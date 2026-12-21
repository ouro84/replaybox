package com.replaybox.provider.api

import com.replaybox.core.health.LocalHealthStore
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import kotlinx.coroutines.CancellationException

/**
 * Records the on-box Santé of the Direct per Chaîne: the outcome of every Flux resolution goes to
 * [store] under [LocalHealthStore.Kind.LIVE], which the Provider badge does not read. The listing is
 * not tracked: a Chaîne being listed does not prove that it plays. A cancelled call (the viewer
 * zapped on) records nothing.
 */
class HealthTrackingLiveSource(
    private val inner: LiveSource,
    private val store: LocalHealthStore,
    private val clock: () -> Long = System::currentTimeMillis,
) : LiveSource by inner {

    override suspend fun liveStream(channel: LiveChannelId): Stream {
        val stream = try {
            inner.liveStream(channel)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            record(channel, HealthTrackingProvider.describe(error))
            throw error
        }
        record(channel, error = null)
        return stream
    }

    private fun record(channel: LiveChannelId, error: String?) =
        store.record(groupId, LocalHealthStore.Kind.LIVE, ok = error == null, error = error, at = clock(), source = channel.value)
}
