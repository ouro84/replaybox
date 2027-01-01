package com.replaybox.provider.tv5monde

import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import com.replaybox.core.model.Titles
import com.replaybox.provider.francetv.FtvJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One page of the listing: [count] titles, of which France can watch [shows] now; [total] counts every page of its type. */
class Tv5Page(val shows: List<Show>, val total: Int, val count: Int)

/** A Saison and the Épisodes France can watch. */
class Tv5Season(val season: Season, val episodes: List<Episode>)

/** Pure parsing of the TV5MONDE+ answers (SPEC « Provider TV5MONDE+ »; fixtures tv5_*.json). */
object Tv5Parsers {

    const val ID_PREFIX = "tv5:"
    private const val SEPARATOR = ':'
    private const val UNNUMBERED_SEASON = "Épisodes"

    // ---- Ids ----

    private fun showId(asset: String) = ShowId(ID_PREFIX + asset)

    fun asset(id: String): String = id.removePrefix(ID_PREFIX)

    /** `tv5:<asset>:2`, or `tv5:<asset>:` without a number: never equal to the ShowId. */
    private fun seasonId(show: ShowId, number: Int?) = SeasonId(show.value + SEPARATOR + (number ?: ""))

    fun showOf(season: SeasonId): ShowId = ShowId(season.value.substringBeforeLast(SEPARATOR))

    // ---- Listing and search ----

    /** Throws [IllegalArgumentException] when the answer has no list or no total: an empty page would drop what was listed before. */
    fun page(text: String, now: Instant): Tv5Page {
        val root = FtvJson.parse(text)
        val items = requireNotNull(FtvJson.array(root, "items")) { "no items" }
        val total = requireNotNull(FtvJson.int(root, "totalCount")) { "no total" }
        return Tv5Page(FtvJson.objects(items).mapNotNull { show(it, now) }, total, items.size)
    }

    fun search(text: String, now: Instant): List<Show> =
        FtvJson.objects(FtvJson.array(FtvJson.parse(text), "items")).mapNotNull { FtvJson.obj(it, "asset") }.mapNotNull { show(it, now) }

    /**
     * Null when France cannot watch it now: `allowedCountry` lets through titles that ended or have not
     * begun, 3 of the 76 in French of a saved page.
     */
    private fun show(asset: JsonObject, now: Instant): Show? {
        window(asset, now) ?: return null
        // An id goes into paths and stored rows: one of another shape skips its item only.
        val id = FtvJson.string(asset, "assetId")?.takeIf(Tv5Http::isId) ?: return null
        val texts = texts(asset)
        val title = title(texts) ?: return null
        val images = images(texts.first())
        return Show(
            id = showId(id),
            title = title,
            posterUrl = images["poster"],
            synopsis = synopsis(texts.first(), title),
            genres = Tv5Genres.map(tags(asset, "category_new", "cat_new_"), tags(asset, "subcategory_new", "subcat_new_")),
            backdropUrl = images["cover"] ?: images["thumbnail"] ?: images["other"],
            recencyAt = recency(asset, now),
        )
    }

    /** `cat_new_films_74079A` is « films ». */
    private fun tags(asset: JsonObject, type: String, prefix: String): List<String> =
        FtvJson.objects(FtvJson.array(asset, "tags")).filter { FtvJson.string(it, "type") == type }
            .flatMap { FtvJson.objects(FtvJson.array(it, "tagValues")) }
            .mapNotNull { FtvJson.string(it, "tagId")?.takeIf { id -> id.startsWith(prefix) }?.removePrefix(prefix)?.substringBeforeLast('_') }

    /** A rerun announced for next week is already dated: it makes nothing recent today. */
    private fun recency(asset: JsonObject, now: Instant): Long? =
        publications(asset).filter { it.forFrance }.mapNotNull { it.published }.filterNot { it.isAfter(now) }.maxOrNull()?.toEpochMilli()

    // ---- Texts and images ----

    /** The French texts first, then the other languages: a title without a French one keeps its own. */
    private fun texts(asset: JsonObject): List<JsonObject> {
        val all = FtvJson.objects(FtvJson.array(asset, "localized"))
        val french = all.firstOrNull { FtvJson.string(it, "locale") == "fr" }
        // Without French, an empty first one: a German synopsis says nothing here.
        return listOf(french ?: JsonObject(emptyMap())) + (all - setOfNotNull(french))
    }

