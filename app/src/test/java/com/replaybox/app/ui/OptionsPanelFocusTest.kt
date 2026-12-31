package com.replaybox.app.ui

import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The Options panel when « Ce programme » comes, changes and goes (issue #110): what OK presses. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi-dpad")
class OptionsPanelFocusTest {
    private var offer by mutableStateOf<LiveOffer?>(null)
    private val pressed = mutableListOf<String>()
    private val robot = ComposeRobot()

    @After
    fun close() = robot.close()

    private fun chip(name: String, selected: Boolean = false) = OptionChip(name, selected) { pressed += name }

    private fun show() = robot.show {
        val own = offer?.let { liveOfferRow(it, onPin = { pressed += "pin" }, onSeen = { pressed += "seen" }) }
        OptionsPanel(
            listOfNotNull(own) + listOf(
                OptionRow("Audio", listOf(chip("Français", selected = true), chip("VO"))),
                OptionRow("Qualité", listOf(chip("Auto", selected = true), chip("720p"))),
            ),
        )
    }

    private fun ok(): String {
        robot.press(KeyEvent.KEYCODE_DPAD_CENTER)
        return pressed.last()
    }

    private val both = LiveOffer("Série", "Épisode 1", pinned = false, seen = LiveSeen.UNWATCHED)

    @Test
    fun `« Ce programme » has the first focus, and keeps it when its label changes`() {
        offer = both
        show()
        assertThat(ok()).isEqualTo("pin")
        offer = both.copy(pinned = true)
        robot.settle()
        assertThat(ok()).isEqualTo("pin")

        robot.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertThat(ok()).isEqualTo("seen")
        offer = both.copy(seen = LiveSeen.WAITING)
        robot.settle()
        assertThat(ok()).isEqualTo("seen")
    }

    @Test
    fun `it never takes the focus from another row, coming or going`() {
        show()
        robot.press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertThat(ok()).isEqualTo("Auto")
        offer = both
        robot.settle()
        assertThat(ok()).isEqualTo("Auto")
        offer = null
        robot.settle()
        assertThat(ok()).isEqualTo("Auto")
    }

    @Test
    fun `gone with the focus, it leaves it to the first row, or to its other button`() {
        offer = both
        show()
        robot.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        offer = both.copy(seen = LiveSeen.NONE)
        robot.settle()
        assertThat(ok()).isEqualTo("pin")
        offer = null
        robot.settle()
        assertThat(ok()).isEqualTo("Français")
    }
}
