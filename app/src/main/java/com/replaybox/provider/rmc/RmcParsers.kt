package com.replaybox.provider.rmc

import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Titles
import com.replaybox.provider.m6.M6Parsers.get
import com.replaybox.provider.m6.M6Parsers.objects
import com.replaybox.provider.m6.M6Parsers.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * A Programme as one list of RMC+ shows it. [genres] is null when the tile says nothing of its kind.
 * [own] is false when the tile is another one's that opens this page: often an Épisode's, with its title.
 * [video] is what « regarder » plays.
 */
data class RmcTile(
    val id: ShowId,
    val title: String,
    val synopsis: String?,
    val portrait: String?,
    val square: String?,
    val landscape: String?,
    val genres: Set<Genre>?,
    val broadcastAt: Instant?,
    val availableUntil: Instant?,
    val own: Boolean = true,
    val video: String? = null,
)

/**
 * A list of a page: the Programmes among its [shown] tiles, out of [total]. [more] is the address of
 * the whole list, when there is one.
 */
data class RmcRail(val title: String, val tiles: List<RmcTile>, val shown: Int, val total: Int, val more: String?)

/** What the page of a Programme gives: one request for its Saisons and all their Épisodes. */
class RmcProgramme(val show: Show, val seasons: List<Season>, private val episodes: Map<SeasonId, List<Episode>>) {
    fun episodes(season: SeasonId): List<Episode> = episodes[season].orEmpty()
}

/** The pages of RMC+ (SPEC « Provider RMC+ », answers of 2026-12-31 and 2027-01-01). Ids: `rmc:<id>`. */
object RmcParsers {
    const val ID_PREFIX = "rmc:"
    private const val SEPARATOR = ":"

    // ---- Lists ----

    /** The lists of a page, or the only one of a whole list, in page order. */
    fun rails(body: String): List<RmcRail> = sections(body).mapNotNull { section ->
        // « composant_simple » has an object there.
        val items = get(section, "items") as? JsonArray ?: return@mapNotNull null
        RmcRail(
            title = text(section, "titre").orEmpty(),
            tiles = objects(items).mapNotNull { tile(it, landscape = str(section, "format") == LANDSCAPE) },
            shown = items.size,
            total = str(section, "total_items")?.toIntOrNull() ?: items.size,
            more = str(section, "voir_plus", "endpoint")?.takeIf { it.startsWith("/page?") && LIST_PAGE in it },
        )
    }

    private fun sections(body: String): List<JsonObject> =
        objects(get(RmcPlayer.parse(body), "sections") as? JsonArray ?: throw RmcHttpException(200, "answer has no sections"))

    /** Null for what is no Programme: an extra, a Chaîne, a category. */
    private fun tile(item: JsonObject, landscape: Boolean): RmcTile? {
        val id = programmeId(item) ?: return null
        val title = text(item, "background_image", "alt") ?: text(item, "infos_survol", "titre") ?: return null
        val label = get(item, "infos_survol", "etiquette") ?: get(item, "etiquette")
        val nature = str(label, "nature")
        if (nature == EXTRA) return null
        val genre = str(label, "genre")
        val art = art(item, landscape)
        return RmcTile(
            id = ShowId(ID_PREFIX + id),
            title = title,
            synopsis = text(item, "description"),
            portrait = art.portrait,
            square = art.square,
            landscape = art.landscape,
            genres = if (nature == null && genre == null) null else RmcGenres.map(nature, genre),
            broadcastAt = date(item, BROADCAST),
            availableUntil = date(item, UNTIL),
            own = str(item, "id") == id,
            video = video(item),
        )
    }

    /**
     * The id of the page a tile opens, which is not always the tile's own. An edited page
     * (`fip-edito`) goes by a name; its tile then carries the id of the ordinary page, a number.
     */
    private fun programmeId(item: JsonObject): String? {
        for (link in links(item, "lien")) {
            PROGRAMME_LINK.find(link)?.let { return it.groupValues[1] }
            if (EDITED_LINK in link) return str(item, "id")?.takeIf { id -> id.isNotEmpty() && id.all { it in '0'..'9' } }
        }
        return null
    }

    private fun links(item: JsonElement?, type: String): List<String> =
        objects(get(item, "call_to_actions")).filter { str(it, "type") == type }.mapNotNull { str(it, "endpoint") }

    private fun video(item: JsonElement): String? =
        links(item, "regarder").firstNotNullOfOrNull { PLAYER_LINK.find(it)?.groupValues?.get(1) }

    private class Art(val portrait: String?, val square: String?, val landscape: String?)

    /** One address, or one per shape. In a [landscape] list the only address is a landscape one. */
    private fun art(item: JsonElement?, landscape: Boolean = false): Art {
        val url = get(item, "background_image", "url")
        if (url is JsonObject) return Art(null, str(url, "square"), str(url, "landscape"))
        val only = str(item, "background_image", "url")
        return if (landscape) Art(null, null, only) else Art(only, null, null)
    }

    // ---- Programme page ----

