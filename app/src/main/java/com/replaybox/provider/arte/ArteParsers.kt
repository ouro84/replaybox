package com.replaybox.provider.arte

import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import com.replaybox.core.model.Titles
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.api.ContentUnavailableException.Reason
import com.replaybox.provider.francetv.FtvJson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One teaser of an Arte zone, or the program itself on its own page. */
data class ArteItem(
    val programId: String,
    val kind: String,
    val title: String,
    val subtitle: String? = null,
    val synopsis: String? = null,
    /** With its `__SIZE__` placeholder, see [ArteParsers.image]. */
    val imageUrl: String? = null,
    val durationSeconds: Int? = null,
    val start: Instant? = null,
    val end: Instant? = null,
    /** False on a programme announced or withdrawn: nothing to play. Null on collections. */
    val hasVideoStreams: Boolean? = null,
    /** `episodeInfo` is present: always null in search results. */
    val hasEpisodeInfo: Boolean = false,
    val season: Int? = null,
    val episode: Int? = null,
    val genreId: Int? = null,
    /** Its `parentCollections[]`: only a programme's own page gives them. */
    val parents: List<ArteParentLink> = emptyList(),
) {
    val isCollection: Boolean get() = programId.startsWith("RC-")

    val isConcert: Boolean get() = genreId == ArteGenres.CONCERT

    /** The title without its « (2/3) ». */
    val baseTitle: String get() = title.replace(PART, "")

    /** « (2/3) » when the title carries it. */
    val part: String? get() = PART.find(title)?.value?.trim()

    /** 2 for « (2/3) ». */
    val partNumber: Int? get() = PART.find(title)?.groupValues?.get(1)?.toIntOrNull()

    /**
     * A sign that this programme is an Épisode of something: Arte numbers it, or its production
     * number (`098037-001-A`) is not the lone `000`. Only a sign: concerts of a festival have
     * it too, and belong to no series.
     */
    val looksLikeEpisode: Boolean
        get() = !isCollection && (hasEpisodeInfo || part != null || programId.split('-').getOrNull(1) != "000")

    /** `098037` of `098037-001-A`: the production the programme belongs to. */
    val production: String get() = programId.substringBefore('-')

    fun isPlayable(now: Instant): Boolean =
        hasVideoStreams != false && start?.isAfter(now) != true && end?.isBefore(now) != true

    private companion object {
        val PART = Regex("""\s*\((\d+)/\d+\)\s*$""")
    }
}

/** A page of items; [next] is the zone's own link to the following page. */
data class ArteContent(val items: List<ArteItem>, val next: String?) {
    companion object {
        val EMPTY = ArteContent(emptyList(), null)
    }
}

/** A collection a programme declares on its page (`parentCollections[]`). */
data class ArteParentLink(val catalogType: String, val kind: String, val id: String, val title: String, val url: String?)

data class ArteZone(val code: String, val content: ArteContent)

/** A collection or program page. */
data class ArtePage(
    val title: String?,
    val kind: String?,
    val zones: List<ArteZone>,
    val synopsis: String? = null,
    val imageUrl: String? = null,
)

/** A programme of the TV guide and when Arte broadcasts it. */
/** [hasReplay] is false when Arte says, before the broadcast too, that there will be no video. */
data class ArteSlot(val programId: String, val startAt: Instant, val hasReplay: Boolean = true)

/** What a Programme page needs: every playable Épisode of a collection, or the lone programme. */
class ArteProgramme private constructor(val title: String, val kind: String?, val items: List<ArteItem>) {

    val isMagazine: Boolean get() = kind == ArteParsers.KIND_MAGAZINE

    companion object {
        /**
         * Arte rarely numbers the Saison of a mini-series (« Les hautes herbes (1/3) », `season`
         * null) or of a film in two parts. When its parts are numbered without a clash they are
         * the Saison 1: only a numbered Saison has a play order (NextEpisodePolicy).
         */
        fun of(title: String, kind: String?, items: List<ArteItem>): ArteProgramme {
            val numbers = items.map { it.episode ?: it.partNumber }
            val oneSeason = kind != ArteParsers.KIND_MAGAZINE && items.size > 1 &&
                items.all { it.season == null } && null !in numbers && numbers.toSet().size == items.size
            val numbered = if (oneSeason) items.mapIndexed { i, item -> item.copy(season = 1, episode = numbers[i]) } else items
            return ArteProgramme(title, kind, numbered)
        }
    }
}

