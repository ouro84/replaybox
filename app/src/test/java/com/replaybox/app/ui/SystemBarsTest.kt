package com.replaybox.app.ui

import android.app.Activity
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsCompat.Type
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class SystemBarsTest {

    private val activity = Robolectric.buildActivity(Activity::class.java).setup()
    private val child = View(activity.get())
    private val root = FrameLayout(activity.get()).apply {
        addView(child)
        activity.get().setContentView(this)
    }
    private var closed = 0

    private fun dispatch(keyboard: Boolean) {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(Type.ime(), Insets.of(0, 0, 0, if (keyboard) 600 else 0))
            .setVisible(Type.ime(), keyboard)
            .build()
        ViewCompat.dispatchApplyWindowInsets(root, insets)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `it tells each time the keyboard closes, once`() {
        root.onKeyboardClosed { closed++ }
        dispatch(keyboard = true)
        assertThat(closed).isEqualTo(0)
        dispatch(keyboard = false)
        dispatch(keyboard = false)
        assertThat(closed).isEqualTo(1)
        dispatch(keyboard = true)
        dispatch(keyboard = false)
        assertThat(closed).isEqualTo(2)
    }

    @Test
    fun `without a keyboard it says nothing`() {
        root.onKeyboardClosed { closed++ }
        dispatch(keyboard = false)
        dispatch(keyboard = false)
        assertThat(closed).isEqualTo(0)
    }

    @Test
    fun `the views below still get the insets`() {
        var seen: Boolean? = null
        ViewCompat.setOnApplyWindowInsetsListener(child) { _, insets ->
            seen = insets.isVisible(Type.ime())
            insets
        }
        root.onKeyboardClosed { closed++ }
        dispatch(keyboard = true)
        assertThat(seen).isTrue()
        dispatch(keyboard = false)
        assertThat(seen).isFalse()
    }
}
