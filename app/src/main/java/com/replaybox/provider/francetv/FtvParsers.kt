package com.replaybox.provider.francetv

import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.StreamType
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Pure parsers for France TV payloads (yatta, k7, hdfauth).
 * Every function is tested against JSON fixtures captured from the real APIs
 * (src/test/resources/fixtures/ftv_*.json, measured 2026-11-05) — no network.
 * Measured contract notes live in SPEC §Provider France TV.
 */
object FtvParsers {

    /** Id namespace so the app can route any id back to this provider. */
    const val ID_PREFIX = "ftv::"
    internal const val SEPARATOR = "::"
    internal const val INTEGRALE = "integrale"
    internal const val MISC_SEASON = "Divers"

    private const val PLAYLIST_VIDEO = "playlist_video"
    private const val LIVE = "live"
    private const val NO_END = 2147483647L
    private val SEASON_LABEL = Regex("^Saison\\s*(\\d+)$", RegexOption.IGNORE_CASE)
    private val DATE_FORMAT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("dd/MM/yyyy").withZone(ZoneId.of("Europe/Paris"))

    // ---- Channel listing (flat items across all collections) ----

    fun showsFromChannel(root: JsonObject): List<Show> {
        val featured = featuredEpisodeDates(root)
        val byPath = LinkedHashMap<String, Show>()
        for (collection in FtvJson.objects(root["collections"])) {
            for (item in FtvJson.objects(collection["items"])) {
                val path = FtvJson.str(item, "program_path") ?: continue
                if (byPath.containsKey(path)) continue
                byPath[path] = showFrom(item, path, featured[path])
            }
        }
        return byPath.values.toList()
    }

    /** The Programme of a meta answer (`/apps/program/meta/<path>`), shaped like a listing item; null without a name. */
    fun showFromMeta(root: JsonObject, id: ShowId): Show? =
        if (FtvJson.string(root, "label").isNullOrBlank()) null else showFrom(root, programPath(id), recencyAt = null)

    private fun showFrom(item: JsonObject, path: String, recencyAt: Long?) = Show(
        id = showIdFromPath(path),
        title = FtvJson.str(item, "label") ?: "",
        posterUrl = posterFrom(item),
        synopsis = FtvJson.text(item, "synopsis") ?: FtvJson.text(item, "description"),
        genres = FtvGenres.map(
            FtvJson.str(item, "category", "url_complete"),
            FtvJson.objects(item["sub_categories"]).mapNotNull { FtvJson.str(it, "url_complete") },
        ),
        backdropUrl = imageOf(item, "background_16x9", "vignette_16x9"),
        recencyAt = recencyAt,
    )

    /**
     * Show.recencyAt from a Chaîne page (SPEC §Provider France TV, measured 2026-11-07):
     * `program` items carry no date, but the page also features `integrale` items (an Épisode,
     * its Programme under `program.program_path`) whose `begin_date` is the online date. The
     * latest one per Programme dates it (epoch ms). The `live` collection is skipped: it holds
     * the broadcast on air, whose `begin_date` is still ahead (not an available Épisode yet).
     */
    private fun featuredEpisodeDates(root: JsonObject): Map<String, Long> {
        val latest = HashMap<String, Long>()
        for (collection in FtvJson.objects(root["collections"])) {
            if (FtvJson.str(collection, "type") == LIVE) continue
            for (item in FtvJson.objects(collection["items"])) {
                if (FtvJson.str(item, "type") != INTEGRALE) continue
                val path = FtvJson.str(item, "program", "program_path") ?: continue
                val at = FtvJson.long(item, "begin_date")?.times(1000) ?: continue
                latest[path] = maxOf(latest[path] ?: at, at)
            }
        }
        return latest
    }

    // ---- Program detail: Seasons + Episodes ----

    fun seasonsFromProgram(root: JsonObject, showId: ShowId): List<Season> {
        val numbered = LinkedHashMap<Int, String>()
        var hasVideoCollection = false
        for (collection in FtvJson.objects(root["collections"])) {
            if (FtvJson.str(collection, "type") != PLAYLIST_VIDEO) continue
            hasVideoCollection = true
            val label = FtvJson.str(collection, "label") ?: continue
            val match = SEASON_LABEL.find(label) ?: continue
            val number = match.groupValues[1].toIntOrNull() ?: continue
            numbered.putIfAbsent(number, label)
        }
        return when {
            numbered.isNotEmpty() -> numbered.entries
                .sortedByDescending { it.key }
                .map { (n, label) -> Season(seasonId(showId, n), showId, n, label) }
            // Magazine: the Chaîne does not number episodes — one Season holds
            // every integrale (glossary: Season absent when unnumbered).
            hasVideoCollection -> listOf(Season(seasonId(showId, null), showId, null, MISC_SEASON))
            else -> emptyList()
        }
    }

