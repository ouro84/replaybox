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
     * label takes the Genre of its list when all the labelled ones agree; its own label wins.
     */
    fun shows(rails: List<RmcRail>, now: Instant): List<Show> {
        val tiles = LinkedHashMap<ShowId, MutableList<RmcTile>>()
        val inherited = HashMap<ShowId, Set<Genre>>()
        for (rail in rails) {
            val common = rail.tiles.mapNotNull { it.genres }.distinct().singleOrNull().orEmpty()
            for (tile in rail.tiles) {
                tiles.getOrPut(tile.id) { ArrayList() } += tile
                if (common.isNotEmpty()) inherited.putIfAbsent(tile.id, common)
            }
        }
        return tiles.filterValues { same -> same.none { it.availableUntil?.isBefore(now) == true } }.map { (id, same) ->
            Show(
                id = id,
                title = same.first().title,
                posterUrl = same.firstNotNullOfOrNull { it.portrait } ?: same.firstNotNullOfOrNull { it.square },
                synopsis = same.firstNotNullOfOrNull { it.synopsis },
                genres = same.firstNotNullOfOrNull { it.genres } ?: inherited[id].orEmpty(),
                backdropUrl = same.firstNotNullOfOrNull { it.landscape },
                recencyAt = same.mapNotNull { it.broadcastAt }.maxOrNull()?.toEpochMilli(),
            )
        }
    }

    private const val EVERYTHING = "tous les programmes"
    private val LIST_ID = Regex("""(?<=[?&]page_id=)[^&]+""")
}
