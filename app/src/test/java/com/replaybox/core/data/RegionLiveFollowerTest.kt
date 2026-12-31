package com.replaybox.core.data

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.LiveAntenna
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import com.replaybox.core.profile.RegionChoice
import com.replaybox.provider.api.LiveSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException

/** A new region or territory, or a switch of Profile, over the real [LiveCatalog]. */
@OptIn(ExperimentalCoroutinesApi::class)
class RegionLiveFollowerTest {

    private val choice = MutableStateFlow(RegionChoice())
    private val ready = CompletableDeferred<Unit>()
    private var offline = false
    private var listings = 0
    private var gate: CompletableDeferred<Unit>? = null
    private val replays = mutableListOf<RegionChoice>()

    private val source = object : LiveSource {
        override val groupId = "francetv"
        private fun chosen() = choice.value.region?.let {
            LiveChannel(LiveChannelId(it), it, 28, logoUrl = null, now = null, place = 3, antenna = LiveAntenna("France 3", it))
        }
        private fun territory() = choice.value.territory?.let {
            LiveChannel(LiveChannelId(it), it, 29, logoUrl = null, now = null, place = 29, antenna = LiveAntenna("La 1ère", it))
        }
        override suspend fun liveChannels(): List<LiveChannel> {
            listings++
            val answer = listOfNotNull(territory(), LiveChannel(LiveChannelId("france-3"), "France 3", 3, null, null), chosen())
            gate?.await()
            if (offline) throw IOException("offline")
            return answer
        }
        override suspend fun offers(channel: LiveChannelId) = channel.value in setOf("france-3", choice.value.region, choice.value.territory)
        override suspend fun liveStream(channel: LiveChannelId): Stream = error("not played here")
    }
    private val store = object : LiveChannelStore {
        var saved: Map<String, List<LiveChannel>> = emptyMap()
        override fun read() = saved
        override fun write(channels: Map<String, List<LiveChannel>>) {
            saved = channels
        }
    }

    private fun live(body: suspend TestScope.(LiveCatalog) -> Unit) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val background = CoroutineScope(dispatcher + Job())
        try {
            val catalog = LiveCatalog(listOf(source), store, background, { currentTime }, { currentTime }, dispatcher)
            RegionLiveFollower(choice, { catalog }, background, ready::await) { replays += it }.start()
            body(catalog)
        } finally {
            background.cancel()
        }
    }

    private fun LiveCatalog.ids() = channels.value.map { it.id.value }

    @Test
    fun `another region takes the place of the first, within the minute of the last refresh`() {
        choice.value = RegionChoice("france-3-bretagne")
        ready.complete(Unit)
        live { catalog ->
            catalog.refresh()
            assertThat(catalog.ids()).containsExactly("france-3", "france-3-bretagne").inOrder()

            choice.value = RegionChoice("france-3-alsace")
            runCurrent()
            assertThat(catalog.ids()).containsExactly("france-3", "france-3-alsace").inOrder()

            choice.value = RegionChoice()
            runCurrent()
            assertThat(catalog.ids()).containsExactly("france-3")
        }
    }

    @Test
    fun `another territory takes the place of the first, last in the list, and the region stays`() {
        choice.value = RegionChoice("france-3-bretagne", "la1ere-mayotte")
        ready.complete(Unit)
        live { catalog ->
            catalog.refresh()
            assertThat(catalog.ids()).containsExactly("france-3", "france-3-bretagne", "la1ere-mayotte").inOrder()

            choice.value = RegionChoice("france-3-bretagne", "la1ere-guadeloupe")
            runCurrent()
            assertThat(catalog.ids()).containsExactly("france-3", "france-3-bretagne", "la1ere-guadeloupe").inOrder()

            // Offline: only the follower can take it away.
            offline = true
            choice.value = RegionChoice("france-3-bretagne")
            runCurrent()
            assertThat(catalog.ids()).containsExactly("france-3", "france-3-bretagne").inOrder()
        }
    }

    @Test
    fun `the old region leaves the list and the device, offline too`() {
        choice.value = RegionChoice("france-3-bretagne")
        ready.complete(Unit)
        live { catalog ->
            catalog.refresh()
            offline = true

            choice.value = RegionChoice()
            runCurrent()

            assertThat(catalog.ids()).containsExactly("france-3")
            assertThat(store.saved.getValue("francetv").map { it.id.value }).containsExactly("france-3")
        }
    }

    @Test
    fun `the replay of a new choice is read at once, that of the launch by Home`() {
        choice.value = RegionChoice("france-3-bretagne")
        ready.complete(Unit)
        live {
            runCurrent()
            assertThat(replays).isEmpty()

            choice.value = RegionChoice("france-3-alsace")
            runCurrent()
            assertThat(replays).containsExactly(RegionChoice("france-3-alsace"))
        }
    }

    @Test
    fun `an answer asked for the old region does not bring it back`() {
        choice.value = RegionChoice("france-3-bretagne")
        ready.complete(Unit)
        live { catalog ->
            runCurrent()
            val answer = CompletableDeferred<Unit>().also { gate = it }
            launch { catalog.refresh() }
            runCurrent()

            choice.value = RegionChoice("france-3-alsace")
            runCurrent()
            answer.complete(Unit)
            runCurrent()

            assertThat(catalog.ids()).containsExactly("france-3", "france-3-alsace").inOrder()
        }
    }

    @Test
    fun `a region stored by an earlier run and no longer chosen never shows`() {
        store.saved = mapOf(
            "francetv" to listOf("france-3", "france-3-bretagne").map { LiveChannel(LiveChannelId(it), it, 3, logoUrl = null, now = null) },
        )
        choice.value = RegionChoice("france-3-alsace")
        ready.complete(Unit)
        live { catalog ->
            runCurrent()
            assertThat(catalog.ids()).containsExactly("france-3")
        }
    }

    @Test
    fun `reading the choice at launch asks nothing, nor does the same choice again`() = live { catalog ->
        runCurrent()
        choice.value = RegionChoice("france-3-bretagne")
        ready.complete(Unit)
        runCurrent()
        assertThat(listings).isEqualTo(0)

        catalog.refresh()
        choice.value = RegionChoice("france-3-bretagne")
        runCurrent()
        assertThat(listings).isEqualTo(1)
    }
}