    private fun title(texts: List<JsonObject>): String? = texts.firstNotNullOfOrNull { FtvJson.string(it, "title")?.trim()?.ifEmpty { null } }

    /**
     * What the Programme is about, on one line. `description` may open with the title and ends with the
     * credits, paragraphs apart; `shortDescription`, when asked for, has neither.
     */
    private fun synopsis(text: JsonObject, title: String): String? {
        FtvJson.string(text, "shortDescription")?.let(::oneLine)?.let { return it }
        return FtvJson.string(text, "description").orEmpty().split(PARAGRAPH).mapNotNull(::oneLine)
            .firstOrNull { Titles.normalize(it) != Titles.normalize(title) }
    }

    private fun oneLine(text: String): String? = FtvJson.plainText(text).replace(LINE, " ").trim().ifEmpty { null }

    private val PARAGRAPH = Regex("""\r\s*\r|\n\s*\n""")
    private val LINE = Regex("""\s*[\r\n]+\s*""")

    /** The first address of each type: `poster` is upright, `cover` and `thumbnail` wide, `other` the still of an Épisode. */
    private fun images(text: JsonObject): Map<String, String> {
        val found = HashMap<String, String>()
        for (image in FtvJson.objects(FtvJson.array(text, "images"))) {
            val url = FtvJson.string(image, "url")?.takeIf { it.startsWith("https://") && !it.endsWith(".svg") } ?: continue
            FtvJson.string(image, "type")?.let { found.putIfAbsent(it, url) }
        }
        return found
    }

    // ---- What France can watch ----

    private class Publication(val forFrance: Boolean, val published: Instant?, val from: Instant, val to: Instant)

    /**
     * The signals TV5MONDE+ serves France with (measured 2027-01-01). Each publication belongs to one
     * signal and has its own countries and dates; the others are for other parts of the world, even when
     * they name no country.
     */
    private val FRANCE_PRODUCTS = setOf("channel-29_74079A", "channel-61_74079A")

    private fun publications(asset: JsonObject): List<Publication> =
        FtvJson.objects(FtvJson.array(asset, "publications")).map { publication ->
            val countries = strings(publication, "countries")
            Publication(
                forFrance = strings(publication, "products").any { it in FRANCE_PRODUCTS } && (countries.isEmpty() || "FR" in countries),
                published = instant(FtvJson.string(publication, "publicationDate")),
                from = instant(FtvJson.string(publication, "fromDate")) ?: Instant.MIN,
                to = instant(FtvJson.string(publication, "toDate")) ?: Instant.MAX,
            )
        }

