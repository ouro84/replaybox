package com.replaybox.app.ui

import android.view.KeyEvent
import com.replaybox.core.data.LiveNumber
import com.replaybox.core.model.LiveChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

/**
 * What the banner says of the number being typed, or of the one just refused. [more]: a second digit
 * may follow. [channel] is the Chaîne it would open, null when there is none.
 */
data class LiveDialState(
    val number: Int,
    val more: Boolean = false,
    val channel: LiveChannel? = null,
    /** Why [number] opened nothing; null while typing. */
    val refusal: LiveNumber? = null,
) {
    val typing: Boolean get() = refusal == null
}

/**
 * A TNT number typed on the remote (SPEC « Touches numériques »). It opens at once, unless a second
 * digit could follow ([numbers]): then after [WAIT_MS], or on OK. Back clears it; any other key clears
 * it and goes on to the screen. A number that opens nothing says why for [MESSAGE_MS].
 *
 * Main thread only. [scope] is the screen's: a number still typed when it leaves opens nothing.
 */
class LiveDial(
    private val scope: CoroutineScope,
    private val numbers: Set<Int>,
    /** The Chaîne to show under a number, at once. */
    private val preview: (Int) -> LiveChannel?,
    private val lookup: suspend (Int) -> LiveNumber,
    /** True from the first digit; false once the number is cleared, refused or about to [open]. */
    private val onTyping: (Boolean) -> Unit = {},
    private val open: (LiveChannel) -> Unit,
) {
    private val published = MutableStateFlow<LiveDialState?>(null)
    val state: StateFlow<LiveDialState?> = published.asStateFlow()

    private var pending: Job? = null

    /** Keys whose press was taken: their repeats and their release are too, whatever happened since. */
    private val taken = HashSet<Int>()

    private val typing: Boolean get() = state.value?.typing == true

    /** True when the key stops here. [accepts]: digits count on what is shown. */
    fun onKey(keyCode: Int, down: Boolean, repeatCount: Int = 0, accepts: Boolean = true): Boolean {
        if (!down) return taken.remove(keyCode)
        if (repeatCount > 0 && keyCode in taken) return true
        // A release that went elsewhere.
        taken.remove(keyCode)
        return take(keyCode, repeatCount, accepts).also { if (it) taken += keyCode }
    }

    private fun take(keyCode: Int, repeatCount: Int, accepts: Boolean): Boolean {
        val digit = digit(keyCode)
        if (digit != null && accepts) {
            if (repeatCount == 0) type(digit)
            return true
        }
        val now = state.value
        if (now?.typing != true) {
            clear()
            return false
        }
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (now.more) show(now.copy(more = false))
            KeyEvent.KEYCODE_BACK -> clear()
            else -> {
                clear()
                return false
            }
        }
        return true
    }

    /** Back without a key (a gesture). True when a number was cleared. */
    fun back(): Boolean = typing.also { if (it) clear() }

    /** Nothing typed, no message. */
    fun clear() {
        pending?.cancel()
        val typed = typing
        published.value = null
        if (typed) onTyping(false)
    }

    private fun type(digit: Int) {
        val first = state.value?.takeIf { it.typing && it.more }?.number
        if (first == null && digit == 0) return
        val number = (first ?: 0) * 10 + digit
        show(LiveDialState(number, more = first == null && numbers.any { it / 10 == number }, preview(number)))
    }

    private fun show(typed: LiveDialState) {
        val began = !typing
        published.value = typed
        if (began) onTyping(true)
        pending?.cancel()
        pending = scope.launch {
            if (typed.more) delay(WAIT_MS)
            finish(typed.number)
        }
    }

    private suspend fun finish(number: Int) {
        val found = lookup(number)
        coroutineContext.ensureActive()
        if (found is LiveNumber.Open) {
            published.value = null
            onTyping(false)
            open(found.channel)
            return
        }
        published.value = LiveDialState(number, refusal = found)
        onTyping(false)
        delay(MESSAGE_MS)
        published.value = null
    }

    companion object {
        /** For the second digit: the remote's Bluetooth may have to wake up. */
        const val WAIT_MS = 2_000L

        /** As long as the banner. */
        const val MESSAGE_MS = 5_000L

        private fun digit(keyCode: Int): Int? = when (keyCode) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> keyCode - KeyEvent.KEYCODE_0
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> keyCode - KeyEvent.KEYCODE_NUMPAD_0
            else -> null
        }
    }
}
