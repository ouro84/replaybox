package com.replaybox.app.ui

import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.app.ui.OkPress.Action
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** Holding OK opens what MENU opens (issue #114), and the dialog outlives the release. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi-dpad")
class OptionsKeysTest {

    private val robot = ComposeRobot()
    private var clicks = 0
    private var menus = 0
    private var marked = 0
    private var open by mutableStateOf(false)

    @After
    fun close() = robot.close()

    // ---- One press ----

    @Test
    fun `a short press clicks on release`() {
        val press = OkPress()
        assertThat(press.down(repeatCount = 0, heldMs = 0)).isEqualTo(Action.NONE)
        assertThat(press.up()).isEqualTo(Action.CLICK)
        assertThat(press.up()).isEqualTo(Action.NONE)
    }

    @Test
    fun `a held press opens the menu once, and its release clicks nothing`() {
        val press = OkPress()
        press.down(repeatCount = 0, heldMs = 0)
        assertThat(press.down(repeatCount = 1, heldMs = 400)).isEqualTo(Action.NONE)
        assertThat(press.down(repeatCount = 2, heldMs = 500)).isEqualTo(Action.OPTIONS)
        assertThat(press.down(repeatCount = 3, heldMs = 550)).isEqualTo(Action.NONE)
        assertThat(press.up()).isEqualTo(Action.NONE)
        // The next press starts over.
        press.down(repeatCount = 0, heldMs = 0)
        assertThat(press.up()).isEqualTo(Action.CLICK)
    }

    @Test
    fun `a key held since another element, or cancelled, does nothing`() {
        val press = OkPress()
        assertThat(press.down(repeatCount = 9, heldMs = 900)).isEqualTo(Action.NONE)
        assertThat(press.up()).isEqualTo(Action.NONE)
        press.down(repeatCount = 0, heldMs = 0)
        assertThat(press.up(canceled = true)).isEqualTo(Action.NONE)
    }

    @Test
    fun `a dialog leaves the press that opened it alone`() {
        val ok = FreshOk()
        assertThat(ok.takes(down = true, repeatCount = 4)).isFalse()
        assertThat(ok.takes(down = false, repeatCount = 0)).isFalse()
        assertThat(ok.takes(down = true, repeatCount = 0)).isTrue()
        assertThat(ok.takes(down = false, repeatCount = 0)).isTrue()
    }

    // ---- Buttons of the dialog, label widths measured on the box ----

    @Test
    fun `the buttons share a row only when no label is cut`() {
        val cancel = 62.dp
        // « Marquer comme non vue », in the confirmation.
        assertThat(fitsOneRow(listOf(cancel, 201.dp), panel = 440.dp)).isTrue()
        // « Marquer la Saison comme vue », cut before « vue » on the box.
        assertThat(fitsOneRow(listOf(cancel, 245.dp), panel = 440.dp)).isFalse()
        // To the dp: 24 + 20 + 62 + 20 + 12 + 20 + 238 + 20 + 24 = 440.
        assertThat(fitsOneRow(listOf(cancel, 238.dp), panel = 440.dp)).isTrue()
        assertThat(fitsOneRow(listOf(cancel, 239.dp), panel = 440.dp)).isFalse()
    }

    // ---- On screen ----

    private fun show() = robot.show {
        val requester = remember { FocusRequester() }
        LaunchedEffect(Unit) { requester.requestFocus() }
        Column {
            Box(
                Modifier.size(100.dp).focusRequester(requester).optionsClickable(
                    onClick = { clicks++ },
                    onOptions = {
                        menus++
                        open = true
                    },
                ),
            )
        }
        if (open) {
            ActionDialog(
                title = "Compagnon",
                hint = null,
                actions = listOf(DialogAction("Marquer comme vu") {
                    marked++
                    open = false
                }),
                onDismiss = { open = false },
            )
        }
    }

    @Test
    fun `OK plays, MENU opens the menu`() {
        show()
        robot.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(clicks).isEqualTo(1)
        assertThat(menus).isEqualTo(0)

        robot.press(KeyEvent.KEYCODE_MENU)
        assertThat(menus).isEqualTo(1)
        assertThat(clicks).isEqualTo(1)
    }

    @Test
    fun `holding OK opens the menu, which stays open once the key is released`() {
        show()
        robot.hold(KeyEvent.KEYCODE_DPAD_CENTER, ms = 700)
        assertThat(menus).isEqualTo(1)
        assertThat(open).isTrue()

        // The key is still down: the dialog's window now gets its repeats, then its release.
        val dialog = ShadowDialog.getLatestDialog()
        robot.keepHolding(dialog, KeyEvent.KEYCODE_DPAD_CENTER, ms = 300)
        assertThat(open).isTrue()
        assertThat(clicks).isEqualTo(0)

        // A new press is for « Annuler », which has the focus.
        robot.press(dialog, KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(open).isFalse()
        assertThat(marked).isEqualTo(0)
        assertThat(clicks).isEqualTo(0)
    }
}
