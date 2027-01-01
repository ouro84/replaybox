package com.replaybox.provider.api

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.data.blocking
import com.replaybox.core.health.InMemoryLocalHealthStore
import com.replaybox.core.health.LiveHealth
import com.replaybox.core.health.LocalHealth
import com.replaybox.core.health.Outcome
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class HealthTrackingLiveSourceTest {

    private val store = InMemoryLocalHealthStore()
    private val arte = LiveChannelId("arte")
    private val flux = Stream("https://cdn.example/arte.m3u8", StreamType.HLS)
    private var now = 1L
    private var error: Exception? = null
    private var gate: CompletableDeferred<Unit>? = null

    private val tracked = HealthTrackingLiveSource(
        object : LiveSource {
            override val groupId = "francetv"
            override val directory = listOf(LiveChannel(LiveChannelId("arte"), "Arte", 7, null, null))
            override suspend fun liveChannels(): List<LiveChannel> = error?.let { throw it } ?: emptyList()
            override suspend fun liveStream(channel: LiveChannelId): Stream {
                withContext(NonCancellable) { gate?.await() }
                return error?.let { throw it } ?: flux
            }
        },
        store,
    ) { now }

    @Test
    fun `a resolved Flux is a success of its Chaine alone`() = blocking<Unit> {
        now = 42

        assertThat(tracked.liveStream(arte)).isEqualTo(flux)

        assertThat(store.readLive(arte)).isEqualTo(LiveHealth(Outcome(true, 42, null), lastSuccessAt = 42))
        assertThat(store.readLive(LiveChannelId("france-2"))).isEqualTo(LiveHealth(null, null))
    }

    @Test
    fun `a failure passes through, keeps the last success and leaves the Provider badge alone`() {
        blocking { tracked.liveStream(arte) }
        now = 50
        error = IOException("HTTP 503")

        assertThrows(IOException::class.java) { blocking { tracked.liveStream(arte) } }

        assertThat(store.readLive(arte))
            .isEqualTo(LiveHealth(Outcome(false, 50, "IOException: HTTP 503"), lastSuccessAt = 1))
        assertThat(store.read("francetv")).isEqualTo(LocalHealth(null, null))
    }

    @Test
    fun `a refused account says nothing of the Chaine, a broken account service does`() {
        blocking { tracked.liveStream(arte) }
        now = 50
        // REJECTED also covers the codes of an outage.
        val outages = listOf(AccountFailure.SERVICE, AccountFailure.REJECTED)
        for (refusal in (AccountFailure.values().toList() - outages).map { AccountException(it, "refused") } + UnknownLiveChannelException(arte)) {
            error = refusal
            assertThrows(refusal.javaClass) { blocking { tracked.liveStream(arte) } }
        }
        assertThat(store.readLive(arte)).isEqualTo(LiveHealth(Outcome(true, 1, null), lastSuccessAt = 1))

        for (outage in outages) {
            now++
            error = AccountException(outage, "getJwt HTTP 500")
            assertThrows(AccountException::class.java) { blocking { tracked.liveStream(arte) } }
            assertThat(store.readLive(arte).latest).isEqualTo(Outcome(false, now, "AccountException: getJwt HTTP 500"))
        }
    }

    @Test
    fun `a refusal by country says nothing of the Chaine`() {
        blocking { tracked.liveStream(arte) }
        now = 50
        error = ContentUnavailableException(ContentUnavailableException.Reason.GEOBLOCKED)

        assertThrows(ContentUnavailableException::class.java) { blocking { tracked.liveStream(arte) } }

        assertThat(store.readLive(arte)).isEqualTo(LiveHealth(Outcome(true, 1, null), lastSuccessAt = 1))
    }

    @Test
    fun `a sign-in refused once counts once, however often it is told again`() {
        val france2 = LiveChannelId("france-2")
        error = AccountException(AccountFailure.REJECTED, "refused (400006)")
        now = 50
        assertThrows(AccountException::class.java) { blocking { tracked.liveStream(arte) } }
        now = 60
        for (channel in listOf(arte, france2)) {
            assertThrows(AccountException::class.java) { blocking { tracked.liveStream(channel) } }
        }
        assertThat(store.readLive(arte).latest?.at).isEqualTo(50)
        assertThat(store.readLive(france2).latest).isNull()

        // Another attempt.
        error = AccountException(AccountFailure.REJECTED, "refused (400006)")
        assertThrows(AccountException::class.java) { blocking { tracked.liveStream(arte) } }
        assertThat(store.readLive(arte).latest?.at).isEqualTo(60)
    }

    @Test
    fun `a Flux zapped away from is not recorded, even when its late error comes`() = runTest {
        // OkHttp blocks: the error arrives after the cancellation.
        gate = CompletableDeferred()
        error = IOException("timeout")
        val zapped = launch { tracked.liveStream(arte) }
        runCurrent()
        zapped.cancel()
        gate!!.complete(Unit)
        zapped.join()

        assertThat(zapped.isCancelled).isTrue()
        assertThat(store.readLive(arte)).isEqualTo(LiveHealth(null, null))
    }

    @Test
    fun `a timeout inside the source is a failure, not a caller that left`() {
        error = runCatching { blocking { withTimeout(1) { awaitCancellation() } } }.exceptionOrNull() as Exception

        assertThrows(IOException::class.java) { blocking { tracked.liveStream(arte) } }

        assertThat(store.readLive(arte).latest?.error).startsWith("TimeoutCancellationException")
    }

    @Test
    fun `the listing is not recorded`() {
        error = IOException("down")
        assertThrows(IOException::class.java) { blocking { tracked.liveChannels() } }

        assertThat(store.readLive(arte)).isEqualTo(LiveHealth(null, null))
    }

    @Test
    fun `the directory is the source's own`() {
        assertThat(tracked.directory.map { it.number }).containsExactly(7)
    }
}
