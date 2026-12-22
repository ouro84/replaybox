package com.replaybox.app.ui

import android.view.KeyEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.tv.foundation.lazy.list.TvLazyListState
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.LiveChannelId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** The « En direct » row on the box's canvas, driven by D-pad keys: where the focus enters and stays. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi-dpad")
class LiveRailFocusTest {

    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val source = FakeLiveSource("test", (1..8).map { liveChannel(it) })
    private val live = liveCatalog(scope, source)

    private val focus = LiveFocus()
    private val rowState = TvLazyListState()
    private val button = FocusRequester()
    private val requesters = HashMap<LiveChannelId, FocusRequester>()
    private var plays = 0
    private var last by mutableStateOf<LiveChannelId?>(null)
    private var rowShown by mutableStateOf(true)
    private var focusedLive by mutableStateOf<LiveChannelId?>(null)

    /** « button » or a Chaîne id; what the screen reports, in order. */
    private val focused = mutableListOf<String>()
    private val opened = mutableListOf<LiveChannelId>()
    private lateinit var robot: ComposeRobot

    @Before
    fun listChannels() = runBlocking { live.refresh() }

    @After
    fun close() {
        robot.close()
        scope.cancel()
    }

    private fun show(mobile: Boolean = false) {
        robot = ComposeRobot()
        robot.show {
            CompositionLocalProvider(LocalMobile provides mobile) {
                var hasFocus by remember { mutableStateOf(false) }
                OnFocusedLiveGone(live, focusedLive, { hasFocus }) {
                    focus.target(live.channels.value.map { it.id }, last, plays)?.let { requesters.getValue(it).requestFocus() }
                }
                Column(Modifier.onFocusChanged { hasFocus = it.hasFocus }) {
                    // Right above the fourth card: without the row's own rule, Down lands there.
                    Row(Modifier.padding(start = 620.dp)) {
                        PanelButton("Reprendre", null, button, onFocused = {
                            focusedLive = null
                            focused += "button"
                        }) {}
                    }
                    if (rowShown) {
                        LiveRail(
                            live = live,
                            rowState = rowState,
                            focus = focus,
                            last = last,
                            plays = { plays },
                            requester = { requesters.getOrPut(it) { FocusRequester() } },
                            onFocused = {
                                focus.onFocused(it.id, plays)
                                focusedLive = it.id
                                focused += it.id.value
                            },
                            onOpen = { opened += it },
                        )
                    }
                }
            }
        }
        button.requestFocus()
        robot.settle()
    }

    @Test
    fun `down enters the row on the last Chaîne watched, even off the screen at rest`() {
        last = LiveChannelId("c7")
        show()

        robot.press(KeyEvent.KEYCODE_DPAD_DOWN)

        assertThat(focused).containsExactly("button", "c7").inOrder()
    }

    @Test
    fun `without a last Chaîne, or once it is no longer listed, down enters on the first one`() {
        last = LiveChannelId("tf1")
        show()

        robot.press(KeyEvent.KEYCODE_DPAD_DOWN)

        assertThat(focused).containsExactly("button", "c1").inOrder()
    }

    @Test
    fun `leaving the row and coming back finds the card left, then the Chaîne played since`() {
        last = LiveChannelId("c1")
        show()
        robot.press(KeyEvent.KEYCODE_DPAD_DOWN)
        robot.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        robot.press(KeyEvent.KEYCODE_DPAD_UP)
        robot.press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertThat(focused).containsExactly("button", "c1", "c2", "button", "c2").inOrder()

        robot.press(KeyEvent.KEYCODE_DPAD_UP)
        // Opened, then zapped far to the right.
        plays++
        last = LiveChannelId("c8")
        robot.settle()
        robot.press(KeyEvent.KEYCODE_DPAD_DOWN)

        assertThat(focused.last()).isEqualTo("c8")
    }

    @Test
    fun `a refresh, and Chaînes that arrive before the focused one, leave the focus alone`() {
        last = LiveChannelId("c2")
        show()
        robot.press(KeyEvent.KEYCODE_DPAD_DOWN)
        focused.clear()

        source.channels = listOf(liveChannel(0)) + (1..8).map { liveChannel(it, title = "Suivant $it") }
        runBlocking { live.refresh(force = true) }
        robot.settle()
        assertThat(focused).isEmpty()

        robot.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(opened).containsExactly(LiveChannelId("c2"))
    }

    @Test
    fun `Chaînes going down and coming back around the focused one leave the focus alone`() {
        last = LiveChannelId("c3")
        show()
        robot.press(KeyEvent.KEYCODE_DPAD_DOWN)
        focused.clear()

        live.hidden = setOf(LiveChannelId("c1"), LiveChannelId("c2"), LiveChannelId("c4"))
        robot.settle()
        live.hidden = emptySet()
        robot.settle()

        assertThat(focused).isEmpty()
        robot.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(opened).containsExactly(LiveChannelId("c3"))
    }

    @Test
    fun `the focused Chaîne going down gives the focus to the last one watched, and does not take it back`() {
        last = LiveChannelId("c1")
        show()
        robot.press(KeyEvent.KEYCODE_DPAD_DOWN)
        robot.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        focused.clear()

        live.hidden = setOf(LiveChannelId("c2"))
        robot.settle()
        live.hidden = emptySet()
        robot.settle()

        assertThat(focused).containsExactly("c1")
        robot.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(opened).containsExactly(LiveChannelId("c1"))
    }

    @Test
    fun `MENU on a live card opens nothing`() {
        show()
        robot.press(KeyEvent.KEYCODE_DPAD_DOWN)

        robot.press(KeyEvent.KEYCODE_MENU)

        assertThat(ShadowDialog.getShownDialogs()).isEmpty()
        assertThat(opened).isEmpty()
        assertThat(focused).containsExactly("button", "c1").inOrder()
    }

    @Test
    fun `on a phone the row coming back on screen keeps the viewer's scroll, until a Chaîne plays`() {
        last = LiveChannelId("c7")
        show(mobile = true)
        assertThat(rowState.firstVisibleItemIndex).isGreaterThan(0)

        // Dragged back to the start, then Home scrolled down and up again.
        runBlocking { rowState.scrollToItem(0) }
        rowShown = false
        robot.settle()
        rowShown = true
        robot.settle()
        assertThat(rowState.firstVisibleItemIndex).isEqualTo(0)

        plays++
        last = LiveChannelId("c8")
        robot.settle()
        assertThat(rowState.firstVisibleItemIndex).isGreaterThan(0)
    }
}
