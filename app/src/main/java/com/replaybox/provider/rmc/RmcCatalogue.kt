package com.replaybox.provider.rmc

import com.replaybox.core.model.Genre
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Titles
import java.time.Instant

/** What a refresh reads, and the listing it makes of it (SPEC « Provider RMC+ »). RMC+ has no Index. */
object RmcCatalogue {

    /** The home page, the five categories, then the Chaînes. */
    val PAGES: List<String> = listOf(
        RmcHttp.HOME,
        "divertissement", "documentaires", "fiction", "info", "sport",
        "bfmtv", "rmc-story", "rmc-decouverte", "rmc-life", "brut", "rmc-radio", "bfm-business", "tech-co",
    )

    /** Requests of one refresh, [PAGES] included. */
    const val MAX_REQUESTS = 40

    /**
     * The [max] lists of [rails] worth reading whole: only the cut ones, « Tous les programmes » first,
     * then the longest. Two pages often show the same list, sometimes under two names: the same
     * address, or the same first Programmes, is read once.
     */
    fun lists(rails: List<RmcRail>, max: Int): List<RmcRail> = rails
        .filter { it.more != null && it.total > it.shown && it.tiles.isNotEmpty() }
        .sortedWith(compareByDescending<RmcRail> { Titles.normalize(it.title) == EVERYTHING }.thenByDescending { it.total })
        .distinctBy { rail -> rail.more?.let { LIST_ID.find(it)?.value ?: it } }
        .distinctBy { rail -> rail.tiles.mapTo(HashSet()) { it.id } }
        .take(max)

    /**
     * Every Programme of [rails] once, in their order, without what ended before [now]. A tile without a
     * label takes the Genre of its list ([genreOf]), else of a Programme with its title; its own label
     * wins. Programmes that share a title: see [samePages] and [numbers].
     */
    fun shows(rails: List<RmcRail>, now: Instant): List<Show> {
        val byId = rails.flatMap { it.tiles }.groupBy { it.id }
        val titles = byId.mapValues { (_, same) -> (same.firstOrNull { it.own } ?: same.first()).title }
        val kept = samePages(byId, titles)
        val inherited = HashMap<ShowId, Set<Genre>>()
        for (rail in rails) {
            val genre = genreOf(rail.tiles) ?: continue
            for (tile in rail.tiles) inherited.putIfAbsent(kept.getValue(tile.id), setOf(genre))
        }
        val programmes = byId.keys.groupBy { kept.getValue(it) }.mapValues { (_, ids) -> ids.flatMap { byId.getValue(it) } }
        val genres = programmes.mapValues { (id, all) ->
            val labels = all.mapNotNull { it.genres }
            labels.firstOrNull { it.isNotEmpty() } ?: if (labels.isEmpty()) inherited[id].orEmpty() else emptySet()
        }
        // The pages of one series: RMC+ labels one of them.
        val byTitle = HashMap<String, Set<Genre>>()
        for ((id, known) in genres) if (known.isNotEmpty()) byTitle.putIfAbsent(Titles.normalize(titles.getValue(id)), known)
        val numbers = numbers(rails, titles, kept)
        return programmes.mapNotNull { (id, all) ->
            val title = titles.getValue(id)
            // A tile with another title tells of an Épisode, its end included.
            val same = all.filter { it.own || Titles.normalize(it.title) == Titles.normalize(title) }.sortedByDescending { it.own }
            if (same.any { it.availableUntil?.isBefore(now) == true }) return@mapNotNull null
            Show(
                id = id,
                title = numbers[id]?.takeIf { it > 1 }?.let { "$title ($it)" } ?: title,
                posterUrl = same.firstNotNullOfOrNull { it.portrait } ?: same.firstNotNullOfOrNull { it.square }
                    ?: same.firstNotNullOfOrNull { it.landscape },
                synopsis = same.firstNotNullOfOrNull { it.synopsis },
                genres = genres.getValue(id).ifEmpty { byTitle[Titles.normalize(title)].orEmpty() },
                backdropUrl = same.firstNotNullOfOrNull { it.landscape },
                recencyAt = all.mapNotNull { it.broadcastAt }.maxOrNull()?.toEpochMilli(),
            )
        }
    }

    /** The Genre that [AGREED_PERCENT] of the labelled [tiles] share, when they are [AGREED_MIN] or more. */
    private fun genreOf(tiles: List<RmcTile>): Genre? {
        val labelled = tiles.filter { it.genres != null }.distinctBy { it.id }
        if (labelled.size < AGREED_MIN) return null
        val (genre, count) = labelled.flatMap { it.genres.orEmpty() }.groupingBy { it }.eachCount().maxByOrNull { it.value } ?: return null
        return genre.takeIf { count * 100 >= labelled.size * AGREED_PERCENT }
    }

    /**
     * The id each Programme goes by: two pages with the same title and the same video are the same one,
     * under its ordinary id (a number) when it has one.
     */
    private fun samePages(byId: Map<ShowId, List<RmcTile>>, titles: Map<ShowId, String>): Map<ShowId, ShowId> {
        val kept = HashMap<ShowId, ShowId>()
        for (ids in byId.keys.groupBy { Titles.normalize(titles.getValue(it)) }.values) {
            val pages = ArrayList<MutableList<ShowId>>()
            for (id in ids) {
                val videos = byId.getValue(id).mapNotNullTo(HashSet()) { it.video }
                val page = pages.firstOrNull { page -> page.any { other -> byId.getValue(other).any { it.video != null && it.video in videos } } }
                if (page != null) page.add(id) else pages.add(mutableListOf(id))
            }
            for (page in pages) {
                val id = page.firstOrNull { RmcParsers.bare(it.value).all(Char::isDigit) } ?: page.first()
                page.forEach { kept[it] = id }
            }
        }
        return kept
    }

    /**
     * Different Programmes of one list under one title, numbered in its order: the app shows one
     * Programme per title, and would hide the others. A Programme keeps the number of its first list.
     */
    private fun numbers(rails: List<RmcRail>, titles: Map<ShowId, String>, kept: Map<ShowId, ShowId>): Map<ShowId, Int> {
        val numbers = HashMap<ShowId, Int>()
        val last = HashMap<String, Int>()
        for (rail in rails) {
            val ids = rail.tiles.map { kept.getValue(it.id) }.distinct()
            for ((title, same) in ids.groupBy { Titles.normalize(titles.getValue(it)) }) {
                if (same.size < 2) continue
                for (id in same) if (id !in numbers) numbers[id] = (last[title] ?: 0).plus(1).also { last[title] = it }
            }
        }
        return numbers
    }

    private const val AGREED_MIN = 5
    private const val AGREED_PERCENT = 80
    private const val EVERYTHING = "tous les programmes"
    private val LIST_ID = Regex("""(?<=[?&]page_id=)[^&]+""")
}
