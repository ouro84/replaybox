package com.replaybox.app.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment

/**
 * What the device may change while a video plays. A change missing from the manifest recreates
 * MainActivity: playback stops and the app is back on Home.
 */
@RunWith(AndroidJUnit4::class)
class ConfigChangesTest {

    @Test
    fun `a setting changed during playback never recreates the activity`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        @Suppress("DEPRECATION") // The flags variant needs Android 13.
        val handled = context.packageManager.getActivityInfo(ComponentName(context, MainActivity::class.java), 0).configChanges

        val changes = mapOf(
            "orientation" to ActivityInfo.CONFIG_ORIENTATION,
            "screenSize" to ActivityInfo.CONFIG_SCREEN_SIZE,
            "smallestScreenSize" to ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE,
            "screenLayout" to ActivityInfo.CONFIG_SCREEN_LAYOUT,
            "keyboardHidden" to ActivityInfo.CONFIG_KEYBOARD_HIDDEN,
            "uiMode (dark theme)" to ActivityInfo.CONFIG_UI_MODE,
            "fontScale (text size)" to ActivityInfo.CONFIG_FONT_SCALE,
            "density (display size)" to ActivityInfo.CONFIG_DENSITY,
            "locale" to ActivityInfo.CONFIG_LOCALE,
            "layoutDirection" to ActivityInfo.CONFIG_LAYOUT_DIRECTION,
            "keyboard (Bluetooth)" to ActivityInfo.CONFIG_KEYBOARD,
            "navigation (game pad)" to ActivityInfo.CONFIG_NAVIGATION,
        )
        val recreating = changes.filterValues { handled and it == 0 }.keys
        assertWithMessage("changes that recreate the activity").that(recreating).isEmpty()
    }

    @Test
    fun `a new text size applies to the texts already on screen`() {
        fun height(before: Float, then: Float?): Int {
            var height = 0
            val robot = ComposeRobot()
            try {
                robot.fontScale(before)
                robot.show {
                    WindowLayout(mobile = true, inPip = false) {
                        BasicText("Recommencer", Modifier.onSizeChanged { height = it.height }, RbType.body)
                    }
                }
                then?.let(robot::fontScale)
                return height
            } finally {
                robot.close()
                // The resources outlive the activity: the next one starts at the usual size.
                RuntimeEnvironment.setFontScale(1f)
            }
        }

        val small = height(1f, then = null)
        val large = height(1.5f, then = null)
        assertThat(large).isGreaterThan(small)
        assertThat(height(1f, then = 1.5f)).isEqualTo(large)
    }
}
