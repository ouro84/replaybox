package com.replaybox.app.ui

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.LiveCatalog
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.ShowId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Digits over the « Direct » screen, whose own OK opens the focused card: 2, the last one watched. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi-dpad")
class LiveDialHostTest {

    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val state = LiveChannelsUiState()
    private val live: LiveCatalog = liveCatalog(scope, FakeLiveSource("test", listOf(1, 2, 3, 15).map { liveChannel(it) }))
    private var screen: Any? by mutableStateOf(Screen.LiveChannels)
    private val dialled = mutableListOf<String>()
    private val cards = mutableListOf<String>()
    private var backs = 0
    private val robot = ComposeRobot()

    @After
    fun close() {
        robot.close()
        scope.cancel()
    }

    private fun show() = robot.show {
        BackHandler { backs++ }
        LiveDialHost(screen, live, onOpen = { dialled += it.value }) {
            LiveChannelsGrid(state, live, LiveChannelId("c2"), { 0 }) { cards += it.value }
        }
    }

    @Test
    fun `1 then 5 opens that Chaîne`() {
        show()
        robot.press(KeyEvent.KEYCODE_1)
        robot.press(KeyEvent.KEYCODE_5)

        assertThat(dialled).containsExactly("c15")
        assertThat(cards).isEmpty()
    }

    @Test
    fun `OK while typing opens the number, never the focused card`() {
        show()
        robot.press(KeyEvent.KEYCODE_1)
        robot.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(dialled).containsExactly("c1")
        assertThat(cards).isEmpty()

        robot.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(cards).containsExactly("c2")
    }

    @Test
    fun `Back while typing clears the number and stays`() {
        show()
        robot.press(KeyEvent.KEYCODE_1)
        robot.press(KeyEvent.KEYCODE_BACK)
        robot.elapse(5_000)
        assertThat(backs).isEqualTo(0)
        assertThat(dialled).isEmpty()

        robot.press(KeyEvent.KEYCODE_BACK)
        assertThat(backs).isEqualTo(1)
    }

    @Test
    fun `an arrow while typing moves the focus and opens nothing`() {
        show()
        robot.press(KeyEvent.KEYCODE_1)
        robot.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        robot.elapse(5_000)
        assertThat(dialled).isEmpty()

        robot.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(cards).containsExactly("c3")
    }

    @Test
    fun `a number still typed when another screen comes opens nothing over it`() {
        show()
        robot.press(KeyEvent.KEYCODE_1)
        screen = Screen.Home
        robot.settle()
        robot.elapse(5_000)

        assertThat(dialled).isEmpty()
    }

    @Test
    fun `a number still typed when the screen is covered opens nothing`() {
        show()
        robot.press(KeyEvent.KEYCODE_1)
        screen = null
        // The frame that covers it, well before the 2 s.
        robot.settle()
        robot.elapse(5_000)
        robot.press(KeyEvent.KEYCODE_3)

        assertThat(dialled).isEmpty()
    }

    @Test
    fun `digits count on Home and « Direct » alone, with nothing over them`() {
        for (screen in listOf(Screen.Home, Screen.LiveChannels)) {
            assertThat(dialsFrom(screen, covered = false)).isTrue()
            assertThat(dialsFrom(screen, covered = true)).isFalse()
        }
        val others = listOf(
            // It has its own.
            Screen.Live(LiveChannelId("lci")),
            Screen.Player(EpisodeId("e"), "Épisode"),
            Screen.ShowDetail(ShowId("s"), "Programme"),
            Screen.Search,
            Screen.Settings,
            Screen.Genres,
            Screen.ProfileName(null, fromPicker = true),
        )
        assertThat(others.filter { dialsFrom(it, covered = false) }).isEmpty()
    }
}
