package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Test
import java.io.IOException

/** Zapping, late answers, errors, leaving and coming back. */
@OptIn(ExperimentalCoroutinesApi::class)
class LivePlayerModelTest {

    private val ids = listOf("france-2", "france-3", "arte", "lci")
    private val resolved = mutableListOf<String>()
    private val failing = mutableSetOf<String>()
    private val gates = HashMap<String, CompletableDeferred<Unit>>()

    private suspend fun resolve(id: LiveChannelId): Stream {
        resolved += id.value
        val signature = resolved.size
        // An OkHttp call does not stop with its coroutine.
        gates[id.value]?.let { withContext(NonCancellable) { it.await() } }
        if (id.value in failing) throw IOException("down")
        return Stream("https://cdn.example/${id.value}?signature=$signature", StreamType.DASH)
    }

    private fun next(id: LiveChannelId, step: Int): LiveChannel {
        val to = ids[Math.floorMod(ids.indexOf(id.value) + step, ids.size)]
        return LiveChannel(LiveChannelId(to), to, 0, null, null)
    }

    private fun live(start: Boolean = true, body: suspend TestScope.(LivePlayerModel) -> Unit) = runTest {
        val background = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        try {
            val model = LivePlayerModel(LiveChannelId("france-2"), background, ::resolve, ::next)
            if (start) {
                model.start()
                runCurrent()
            }
            body(model)
        } finally {
            background.cancel()
        }
    }

    private val LivePlayerModel.flux get() = state.value.flux
    private val LivePlayerModel.ready get() = flux as LiveFlux.Ready
    private val LivePlayerModel.banner get() = state.value.channel.value

    @Test
    fun `the Chaîne starts at live`() = live { model ->
        assertThat(model.ready.channel.value).isEqualTo("france-2")
        assertThat(model.ready.start).isEqualTo(LiveStart.Live)
    }

    @Test
    fun `a zap changes the banner at once and the Flux after 700 ms`() = live { model ->
        model.zap(1)
        assertThat(model.banner).isEqualTo("france-3")
        assertThat(model.ready.channel.value).isEqualTo("france-2")
        advanceTimeBy(699)
        assertThat(resolved).containsExactly("france-2")
        advanceTimeBy(2)
        assertThat(model.ready.channel.value).isEqualTo("france-3")
    }

    @Test
    fun `ten quick zaps resolve one Flux`() = live { model ->
        repeat(10) {
            model.zap(1)
            advanceTimeBy(200)
        }
        assertThat(model.banner).isEqualTo("arte")
        advanceTimeBy(701)
        assertThat(resolved).containsExactly("france-2", "arte").inOrder()
        assertThat(model.ready.channel.value).isEqualTo("arte")
    }

    @Test
    fun `back on the playing Chaîne, its Flux never stops`() = live { model ->
        val before = model.ready
        model.zap(1)
        model.zap(-1)
        advanceTimeBy(1_000)
        assertThat(model.ready).isEqualTo(before)
        assertThat(resolved).hasSize(1)
    }

    @Test
    fun `a late answer of an earlier Chaîne is dropped and never waited for`() = live(start = false) { model ->
        gates["france-2"] = CompletableDeferred()
        model.start()
        runCurrent()
        model.zap(1)
        advanceTimeBy(701)
        // france-2 has still not answered.
        assertThat(model.ready.channel.value).isEqualTo("france-3")
        gates.getValue("france-2").complete(Unit)
        runCurrent()
        assertThat(model.ready.channel.value).isEqualTo("france-3")
    }

    @Test
    fun `coming back to a Chaîne that was still resolving asks a new Flux`() = live(start = false) { model ->
        val gate = CompletableDeferred<Unit>()
        gates["france-2"] = gate
        model.start()
        runCurrent()
        model.zap(1)
        gates.clear()
        model.zap(-1)
        gate.complete(Unit)
        runCurrent()
        assertThat(model.flux).isEqualTo(LiveFlux.Idle)
        advanceTimeBy(701)
        assertThat(model.ready.stream.manifestUrl).endsWith("signature=2")
    }

    @Test
    fun `a failed resolution is retried once, then says so`() = live(start = false) { model ->
        failing += "france-2"
        model.start()
        runCurrent()
        assertThat(resolved).hasSize(2)
        assertThat(model.state.value.unavailable?.channel?.value).isEqualTo("france-2")
        assertThat(model.state.value.unavailable?.cause).isInstanceOf(IOException::class.java)
        failing.clear()
        model.retry()
        runCurrent()
        assertThat(model.ready.channel.value).isEqualTo("france-2")
    }

