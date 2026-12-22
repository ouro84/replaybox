package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import com.replaybox.provider.arte.ArteHttpException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** « Connexion perdue »: what the Direct does by itself, and what stops it. Virtual time, no network. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveConnectionLostTest {

    private val cut = UnknownHostException("cdn.example")

    /** When each resolution started, in seconds of virtual time. */
    private val askedAt = mutableListOf<Long>()

    /** What the next resolutions throw. */
    private var failure: Exception? = null
    private var gate: CompletableDeferred<Unit>? = null

    private fun live(body: suspend TestScope.(LivePlayerModel) -> Unit) = runTest {
        val background = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        try {
            val model = LivePlayerModel(
                LiveChannelId("france-2"),
                background,
                resolve = {
                    askedAt += testScheduler.currentTime / 1_000
                    gate?.await()
                    failure?.let { error -> throw error }
                    Stream("https://cdn.example/$it?signature=${askedAt.size}", StreamType.DASH)
                },
                next = { id, step -> LiveChannel(LiveChannelId("${id.value}${if (step > 0) "+" else "-"}"), "", 0, null, null) },
                elapsed = { testScheduler.currentTime },
            )
            model.onNetwork("wifi")
            model.onFront(true)
            model.start()
            runCurrent()
            askedAt.clear()
            body(model)
        } finally {
            background.cancel()
        }
    }

    private val LivePlayerModel.lost get() = state.value.lost
    private val LivePlayerModel.ready get() = state.value.flux as LiveFlux.Ready

    private fun LivePlayerModel.fails(
        error: Exception?,
        at: LiveStart = LiveStart.Live,
        paused: Boolean = false,
        behindWindow: Boolean = false,
    ) = onError(ready.request, behindWindow, at, paused, error)

    /** The device loses its network, then the buffer runs out. */
    private fun TestScope.offline(model: LivePlayerModel, at: LiveStart = LiveStart.Live) {
        failure = cut
        model.onNetwork(null)
        model.fails(cut, at)
        runCurrent()
    }

    /** The router loses the internet: the Wi-Fi stays. */
    private fun TestScope.routerDown(model: LivePlayerModel) {
        failure = cut
        model.fails(cut)
        runCurrent()
        askedAt.clear()
    }

    private fun TestScope.wait(seconds: Int) {
        advanceTimeBy(seconds * 1_000L)
        runCurrent()
    }

    @Test
    fun `without a network the message comes at once, and nothing is asked until one is back`() = live { model ->
        offline(model)
        assertThat(model.lost).isTrue()
        assertThat(model.state.value.unavailable).isNull()
        wait(3_600)
        assertThat(askedAt).isEmpty()
        failure = null
        model.onNetwork("wifi 2")
        runCurrent()
        assertThat(askedAt).containsExactly(3_600L)
        assertThat(model.ready.start).isEqualTo(LiveStart.Live)
    }

    @Test
    fun `a late viewer comes back at the same time`() = live { model ->
        offline(model, at = LiveStart.At(9_000))
        failure = null
        model.onNetwork("wifi 2")
        runCurrent()
        assertThat(model.ready.start).isEqualTo(LiveStart.At(9_000))
        // That time left the window meanwhile: the oldest point, still under the message.
        model.fails(null, at = LiveStart.Oldest, behindWindow = true)
        runCurrent()
        assertThat(model.lost).isTrue()
        assertThat(model.ready.start).isEqualTo(LiveStart.Oldest)
    }

    @Test
    fun `the message stays until the first image, then goes`() = live { model ->
        offline(model)
        failure = null
        gate = CompletableDeferred()
        model.onNetwork("wifi 2")
        runCurrent()
        assertThat(model.state.value.flux).isInstanceOf(LiveFlux.Resolving::class.java)
        assertThat(model.lost).isTrue()
        gate?.complete(Unit)
        runCurrent()
        assertThat(model.lost).isTrue()
        assertThat(model.state.value.meantToPlay(playIntent = true)).isFalse()
        model.onImage(model.ready.request - 1)
        assertThat(model.lost).isTrue()
        model.onImage(model.ready.request)
        assertThat(model.lost).isFalse()
        assertThat(model.state.value.meantToPlay(playIntent = true)).isTrue()
    }

    @Test
    fun `behind a dead router it asks after 10, 20, 40, then every 60 s, for 10 minutes`() = live { model ->
        routerDown(model)
        assertThat(model.lost).isTrue()
        wait(3_600)
        assertThat(askedAt).containsExactly(10L, 30L, 70L, 130L, 190L, 250L, 310L, 370L, 430L, 490L, 550L).inOrder()
        assertThat(model.lost).isTrue()
        // « Réessayer » and a network remain.
        model.onNetwork("ethernet")
        runCurrent()
        assertThat(askedAt.last()).isEqualTo(3_600L)
        askedAt.clear()
        model.retry()
        runCurrent()
        assertThat(askedAt.first()).isEqualTo(3_600L)
    }

    @Test
    fun `a slow attempt is never doubled`() = live { model ->
        routerDown(model)
        gate = CompletableDeferred()
        wait(10)
        model.onNetwork("ethernet")
        model.onFront(false)
        model.onFront(true)
        wait(300)
        assertThat(askedAt).containsExactly(10L)
        gate?.complete(Unit)
        gate = null
        runCurrent()
        wait(9)
        assertThat(askedAt).hasSize(1)
        wait(1)
        assertThat(askedAt).containsExactly(10L, 320L)
    }

    @Test
    fun `a Flux that resolves but does not play keeps the same pace`() = live { model ->
        routerDown(model)
        failure = null
        repeat(3) {
            wait(if (it == 0) 10 else if (it == 1) 20 else 40)
            model.fails(SocketTimeoutException("segment"))
            assertThat(model.lost).isTrue()
        }
        assertThat(askedAt).containsExactly(10L, 30L, 70L).inOrder()
    }

    @Test
    fun `an image that does not last goes on at the same pace, 30 s of playback start afresh`() = live { model ->
        routerDown(model)
        failure = null
        wait(10)
        model.onImage(model.ready.request)
        model.onPlaying(model.ready.request, playing = true)
        wait(5)
        model.fails(cut)
        runCurrent()
        assertThat(model.lost).isTrue()
        wait(20)
        assertThat(askedAt).containsExactly(10L, 35L).inOrder()
        model.onImage(model.ready.request)
        model.onPlaying(model.ready.request, playing = true)
        wait(31)
        model.fails(cut)
        runCurrent()
        // The usual silent new Flux.
        assertThat(model.lost).isFalse()
        assertThat(askedAt).hasSize(3)
    }

    @Test
    fun `no attempt while the network is gone or something covers the app`() = live { model ->
        routerDown(model)
        model.onFront(false)
        wait(60)
        assertThat(askedAt).isEmpty()
        model.onFront(true)
        runCurrent()
        assertThat(askedAt).containsExactly(60L)
        model.onNetwork(null)
        wait(300)
        assertThat(askedAt).hasSize(1)
    }

    @Test
    fun `an attempt that gets an answer says Flux indisponible and stops`() = live { model ->
        routerDown(model)
        failure = ArteHttpException(403)
        wait(10)
        assertThat(model.lost).isFalse()
        assertThat(model.state.value.unavailable?.cause).isEqualTo(failure)
        val asked = askedAt.size
        model.onNetwork("ethernet")
        wait(3_600)
        assertThat(askedAt).hasSize(asked)
    }

    @Test
    fun `other failures never start again by themselves`() = live { model ->
        model.fails(ArteHttpException(503))
        runCurrent()
        model.fails(IndexOutOfBoundsException())
        assertThat(model.lost).isFalse()
        assertThat(model.state.value.unavailable).isNotNull()
        askedAt.clear()
        model.onNetwork("ethernet")
        wait(3_600)
        assertThat(askedAt).isEmpty()
    }

    @Test
    fun `a paused viewer sees nothing move, and an attempt paused meanwhile stays paused`() = live { model ->
        model.onNetwork(null)
        model.fails(cut, at = LiveStart.At(9_000), paused = true)
        model.onNetwork("wifi 2")
        wait(600)
        assertThat(model.lost).isFalse()
        assertThat(askedAt).isEmpty()
        failure = cut
        assertThat(model.resume()).isTrue()
        runCurrent()
        assertThat(model.lost).isTrue()
        failure = null
        wait(10)
        assertThat(model.ready.paused).isFalse()
        assertThat(model.ready.start).isEqualTo(LiveStart.At(9_000))
        // A pause key, or a call, during the attempt.
        model.fails(cut, at = LiveStart.At(9_000), paused = true)
        assertThat(model.lost).isTrue()
        wait(20)
        assertThat(model.ready.paused).isTrue()
        assertThat(model.ready.start).isEqualTo(LiveStart.At(9_000))
        // « Réessayer » asks to play.
        model.retry()
        runCurrent()
        assertThat(model.ready.paused).isFalse()
    }

    @Test
    fun `a zap or leaving ends the attempts, the one under way included`() = live { model ->
        for (leave in listOf<(LivePlayerModel) -> Unit>({ it.zap(1) }, { it.stop() })) {
            for (seconds in listOf(5, 10)) {
                model.stop()
                failure = null
                model.start()
                runCurrent()
                routerDown(model)
                failure = null
                wait(seconds)
                askedAt.clear()
                leave(model)
                assertThat(model.lost).isFalse()
                assertThat(model.state.value.flux).isEqualTo(LiveFlux.Idle)
                model.onNetwork("network $seconds ${model.state.value.channel}")
                wait(3_600)
                // The new Chaîne, or nothing.
                assertThat(askedAt.size).isAtMost(1)
                assertThat(model.lost).isFalse()
                model.stop()
                assertThat(model.state.value.flux).isEqualTo(LiveFlux.Idle)
            }
        }
    }

    @Test
    fun `a new Chaîne opened without a network says so after one call`() = live { model ->
        offline(model)
        model.zap(1)
        wait(1)
        assertThat(model.lost).isTrue()
        assertThat(askedAt).hasSize(1)
    }
}
