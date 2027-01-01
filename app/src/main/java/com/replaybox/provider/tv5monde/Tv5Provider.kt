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
import com.replaybox.provider.api.BackgroundWork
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
import com.replaybox.provider.api.Stamp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant

/**
 * TV5MONDE+ (SPEC « Provider TV5MONDE+ »): a public catalogue, listed whole once a day, and Widevine Flux
 * opened by an anonymous session. Calls stay few: [MAX_REQUESTS] a day for the listing, one page per
 * search, one request per Programme, and a [pause] after a failure.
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

    /** A day, or an hour while pages are missing and may still be asked. */
    override val listingMaxAgeMs: Long
        get() = day.load().on(clock()).let { if (it.left.isNotEmpty() && it.asked < MAX_REQUESTS) RefreshPause.FAILED_MS else LISTING_MAX_AGE_MS }

    override val searchesRemotely: Boolean get() = true

    private val session = Tv5Session(sessionStore, clock, http::signIn)

    private val programmes = ProgrammeMemo<ShowId, List<Tv5Season>>(clock = clock)
    private val searches = ProgrammeMemo<String, List<Show>>(clock = clock)

    private val oneListing = Mutex()

    private fun now(): Instant = Instant.ofEpochMilli(clock())

    // ---- Listing ----

    override suspend fun shows(genre: Genre?): List<Show> {
        val shows = listing().shows
        return if (genre == null) shows else shows.filter { genre in it.genres }
    }

    /**
     * Every page of both types, or the ones the last try missed: the day goes on where it stopped
     * ([Tv5Day]). Whatever was read makes a listing, incomplete unless all of it was read at once: what was
     * listed before then stays (CatalogStore). Only a pass without one page is a failure.
     */
    override suspend fun listing(): Listing = withContext(Dispatchers.IO) {
        oneListing.withLock {
            pause.checkListing()
            val today = day.load().on(clock())
            if (today.asked >= MAX_REQUESTS) throw RefreshPausedException("TV5MONDE+ : prochaine actualisation demain.")
            val whole = today.left.isEmpty() || today.left == FIRST_PAGES
            val pass = Pass(today.copy(startedAt = today.startedAt ?: Stamp(clock()), left = today.left.ifEmpty { FIRST_PAGES }))
            pass.read()
            val failure = when {
                pass.answered > 0 && !(whole && pass.shows.isEmpty()) -> null
                else -> pass.cause ?: IOException("Listing TV5MONDE+ vide")
            }
            pause.listingTried(failure ?: pass.cause?.takeIf { it.isRefusal() })
            if (failure != null) throw failure
            // A title published between two requests moves one from a page to the next.
            Listing(pass.shows.distinctBy { it.id }, complete = whole && pass.cause == null && pass.finished)
        }
    }

    private fun IOException.isRefusal() = (this as? Tv5HttpException)?.isRefusal == true

    /** One page at a time, until a refusal, a lost network, [MAX_MISSING_PAGES] passed or the requests of the day spent. */
    private inner class Pass(private var state: Tv5Day) {
        val shows = ArrayList<Show>()
        var answered = 0
            private set

        /** The last page that failed: a refusal and a lost network end the pass. */
        var cause: IOException? = null
            private set

        /** No page is left. */
        val finished: Boolean get() = state.left.isEmpty()

        suspend fun read() {
            val queue = ArrayDeque(state.left)
            val missing = ArrayList<Tv5PageId>()
            while (queue.isNotEmpty() && state.asked < MAX_REQUESTS) {
                val page = queue.removeFirst()
                try {
                    val answer = ask(page)
                    answered += 1
                    shows += answer.shows
                    // The first page alone tells how many follow.
                    if (page.number == 1) queue.addAll(0, (2..pagesOf(answer)).map { Tv5PageId(page.type, it) })
                } catch (error: IOException) {
                    missing += page
                    cause = error
                    if (error is Tv5UnreachableException || error.isRefusal() || missing.size > MAX_MISSING_PAGES) break
                }
            }
            keep(state.copy(left = missing + queue))
        }

        private suspend fun ask(page: Tv5PageId): Tv5Page {
            spend(1)
            val body = try {
                http.listing(page.type, page.number) { error ->
                    (error !is Tv5UnreachableException && state.asked < MAX_REQUESTS).also { if (it) spend(1) }
                }
            } catch (offline: Tv5UnreachableException) {
                // Nothing was asked.
                spend(-1)
                throw offline
            }
            val answer = http.parsed { Tv5Parsers.page(body, now()) }
            // Empty where titles should be, it would erase a hundred of them; past the end, they left meanwhile.
            if (answer.count == 0 && (page.number == 1 || page.number <= pagesOf(answer))) throw IOException("Page TV5MONDE+ vide")
            return answer
        }

        private fun pagesOf(answer: Tv5Page) = (answer.total + Tv5Http.PAGE_SIZE - 1) / Tv5Http.PAGE_SIZE

        private fun spend(requests: Int) = keep(state.copy(asked = state.asked + requests))

        private fun keep(next: Tv5Day) {
            state = next
            day.save(next)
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
            val id = Tv5Parsers.asset(show.value)
            if (BackgroundWork.isIn(coroutineContext)) pause.checkProgramme(id)
            try {
                val body = http.programme(id)
                http.parsed { Tv5Parsers.programme(body, show, now()) }.also { pause.programmeTried(id, null) }
            } catch (error: IOException) {
                // Gone: an empty Programme, not an error.
                val gone = (error as? Tv5HttpException)?.code == 404
                pause.programmeTried(id, error.takeUnless { gone })
                if (gone) emptyList<Tv5Season>() else throw error
            }.also { programmes.put(show, it) }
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
            if (!isOfSession(error)) throw error
            // Once, with a new one: the player does not ask again by itself after a refusal.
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

    /** Any other 403 is about the Épisode: a new session would be refused as well. */
    private fun isOfSession(error: Tv5HttpException): Boolean {
        val word = error.reason.orEmpty()
        return error.code == 401 || (error.code == 403 && ("SESSION" in word || "TOKEN" in word))
    }

    companion object {
        const val CHANNEL_ID = "tv5mondeplus"

        fun newPause(
            store: KeptState<PauseLedger> = InMemoryState(PauseLedger()),
            clock: () -> Long = System::currentTimeMillis,
        ) = RefreshPause("TV5MONDE+", store, { (it as? Tv5HttpException)?.isRefusal == true }, clock)

        const val LISTING_MAX_AGE_MS = 24L * 60 * 60 * 1000

        /** The listing of a day, retries included; 14 pages on 2027-01-01. */
        const val MAX_REQUESTS = 20
        const val MAX_MISSING_PAGES = 2
        private val FIRST_PAGES = Tv5Type.values().map { Tv5PageId(it, 1) }
        private const val MIN_QUERY = 3
    }
}