/** Pure parsing of the Arte answers (SPEC « Provider Arte »; fixtures arte_*.json). */
object ArteParsers {

    const val ID_PREFIX = "arte:"
    private const val SEPARATOR = ':'
    const val UNNUMBERED_SEASON = "Épisodes"

    const val KIND_SHOW = "SHOW"
    const val KIND_MAGAZINE = "MAGAZINE"

    /** What can be a Programme or an Épisode; the rest is trailers, clips, bonuses and themes. */
    val KEPT_KINDS = setOf(KIND_SHOW, "TV_SERIES", KIND_MAGAZINE)

    // ---- Pages ----

    fun content(text: String): ArteContent = content(FtvJson.parse(text))

    private fun content(json: JsonElement?): ArteContent = ArteContent(
        items = FtvJson.objects(FtvJson.array(json, "data")).mapNotNull(::item),
        next = FtvJson.string(json, "pagination", "links", "next"),
    )

    /** The TV guide of one day. A programme without a broadcast time is left out. */
    fun guide(text: String): List<ArteSlot> =
        FtvJson.objects(FtvJson.array(FtvJson.parse(text), "zones"))
            .flatMap { FtvJson.objects(FtvJson.array(it, "content", "data")) }
            .mapNotNull { item ->
                val id = FtvJson.string(item, "programId")?.takeIf(ArteHttp::isId) ?: return@mapNotNull null
                instant(FtvJson.string(item, "availability", "upcomingDate"))?.let {
                    ArteSlot(id, it, hasReplay = FtvJson.bool(item, "availability", "hasVideoStreams") != false)
                }
            }

    fun page(text: String): ArtePage {
        val root = FtvJson.parse(text)
        val zones = FtvJson.objects(FtvJson.array(root, "zones"))
        val own = zones.firstOrNull { FtvJson.string(it, "code").orEmpty().startsWith("collection_content_") }
            ?.let { FtvJson.objects(FtvJson.array(it, "content", "data")).firstOrNull() }
        return ArtePage(
            title = FtvJson.string(root, "metadata", "title"),
            kind = FtvJson.string(own, "kind", "code")
                ?: FtvJson.string(root, "stats", "serverSideTracking", "content", "kind"),
            zones = zones.map { zone ->
                ArteZone(
                    code = FtvJson.string(zone, "code").orEmpty(),
                    content = content(FtvJson.obj(zone, "content")),
                )
            },
            synopsis = (FtvJson.string(own, "shortDescription") ?: FtvJson.string(root, "metadata", "description"))
                ?.let(FtvJson::plainText)?.trim()?.ifEmpty { null },
            imageUrl = FtvJson.string(own, "mainImage", "url"),
        )
    }

    private fun parents(item: JsonObject): List<ArteParentLink> =
        FtvJson.objects(FtvJson.array(item, "parentCollections")).mapNotNull { parent ->
            ArteParentLink(
                catalogType = FtvJson.string(parent, "catalogType").orEmpty(),
                kind = FtvJson.string(parent, "kind").orEmpty(),
                id = FtvJson.string(parent, "programId") ?: return@mapNotNull null,
                title = FtvJson.string(parent, "title") ?: return@mapNotNull null,
                url = FtvJson.string(parent, "url"),
            )
        }

    private fun item(json: JsonObject): ArteItem? {
        // An id goes into paths and stored rows: one of another shape skips its item only.
        val id = FtvJson.string(json, "programId")?.takeIf { ArteHttp.isId(it) } ?: return null
        val title = FtvJson.string(json, "title")?.trim()?.ifEmpty { null } ?: return null
        val info = FtvJson.obj(json, "episodeInfo")
        return ArteItem(
            programId = id,
            // A program page fixture may omit it; a program is a SHOW unless told otherwise.
            kind = FtvJson.string(json, "kind", "code") ?: KIND_SHOW,
            title = title,
            subtitle = FtvJson.string(json, "subtitle")?.trim()?.ifEmpty { null },
            synopsis = FtvJson.string(json, "shortDescription")?.let(FtvJson::plainText)?.trim()?.ifEmpty { null },
            imageUrl = FtvJson.string(json, "mainImage", "url"),
            durationSeconds = FtvJson.int(json, "duration")?.takeIf { it > 0 },
            start = instant(FtvJson.string(json, "availability", "start")),
            end = instant(FtvJson.string(json, "availability", "end")),
            hasVideoStreams = FtvJson.bool(json, "availability", "hasVideoStreams"),
            hasEpisodeInfo = info != null,
            season = FtvJson.int(info, "season"),
            episode = FtvJson.int(info, "episode"),
            genreId = FtvJson.int(json, "genre", "id"),
            parents = parents(json),
        )
    }

