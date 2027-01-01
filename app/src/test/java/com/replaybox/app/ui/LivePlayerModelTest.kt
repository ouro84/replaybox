package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import com.replaybox.provider.api.ContentUnavailableException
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
    private var refusal: Exception? = null
    private val gates = HashMap<String, CompletableDeferred<Unit>>()

    private suspend fun resolve(id: LiveChannelId): Stream {
        resolved += id.value
        val signature = resolved.size
        // An OkHttp call does not stop with its coroutine.
        gates[id.value]?.let { withContext(NonCancellable) { it.await() } }
        refusal?.let { throw it }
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
            val model = LivePlayerModel(LiveChannelId("france-2"), background, ::resolve, ::next) { testScheduler.currentTime }
            model.onNetwork("wifi")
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
    fun `a Chaîne chosen in the list settles like a zap, the one playing changes nothing`() = live { model ->
        assertThat(model.zapTo(LiveChannelId("france-2"))).isFalse()
        assertThat(model.zapTo(LiveChannelId("arte"))).isTrue()
        assertThat(model.banner).isEqualTo("arte")
        assertThat(resolved).containsExactly("france-2")
        advanceTimeBy(701)
        assertThat(resolved).containsExactly("france-2", "arte").inOrder()
        assertThat(model.ready.channel.value).isEqualTo("arte")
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
        model.onPlaying(first.request, playing = true)
        model.onError(first.request, behindWindow = false, at = LiveStart.At(5_000), paused = false, cause = null)
        runCurrent()
        val second = model.ready
        assertThat(second.start).isEqualTo(LiveStart.At(5_000))
        assertThat(second.stream.manifestUrl).isNotEqualTo(first.stream.manifestUrl)
        model.onError(second.request, behindWindow = false, at = LiveStart.At(5_000), paused = false, cause = null)
        assertThat(model.state.value.unavailable).isEqualTo(LiveFlux.Unavailable(LiveChannelId("france-2"), cause = null))
        // « Réessayer » goes back to the same time.
        model.retry()
        runCurrent()
        assertThat(model.ready.start).isEqualTo(LiveStart.At(5_000))
    }

    @Test
    fun `a Flux that plays a few seconds and dies again shows the panel`() = live { model ->
        repeat(2) {
            val request = model.ready.request
            model.onPlaying(request, playing = true)
            advanceTimeBy(29_000)
            model.onError(request, behindWindow = false, at = LiveStart.Live, paused = false, cause = null)
            runCurrent()
        }
        assertThat(model.state.value.unavailable).isNotNull()
        assertThat(resolved).hasSize(2)
    }

    @Test
    fun `30 s of playback restore the silent retry`() = live { model ->
        repeat(3) {
            val request = model.ready.request
            model.onPlaying(request, playing = true)
            advanceTimeBy(30_001)
            model.onError(request, behindWindow = false, at = LiveStart.Live, paused = false, cause = null)
            runCurrent()
            assertThat(model.ready.start).isEqualTo(LiveStart.Live)
        }
    }

    /** Plays [pieces] times [pieceMs], a stall or a pause after each. */
    private fun TestScope.playInPieces(model: LivePlayerModel, pieces: Int, pieceMs: Long) = repeat(pieces) {
        model.onPlaying(model.ready.request, playing = true)
        advanceTimeBy(pieceMs + 1)
        model.onPlaying(model.ready.request, playing = false)
        advanceTimeBy(60_000)
    }

    @Test
    fun `30 s of playback in pieces restore the silent retry too`() = live { model ->
        repeat(3) {
            playInPieces(model, pieces = 4, pieceMs = 8_000)
            model.onError(model.ready.request, behindWindow = false, at = LiveStart.Live, paused = false, cause = null)
            runCurrent()
            assertThat(model.state.value.unavailable).isNull()
        }
    }

    @Test
    fun `a stall is not playback, and an error starts the count again`() = live { model ->
        repeat(2) {
            playInPieces(model, pieces = 2, pieceMs = 14_000)
            model.onError(model.ready.request, behindWindow = false, at = LiveStart.Live, paused = false, cause = null)
            runCurrent()
        }
        assertThat(model.state.value.unavailable).isNotNull()
        assertThat(resolved).hasSize(2)
    }

    @Test
    fun `a Flux that dies after 1 s never loops`() = live { model ->
        repeat(2) {
            playInPieces(model, pieces = 1, pieceMs = 1_000)
            model.onError(model.ready.request, behindWindow = false, at = LiveStart.Live, paused = false, cause = null)
            runCurrent()
        }
        assertThat(model.state.value.unavailable).isNotNull()
    }

    @Test
    fun `out of the window, the oldest point silently, then live silently, then the panel`() = live { model ->
        model.onError(model.ready.request, behindWindow = true, at = LiveStart.Oldest, paused = false, cause = null)
        runCurrent()
        assertThat(model.ready.start).isEqualTo(LiveStart.Oldest)
        // A slow first image used up the margin of the oldest point.
        model.onError(model.ready.request, behindWindow = true, at = LiveStart.Oldest, paused = false, cause = null)
        runCurrent()
        assertThat(model.ready.start).isEqualTo(LiveStart.Live)
        model.onError(model.ready.request, behindWindow = true, at = LiveStart.Oldest, paused = false, cause = null)
        assertThat(model.state.value.unavailable).isNotNull()
        assertThat(resolved).hasSize(3)
        model.retry()
        runCurrent()
        assertThat(model.ready.start).isEqualTo(LiveStart.Live)
    }

    @Test
    fun `out of the window, then any other error, shows the panel`() = live { model ->
        model.onError(model.ready.request, behindWindow = true, at = LiveStart.Oldest, paused = false, cause = null)
        runCurrent()
        model.onError(model.ready.request, behindWindow = false, at = LiveStart.Oldest, paused = false, cause = null)
        assertThat(model.state.value.unavailable).isNotNull()
    }

    @Test
    fun `a resume just after a zap starts the new Chaîne at live, not at the time of the one left`() = live { model ->
        model.onError(model.ready.request, behindWindow = false, at = LiveStart.At(9_000), paused = true, cause = null)
        model.zap(1)
        assertThat(model.resume()).isTrue()
        runCurrent()
        assertThat(model.ready.channel.value).isEqualTo("france-3")
        assertThat(model.ready.start).isEqualTo(LiveStart.Live)
        advanceTimeBy(701)
        assertThat(resolved).hasSize(2)
    }

    @Test
    fun `a pause that left the window resumes at the oldest point, even after an earlier error`() = live { model ->
        model.onError(model.ready.request, behindWindow = false, at = LiveStart.Live, paused = false, cause = null)
        runCurrent()
        model.onError(model.ready.request, behindWindow = true, at = LiveStart.Oldest, paused = true, cause = null)
        assertThat(model.resume()).isTrue()
        runCurrent()
        assertThat(model.ready.start).isEqualTo(LiveStart.Oldest)
    }

    @Test
    fun `every recovery, silent, asked or on resume, resolves again for a new player`() = live { model ->
        // An unexpected Media3 error (TF1, seen once) or a licence refused comes here like any other.
        model.onError(model.ready.request, behindWindow = false, at = LiveStart.Live, paused = false, cause = null)
        runCurrent()
        val silent = model.ready
        model.onError(silent.request, behindWindow = false, at = LiveStart.Live, paused = false, cause = null)
        model.retry()
        runCurrent()
        val asked = model.ready
        model.onError(asked.request, behindWindow = false, at = LiveStart.Live, paused = true, cause = null)
        model.resume()
        runCurrent()
        assertThat(resolved).hasSize(4)
        assertThat(setOf(silent.request, asked.request, model.ready.request)).hasSize(3)
        assertThat(setOf(silent.stream.manifestUrl, asked.stream.manifestUrl, model.ready.stream.manifestUrl)).hasSize(3)
    }

    @Test
    fun `after an error during a pause, the resume starts where the viewer moved`() = live { model ->
        model.onError(model.ready.request, behindWindow = false, at = LiveStart.At(9_000), paused = true, cause = null)
        model.onMoved(LiveStart.At(4_000))
        model.onMoved(LiveStart.Live)
        assertThat(model.resume()).isTrue()
        runCurrent()
        assertThat(model.ready.start).isEqualTo(LiveStart.Live)
    }

    @Test
    fun `a move of a healthy Flux changes nothing for the next one`() = live { model ->
        model.onMoved(LiveStart.At(4_000))
        assertThat(model.resume()).isFalse()
        model.onError(model.ready.request, behindWindow = false, at = LiveStart.At(9_000), paused = false, cause = null)
        runCurrent()
        assertThat(model.ready.start).isEqualTo(LiveStart.At(9_000))
    }

    @Test
    fun `a zap is settling until its own player is there, and stays meant to play`() = live { model ->
        assertThat(model.state.value.settling).isFalse()
        model.zap(1)
        assertThat(model.state.value.settling).isTrue()
        assertThat(model.state.value.meantToPlay(playIntent = null)).isTrue()
        advanceTimeBy(701)
        assertThat(model.state.value.settling).isFalse()
        assertThat(model.state.value.meantToPlay(playIntent = false)).isFalse()
    }

    @Test
    fun `an unavailable Chaîne is not meant to play`() = live(start = false) { model ->
        failing += "france-2"
        model.start()
        runCurrent()
        assertThat(model.state.value.meantToPlay(playIntent = null)).isFalse()
    }

    @Test
    fun `an error during a pause waits for the resume`() = live { model ->
        val paused = model.ready
        model.onError(paused.request, behindWindow = false, at = LiveStart.At(9_000), paused = true, cause = null)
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
        model.onError(old, behindWindow = false, at = LiveStart.Live, paused = false, cause = null)
        runCurrent()
        assertThat(resolved).hasSize(1)
        advanceTimeBy(701)
        val now = model.ready
        model.onError(old, behindWindow = false, at = LiveStart.Live, paused = false, cause = null)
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
        val model = LivePlayerModel(LiveChannelId("france-2"), this, ::resolve, { _, _ -> throw NoSuchElementException() }) { 0L }
        model.start()
        assertThat(model.zap(1)).isFalse()
        runCurrent()
        assertThat(model.ready.channel.value).isEqualTo("france-2")
    }

    @Test
    fun `a refused account is not asked twice, a broken one is`() {
        for (failure in AccountFailure.values()) {
            resolved.clear()
            val error = AccountException(failure, "refused").also { refusal = it }
            live { model ->
                assertThat(model.flux).isEqualTo(LiveFlux.Unavailable(LiveChannelId("france-2"), error))
                assertThat(resolved).hasSize(if (failure == AccountFailure.SERVICE || failure == AccountFailure.REJECTED) 2 else 1)
            }
        }
    }

    @Test
    fun `a Flux refused to this country is not asked twice`() {
        refusal = ContentUnavailableException(ContentUnavailableException.Reason.GEOBLOCKED)
        live { model ->
            assertThat(model.flux).isEqualTo(LiveFlux.Unavailable(LiveChannelId("france-2"), refusal))
            assertThat(resolved).hasSize(1)
        }
    }

    @Test
    fun `a Chaîne chosen by its number starts without the zap delay`() = live { model ->
        assertThat(model.zapTo(LiveChannelId("lci"), atOnce = true)).isTrue()
        runCurrent()
        assertThat(model.ready.channel.value).isEqualTo("lci")
        advanceTimeBy(5_000)
        assertThat(resolved).containsExactly("france-2", "lci").inOrder()
    }

    @Test
    fun `chosen by its number during a zap, the Chaîne still playing never stops`() = live { model ->
        val before = model.ready
        model.zap(1)
        assertThat(model.zapTo(LiveChannelId("france-2"), atOnce = true)).isTrue()
        advanceTimeBy(5_000)
        assertThat(model.ready).isEqualTo(before)
        assertThat(resolved).hasSize(1)
    }

    @Test
    fun `the number of the Chaîne just zapped to starts it without the rest of the delay`() = live { model ->
        model.zap(1)
        model.hold()
        model.release()
        assertThat(model.zapTo(LiveChannelId("france-3"), atOnce = true)).isFalse()
        runCurrent()
        assertThat(model.ready.channel.value).isEqualTo("france-3")
        advanceTimeBy(5_000)
        assertThat(resolved).containsExactly("france-2", "france-3").inOrder()
    }

    @Test
    fun `a held zap waits, then goes on`() = live { model ->
        model.zap(1)
        advanceTimeBy(300)
        model.hold()
        advanceTimeBy(5_000)
        assertThat(resolved).containsExactly("france-2")

        model.release()
        advanceTimeBy(701)
        assertThat(model.ready.channel.value).isEqualTo("france-3")
    }

    @Test
    fun `holding without a zap under way changes nothing`() = live { model ->
        val before = model.ready
        model.hold()
        model.release()
        advanceTimeBy(5_000)
        assertThat(model.ready).isEqualTo(before)
        assertThat(resolved).hasSize(1)
    }

    @Test
    fun `a held zap is forgotten by another choice or by leaving`() = live { model ->
        model.zap(1)
        model.hold()
        model.zapTo(LiveChannelId("lci"), atOnce = true)
        model.release()
        advanceTimeBy(5_000)
        assertThat(resolved).containsExactly("france-2", "lci").inOrder()

        model.zap(1)
        model.hold()
        model.stop()
        model.release()
        advanceTimeBy(5_000)
        assertThat(resolved).hasSize(2)
    }
}
