package com.replaybox.app.ui

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.view.View
import android.view.Window
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Runs [action] each time the system keyboard closes over this window's root view. Up to Android 10
 * the system drops the « bars hidden » flags of the window when the keyboard opens and never puts
 * them back; the window keeps its focus meanwhile, so nothing else says when to hide them again.
 * Posted: the flags never change in the middle of an insets pass.
 */
internal fun View.onKeyboardClosed(action: () -> Unit) {
    var open = false
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        val shown = insets.isVisible(WindowInsetsCompat.Type.ime())
        if (open && !shown) view.post(action)
        open = shown
        ViewCompat.onApplyWindowInsets(view, insets)
    }
}

/**
 * Android's bars on mobile: over an [upright] window they show, clear, and the screens draw under
 * them; in landscape they are hidden and a swipe from the edge shows them for a while.
 */
@Suppress("DEPRECATION") // The bar colours: ignored from Android 15 on, where they are always clear.
internal fun Window.applySystemBars(upright: Boolean) {
    statusBarColor = if (upright) Color.TRANSPARENT else Color.BLACK
    navigationBarColor = if (upright) Color.TRANSPARENT else Color.BLACK
    WindowInsetsControllerCompat(this, decorView).apply {
        isAppearanceLightStatusBars = false
        isAppearanceLightNavigationBars = false
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (upright) show(WindowInsetsCompat.Type.systemBars()) else hide(WindowInsetsCompat.Type.systemBars())
    }
}

/** Which way the window turns (DESIGN.md « Portrait (mobile) »). */
internal object ScreenRotation {
    /**
     * The box never leaves landscape. A phone or tablet follows the system's rotation and its lock,
     * but in the players, which have no portrait layout yet: landscape there, as before.
     */
    fun of(mobile: Boolean, inPlayer: Boolean): Int =
        if (!mobile || inPlayer) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
}
