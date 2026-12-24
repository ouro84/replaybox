package com.replaybox.app.ui

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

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
