package com.replaybox.provider.api

import com.replaybox.core.account.AccountException
import com.replaybox.core.health.LocalHealthStore
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.IOException
import kotlin.coroutines.coroutineContext

/**
 * Records the on-box Santé of the Direct per Chaîne: the outcome of every Flux resolution goes to
 * [store] under [LocalHealthStore.Kind.LIVE], which the Provider badge does not read. The listing is
 * not tracked: a Chaîne being listed does not prove that it plays.
 *
 * A refused or missing account, or a refusal by country, is not an outage of the Chaîne: nothing is recorded, either way.
 * A sign-in that failed otherwise is recorded once, not each time it is told again from memory.
 *
 * Once the caller is cancelled (the viewer zapped on) nothing is recorded, even when the blocking
 * HTTP call ends later with an error. A source's own timeout is a failure like another, and comes
 * out as an [IOException]: a CancellationException would end the caller in silence.
 */
class HealthTrackingLiveSource(
    private val inner: LiveSource,
    private val store: LocalHealthStore,
    /** The app's `liveClock`, no default: these dates are compared with the CI's (LiveVisibility). */
    private val clock: () -> Long,
) : LiveSource by inner {

    override suspend fun liveStream(channel: LiveChannelId): Stream {
        val stream = try {
            inner.liveStream(channel)
        } catch (error: Exception) {
            if (tells(error)) {
                // Before firstCount: a caller that left must not use it up.
                coroutineContext.ensureActive()
                if ((error as? AccountException)?.firstCount() != false) record(channel, HealthTrackingProvider.describe(error))
            }
            throw if (error is CancellationException) IOException(error.message, error) else error
        }
        record(channel, error = null)
        return stream
    }

    /** Whether [error] says something of the Chaîne. */
    private fun tells(error: Exception): Boolean =
        error !is UnknownLiveChannelException && error !is ContentUnavailableException && (error as? AccountException)?.accountRefused != true

    private suspend fun record(channel: LiveChannelId, error: String?) {
        coroutineContext.ensureActive()
        store.record(groupId, LocalHealthStore.Kind.LIVE, ok = error == null, error = error, at = clock(), source = channel.value)
    }
}
