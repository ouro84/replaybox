package com.replaybox.provider.francetv

import com.replaybox.core.data.CatalogStore
import com.replaybox.core.model.Channel
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Stream
import com.replaybox.provider.api.Provider
import com.replaybox.provider.api.ProgrammeMemo
import com.replaybox.provider.api.UnreachableException
import kotlinx.serialization.json.JsonObject

/**
 * France TV provider (Chaîne France 2..5, franceinfo, and the page of a region or of a territory). Anonymous catalogue
 * over yatta; Flux resolved live at k7 + hdfauth signing — no account, no DRM.
 * One instance per Chaîne shares one HTTP layer; seasons/episodes/stream do
 * not depend on the listing Chaîne (SPEC: program_path prefixes are navigation
 * slugs, not channels).
 */
class FtvProvider(
    private val listingChannel: String,
    override val channel: Channel,
    private val http: FtvHttp = FtvHttp(),
    private val localSearch: (suspend (String) -> List<Show>)? = null,
    /** Among the Programmes given, those that a Chaîne listed before this one already has. */
    private val heldElsewhere: suspend (List<ShowId>) -> Set<ShowId> = { emptySet() },
    /** The Chaîne's logo, read on its listing. */
    private val onLogo: (String) -> Unit = {},
) : Provider {

    private val flux = FtvFluxResolver(http)
    private val programCache = ProgrammeMemo<String, JsonObject>()

    override suspend fun shows(genre: Genre?): List<Show> {
        val page = http.channel(listingChannel)
        FtvJson.obj(page, "item")?.let(FtvLive::logo)?.let(onLogo)
        val listed = FtvParsers.showsFromChannel(page)
        val held = heldElsewhere(listed.map { it.id })
        val shows = listed.filter { it.id !in held }
        return if (genre == null) shows else shows.filter { genre in it.genres }
    }

    /** About half of what France TV broadcasts is in none of its listings (SPEC « Du Direct au replay »). */
    override val keepsUnlistedPins: Boolean get() = true

    /** A region's page is read when it is chosen: Home, visited right after, does not ask for it again. */
    override val listingMaxAgeMs: Long get() = if (channel.id in FtvRegions.PAGES) LOCAL_MAX_AGE_MS else 0

    /**
     * `france-3_bretagne_…` goes to the page of that region, chosen or not, `france-5_…` to France 5; a
     * path that names no Chaîne (`sport_…`) stays on this one.
     */
    override fun homeOf(show: ShowId): String {
        val path = FtvParsers.programPath(show)
        return FtvRegions.PAGES.firstOrNull { path.startsWith("${it}_") }
            ?: path.substringBefore('_').takeIf { it in CatalogStore.FTV_CHANNEL_IDS }
            // « la1ere_cut » is common to La 1ère, which has no national Chaîne: any of its pages gives its name.
            ?: FtvRegions.PAGES.firstOrNull { it.substringBefore('_') == path.substringBefore('_') }
            ?: channel.id
    }

    override suspend fun show(id: ShowId): Show? = try {
        FtvParsers.showFromMeta(http.programMeta(FtvParsers.programPath(id)), id)
    } catch (error: FtvHttpException) {
        // Measured: an unknown path answers 500, like an outage. Only a 404 says it for sure.
        if (error.code == 404) null else throw error
    } catch (error: java.io.IOException) {
        throw UnreachableException("Connexion à France TV impossible.", error)
    }

    /** Every `program_path` has its page, listed or not (SPEC « Du Direct au replay »). */
    override suspend fun unlistedId(show: ShowId): ShowId = show

    override suspend fun seasons(show: ShowId): List<Season> {
        val detail = programDetail(FtvParsers.programPath(show))
        return FtvParsers.seasonsFromProgram(detail, show)
    }

    override suspend fun episodes(season: SeasonId?): List<Episode> {
        val path = season?.let(FtvParsers::programPathOfSeason)
            ?: throw IllegalArgumentException("France TV episodes(season=null) requires a season id carrying the program path")
        val detail = programDetail(path)
        return FtvParsers.episodesFromProgram(detail, season)
    }

    /**
     * SPEC §Recherche: France TV has no discovered search route — search is
     * served from the local cache (Room) by normalized title, wired by the
     * app layer. Without a wired cache this stays empty.
     */
    override suspend fun search(query: String): List<Show> =
        localSearch?.invoke(query) ?: emptyList()

    /** The app wires one search over every France TV Chaîne: each would read the same catalogue again. */
    override val searchSource: Any get() = localSearch ?: this

    override suspend fun stream(episode: EpisodeId): Stream =
        flux.resolve(FtvParsers.siIdOf(episode), unsignedFallback = true)

    private suspend fun programDetail(path: String): JsonObject {
        programCache.get(path)?.let { return it }
        val detail = http.program(path)
        programCache.put(path, detail)
        return detail
    }

    private companion object {
        const val LOCAL_MAX_AGE_MS = 15 * 60 * 1_000L
    }
}