    fun episodesFromProgram(root: JsonObject, season: SeasonId?): List<Episode> {
        val wanted = season?.value?.substringAfterLast(SEPARATOR)?.takeIf { it.isNotEmpty() }?.toIntOrNull()
        val bySiId = LinkedHashMap<String, Episode>()
        for (collection in FtvJson.objects(root["collections"])) {
            if (FtvJson.str(collection, "type") != PLAYLIST_VIDEO) continue
            for (item in FtvJson.objects(collection["items"])) {
                if (FtvJson.str(item, "type") != INTEGRALE) continue
                val siId = FtvJson.str(item, "si_id") ?: continue
                val itemSeason = FtvJson.int(item, "season")
                if (wanted != null && itemSeason != wanted) continue
                if (bySiId.containsKey(siId)) continue
                bySiId[siId] = Episode(
                    id = EpisodeId(ID_PREFIX + siId),
                    seasonId = season,
                    title = FtvJson.str(item, "episode_title")
                        ?: FtvJson.str(item, "title")
                        ?: siId,
                    synopsis = FtvJson.text(item, "description"),
                    broadcastDate = broadcastDateFrom(item),
                    durationSeconds = FtvJson.int(item, "duration"),
                    thumbnailUrl = vignetteFrom(item),
                    broadcastAt = broadcastInstantFrom(item),
                    publishedAt = FtvJson.long(item, "begin_date")?.let(Instant::ofEpochSecond),
                    availableUntil = availableUntilFrom(item),
                    number = FtvJson.int(item, "episode"),
                )
            }
        }
        return bySiId.values.toList()
    }

    /** Glossary: an Episode is dated by broadcast; yatta gives unix seconds. */
    private fun broadcastDateFrom(item: JsonObject): String? {
        val seconds = FtvJson.int(item, "broadcast_begin_date")
            ?: FtvJson.int(item, "begin_date")
            ?: return null
        return DATE_FORMAT.format(Instant.ofEpochSecond(seconds.toLong()))
    }

    /**
     * Broadcast start with its time (measured 2026-11-07): france.tv shows « Diffusé le … à … »
     * only for items with a `broadcast_channel`; without one (web exclusives, catalogue
     * re-uploads) `broadcast_begin_date` is a placeholder, so no instant is given.
     */
    private fun broadcastInstantFrom(item: JsonObject): Instant? {
        if (FtvJson.string(item, "broadcast_channel").isNullOrBlank()) return null
        return FtvJson.long(item, "broadcast_begin_date")?.let(Instant::ofEpochSecond)
    }

    /** `end_date` is the end of availability; [NO_END] (int32 max, « 19/01/2038 ») means none. */
    private fun availableUntilFrom(item: JsonObject): Instant? =
        FtvJson.long(item, "end_date")?.takeIf { it != NO_END }?.let(Instant::ofEpochSecond)

    // ---- Flux: k7 + hdfauth (see SPEC for the measured contract) ----

    data class ResolvedFlux(
        val manifestUrl: String,
        val type: StreamType,
        val subtitleUrl: String?,
        val subtitleLanguage: String?,
        val signBase: String,
    )

    fun streamFromK7(root: JsonObject): ResolvedFlux {
        val video = FtvJson.obj(root, "video")
            ?: throw FtvHttpException("k7 response has no video object")
        val drm = FtvJson.bool(video, "drm")
        if (drm == true) throw FtvHttpException("France TV flux is DRM-protected: not supported")
        val url = FtvJson.str(video, "url")
            ?: throw FtvHttpException("k7 response has no video.url")
        val format = (FtvJson.str(video, "format") ?: "dash").lowercase()
        val subtitle = FtvJson.objects(FtvJson.array(root, "meta", "subtitles")).firstOrNull()
        return ResolvedFlux(
            manifestUrl = url,
            type = if (format == "hls") StreamType.HLS else StreamType.DASH,
            subtitleUrl = subtitle?.let { FtvJson.str(it, "url") },
            subtitleLanguage = subtitle?.let { FtvJson.str(it, "lang") },
            // video.token carries the hdfauth signing base; SPEC constant as fallback.
            signBase = FtvJson.str(video, "token") ?: FtvHttp.HDFAUTH,
        )
    }

    /** Null when hdfauth signed nothing: no `url`, JSON `null` or blank. */
    fun signedUrl(hdfauth: JsonObject): String? = FtvJson.string(hdfauth, "url")?.takeIf { it.isNotBlank() }

    // ---- Image picking ----

    /**
     * urls are shaped {"w:800": url, "w:0": empty}; pick the widest non-empty
     * entry of the requested image type, falling back to whatever exists.
     */
    private fun imageOf(item: JsonObject, vararg types: String): String? {
        val list = FtvJson.objects(item["images"])
        for (type in types) {
            val urls = list.firstOrNull { FtvJson.str(it, "type") == type }?.get("urls")
                ?: continue
            val best = (urls as? JsonObject)?.entries
                ?.mapNotNull { (key, value) ->
                    val width = key.removePrefix("w:").toIntOrNull() ?: return@mapNotNull null
                    val url = (value as? kotlinx.serialization.json.JsonPrimitive)?.content
                        ?: return@mapNotNull null
                    if (width <= 0) null else width to url
                }
                ?.maxByOrNull { it.first }
                ?.second
            if (best != null) return best
        }
        return null
    }

    private fun posterFrom(item: JsonObject): String? =
        imageOf(item, "vignette_3x4", "vignette_2x3", "background_16x9", "vignette_16x9")

    private fun vignetteFrom(item: JsonObject): String? =
        imageOf(item, "vignette_16x9", "vignette_3x4", "vignette_2x3")

    // ---- Id plumbing ----

    internal fun showIdFromPath(path: String): ShowId = ShowId(ID_PREFIX + path)

    internal fun programPath(showId: ShowId): String = showId.value.removePrefix(ID_PREFIX)

    internal fun programPathOfSeason(seasonId: SeasonId): String =
        seasonId.value.removePrefix(ID_PREFIX).substringBeforeLast(SEPARATOR)

    internal fun siIdOf(episodeId: EpisodeId): String = episodeId.value.removePrefix(ID_PREFIX)

    internal fun seasonId(showId: ShowId, number: Int?): SeasonId =
        SeasonId(showId.value + SEPARATOR + (number?.toString() ?: ""))
}
