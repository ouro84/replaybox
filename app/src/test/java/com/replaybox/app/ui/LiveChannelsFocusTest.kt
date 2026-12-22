package com.replaybox.app.ui

import android.view.KeyEvent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.LiveCatalog
import com.replaybox.core.model.LiveChannelId
import com.replaybox.provider.api.LiveSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The « Direct » screen on the box's canvas. OK opens the focused Chaîne: that tells where the focus is. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi-dpad")
class LiveChannelsFocusTest {

    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val state = LiveChannelsUiState()
    private var plays = 0
    private var last by mutableStateOf<LiveChannelId?>(null)
    private var shown by mutableStateOf(true)
    private val opened = mutableListOf<String>()
    private val robot = ComposeRobot()

    @After
    fun close() {
        robot.close()
        scope.cancel()
    }

    private fun show(vararg sources: LiveSource) = liveCatalog(scope, *sources).also { show(it) }

    private fun show(live: LiveCatalog, mobile: Boolean = false) = robot.show {
        CompositionLocalProvider(LocalMobile provides mobile) {
            if (shown) LiveChannelsGrid(state, live, last, { plays }) { opened += it.value }
        }
    }

    private fun focusedNow(): String {
        robot.press(KeyEvent.KEYCODE_DPAD_CENTER)
        return opened.last()
    }

    @Test
    fun `focus starts on the last Chaîne watched, else on the first one`() {
        last = LiveChannelId("c6")
        show(FakeLiveSource("test", (1..8).map { liveChannel(it) }))

        assertThat(focusedNow()).isEqualTo("c6")
    }

    @Test
    fun `sources answering one by one on a fresh install - focus ends on the first Chaîne`() {
        val gate = CompletableDeferred<Unit>()
        show(FakeLiveSource("france", listOf(liveChannel(2), liveChannel(3)), gate), FakeLiveSource("lci", listOf(liveChannel(26))))
        gate.complete(Unit)
        robot.settle()

        assertThat(focusedNow()).isEqualTo("c2")
    }

    @Test
    fun `sources answering one by one after « Réessayer » - its OK does not hold the focus`() {
        val gate = CompletableDeferred<Unit>()
        val france = FakeLiveSource("france", emptyList())
        val news = FakeLiveSource("lci", emptyList())
        show(france, news)

        france.gate = gate
        france.channels = listOf(liveChannel(2), liveChannel(3))
        news.channels = listOf(liveChannel(26))
        robot.press(KeyEvent.KEYCODE_DPAD_CENTER)
        gate.complete(Unit)
        robot.settle()

        assertThat(focusedNow()).isEqualTo("c2")
    }

    @Test
    fun `on a phone, with the Chaînes already there, the grid scrolls to the last one watched`() {
        val live = liveCatalog(scope, FakeLiveSource("test", (1..60).map { liveChannel(it) }))
        runBlocking { live.refresh() }
        last = LiveChannelId("c55")

        show(live, mobile = true)

        assertThat(state.grid.layoutInfo.visibleItemsInfo.map { it.key }).contains("c55")
    }

    @Test
    fun `once a key is pressed, a source answering late leaves the focus`() {
        val gate = CompletableDeferred<Unit>()
        show(FakeLiveSource("france", listOf(liveChannel(2), liveChannel(3)), gate), FakeLiveSource("lci", listOf(liveChannel(26), liveChannel(27))))
        robot.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        gate.complete(Unit)
        robot.settle()

        assertThat(focusedNow()).isEqualTo("c27")
    }

    @Test
    fun `the focused Chaîne leaves the list - focus on the last one watched`() {
        last = LiveChannelId("c4")
        val source = FakeLiveSource("test", (1..8).map { liveChannel(it) })
        val live = show(source)
        robot.press(KeyEvent.KEYCODE_DPAD_LEFT)

        source.channels = source.channels.filter { it.id.value != "c3" }
        runBlocking { live.refresh(force = true) }
        robot.settle()

        assertThat(focusedNow()).isEqualTo("c4")
    }

    @Test
    fun `Chaînes going down and coming back - focus moves only with the focused one`() {
        last = LiveChannelId("c4")
        val live = show(FakeLiveSource("test", (1..8).map { liveChannel(it) }))
        robot.press(KeyEvent.KEYCODE_DPAD_LEFT)

        live.hidden = setOf(LiveChannelId("c1"), LiveChannelId("c4"))
        robot.settle()
        live.hidden = emptySet()
        robot.settle()
        assertThat(focusedNow()).isEqualTo("c3")

        live.hidden = setOf(LiveChannelId("c3"))
        robot.settle()
        live.hidden = emptySet()
        robot.settle()
        assertThat(focusedNow()).isEqualTo("c4")
    }

    @Test
    fun `back from the player - the Chaîne played last, else the card that opened it`() {
        show(FakeLiveSource("test", (1..8).map { liveChannel(it) }))
        robot.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertThat(focusedNow()).isEqualTo("c2")
        // In error: nothing played.
        shown = false
        robot.settle()
        shown = true
        robot.settle()
        assertThat(focusedNow()).isEqualTo("c2")

        shown = false
        robot.settle()
        plays++
        last = LiveChannelId("c7")
        shown = true
        robot.settle()
        assertThat(focusedNow()).isEqualTo("c7")
    }
}
