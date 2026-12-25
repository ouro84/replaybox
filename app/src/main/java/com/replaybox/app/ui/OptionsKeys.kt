package com.replaybox.app.ui

import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

/** The remote's « OK », under its three names. */
internal fun isOkKey(keyCode: Int): Boolean =
    keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER

/**
 * One press of OK on an element that has a menu (DESIGN.md « Options dialogs »): released early it
 * plays, held [HOLD_MS] it opens the menu, at once and only once; the release then does nothing.
 */
internal class OkPress {
    enum class Action { NONE, CLICK, OPTIONS }

    private var pressed = false
    private var opened = false

    /** [repeatCount] and [heldMs] as the system counts them: a held key repeats. */
    fun down(repeatCount: Int, heldMs: Long): Action {
        if (repeatCount == 0) {
            pressed = true
            opened = false
            return Action.NONE
        }
        // Held since another element, or already answered.
        if (!pressed || opened || heldMs < HOLD_MS) return Action.NONE
        opened = true
        return Action.OPTIONS
    }

    fun up(canceled: Boolean = false): Action {
        val click = pressed && !opened && !canceled
        pressed = false
        opened = false
        return if (click) Action.CLICK else Action.NONE
    }

    companion object {
        /** Android's own long press. */
        const val HOLD_MS = 500L
    }
}

/**
 * The OK that opened a dialog is still held when the dialog takes the keys, with « Annuler » focused:
 * its repeats and its release would press it. The dialog takes OK from the first new press on.
 */
internal class FreshOk {
    private var fresh = false

    /** False for what is left of the press that opened the dialog. */
    fun takes(down: Boolean, repeatCount: Int): Boolean {
        if (down && repeatCount == 0) fresh = true
        return fresh
    }
}

/**
 * [tvClickable] for an element with a menu: MENU, OK held, and a long press on mobile all open
 * [onOptions]. OK is handled here whole, never by `clickable`, which would click on the release.
 */
internal fun Modifier.optionsClickable(onClick: () -> Unit, onOptions: () -> Unit): Modifier = composed {
    val press = remember { OkPress() }
    val click by rememberUpdatedState(onClick)
    val options by rememberUpdatedState(onOptions)
    // Not the keys of a button inside (the ⋮ of an Épisode row): they pass here first.
    var focused by remember { mutableStateOf(false) }
    onFocusChanged { focused = it.isFocused }
        .onPreviewKeyEvent { event ->
            val key = event.nativeKeyEvent
            val down = event.type == KeyEventType.KeyDown
            when {
                !focused -> false
                key.keyCode == KeyEvent.KEYCODE_MENU -> {
                    if (down && key.repeatCount == 0) options()
                    true
                }
                isOkKey(key.keyCode) -> {
                    when (if (down) press.down(key.repeatCount, key.eventTime - key.downTime) else press.up(key.isCanceled)) {
                        OkPress.Action.CLICK -> click()
                        OkPress.Action.OPTIONS -> options()
                        OkPress.Action.NONE -> Unit
                    }
                    true
                }
                else -> false
            }
        }
        .tvClickable(onClick = { click() }, onLongClick = if (LocalMobile.current) ({ options() }) else null)
}
