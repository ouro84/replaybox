package com.replaybox.app.ui

import android.os.IBinder
import android.os.ResultReceiver
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowInputMethodManager

/** Recherche on a phone: its keyboard must not stay over the Programme page that a result opens. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h914dp-port", shadows = [WindowBoundKeyboard::class])
class SearchFieldKeyboardTest {

    private val robot = ComposeRobot()
    private var inSearch by mutableStateOf(true)
    private val keyboard = shadowOf(
        ApplicationProvider.getApplicationContext<android.app.Application>().getSystemService(InputMethodManager::class.java),
    )

    @After
    fun close() = robot.close()

    @Test
    fun `leaving Recherche closes its keyboard`() {
        robot.show { if (inSearch) SearchField("pyr", openKeyboard = true, onQuery = {}) }
        assertThat(keyboard.isSoftInputVisible).isTrue()

        inSearch = false
        robot.settle()

        assertThat(keyboard.isSoftInputVisible).isFalse()
    }
}

/** As on a device, and unlike Robolectric's own: a request without a window token closes nothing. */
@Implements(InputMethodManager::class)
class WindowBoundKeyboard : ShadowInputMethodManager() {
    @Implementation
    override fun hideSoftInputFromWindow(windowToken: IBinder?, flags: Int, resultReceiver: ResultReceiver?): Boolean =
        windowToken != null && super.hideSoftInputFromWindow(windowToken, flags, resultReceiver)
}
