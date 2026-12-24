package com.replaybox.app.ui

import android.graphics.Color
import android.os.Build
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
    // Else Android lays its own tint behind its three buttons, over our slate or ground.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) isNavigationBarContrastEnforced = false
    WindowInsetsControllerCompat(this, decorView).apply {
        isAppearanceLightStatusBars = false
        isAppearanceLightNavigationBars = false
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (upright) show(WindowInsetsCompat.Type.systemBars()) else hide(WindowInsetsCompat.Type.systemBars())
    }
}