    /** The page of [id] without what ended before [now]. Without an Épisode tab, it is a film. */
    fun programme(id: ShowId, body: String, now: Instant): RmcProgramme {
        val sections = sections(body)
        val banner = sections.firstOrNull { str(it, "type") == "herobannerFIP" }?.let { get(it, "item") }
            ?: throw RmcHttpException(200, "Programme page has no banner")
        val art = art(banner)
        val show = Show(
            id = id,
            title = text(banner, "titre") ?: text(banner, "background_image", "alt").orEmpty(),
            posterUrl = art.portrait ?: art.square,
            synopsis = text(banner, "description"),
            genres = RmcGenres.map(str(banner, "etiquette", "nature"), str(banner, "etiquette", "genre")),
            backdropUrl = art.landscape,
        )
        val rails = sections.filter { str(it, "type") == "onglet" }.flatMap { objects(get(it, "items")) }
            .filter { tab -> text(tab, "titre")?.let(Titles::normalize) in EPISODE_TABS }
            .flatMap { objects(get(it, "sections")) }
        val byNumber = LinkedHashMap<Int?, List<Episode>>()
        fun add(number: Int?, listed: List<Episode?>) {
            val kept = listed.filterNotNull().filterNot { it.availableUntil?.isBefore(now) == true }
            if (kept.isNotEmpty()) byNumber[number] = (byNumber[number].orEmpty() + kept).distinctBy { it.id }
        }
        if (rails.isEmpty()) {
            add(null, listOf(episode(banner, seasonId(id, null), number = null)))
        } else {
            for (rail in rails) {
                val number = text(rail, "titre")?.let { SEASON_TITLE.matchEntire(it) }?.groupValues?.get(1)?.toIntOrNull()
                add(number, objects(get(rail, "items")).map { episode(it, seasonId(id, number), number) })
            }
        }
        // Under « Replay » as well as in its own Saison.
        val numbered = byNumber.filterKeys { it != null }.values.flatten().mapTo(HashSet()) { it.id }
        val rest = byNumber.remove(null).orEmpty().filterNot { it.id in numbered }
        if (rest.isNotEmpty()) byNumber[null] = rest
        val numbers = byNumber.keys.sortedWith(compareByDescending<Int?, Int?>(nullsFirst()) { it })
        return RmcProgramme(
            show,
            numbers.map { Season(seasonId(id, it), id, it, if (it == null) UNNUMBERED_SEASON else "Saison $it") },
            byNumber.mapKeys { (number, _) -> seasonId(id, number) },
        )
    }

    /** Null when nothing plays it. [number] is its Saison's. */
    private fun episode(item: JsonElement, season: SeasonId, number: Int?): Episode? {
        val id = video(item) ?: return null
        val broadcastAt = date(item, BROADCAST)
        val art = art(item)
        return Episode(
            id = EpisodeId(ID_PREFIX + id),
            seasonId = season,
            title = text(item, "titre") ?: text(item, "background_image", "alt") ?: id,
            synopsis = text(item, "description"),
            broadcastDate = broadcastAt?.let(DISPLAY_DATE::format),
            durationSeconds = str(item, "etiquette", "duree")?.let(::seconds),
            thumbnailUrl = art.landscape ?: art.portrait ?: art.square,
            broadcastAt = broadcastAt,
            availableUntil = date(item, UNTIL),
            // « Replay » mixes the Épisodes of several Saisons: their numbers would sort them wrongly.
            number = str(item, "etiquette", "saison_episode")?.let { EPISODE_NUMBER.find(it)?.destructured }
                ?.let { (inSeason, episode) -> episode.toIntOrNull().takeIf { number != null && inSeason.toIntOrNull() == number } },
        )
    }

    // ---- Dates and lengths ----

    /** End of availability of a page, a tile or a player answer. */
    internal fun availableUntil(item: JsonElement): Instant? = date(item, UNTIL)

    internal fun broadcastAt(item: JsonElement): Instant? = date(item, BROADCAST)

    /** RMC+ puts either date under either name: its sentence alone tells which one it is. */
    private fun date(item: JsonElement?, sentence: String): Instant? =
        listOf("info_publication", "info_diffusion").filter { str(item, it, "texte")?.startsWith(sentence) == true }
            .firstNotNullOfOrNull { key -> str(item, key, "date")?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() } }

    /** « 1h40m », « 46m », « 30s ». */
    internal fun seconds(text: String): Int? {
        val (hours, minutes, seconds) = LENGTH.matchEntire(text.trim())?.destructured ?: return null
        val total = (hours.toIntOrNull() ?: 0) * 3600 + (minutes.toIntOrNull() ?: 0) * 60 + (seconds.toIntOrNull() ?: 0)
        return total.takeIf { it > 0 }
    }

    // ---- Ids ----

    internal fun bare(id: String): String = id.removePrefix(ID_PREFIX)

    /** `rmc:<id>:<number>` → the Show id. */
    internal fun showOf(season: SeasonId): ShowId = ShowId(season.value.substringBeforeLast(SEPARATOR))

    private fun seasonId(show: ShowId, number: Int?) = SeasonId(show.value + SEPARATOR + (number ?: ""))

    private fun text(element: JsonElement?, vararg path: String): String? = str(element, *path)?.trim()?.takeIf { it.isNotEmpty() }

    private const val LIST_PAGE = "page_type=mosaique"
    private const val EDITED_LINK = "page_type=fip-edito&"
    private const val EXTRA = "Bonus"
    private const val LANDSCAPE = "landscape"
    private const val UNTIL = "Disponible jusqu"
    private const val BROADCAST = "Diffusé le"
    private const val UNNUMBERED_SEASON = "Épisodes"
    private val EPISODE_TABS = setOf("episodes", "replay")
    private val PROGRAMME_LINK = Regex("""page_type=fip&page_id=([\w-]+)""")
    private val PLAYER_LINK = Regex("""page_type=player&page_id=([\w-]+)""")
    private val SEASON_TITLE = Regex("""Saison (\d+)""")
    private val EPISODE_NUMBER = Regex("""S(\d+) E(\d+)""")
    private val LENGTH = Regex("""(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s)?""")
    private val DISPLAY_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy").withZone(ZoneId.of("Europe/Paris"))
}
