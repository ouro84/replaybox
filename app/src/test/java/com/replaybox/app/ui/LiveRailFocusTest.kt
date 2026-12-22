package com.replaybox.app.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.focus.FocusRequester
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.tv.foundation.lazy.list.TvLazyListState
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.LiveCatalog
import com.replaybox.core.data.LiveChannelStore
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import com.replaybox.core.model.Stream
import com.replaybox.provider.api.LiveSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.Duration

/** The « En direct » row on the box's canvas, driven by D-pad keys: where the focus enters and stays. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi-dpad")
class LiveRailFocusTest {

    private class Source(var channels: List<LiveChannel>) : LiveSource {
        override val groupId = "test"
        override suspend fun liveChannels() = channels
        override suspend fun liveStream(channel: LiveChannelId): Stream = error("not played here")
    }

    private object NoStore : LiveChannelStore {
        override fun read(): Map<String, List<LiveChannel>> = emptyMap()
        override fun write(channels: Map<String, List<LiveChannel>>) = Unit
    }

    private fun channel(number: Int, title: String = "Programme $number") = LiveChannel(
        LiveChannelId("c$number"), "Chaîne $number", number, logoUrl = null,
        now = LiveProgramme(title, null, startAt = 0, endAt = 3_600_000, imageUrl = null),
    )

    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val source = Source((1..8).map(::channel))
    private val live = LiveCatalog(listOf(source), NoStore, scope, clock = { 1_000 }, elapsed = { 0 }, io = Dispatchers.Unconfined)

    private val focus = LiveFocus()
    private val rowState = TvLazyListState()
    private val button = FocusRequester()
    private val requesters = HashMap<LiveChannelId, FocusRequester>()
    private var plays = 0
    private var last by mutableStateOf<LiveChannelId?>(null)

    /** « button » or a Chaîne id; what the screen reports, in order. */
    private val focused = mutableListOf<String>()
    private val opened = mutableListOf<LiveChannelId>()
    // Compose's own frame clock keeps the first test's Choreographer, dead in the next ones: this one
    // is new for each test, and settle() makes its frames.
    private val frames = BroadcastFrameClock()
    private val ui = Handler(Looper.getMainLooper()).asCoroutineDispatcher() + frames
    private val recomposer = Recomposer(ui)
    private lateinit var controller: ActivityController<ComponentActivity>

    @Before
    fun listChannels() = runBlocking {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        live.refresh()
    }

    @After
    fun close() {
        recomposer.cancel()
        controller.pause().stop().destroy()
        scope.cancel()
    }

    private fun show() {
        controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        scope.launch(ui) { recomposer.runRecomposeAndApplyChanges() }
        controller.get().setContent(recomposer) {
            Column {
                Row { PanelButton("Reprendre", null, button, onFocused = { focused += "button" }) {} }
                LiveRail(
                    live = live,
                    rowState = rowState,
                    focus = focus,
                    last = last,
                    plays = { plays },
                    requester = { requesters.getOrPut(it) { FocusRequester() } },
                    onFocused = {
                        focus.onFocused(it.id, plays)
                        focused += it.id.value
                    },
                    onOpen = { opened += it },
                )
            }
        }
        settle()
        button.requestFocus()
        settle()
    }

    /** One second of frames. */
    private fun settle() = repeat(60) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        frames.sendFrame(SystemClock.uptimeMillis() * 1_000_000)
    }

    private fun press(code: Int) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) controller.get().dispatchKeyEvent(KeyEvent(action, code))
        settle()
    }

    @Test
    fun `down enters the row on the last Chaîne watched, even off the screen at rest`() {
        last = LiveChannelId("c7")
        show()

        press(KeyEvent.KEYCODE_DPAD_DOWN)

        assertThat(focused).containsExactly("button", "c7").inOrder()
    }

    @Test
    fun `without a last Chaîne, or once it is no longer listed, down enters on the first one`() {
        last = LiveChannelId("tf1")
        show()

        press(KeyEvent.KEYCODE_DPAD_DOWN)

        assertThat(focused).containsExactly("button", "c1").inOrder()
    }

    @Test
    fun `leaving the row and coming back finds the card left, then the Chaîne played since`() {
        last = LiveChannelId("c2")
        show()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertThat(focused).containsExactly("button", "c2", "c3", "button", "c3").inOrder()

        press(KeyEvent.KEYCODE_DPAD_UP)
        // Opened, then zapped far to the right.
        plays++
        last = LiveChannelId("c8")
        settle()
        press(KeyEvent.KEYCODE_DPAD_DOWN)

        assertThat(focused.last()).isEqualTo("c8")
    }

    @Test
    fun `a refresh, and Chaînes that arrive before the focused one, leave the focus alone`() {
        last = LiveChannelId("c4")
        show()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        focused.clear()

        source.channels = listOf(channel(0)) + (1..8).map { channel(it, title = "Suivant $it") }
        runBlocking { live.refresh(force = true) }
        settle()
        assertThat(focused).isEmpty()

        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(opened).containsExactly(LiveChannelId("c4"))
    }

    @Test
    fun `MENU on a live card does nothing`() {
        show()
        press(KeyEvent.KEYCODE_DPAD_DOWN)

        press(KeyEvent.KEYCODE_MENU)

        assertThat(opened).isEmpty()
        assertThat(focused).containsExactly("button", "c1").inOrder()
    }
}
