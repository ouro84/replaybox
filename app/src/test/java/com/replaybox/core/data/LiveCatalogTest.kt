package com.replaybox.core.data

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.model.LiveAntenna
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import com.replaybox.provider.api.LiveSource
import com.replaybox.provider.api.UnknownLiveChannelException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class LiveCatalogTest {

    private class FakeSource(override val groupId: String, var answer: List<LiveChannel>) : LiveSource {
        var error: Exception? = null
        var streamError: Exception? = null
        var gate: CompletableDeferred<Unit>? = null
        var blocking = false
        var listings = 0
        var streams = 0

        override suspend fun liveChannels(): List<LiveChannel> {
            listings++
            if (blocking) withContext(NonCancellable) { gate?.await() } else gate?.await()
            error?.let { throw it }
            return answer
        }

        /** Every Chaîne it ever had, listed or not. */
        private val own = answer.map { it.id }
        private val always = answer.map { it.copy(now = null) }

        /** Chaînes that a choice adds to the directory while the app runs. */
        var extra: List<LiveChannel> = emptyList()
        override val directory get() = always + extra
        var signedOut: Set<LiveChannelId> = emptySet()

        var offersError: Exception? = null

        override suspend fun offers(channel: LiveChannelId): Boolean {
            offersError?.let { throw it }
            return channel !in signedOut
        }

        override suspend fun liveStream(channel: LiveChannelId): Stream {
            if (channel in signedOut) throw AccountException(AccountFailure.NOT_SIGNED_IN, "signed out")
            if (channel !in own) throw UnknownLiveChannelException(channel)
            streams++
            streamError?.let { throw it }
            return Stream("https://cdn.example/$groupId/${channel.value}?signature=$streams", StreamType.DASH)
        }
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
    private var elapsedShift = 0L

    private var hiddenAtStart = emptySet<LiveChannelId>()

    /** Runs [body] with a catalogue on virtual time, whose background scope ends with the test. */
    private fun live(body: suspend TestScope.(LiveCatalog) -> Unit) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val background = CoroutineScope(dispatcher + Job())
        try {
            body(
                LiveCatalog(
                    listOf(ftv, tf1),
                    store,
                    background,
                    clock = { currentTime + clockShift },
                    elapsed = { currentTime + elapsedShift },
                    io = dispatcher,
                    hiddenAtStart = { hiddenAtStart },
                ),
            )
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
    fun `after a sleep, an ended programme leaves on refresh, even within the minute`() {
        ftv.answer = listOf(channel("france-2", 2, 20_000), channel("france-3", 3, HOUR))
        live { catalog ->
            catalog.refresh()
            // Asleep: both clocks went on, the timers did not.
            clockShift = 30_000
            elapsedShift = 30_000

            catalog.refresh()

            assertThat(catalog.onAir()).containsExactly("france-3", "lci")
            assertThat(ftv.listings).isEqualTo(1)
        }
    }

    @Test
    fun `a clock that jumps cannot keep an ended programme for long`() = live { catalog ->
        catalog.refresh()
        clockShift = HOUR
        advanceTimeBy(5 * MINUTE)
        runCurrent()

        assertThat(catalog.onAir()).isEmpty()
        assertThat(catalog.now()).isEqualTo(HOUR + 5 * MINUTE)
    }

    @Test
    fun `at most one refresh a minute, whatever the wall clock does`() = live { catalog ->
        catalog.refresh()
        advanceTimeBy(MINUTE - 1)
        for (jump in listOf(-HOUR, HOUR, 0)) {
            clockShift = jump
            catalog.refresh()
        }
        assertThat(ftv.listings).isEqualTo(1)

        clockShift = -HOUR
        advanceTimeBy(1)
        catalog.refresh()
        assertThat(ftv.listings).isEqualTo(2)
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
    fun `a screen that leaves neither waits for the refresh nor stops it, the next one joins it`() = live { catalog ->
        // As OkHttp's execute(): cancelling does not end the call.
        ftv.gate = CompletableDeferred()
        ftv.blocking = true
        val left = launch { catalog.refresh() }
        runCurrent()
        left.cancel()
        runCurrent()
        assertThat(left.isCompleted).isTrue()

        val next = launch { catalog.refresh() }
        runCurrent()
        ftv.gate!!.complete(Unit)
        next.join()

        assertThat(ftv.listings).isEqualTo(1)
        assertThat(catalog.onAir()).containsExactly("france-2", "lci", "franceinfo")
    }

    @Test
    fun `a forced refresh ignores the minute and comes after the one under way`() = live { catalog ->
        catalog.refresh()
        catalog.refresh(force = true)
        assertThat(ftv.listings).isEqualTo(2)

        // Signed in while a refresh without the account is under way.
        advanceTimeBy(MINUTE)
        tf1.gate = CompletableDeferred()
        val before = launch { catalog.refresh() }
        runCurrent()
        val after = launch { catalog.refresh(force = true) }
        runCurrent()
        assertThat(tf1.listings).isEqualTo(3)
        tf1.gate!!.complete(Unit)
        before.join()
        after.join()
        assertThat(tf1.listings).isEqualTo(4)
    }

    @Test
    fun `a timeout inside a source is a failure of that source alone`() = live { catalog ->
        catalog.refresh()
        advanceTimeBy(MINUTE)
        ftv.error = runCatching { withTimeout(1) { awaitCancellation() } }.exceptionOrNull() as Exception

        catalog.refresh()

        assertThat(catalog.ids()).containsExactly("france-2", "lci", "franceinfo").inOrder()
        assertThat(catalog.onAir()).containsExactly("lci")
    }

    @Test
    fun `each Flux comes from the Chaine's own source, signed anew`() = live { catalog ->
        catalog.refresh()

        val first = catalog.stream(LiveChannelId("lci")).manifestUrl
        val second = catalog.stream(LiveChannelId("lci")).manifestUrl

        assertThat(first).startsWith("https://cdn.example/tf1/lci")
        assertThat(second).isNotEqualTo(first)
        val unknown = runCatching { catalog.stream(LiveChannelId("tf1")) }.exceptionOrNull()
        assertThat(unknown).isInstanceOf(UnknownLiveChannelException::class.java)
    }

    @Test
    fun `a Chaine never listed is asked to the source that knows it`() = live { catalog ->
        assertThat(catalog.stream(LiveChannelId("lci")).manifestUrl).startsWith("https://cdn.example/tf1/lci")
        assertThat(ftv.listings + tf1.listings).isEqualTo(0)
    }

    @Test
    fun `an unreadable answer of a source is its failure, not an unknown Chaine`() = live { catalog ->
        // SerializationException is an IllegalArgumentException too.
        ftv.streamError = IllegalArgumentException("Unexpected JSON token")

        val error = runCatching { catalog.stream(LiveChannelId("france-2")) }.exceptionOrNull()

        assertThat(error).isSameInstanceAs(ftv.streamError)
        assertThat(ftv.streams).isEqualTo(1)
    }

    @Test
    fun `a stored Chaine whose account is gone never shows`() {
        // The process ended right after the sign-out, before the list was written.
        store.saved = mapOf("tf1" to listOf(channel("tf1", 1), channel("lci", 15)), "francetv" to listOf(channel("france-2", 2)))
        tf1.signedOut = setOf(LiveChannelId("tf1"))
        live { catalog ->
            runCurrent()
            assertThat(catalog.ids()).containsExactly("france-2", "lci").inOrder()

            tf1.error = IOException("offline")
            catalog.refresh()
            assertThat(catalog.ids()).doesNotContain("tf1")
            assertThat(store.saved.getValue("tf1").map { it.id.value }).containsExactly("lci")
        }
    }

    @Test
    fun `an account that cannot be read leaves its stored Chaines out, not the others`() {
        store.saved = mapOf("tf1" to listOf(channel("lci", 15)), "francetv" to listOf(channel("france-2", 2)))
        // The encrypted store, whose key was lost.
        tf1.offersError = IllegalStateException("keystore")
        live { catalog ->
            runCurrent()
            assertThat(catalog.ids()).containsExactly("france-2")

            catalog.refresh()
            assertThat(catalog.ids()).containsExactly("france-2", "lci", "franceinfo").inOrder()
        }
    }

    @Test
    fun `zapping from a stored Chaine whose account is gone goes to its neighbours`() {
        store.saved = mapOf("tf1" to listOf(channel("lci", 15)), "francetv" to listOf(channel("france-2", 2), channel("franceinfo", 16)))
        tf1.signedOut = setOf(LiveChannelId("lci"))
        live { catalog ->
            runCurrent()

            assertThat(catalog.next(LiveChannelId("lci"), 1).id.value).isEqualTo("franceinfo")
            assertThat(catalog.next(LiveChannelId("lci"), -1).id.value).isEqualTo("france-2")
        }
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

    @Test
    fun `keepFresh retries a failing source every minute, though nothing of it is known`() {
        ftv.error = IOException("HTTP 503")
        live { catalog ->
            val screen = launch { catalog.keepFresh() }
            runCurrent()
            assertThat(catalog.ids()).containsExactly("lci")
            screen.cancel()

            // Another screen within the minute: no request, but the failure is not forgotten.
            advanceTimeBy(MINUTE / 2)
            val back = launch { catalog.keepFresh() }
            runCurrent()
            assertThat(ftv.listings).isEqualTo(1)

            ftv.error = null
            advanceTimeBy(MINUTE / 2)
            runCurrent()
            assertThat(ftv.listings).isEqualTo(2)
            assertThat(catalog.onAir()).containsExactly("france-2", "lci", "franceinfo")
            back.cancel()
        }
    }

    @Test
    fun `a hidden Chaine is neither listed nor zapped to, and comes back`() = live { catalog ->
        catalog.hidden = setOf(LiveChannelId("lci"))
        catalog.refresh()

        assertThat(catalog.ids()).containsExactly("france-2", "franceinfo").inOrder()
        assertThat(catalog.next(LiveChannelId("france-2"), 1).id.value).isEqualTo("franceinfo")
        assertThat(store.saved.getValue("tf1")).hasSize(1)

        catalog.hidden = emptySet()
        assertThat(catalog.ids()).containsExactly("france-2", "lci", "franceinfo").inOrder()
    }

    @Test
    fun `zapping from a hidden Chaine goes to its neighbours`() = live { catalog ->
        catalog.refresh()
        catalog.hidden = setOf(LiveChannelId("lci"))
        fun next(step: Int) = catalog.next(LiveChannelId("lci"), step).id.value

        assertThat(next(1)).isEqualTo("franceinfo")
        assertThat(next(-1)).isEqualTo("france-2")
        assertThat(next(2)).isEqualTo("france-2")
        assertThat(next(-2)).isEqualTo("franceinfo")
    }

    @Test
    fun `zapping from a Chaine that left the listing goes to its neighbours, looping`() = live { catalog ->
        ftv.answer = listOf(channel("france-2", 2, HOUR), channel("france-3", 3, HOUR), channel("franceinfo", 16, HOUR))
        catalog.refresh()
        ftv.answer = listOf(channel("france-3", 3, HOUR))
        catalog.refresh(force = true)

        assertThat(catalog.ids()).containsExactly("france-3", "lci").inOrder()
        assertThat(catalog.next(LiveChannelId("franceinfo"), 1).id.value).isEqualTo("france-3")
        assertThat(catalog.next(LiveChannelId("franceinfo"), -1).id.value).isEqualTo("lci")
        assertThat(catalog.next(LiveChannelId("france-2"), 1).id.value).isEqualTo("france-3")
        assertThat(catalog.next(LiveChannelId("france-2"), -1).id.value).isEqualTo("lci")
    }

    @Test
    fun `a hidden Chaine that plays comes back, one that fails does not`() = live { catalog ->
        catalog.refresh()
        catalog.hidden = setOf(LiveChannelId("lci"), LiveChannelId("france-2"))

        tf1.streamError = IOException("HTTP 500")
        runCatching { catalog.stream(LiveChannelId("lci")) }
        assertThat(catalog.ids()).containsExactly("franceinfo")

        tf1.streamError = null
        catalog.stream(LiveChannelId("lci"))
        assertThat(catalog.ids()).containsExactly("lci", "franceinfo").inOrder()
    }

    @Test
    fun `the Chaines known to be down never show, not even at the first publication`() {
        store.saved = mapOf("francetv" to listOf(channel("france-2", 2), channel("franceinfo", 16)))
        hiddenAtStart = setOf(LiveChannelId("france-2"))
        live { catalog ->
            val seen = mutableSetOf<String>()
            val watch = launch { catalog.channels.collect { list -> seen += list.map { it.id.value } } }
            runCurrent()

            assertThat(seen).containsExactly("franceinfo")
            watch.cancel()
        }
    }

    @Test
    fun `an answer that came before the stored list wins over the hidden Chaines of the last run`() {
        hiddenAtStart = setOf(LiveChannelId("france-2"))
        live { catalog ->
            catalog.hidden = emptySet()
            catalog.refresh()

            assertThat(catalog.ids()).contains("france-2")
        }
    }

    @Test
    fun `a Chaine that just left the listing still plays`() = live { catalog ->
        catalog.refresh()
        advanceTimeBy(MINUTE)
        tf1.answer = emptyList()
        catalog.refresh()

        assertThat(catalog.ids()).doesNotContain("lci")
        assertThat(catalog.stream(LiveChannelId("lci")).manifestUrl).startsWith("https://cdn.example/tf1/lci")
    }

    @Test
    fun `forgotten Chaines leave the list and the device without network`() = live { catalog ->
        catalog.refresh()

        catalog.forget(setOf(LiveChannelId("lci")))

        assertThat(catalog.ids()).containsExactly("france-2", "franceinfo").inOrder()
        assertThat(store.saved.getValue("tf1")).isEmpty()
        assertThat(tf1.listings).isEqualTo(1)

        // Its source says why it does not play.
        tf1.signedOut = setOf(LiveChannelId("lci"))
        val error = runCatching { catalog.stream(LiveChannelId("lci")) }.exceptionOrNull()
        assertThat((error as AccountException).failure).isEqualTo(AccountFailure.NOT_SIGNED_IN)
    }

    @Test
    fun `a refresh begun before the sign-out does not bring its Chaines back`() = live { catalog ->
        tf1.gate = CompletableDeferred()
        val before = launch { catalog.refresh() }
        runCurrent()
        val signOut = launch { catalog.forget(setOf(LiveChannelId("lci"))) }
        runCurrent()
        tf1.gate!!.complete(Unit)
        before.join()
        signOut.join()

        assertThat(catalog.ids()).containsExactly("france-2", "franceinfo").inOrder()
        assertThat(store.saved.getValue("tf1")).isEmpty()
    }

    @Test
    fun `a TNT number leads to its Chaîne, with what is on air`() = live { catalog ->
        catalog.refresh()

        val open = catalog.byNumber(15) as LiveNumber.Open

        assertThat(open.channel.id.value).isEqualTo("lci")
        assertThat(open.channel.now?.title).isEqualTo("On lci")
        assertThat(catalog.numbered(15)).isEqualTo(open.channel)
        assertThat(catalog.byNumber(13)).isEqualTo(LiveNumber.Unknown)
        assertThat(catalog.numbered(13)).isNull()
        assertThat(catalog.tntNumbers).containsExactly(2, 15, 16)
    }

    @Test
    fun `a number is known before any listing, and asks nothing to the network`() = live { catalog ->
        assertThat((catalog.byNumber(16) as LiveNumber.Open).channel.name).isEqualTo("franceinfo")
        assertThat(catalog.named(LiveChannelId("franceinfo"))?.number).isEqualTo(16)
        assertThat(catalog.named(LiveChannelId("nowhere"))).isNull()
        assertThat(ftv.listings + tf1.listings).isEqualTo(0)
    }

    @Test
    fun `the number of a hidden Chaîne still opens it`() = live { catalog ->
        catalog.refresh()
        catalog.hidden = setOf(LiveChannelId("lci"))

        assertThat(catalog.ids()).doesNotContain("lci")
        assertThat((catalog.byNumber(15) as LiveNumber.Open).channel.id.value).isEqualTo("lci")
    }

    @Test
    fun `without its account a Chaîne says which one, still listed or hidden`() = live { catalog ->
        catalog.refresh()
        assertThat(catalog.ids()).contains("lci")
        tf1.signedOut = setOf(LiveChannelId("lci"))
        for (hidden in listOf(emptySet(), setOf(LiveChannelId("lci")))) {
            catalog.hidden = hidden
            val needed = catalog.byNumber(15) as LiveNumber.AccountNeeded
            assertThat(needed.groupId).isEqualTo("tf1")
            assertThat(needed.channel.id.value).isEqualTo("lci")
        }

        tf1.offersError = IOException("encrypted store")
        assertThat(catalog.byNumber(15)).isInstanceOf(LiveNumber.AccountNeeded::class.java)
    }

    @Test
    fun `from a Chaîne opened by its number and never listed, a zap goes to its neighbours`() = live { catalog ->
        tf1.answer = emptyList()
        catalog.refresh()

        assertThat(catalog.next(LiveChannelId("lci"), 1).id.value).isEqualTo("franceinfo")
        assertThat(catalog.next(LiveChannelId("lci"), -1).id.value).isEqualTo("france-2")
    }

    private fun region(id: String) =
        LiveChannel(LiveChannelId(id), "France 3 Bretagne", 28, logoUrl = null, now = null, place = 3, antenna = LiveAntenna("France 3", "Bretagne"))

    @Test
    fun `a region sits after its national Chaîne and keeps its own number`() = live { catalog ->
        ftv.answer = listOf(channel("france-3", 3, HOUR), channel("france-4", 4, HOUR), region("bretagne"))
        catalog.refresh()

        assertThat(catalog.ids()).containsExactly("france-3", "bretagne", "france-4", "lci").inOrder()
        assertThat(catalog.next(LiveChannelId("france-3"), 1).id.value).isEqualTo("bretagne")
        assertThat(catalog.next(LiveChannelId("france-4"), -1).id.value).isEqualTo("bretagne")
        assertThat(catalog.numbered(28)?.id?.value).isEqualTo("bretagne")
        assertThat(catalog.numbered(3)?.id?.value).isEqualTo("france-3")

        // Down: a zap from it still goes to its neighbours in the row, not after 27.
        catalog.hidden = setOf(LiveChannelId("bretagne"))
        assertThat(catalog.next(LiveChannelId("bretagne"), 1).id.value).isEqualTo("france-4")
        assertThat(catalog.next(LiveChannelId("bretagne"), -1).id.value).isEqualTo("france-3")
    }

    @Test
    fun `a Chaîne without a guide does not ask again every minute`() {
        ftv.answer = listOf(channel("france-2", 2, 30 * MINUTE), region("bretagne"))
        tf1.answer = emptyList()
        live { catalog ->
            val screen = launch { catalog.keepFresh() }
            advanceTimeBy(29 * MINUTE)

            assertThat(ftv.listings).isEqualTo(1)

            advanceTimeBy(2 * MINUTE)
            assertThat(ftv.listings).isEqualTo(2)
            screen.cancel()
        }
    }

    @Test
    fun `a number exists as soon as its region is chosen`() = live { catalog ->
        assertThat(catalog.tntNumbers).doesNotContain(28)
        assertThat(catalog.numbered(28)).isNull()

        ftv.extra = listOf(region("bretagne"))

        assertThat(catalog.tntNumbers).contains(28)
        assertThat(catalog.numbered(28)?.name).isEqualTo("France 3 Bretagne")
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}