    /** `Z` in the listings, `+00:00` in the search, `+01:00` in the time slot. */
    fun instant(raw: String?): Instant? = raw?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }

    // ---- Images (sizes checked 2026-12-22) ----

    /** A true portrait: Arte crops it itself, and `?type=TEXT` draws the title on it. */
    const val POSTER = "500x750"
    const val BACKDROP = "1280x720"
    const val THUMBNAIL = "480x270"

    /** Only the poster carries Arte's title: key art sits behind the app's own. */
    fun image(url: String?, size: String): String? {
        val sized = url?.takeIf { it.startsWith("https://") }?.substringBefore('?')?.replace("__SIZE__", size) ?: return null
        return if (size == POSTER) "$sized?type=TEXT" else sized
    }

    // ---- Ids ----

    fun showId(id: String) = ShowId(ID_PREFIX + id)

    fun arteId(show: ShowId): String = show.value.removePrefix(ID_PREFIX)

    /** `arte:RC-021790:2`, or `arte:RC-021790:` for the unnumbered Saison: never equal to the ShowId. */
    private fun seasonId(show: ShowId, number: Int?) = SeasonId(show.value + SEPARATOR + (number ?: ""))

    fun showOf(season: SeasonId): ShowId = ShowId(season.value.substringBeforeLast(SEPARATOR))

    fun programId(episode: EpisodeId): String = episode.value.removePrefix(ID_PREFIX)

    // ---- Saisons and Épisodes ----

    /** The zones of a collection page that hold its Épisodes. */
    fun episodeZones(page: ArtePage): List<ArteZone> {
        val videos = page.zones.filter { it.code.startsWith("collection_videos_") }
        val parts = page.zones.filter { it.code.startsWith("collection_subcollection_") }
        // A magazine's sub-collections are themes (« Top 5 ») repeating the same videos; a
        // series has one per Saison and leaves the videos zone empty, or the reverse.
        if (page.kind == KIND_MAGAZINE && videos.any { it.content.items.isNotEmpty() }) return videos
        return parts + videos
    }

    /** The programmes a page of [zones] offers as Épisodes, each once, announced and expired ones left out. */
    fun playable(items: List<ArteItem>, now: Instant): List<ArteItem> =
        items.filter { it.kind == KIND_SHOW && it.isPlayable(now) }.distinctBy { it.programId }

    /**
     * Saisons newest first, then one for the Épisodes without a Saison (the only one for a film
     * and for most magazines). A magazine's Saisons are its years: they keep their name but no
     * number, so the app treats it as a magazine (newest Épisode first, no Épisode suivant).
     */
    fun seasons(show: ShowId, programme: ArteProgramme): List<Season> {
        val numbers = programme.items.mapNotNull { it.season }.distinct().sortedDescending()
        val named = numbers.map { n ->
            Season(seasonId(show, n), show, n.takeUnless { programme.isMagazine }, "Saison $n")
        }
        if (named.isNotEmpty() && programme.items.none { it.season == null }) return named
        return named + Season(seasonId(show, null), show, null, UNNUMBERED_SEASON)
    }

    fun episodes(season: SeasonId, programme: ArteProgramme): List<Episode> {
        val wanted = season.value.substringAfterLast(SEPARATOR)
        return programme.items
            .filter { (it.season?.toString() ?: "") == wanted }
            .map { item ->
                Episode(
                    id = EpisodeId(ID_PREFIX + item.programId),
                    seasonId = season,
                    title = episodeTitle(item, programme),
                    synopsis = item.synopsis,
                    broadcastDate = item.start?.let(DISPLAY_DATE::format),
                    durationSeconds = item.durationSeconds,
                    thumbnailUrl = image(item.imageUrl, THUMBNAIL),
                    publishedAt = item.start,
                    availableUntil = item.end,
                    // A number sorts the Saison oldest first (CatalogStore): not for a magazine.
                    number = item.episode.takeUnless { programme.isMagazine },
                )
            }
    }

    /**
     * Arte writes the Programme's name in either field: « Westend Girl (1/6) » with « Joyeux
     * anniversaire » below, or « Génération Timothée Chalamet » with « Blow up » below. The
     * Épisode takes the other one, and keeps its « (1/3) ».
     */
    private fun episodeTitle(item: ArteItem, programme: ArteProgramme): String {
        val subtitle = item.subtitle?.takeIf { programme.items.size > 1 || programme.kind != null } ?: return item.title
        val show = Titles.normalize(programme.title)
        if (Titles.normalize(subtitle) == show) return item.title
        val base = Titles.normalize(item.baseTitle)
        if (!base.startsWith(show) && !show.startsWith(base)) return item.title
        return listOfNotNull(subtitle, item.part).joinToString(" ")
    }

    private val DISPLAY_DATE: DateTimeFormatter =
        DateTimeFormatter.ofPattern("dd/MM/yyyy").withZone(ZoneId.of("Europe/Paris"))

    // ---- Flux ----

    /**
     * The French HLS master of a player config, or why there is none. HTTP 200 covers every
     * case, down to a playable trailer under the id of a programme not online yet: that one is
     * never returned as the Épisode.
     */
    fun stream(text: String, now: Instant): Stream {
        val config = FtvJson.obj(FtvJson.parse(text), "data", "attributes")
        // First: before its rights begin, a config may also carry a clip, or no stream at all.
        if (instant(FtvJson.string(config, "rights", "begin"))?.isAfter(now) == true) {
            throw ContentUnavailableException(Reason.NOT_YET_AVAILABLE)
        }
        val error = FtvJson.string(config, "error", "code").orEmpty()
        val streams = FtvJson.objects(FtvJson.array(config, "streams"))
        if (FtvJson.bool(config, "restriction", "geoblocking", "restrictedArea") == true || "GEO" in error) {
            throw ContentUnavailableException(Reason.GEOBLOCKED)
        }
        // Outside 22:00-06:00: no stream and ERROR_AGE_RESTRICTION_16 (measured 2026-12-22, 14:00).
        if (error.startsWith("ERROR_AGE") || (streams.isEmpty() && FtvJson.obj(config, "restriction", "timeSlot") != null)) {
            throw ContentUnavailableException(Reason.AGE_SLOT)
        }
        if (isClip(config)) throw ContentUnavailableException(Reason.NOT_YET_AVAILABLE)
        val over = instant(FtvJson.string(config, "rights", "end"))?.isBefore(now) == true
        if (over || error == "ERROR_NO_RIGHTS") throw ContentUnavailableException(Reason.EXPIRED)
        val url = streams
            .filter { "HLS" in FtvJson.string(it, "protocol").orEmpty() }
            .mapNotNull { stream -> FtvJson.string(stream, "url")?.takeIf { it.startsWith("https://") }?.let { it to frenchRank(stream) } }
            .minByOrNull { it.second }
            ?.first
            // Arte's own French sentence when it gives one.
            ?: throw IOException(FtvJson.string(config, "error", "title") ?: "Aucun Flux dans la réponse d'Arte.")
        return Stream(url, StreamType.HLS)
    }

    private fun isClip(config: JsonObject?): Boolean =
        FtvJson.string(config, "metadata", "providerId").orEmpty().endsWith("_CLIP") ||
            FtvJson.string(config, "stat", "serverSideTracking", "kind") in CLIP_KINDS ||
            FtvJson.objects(FtvJson.array(config, "stickers")).any { FtvJson.string(it, "code") in CLIP_KINDS }

    private val CLIP_KINDS = setOf("CLIP", "TRAILER")

    /**
     * 0 for plain French audio, then any French audio, French subtitles, the rest. Usually one
     * master carries every version; when Arte splits them, the plain French one was measured to
     * hold the subtitles for the deaf as well (2026-12-22), so nothing is lost by taking it.
     */
    private fun frenchRank(stream: JsonObject): Int =
        FtvJson.objects(FtvJson.array(stream, "versions")).minOfOrNull { version ->
            val described = FtvJson.bool(version, "audioDescription") == true
            val captioned = FtvJson.bool(version, "closedCaptioning") == true
            val foreignSubtitles = FtvJson.string(version, "subtitleLanguage") !in setOf(null, "", "und", "fr")
            when {
                described -> 4
                FtvJson.string(version, "audioLanguage") == "fr" -> if (captioned || foreignSubtitles) 1 else 0
                FtvJson.string(version, "subtitleLanguage") == "fr" -> 2
                else -> 3
            }
        } ?: 3
}

