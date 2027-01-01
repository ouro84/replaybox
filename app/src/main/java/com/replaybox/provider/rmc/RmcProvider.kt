package com.replaybox.provider.rmc

import com.replaybox.core.model.Channel
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.api.ContentUnavailableException.Reason
import com.replaybox.provider.api.Listing
import com.replaybox.provider.api.ProgrammeMemo
import com.replaybox.provider.api.Provider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import java.time.Instant
import java.util.Collections

/**
 * The replay of RMC+ (SPEC « Provider RMC+ »): its lists and pages are anonymous, a Flux needs the
 * account. Listed only while one is stored (Providers.all), as M6+. Calls stay few: one refresh per
 * [listingMaxAgeMs] and [RmcCatalogue.MAX_REQUESTS] requests in it, one request per Programme page.
 *
 * Everything runs off the caller's thread: an answer is up to 500 KB of JSON.
 */
class RmcProvider(
    private val http: RmcHttp,
    /** RmcAuth.token: null without an account. */
    private val token: suspend (refused: String?) -> String?,
    /** RMC+'s own search was not measured: the stored listing answers, as for M6+. */
    private val localSearch: suspend (String) -> List<Show>,
    private val pause: RmcPause = RmcPause(),
    private val clock: () -> Long = System::currentTimeMillis,
) : Provider {

    override val channel: Channel = Channel(CHANNEL_ID, "RMC+")

    override val listingMaxAgeMs: Long get() = LISTING_MAX_AGE_MS

    /** A list stops at [RmcHttp.LIST_SIZE] titles: a pin may be in none. */
    override val keepsUnlistedPins: Boolean get() = true

    private val programmes = ProgrammeMemo<ShowId, RmcProgramme>(clock = clock)

    // ---- Listing ----

    override suspend fun shows(genre: Genre?): List<Show> {
        val shows = listing().shows
        return if (genre == null) shows else shows.filter { genre in it.genres }
    }

    /** What lies past the end of a list is a known limit, not a missing page: only a failure makes it incomplete. */
    override suspend fun listing(): Listing = withContext(Dispatchers.IO) {
        val pass = Pass()
        val pages = pass.read(RmcCatalogue.PAGES) { RmcParsers.rails(http.page(it)) }.flatten()
        val lists = pass.read(RmcCatalogue.lists(pages, RmcCatalogue.MAX_REQUESTS - RmcCatalogue.PAGES.size)) { rail ->
            // With the tiles of the page: they alone say their Genre.
            rail.copy(tiles = rail.tiles + RmcParsers.rails(http.wholeList(rail.more.orEmpty())).flatMap { it.tiles })
        }
        val shows = RmcCatalogue.shows(pages + lists, now())
        if (shows.isEmpty()) throw pass.failures.firstOrNull() ?: RmcHttpException(200, "no Programme in the lists")
        Listing(shows, complete = pass.failures.isEmpty())
    }

    /** One refresh: a few requests at a time, all but [MAX_FAILURES] of them good. */
    private class Pass {
        val failures: MutableList<Exception> = Collections.synchronizedList(ArrayList())
        private val gate = Semaphore(MAX_PARALLEL)

        /** The cancellation reaches the waiting requests too late: they would still go out. */
        @Volatile
        private var ended = false

        /** [ask] for each of [all], in order, without the ones RMC+ no longer has. A refusal ends the refresh. */
        suspend fun <T, R : Any> read(all: List<T>, ask: suspend (T) -> R): List<R> = coroutineScope {
            all.map { one ->
                async {
                    gate.withPermit {
                        if (ended) return@withPermit null
                        try {
                            ask(one)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            val code = (error as? RmcHttpException)?.code
                            if (code == 404) return@withPermit null
                            failures += error
                            if (code in REFUSALS || failures.size > MAX_FAILURES) {
                                ended = true
                                throw error
                            }
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    // ---- Programme page ----

    override suspend fun seasons(show: ShowId): List<Season> = programme(show)?.seasons.orEmpty()

    override suspend fun episodes(season: SeasonId?): List<Episode> {
        requireNotNull(season) { "RMC+ episodes(season=null) requires a season id carrying the Programme" }
        return programme(RmcParsers.showOf(season))?.episodes(season).orEmpty()
    }

    override suspend fun show(id: ShowId): Show? = programme(id)?.show

    /** Null when RMC+ no longer has it. */
    private suspend fun programme(show: ShowId): RmcProgramme? = withContext(Dispatchers.IO) {
        programmes.get(show)?.let { return@withContext it }
        val body = try {
            http.programme(RmcParsers.bare(show.value))
        } catch (error: RmcHttpException) {
            if (error.code == 404) return@withContext null else throw error
        }
        RmcParsers.programme(show, body, now()).also { programmes.put(show, it) }
    }

    // ---- Search and Flux ----

    override suspend fun search(query: String): List<Show> = localSearch(query)

    /** A new answer for each Flux: its play token is short-lived. */
    override suspend fun stream(episode: EpisodeId): Stream = withContext(Dispatchers.IO) {
        val id = RmcParsers.bare(episode.value)
        RmcPlayer.withToken(token, id) { token ->
            val body = try {
                http.player(id, token)
            } catch (error: RmcHttpException) {
                throw if (error.code == 404) ContentUnavailableException(Reason.EXPIRED) else error
            }
            val answer = RmcPlayer.parse(body)
            RmcPlayer.stream(answer, id, StreamType.DASH) ?: unavailable(answer)?.let { throw ContentUnavailableException(it) }
        }
    }

    /**
     * Why an answer without `video` has none, when its dates tell. Else null: RMC+ answers the same to
     * an account without the right to it.
     */
    private fun unavailable(answer: JsonElement): Reason? = when {
        RmcParsers.availableUntil(answer)?.isBefore(now()) == true -> Reason.EXPIRED
        RmcParsers.broadcastAt(answer)?.isAfter(now()) == true -> Reason.NOT_YET_AVAILABLE
        else -> null
    }

    private fun now(): Instant = Instant.ofEpochMilli(clock())

    companion object {
        const val CHANNEL_ID = "rmcplus"
        const val LISTING_MAX_AGE_MS = 24L * 60 * 60 * 1000
        private const val MAX_PARALLEL = 3

        /** Requests a refresh may miss and still be stored. */
        private const val MAX_FAILURES = 5
        private val REFUSALS = setOf(401, 403, 429)
    }
}
