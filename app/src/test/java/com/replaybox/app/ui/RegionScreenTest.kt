package com.replaybox.app.ui

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.provider.francetv.FtvRegions
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** « Ma région » on the box: nine rows, taller than the screen. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi-dpad")
class RegionScreenTest {

    private val robot = ComposeRobot()

    @After
    fun close() = robot.close()

    @Test
    fun `the focused region keeps the safe margins, down to the last row and back up`() {
        robot.show { AntennaChoices("Ma région", "Sa Chaîne.", "Aucune", FtvRegions.FRANCE_3, null) {} }

        val down = List(ROWS) { robot.press(KeyEvent.KEYCODE_DPAD_DOWN); robot.focusedMargins() }
        val up = List(ROWS) { robot.press(KeyEvent.KEYCODE_DPAD_UP); robot.focusedMargins() }

        for ((above, below) in down + up) {
            assertThat(above).isAtLeast(MARGIN)
            assertThat(below).isAtLeast(MARGIN)
        }
    }

    private companion object {
        const val ROWS = 9

        /** 27 dp (DESIGN.md « The Overscan Rule »), less what the focus scale adds to a button. */
        const val MARGIN = 25f
    }
}