    @Test
    fun `zapping works from an unavailable Chaîne`() = live(start = false) { model ->
        failing += "france-2"
        model.start()
        runCurrent()
        model.zap(1)
        assertThat(model.state.value.unavailable).isNull()
        advanceTimeBy(701)
        assertThat(model.ready.channel.value).isEqualTo("france-3")
    }

    @Test
    fun `the first playback error signs a new Flux at the same time, the second shows the panel`() = live { model ->
        val first = model.ready
        model.onPlaying(first.request)
        model.onError(first.request, behindWindow = false, wallClockMs = 5_000, paused = false)
        runCurrent()
        val second = model.ready
        assertThat(second.start).isEqualTo(LiveStart.At(5_000))
        assertThat(second.stream.manifestUrl).isNotEqualTo(first.stream.manifestUrl)
        model.onError(second.request, behindWindow = false, wallClockMs = 5_000, paused = false)
        assertThat(model.state.value.unavailable).isEqualTo(LiveFlux.Unavailable(LiveChannelId("france-2"), cause = null))
        // « Réessayer » goes back to the same time.
        model.retry()
        runCurrent()
        assertThat(model.ready.start).isEqualTo(LiveStart.At(5_000))
    }

    @Test
    fun `playing again restores the silent retry`() = live { model ->
        repeat(3) {
            val request = model.ready.request
            model.onPlaying(request)
            model.onError(request, behindWindow = false, wallClockMs = null, paused = false)
            runCurrent()
            assertThat(model.ready.start).isEqualTo(LiveStart.Live)
        }
    }

    @Test
    fun `out of the window, the oldest point silently, then live, then the panel`() = live { model ->
        model.onError(model.ready.request, behindWindow = true, wallClockMs = null, paused = false)
        runCurrent()
        assertThat(model.ready.start).isEqualTo(LiveStart.Oldest)
        model.onError(model.ready.request, behindWindow = true, wallClockMs = null, paused = false)
        runCurrent()
        assertThat(model.ready.start).isEqualTo(LiveStart.Live)
        model.onError(model.ready.request, behindWindow = true, wallClockMs = null, paused = false)
        assertThat(model.state.value.unavailable).isNotNull()
    }

    @Test
    fun `an error during a pause waits for the resume`() = live { model ->
        val paused = model.ready
        model.onError(paused.request, behindWindow = false, wallClockMs = 9_000, paused = true)
        runCurrent()
        assertThat(model.ready).isEqualTo(paused)
        assertThat(resolved).hasSize(1)
        assertThat(model.resume()).isTrue()
        runCurrent()
        assertThat(model.ready.start).isEqualTo(LiveStart.At(9_000))
        assertThat(model.resume()).isFalse()
    }

    @Test
    fun `an error of a released player, or of a Chaîne being left, opens nothing`() = live { model ->
        val old = model.ready.request
        model.zap(1)
        model.onError(old, behindWindow = false, wallClockMs = null, paused = false)
        runCurrent()
        assertThat(resolved).hasSize(1)
        advanceTimeBy(701)
        val now = model.ready
        model.onError(old, behindWindow = false, wallClockMs = null, paused = false)
        runCurrent()
        assertThat(model.ready).isEqualTo(now)
    }

    @Test
    fun `leaving drops the Flux, coming back starts the same Chaîne at live`() = live { model ->
        model.zap(1)
        advanceTimeBy(701)
        model.stop()
        assertThat(model.flux).isEqualTo(LiveFlux.Idle)
        assertThat(model.zap(1)).isFalse()
        advanceTimeBy(5_000)
        assertThat(resolved).hasSize(2)
        model.start()
        runCurrent()
        assertThat(model.ready.channel.value).isEqualTo("france-3")
        assertThat(model.ready.start).isEqualTo(LiveStart.Live)
        assertThat(model.ready.stream.manifestUrl).endsWith("signature=3")
    }

    @Test
    fun `leaving during a zap or a resolution opens nothing behind`() = live { model ->
        model.zap(1)
        model.stop()
        advanceTimeBy(5_000)
        assertThat(resolved).hasSize(1)
        assertThat(model.flux).isEqualTo(LiveFlux.Idle)
    }

    @Test
    fun `no other Chaîne known, no zap`() = runTest {
        val model = LivePlayerModel(LiveChannelId("france-2"), this, ::resolve) { _, _ -> throw NoSuchElementException() }
        model.start()
        assertThat(model.zap(1)).isFalse()
        runCurrent()
        assertThat(model.ready.channel.value).isEqualTo("france-2")
    }
}
