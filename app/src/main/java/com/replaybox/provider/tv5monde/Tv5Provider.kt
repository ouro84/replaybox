package com.replaybox.provider.tv5monde

import com.replaybox.core.model.Channel
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Stream
import com.replaybox.core.model.Titles
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.api.ContentUnavailableException.Reason
import com.replaybox.provider.api.InMemoryState
import com.replaybox.provider.api.KeptState
import com.replaybox.provider.api.Listing
import com.replaybox.provider.api.PauseLedger
import com.replaybox.provider.api.ProgrammeMemo
import com.replaybox.provider.api.Provider
import com.replaybox.provider.api.RefreshPause
import com.replaybox.provider.api.RefreshPausedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant

/**
 * TV5MONDE+ (SPEC « Provider TV5MONDE+ »): a public catalogue, listed whole once a day, and Widevine Flux
 * opened by an anonymous session. Calls stay few: [MAX_REQUESTS] per refresh, one page per search, one
 * request per Programme.
 *
 * Everything runs off the caller's thread: a page is 600 KB of JSON, read one at a time for the box.
 */
class Tv5Provider(
    private val http: Tv5Http = Tv5Http(),
    sessionStore: Tv5SessionStore = InMemoryTv5SessionStore(),
    private val pause: RefreshPause = newPause(),
    private val day: KeptState<Tv5Day> = InMemoryState(Tv5Day()),
    private val clock: () -> Long = System::currentTimeMillis,
) : Provider {

    override val channel: Channel = Channel(CHANNEL_ID, "TV5MONDE+")

    override val listingMaxAgeMs: Long get() = LISTING_MAX_AGE_MS

    override val searchesRemotely: Boolean get() = true

    private val session = Tv5Session(sessionStore, clock, http::signIn)

    /** Good pages of a refresh that failed: the next try, an hour later, only asks for the others. */
    @Volatile
    private var pages = newPages()
    private val programmes = ProgrammeMemo<ShowId, List<Tv5Season>>(clock = clock)
    private val searches = ProgrammeMemo<String, List<Show>>(clock = clock)

    @Volatile
    private var failedAt: Long? = null

    private fun newPages() = ProgrammeMemo<Pair<Tv5Type, Int>, Tv5Page>(lifetimeMs = 2 * FAILED_MS, clock = clock)

    private fun now(): Instant = Instant.ofEpochMilli(clock())

    // ---- Listing ----

    override suspend fun shows(genre: Genre?): List<Show> {
        val shows = listing().shows
        return if (genre == null) shows else shows.filter { genre in it.genres }
    }

    override suspend fun listing(): Listing = withContext(Dispatchers.IO) {
        if (failedAt?.let { clock() - it in 0 until FAILED_MS } == true) {
            throw RefreshPausedException("TV5MONDE+ : prochaine actualisation plus tard.")
        }
        try {
            read().also {
                failedAt = null
                // The whole catalogue, for nothing: the next refresh is a day away.
                pages = newPages()
            }
        } catch (error: Tv5UnreachableException) {
            // The box has no network: TV5MONDE+ did not fail, « Réessayer » may ask at once.
            throw error
        } catch (error: IOException) {
            failedAt = clock()
            throw error
        }
    }

    /**
     * Every page of both types, or all but [MAX_MISSING_PAGES]. The first page of a type must answer: it
     * alone tells how many follow. A refusal or a lost network ends the pass.
     */
    private suspend fun read(): Listing {
        val pass = Pass()
        val shows = ArrayList<Show>()
        for (type in Tv5Type.values()) {
            val first = pass.page(type, 1)
            // One type gone missing is no catalogue: its Programmes would leave the listing.
            if (first.shows.isEmpty()) throw IOException("Listing TV5MONDE+ vide")
            shows += first.shows
            val last = (first.total + Tv5Http.PAGE_SIZE - 1) / Tv5Http.PAGE_SIZE
            for (number in 2..last) pass.pageOrNull(type, number)?.let { shows += it.shows }
        }
        // A title published between two requests moves one from a page to the next.
        return Listing(shows.distinctBy { it.id }, complete = pass.missing == 0)
    }

    private inner class Pass {
        private var left = MAX_REQUESTS
        var missing = 0
            private set

        suspend fun page(type: Tv5Type, number: Int): Tv5Page {
            pages.get(type to number)?.let { return it }
            if (left <= 0) throw IOException("Listing TV5MONDE+ trop long")
            left -= 1
            val body = http.listing(type, number) { error ->
                (error !is Tv5UnreachableException && left > 0).also { if (it) left -= 1 }
            }
            return http.parsed { Tv5Parsers.page(body, now()) }.also { if (it.shows.isNotEmpty()) pages.put(type to number, it) }
        }

        /** Null when this page is missing: what was listed before then stays (CatalogStore). */
        suspend fun pageOrNull(type: Tv5Type, number: Int): Tv5Page? = try {
            page(type, number)
        } catch (error: IOException) {
            if (error is Tv5UnreachableException || (error as? Tv5HttpException)?.isRefusal == true) throw error
            missing += 1
            // Past the ceiling the pages left are known to be missing, and nothing failed.
            if (left > 0 && missing > MAX_MISSING_PAGES) throw error
            null
        }
    }

    // ---- Programme page ----

    override suspend fun seasons(show: ShowId): List<Season> = programme(show).map { it.season }

    override suspend fun episodes(season: SeasonId?): List<Episode> {
        requireNotNull(season) { "TV5MONDE+ episodes(season=null) requires a season id carrying the Programme" }
        return programme(Tv5Parsers.showOf(season)).firstOrNull { it.season.id == season }?.episodes.orEmpty()
    }

    private suspend fun programme(show: ShowId): List<Tv5Season> {
        programmes.get(show)?.let { return it }
        return withContext(Dispatchers.IO) {
            val body = try {
                http.programme(Tv5Parsers.asset(show.value))
            } catch (error: Tv5HttpException) {
                // Gone: an empty Programme, not an error.
                if (error.code == 404) null else throw error
            }
            val seasons = body?.let { http.parsed { Tv5Parsers.programme(it, show, now()) } }.orEmpty()
            programmes.put(show, seasons)
            seasons
        }
    }

    // ---- Search and Flux ----

    override suspend fun search(query: String): List<Show> {
        val wanted = Titles.normalize(query)
        if (wanted.length < MIN_QUERY) return emptyList()
        searches.get(wanted)?.let { return it }
        return withContext(Dispatchers.IO) {
            val body = http.search(query.trim())
            http.parsed { Tv5Parsers.search(body, now()) }.also { searches.put(wanted, it) }
        }
    }

    override suspend fun stream(episode: EpisodeId): Stream = withContext(Dispatchers.IO) {
        val asset = Tv5Parsers.asset(episode.value)
        // Before the sign-in: a stored row that holds no id asks for nothing.
        require(Tv5Http.isId(asset)) { "Not a TV5MONDE+ id" }
        val token = session.token()
        val body = try {
            http.play(asset, token)
        } catch (error: Tv5HttpException) {
            unavailable(error)?.let { throw it }
            if (error.code != 401 && error.code != 403) throw error
            // The session may be the one refused: once, with a new one.
            val renewed = session.token(refused = token)
            try {
                http.play(asset, renewed)
            } catch (again: Tv5HttpException) {
                throw unavailable(again) ?: again
            }
        }
        http.parsed { Tv5Parsers.stream(body) }
    }

    /**
     * What an answer says about the Épisode itself. Only the 404 of an unknown id was measured: the
     * words of a refusal by country or of an Épisode that ended are expected, not seen (SPEC).
     */
    private fun unavailable(error: Tv5HttpException): ContentUnavailableException? {
        val word = error.reason.orEmpty()
        return when {
            error.code == 404 -> ContentUnavailableException(Reason.EXPIRED)
            "GEO" in word -> ContentUnavailableException(Reason.GEOBLOCKED)
            "EXPIRED" in word && "SESSION" !in word && "TOKEN" !in word -> ContentUnavailableException(Reason.EXPIRED)
            else -> null
        }
    }

    companion object {
        const val CHANNEL_ID = "tv5mondeplus"

        fun newPause(
            store: KeptState<PauseLedger> = InMemoryState(PauseLedger()),
            clock: () -> Long = System::currentTimeMillis,
        ) = RefreshPause("TV5MONDE+", store, { (it as? Tv5HttpException)?.isRefusal == true }, clock)

        const val LISTING_MAX_AGE_MS = 24L * 60 * 60 * 1000

        /** One refresh, retries included; 14 pages on 2027-01-01. */
        const val MAX_REQUESTS = 20
        const val MAX_MISSING_PAGES = 2

        /** After a refresh that failed. */
        const val FAILED_MS = 60L * 60 * 1000
        private const val MIN_QUERY = 3
    }
}