    private fun strings(json: JsonObject, key: String): List<String> =
        FtvJson.array(json, key).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }

    private fun instant(raw: String?): Instant? = raw?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }

    private class Window(val from: Instant, val to: Instant)

    /** When France can watch [asset], [now] included; null when it cannot. Publications that follow each other are one. */
    private fun window(asset: JsonObject, now: Instant): Window? {
        val windows = ArrayList<Window>()
        for (next in publications(asset).filter { it.forFrance }.sortedBy { it.from }) {
            val last = windows.lastOrNull()?.takeIf { next.from <= it.to }
            if (last != null) windows[windows.lastIndex] = Window(last.from, maxOf(last.to, next.to)) else windows += Window(next.from, next.to)
        }
        return windows.firstOrNull { it.from <= now && now < it.to }
    }

    // ---- Programme page ----

    /** Saisons newest first, those without an Épisode for France left out. A film is one Épisode. */
    fun programme(text: String, show: ShowId, now: Instant): List<Tv5Season> {
        val root = FtvJson.parse(text)
        if (FtvJson.string(root, "type") == Tv5Type.MOVIE.name) {
            val season = Season(seasonId(show, null), show, null, UNNUMBERED_SEASON)
            return listOfNotNull(episode(root, season.id, numbered = false, now)?.let { Tv5Season(season, listOf(it)) })
        }
        // « Le journal Afrique » has two Saisons « 2025 »: one for the viewer.
        return FtvJson.objects(FtvJson.array(root, "seasons")).groupBy { FtvJson.int(it, "season") }.entries
            .sortedByDescending { it.key ?: Int.MIN_VALUE }
            .mapNotNull { (number, parts) -> season(show, number, parts, now) }
    }

    private fun season(show: ShowId, number: Int?, parts: List<JsonObject>, now: Instant): Tv5Season? {
        val id = seasonId(show, number)
        // News and magazines count their Saisons in years: newest Épisode first, and none that follows.
        val numbered = number != null && number < FIRST_YEAR
        val episodes = parts.flatMap { FtvJson.objects(FtvJson.array(it, "episodes")) }
            .mapNotNull { episode(it, id, numbered, now) }.distinctBy { it.id }
            .let { all -> if (numbered) all else all.sortedByDescending { it.publishedAt } }
        if (episodes.isEmpty()) return null
        val title = if (numbered) "Saison $number" else title(texts(parts.first())) ?: number?.toString() ?: UNNUMBERED_SEASON
        return Tv5Season(Season(id, show, number.takeIf { numbered }, title), episodes)
    }

    private fun episode(asset: JsonObject, season: SeasonId, numbered: Boolean, now: Instant): Episode? {
        val id = FtvJson.string(asset, "assetId")?.takeIf(Tv5Http::isId) ?: return null
        val window = window(asset, now) ?: return null
        val texts = texts(asset)
        val title = title(texts) ?: return null
        val images = images(texts.first())
        val from = window.from.takeIf { it != Instant.MIN }
        return Episode(
            id = EpisodeId(ID_PREFIX + id),
            seasonId = season,
            title = title,
            synopsis = synopsis(texts.first(), title),
            broadcastDate = from?.let(DISPLAY_DATE::format),
            durationSeconds = FtvJson.long(asset, "duration")?.let { (it / 1000).toInt() }?.takeIf { it > 0 },
            thumbnailUrl = images["other"] ?: images["thumbnail"] ?: images["cover"],
            publishedAt = from,
            availableUntil = window.to.takeIf { it < NO_END },
            number = if (numbered) FtvJson.int(asset, "episode") else null,
        )
    }

    private const val FIRST_YEAR = 1900

    /** « 3999-12-30 » and « 4000-01-01 » are how TV5MONDE+ writes « for good ». */
    private val NO_END: Instant = Instant.parse("3000-01-01T00:00:00Z")

    private val DISPLAY_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy").withZone(ZoneId.of("Europe/Paris"))

    // ---- Session and Flux ----

    /** Throws [IllegalArgumentException] when the answer has no session. */
    fun session(text: String): Tv5Token {
        val root = FtvJson.parse(text)
        val value = requireNotNull(FtvJson.string(root, "sessionToken")?.ifEmpty { null }) { "no session" }
        return Tv5Token(value, instant(FtvJson.string(root, "expirationDateTime"))?.toEpochMilli())
    }

    /**
     * The DASH manifest and where its Widevine licence is asked. The licence answer itself was never
     * measured: it is taken as raw Widevine, without a header of ours (SPEC), here and nowhere else.
     */
    fun stream(text: String): Stream {
        val format = FtvJson.objects(FtvJson.array(FtvJson.parse(text), "formats"))
            .filter { FtvJson.string(it, "format") == "DASH" }
            .firstOrNull { FtvJson.obj(it, "drm") == null || licence(it) != null }
        val manifest = FtvJson.string(format, "mediaLocator")?.takeIf { it.startsWith("https://") }
        requireNotNull(manifest) { "no DASH Flux" }
        return Stream(manifest, StreamType.DASH, licenseUrl = format?.let(::licence), licenseResponseField = null)
    }

    private fun licence(format: JsonObject): String? =
        FtvJson.string(format, "drm", "com.widevine.alpha", "licenseServerUrl")?.takeIf { it.startsWith("https://") }

    /** The word an error answer gives: `{"httpCode":404,"message":"UNKNOWN_ASSET"}`. Anything else may hold a secret. */
    fun reason(text: String): String? =
        runCatching { FtvJson.string(FtvJson.parse(text), "message") }.getOrNull()?.takeIf { REASON.matches(it) }

    private val REASON = Regex("[A-Z]+(_[A-Z]+){0,5}")
}
