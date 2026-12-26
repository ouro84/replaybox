package com.replaybox.app.ui

import androidx.lifecycle.Lifecycle

/**
 * When the players may play. On a phone or tablet as long as the app is visible: next to another app
 * (split screen), under a system dialog, in picture-in-picture. On the box only while nothing is
 * over it, as before: there [Lifecycle.Event.ON_PAUSE] is the first sign of Home and standby.
 */
internal class AppFront(mobile: Boolean) {
    private val needed = if (mobile) Lifecycle.State.STARTED else Lifecycle.State.RESUMED

    /** True when [event] lets the players play, false when it stops them, null when it changes nothing. */
    fun change(event: Lifecycle.Event): Boolean? = when (event) {
        Lifecycle.Event.upTo(needed) -> true
        Lifecycle.Event.downFrom(needed) -> false
        else -> null
    }

    fun at(state: Lifecycle.State): Boolean = state.isAtLeast(needed)
}
