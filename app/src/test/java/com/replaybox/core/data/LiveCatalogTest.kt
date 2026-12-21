package com.replaybox.core.data

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import com.replaybox.provider.api.LiveSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class LiveCatalogTest {

    private class FakeSource(override val groupId: String, var answer: List<LiveChannel>) : LiveSource {
        var error: Exception? = null
        var gate: CompletableDeferred<Unit>? = null
        var listings = 0
        var streams = 0

        override suspend fun liveChannels(): List<LiveChannel> {
            listings++
            gate?.await()
            error?.let { throw it }
            return answer
        }

        override suspend fun liveStream(channel: LiveChannelId) =
            Stream("https://cdn.example/$groupId/${channel.value}?signature=${++streams}", StreamType.DASH)
    }

    private class FakeStore(var saved: Map<String, List<LiveChannel>> = emptyMap()) : LiveChannelStore {
        var writes = 0
        override fun read() = saved
        override fun write(channels: Map<String, List<LiveChannel>>) {
            writes++
            saved = channels
        }
    }

    private fun channel(id: String, number: Int, endAt: Long? = null) = LiveChannel(
        LiveChannelId(id),
        id,
        number,
        logoUrl = null,
        now = endAt?.let { LiveProgramme("On $id", null, 0, it, null) },
    )

    private val ftv = FakeSource("francetv", listOf(channel("france-2", 2, HOUR), channel("franceinfo", 16, HOUR)))
    private val tf1 = FakeSource("tf1", listOf(channel("lci", 15, HOUR)))
    private val store = FakeStore()
    private var clockShift = 0L

    /** Runs [body] with a catalogue on virtual time, whose background scope ends with the test. */
    private fun live(body: suspend TestScope.(LiveCatalog) -> Unit) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val background = CoroutineScope(dispatcher + Job())
        try {
            body(LiveCatalog(listOf(ftv, tf1), store, background, { currentTime + clockShift }, dispatcher))
        } finally {
            background.cancel()
        }
    }

    private fun LiveCatalog.ids() = channels.value.map { it.id.value }

    private fun LiveCatalog.onAir() = channels.value.filter { it.now != null }.map { it.id.value }

    @Test
    fun `merges the sources by TNT number`() = live { catalog ->
        catalog.refresh()

        assertThat(catalog.ids()).containsExactly("france-2", "lci", "franceinfo").inOrder()
    }

    @Test
    fun `next loops both ways`() = live { catalog ->
        catalog.refresh()
        fun next(id: String, step: Int) = catalog.next(LiveChannelId(id), step).id.value

        assertThat(next("france-2", 1)).isEqualTo("lci")
        assertThat(next("franceinfo", 1)).isEqualTo("france-2")
        assertThat(next("france-2", -1)).isEqualTo("franceinfo")
        assertThat(next("lci", -5)).isEqualTo("franceinfo")
        // A Chaîne that left the list while it played.
        assertThat(next("gone", 1)).isEqualTo("france-2")
        assertThat(next("gone", -1)).isEqualTo("franceinfo")
    }

    @Test
    fun `next without any Chaine throws`() = live { catalog ->
        assertThrows(NoSuchElementException::class.java) { catalog.next(LiveChannelId("lci"), 1) }
    }

    @Test
    fun `the stored Chaines show before any refresh, without a programme`() {
        store.saved = mapOf("francetv" to listOf(channel("france-2", 2)), "gone" to listOf(channel("old", 1)))
        live { catalog ->
            runCurrent()

            assertThat(catalog.ids()).containsExactly("france-2")
            assertThat(catalog.onAir()).isEmpty()
            assertThat(ftv.listings).isEqualTo(0)
            assertThat(catalog.stream(LiveChannelId("france-2")).manifestUrl).contains("/francetv/france-2")
        }
    }

    @Test
    fun `stores the list without programmes, and only when it changes`() = live { catalog ->
        catalog.refresh()
        advanceTimeBy(MINUTE)
        catalog.refresh()

        assertThat(store.writes).isEqualTo(1)
        assertThat(store.saved.getValue("francetv").map { it.id.value }).containsExactly("france-2", "franceinfo")
        assertThat(store.saved.values.flatten().map { it.now }.distinct()).containsExactly(null)
    }

    @Test
    fun `a failing source keeps its Chaines without their programme, the others stay whole`() = live { catalog ->
        catalog.refresh()
        advanceTimeBy(MINUTE)
        ftv.error = IOException("HTTP 503")
        catalog.refresh()

        assertThat(catalog.ids()).containsExactly("france-2", "lci", "franceinfo").inOrder()
        assertThat(catalog.onAir()).containsExactly("lci")
        assertThat(store.writes).isEqualTo(1)
    }

    @Test
    fun `a Chaine its source no longer lists leaves`() = live { catalog ->
        catalog.refresh()
        advanceTimeBy(MINUTE)
        tf1.answer = emptyList()
        catalog.refresh()

        assertThat(catalog.ids()).containsExactly("france-2", "franceinfo").inOrder()
        assertThat(store.saved.getValue("tf1")).isEmpty()
    }

    @Test
    fun `a slow source does not hold the others back`() = live { catalog ->
        tf1.gate = CompletableDeferred()
        val refresh = launch { catalog.refresh() }
        runCurrent()

        assertThat(catalog.ids()).containsExactly("france-2", "franceinfo").inOrder()
        tf1.gate!!.complete(Unit)
        refresh.join()
        assertThat(catalog.ids()).contains("lci")
    }

    @Test
    fun `an ended programme leaves by itself, or never shows`() {
        ftv.answer = listOf(channel("france-2", 2, 0), channel("france-3", 3, MINUTE / 2), channel("france-4", 4, HOUR))
        live { catalog ->
            catalog.refresh()
            assertThat(catalog.onAir()).containsExactly("france-3", "france-4", "lci")

            advanceTimeBy(MINUTE / 2)
            runCurrent()

            assertThat(catalog.onAir()).containsExactly("france-4", "lci")
            assertThat(catalog.ids()).hasSize(4)
            assertThat(ftv.listings).isEqualTo(1)
        }
    }

    @Test
    fun `an ended programme leaves on refresh even within the minute, after a sleep`() = live { catalog ->
        catalog.refresh()
        clockShift = HOUR
        // The timer slept with the device; the network is held.
        ftv.gate = CompletableDeferred()
        tf1.gate = CompletableDeferred()
        val refresh = launch { catalog.refresh() }
        runCurrent()

        assertThat(catalog.onAir()).isEmpty()
        refresh.cancel()
    }

    @Test
    fun `at most one refresh a minute, a clock set back excepted`() = live { catalog ->
        catalog.refresh()
        advanceTimeBy(MINUTE - 1)
        catalog.refresh()
        assertThat(ftv.listings).isEqualTo(1)

        advanceTimeBy(1)
        catalog.refresh()
        assertThat(ftv.listings).isEqualTo(2)

        clockShift = -HOUR
        catalog.refresh()
        assertThat(ftv.listings).isEqualTo(3)
    }

    @Test
    fun `a failed refresh counts in the minute`() = live { catalog ->
        ftv.error = IOException("offline")
        tf1.error = IOException("offline")
        catalog.refresh()
        catalog.refresh()

        assertThat(ftv.listings).isEqualTo(1)
    }

    @Test
    fun `concurrent refreshes collapse into one`() = live { catalog ->
        ftv.gate = CompletableDeferred()
        val callers = List(5) { launch { catalog.refresh() } }
        runCurrent()
        ftv.gate!!.complete(Unit)
        callers.forEach { it.join() }

        assertThat(ftv.listings).isEqualTo(1)
        assertThat(tf1.listings).isEqualTo(1)
    }

    @Test
    fun `a caller waiting on a cancelled refresh does its own`() = live { catalog ->
        ftv.gate = CompletableDeferred()
        val left = launch { catalog.refresh() }
        runCurrent()
        val waiting = launch { catalog.refresh() }
        runCurrent()
        left.cancel()
        runCurrent()
        ftv.gate!!.complete(Unit)
        waiting.join()

        assertThat(ftv.listings).isEqualTo(2)
        assertThat(catalog.onAir()).contains("france-2")
    }

    @Test
    fun `a cancellation comes out and is not a failure`() = live { catalog ->
        catalog.refresh()
        advanceTimeBy(MINUTE)
        ftv.error = CancellationException("stop")

        val thrown = runCatching { catalog.refresh() }.exceptionOrNull()

        assertThat(thrown).isInstanceOf(CancellationException::class.java)
        assertThat(catalog.onAir()).contains("france-2")
    }

    @Test
    fun `each Flux comes from the Chaine's own source, signed anew`() = live { catalog ->
        catalog.refresh()

        val first = catalog.stream(LiveChannelId("lci")).manifestUrl
        val second = catalog.stream(LiveChannelId("lci")).manifestUrl

        assertThat(first).startsWith("https://cdn.example/tf1/lci")
        assertThat(second).isNotEqualTo(first)
        val unknown = runCatching { catalog.stream(LiveChannelId("tf1")) }.exceptionOrNull()
        assertThat(unknown).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `keepFresh asks again at the earliest programme end, then every minute while one is missing`() {
        ftv.answer = listOf(channel("france-2", 2, 10 * MINUTE))
        live { catalog ->
            val screen = launch { catalog.keepFresh() }
            advanceTimeBy(10 * MINUTE - 1)
            runCurrent()
            assertThat(ftv.listings).isEqualTo(1)

            // The server still gives the ended programme.
            advanceTimeBy(1)
            runCurrent()
            assertThat(ftv.listings).isEqualTo(2)
            assertThat(catalog.onAir()).containsExactly("lci")

            ftv.answer = listOf(channel("france-2", 2, HOUR))
            advanceTimeBy(MINUTE)
            runCurrent()
            assertThat(ftv.listings).isEqualTo(3)
            assertThat(catalog.onAir()).containsExactly("france-2", "lci")

            advanceTimeBy(5 * MINUTE)
            runCurrent()
            assertThat(ftv.listings).isEqualTo(3)
            screen.cancel()
        }
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}
