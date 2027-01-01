package com.replaybox.provider.api

import com.replaybox.core.account.AccountException
import com.replaybox.core.health.LocalHealthStore
import com.replaybox.core.model.Channel
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Stream
import kotlinx.coroutines.CancellationException

/**
 * Records the on-box Santé of a network Provider: the outcome of every
 * catalogue listing ([shows]) and Flux resolution ([stream]) goes to [store]
 * under [groupId], then the result or the error passes through unchanged.
 * Seasons, Épisodes and search are not tracked. A cancelled call (the user
 * left the screen) records nothing, nor does an Épisode that cannot be watched now
 * ([ContentUnavailableException]). Sits under [CachedProvider], so only real
 * network calls are counted, never cache hits.
 */
class HealthTrackingProvider(
    private val inner: Provider,
    private val groupId: String,
    private val store: LocalHealthStore,
    private val clock: () -> Long = System::currentTimeMillis,
) : Provider {

    override val channel: Channel get() = inner.channel

    override val listingMaxAgeMs: Long get() = inner.listingMaxAgeMs

    override val listsRecentOnly: Boolean get() = inner.listsRecentOnly

    override val keepsUnlistedPins: Boolean get() = inner.keepsUnlistedPins

    override fun homeOf(show: ShowId): String = inner.homeOf(show)

    override val searchesRemotely: Boolean get() = inner.searchesRemotely

    override val searchSource: Any get() = inner.searchSource

    override suspend fun shows(genre: Genre?): List<Show> =
        track(LocalHealthStore.Kind.CATALOGUE) { inner.shows(genre) }

    override suspend fun listing(): Listing = track(LocalHealthStore.Kind.CATALOGUE) { inner.listing() }

    override suspend fun refineListing(): Listing? = inner.refineListing()

    override suspend fun currentId(show: ShowId): ShowId = inner.currentId(show)

    override suspend fun knownTitle(show: ShowId): String? = inner.knownTitle(show)

    override suspend fun show(id: ShowId): Show? = inner.show(id)

    override fun isSameShow(a: ShowId, b: ShowId): Boolean = inner.isSameShow(a, b)

    override suspend fun unlistedId(show: ShowId): ShowId? = inner.unlistedId(show)

    override suspend fun seasons(show: ShowId): List<Season> = inner.seasons(show)

    override suspend fun episodes(season: SeasonId?): List<Episode> = inner.episodes(season)

    override suspend fun search(query: String): List<Show> = inner.search(query)

    override suspend fun stream(episode: EpisodeId): Stream =
        track(LocalHealthStore.Kind.STREAM) { inner.stream(episode) }

    private suspend fun <T> track(kind: LocalHealthStore.Kind, call: suspend () -> T): T {
        val result = try {
            call()
        } catch (error: CancellationException) {
            throw error
        } catch (error: ContentUnavailableException) {
            // The Chaîne answered: neither a breakdown nor a proof that its Flux play.
            throw error
        } catch (error: RefreshPausedException) {
            // Nothing was asked: the last outcome stands.
            throw error
        } catch (error: Exception) {
            // A refused sign-in told again from memory is no new failure.
            if ((error as? AccountException)?.firstCount() != false) {
                store.record(groupId, kind, ok = false, error = describe(error), at = clock(), source = channel.id)
            }
            throw error
        }
        store.record(groupId, kind, ok = true, error = null, at = clock(), source = channel.id)
        return result
    }

    companion object {
        private const val MAX_ERROR = 120

        /** « IOException: HTTP 503 », cut to 120 chars. */
        fun describe(error: Throwable): String {
            val name = error::class.java.simpleName
            val text = error.message?.let { "$name: $it" } ?: name
            return text.take(MAX_ERROR)
        }
    }
}
