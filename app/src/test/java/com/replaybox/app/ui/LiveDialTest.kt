package com.replaybox.app.ui

import android.view.KeyEvent
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.LiveNumber
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** A TNT number typed on the remote: 1, 2, 3, 15 and 16 exist here, 1 without its account. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveDialTest {

    private val channels = listOf(1 to "tf1", 2 to "france-2", 3 to "france-3", 10 to "tmc", 15 to "lci", 16 to "franceinfo")
        .associate { (number, id) -> number to LiveChannel(LiveChannelId(id), id, number, null, null) }
    private val opened = mutableListOf<String>()
    private val typing = mutableListOf<Boolean>()
    private var gate: CompletableDeferred<Unit>? = null

    private suspend fun lookup(number: Int): LiveNumber {
        gate?.await()
        val channel = channels[number] ?: return LiveNumber.Unknown
        return if (number == 1) LiveNumber.AccountNeeded(channel, "tf1") else LiveNumber.Open(channel)
    }

    private fun dial(body: suspend TestScope.(LiveDial) -> Unit) = runTest {
        val screen = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        try {
            body(LiveDial(screen, channels.keys, channels::get, ::lookup, { typing += it }) { opened += it.id.value })
        } finally {
            screen.cancel()
        }
    }

    /** Down and up. True when the screen under it never sees the key. */
    private fun LiveDial.press(keyCode: Int, accepts: Boolean = true): Boolean {
        val down = onKey(keyCode, down = true, accepts = accepts)
        val up = onKey(keyCode, down = false, accepts = accepts)
        assertThat(up).isEqualTo(down)
        return down
    }

    private fun LiveDial.type(vararg digits: Int) = digits.forEach { assertThat(press(KeyEvent.KEYCODE_0 + it)).isTrue() }

    @Test
    fun `1 then 5 opens LCI at once`() = dial { dial ->
        dial.type(1)
        advanceTimeBy(1_500)
        dial.type(5)
        runCurrent()
        assertThat(opened).containsExactly("lci")
        assertThat(dial.state.value).isNull()
    }

    @Test
    fun `a digit that starts no longer number opens at once`() = dial { dial ->
        dial.type(3)
        runCurrent()
        assertThat(opened).containsExactly("france-3")
    }

    @Test
    fun `a digit that may start a longer number shows its Chaîne and waits 2 s`() = runTest {
        val two = LiveDial(this, setOf(2, 21), channels::get, ::lookup) { opened += it.id.value }
        two.type(2)
        assertThat(two.state.value).isEqualTo(LiveDialState(2, more = true, channel = channels[2]))
        advanceTimeBy(1_999)
        assertThat(opened).isEmpty()
        advanceTimeBy(2)
        assertThat(opened).containsExactly("france-2")
    }

    @Test
    fun `the numeric pad types too`() = dial { dial ->
        dial.press(KeyEvent.KEYCODE_NUMPAD_1)
        dial.press(KeyEvent.KEYCODE_NUMPAD_5)
        runCurrent()
        assertThat(opened).containsExactly("lci")
    }

    @Test
    fun `a leading 0 is ignored, a second one counts`() = dial { dial ->
        dial.type(0)
        assertThat(dial.state.value).isNull()
        dial.type(3)
        runCurrent()
        dial.type(1, 0)
        runCurrent()
        assertThat(opened).containsExactly("france-3", "tmc").inOrder()
    }

    @Test
    fun `a held digit counts once`() = dial { dial ->
        dial.onKey(KeyEvent.KEYCODE_1, down = true)
        repeat(5) { assertThat(dial.onKey(KeyEvent.KEYCODE_1, down = true, repeatCount = it + 1)).isTrue() }
        assertThat(dial.state.value?.number).isEqualTo(1)
        assertThat(dial.state.value?.more).isTrue()
    }

    @Test
    fun `OK opens the number now, and the screen never sees it, held or released`() = dial { dial ->
        for (ok in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            opened.clear()
            gate = CompletableDeferred()
            dial.type(1)
            dial.type(6)
            runCurrent()
            // Its account is being read: the number is still on screen.
            assertThat(dial.onKey(ok, down = true)).isTrue()
            gate!!.complete(Unit)
            runCurrent()
            assertThat(opened).containsExactly("franceinfo")
            assertThat(dial.onKey(ok, down = true, repeatCount = 1)).isTrue()
            assertThat(dial.onKey(ok, down = false)).isTrue()
            // The next one is the screen's again.
            assertThat(dial.press(ok)).isFalse()
        }
    }

    @Test
    fun `OK does not wait for the 2 s`() = dial { dial ->
        dial.type(1)
        dial.press(KeyEvent.KEYCODE_DPAD_CENTER)
        runCurrent()
        assertThat(dial.state.value?.refusal).isInstanceOf(LiveNumber.AccountNeeded::class.java)
    }

    @Test
    fun `Back clears the number and stays`() = dial { dial ->
        dial.type(1)
        assertThat(dial.press(KeyEvent.KEYCODE_BACK)).isTrue()
        assertThat(dial.state.value).isNull()
        assertThat(dial.press(KeyEvent.KEYCODE_BACK)).isFalse()
        advanceTimeBy(5_000)
        assertThat(opened).isEmpty()
        assertThat(typing).containsExactly(true, false).inOrder()
    }

    @Test
    fun `a Back without a key clears it too`() = dial { dial ->
        assertThat(dial.back()).isFalse()
        dial.type(1)
        assertThat(dial.back()).isTrue()
        assertThat(dial.state.value).isNull()
    }

    @Test
    fun `any other key clears the number and does its usual action`() = dial { dial ->
        dial.type(1)
        assertThat(dial.press(KeyEvent.KEYCODE_DPAD_UP)).isFalse()
        assertThat(dial.state.value).isNull()
        advanceTimeBy(5_000)
        assertThat(opened).isEmpty()
    }

    @Test
    fun `an unknown number says so for 5 s`() = dial { dial ->
        dial.type(1, 3)
        runCurrent()
        assertThat(dial.state.value).isEqualTo(LiveDialState(13, refusal = LiveNumber.Unknown))
        advanceTimeBy(4_999)
        assertThat(dial.state.value).isNotNull()
        advanceTimeBy(2)
        assertThat(dial.state.value).isNull()
        assertThat(opened).isEmpty()
        assertThat(typing).containsExactly(true, false).inOrder()
    }

    @Test
    fun `a missing account is named, and a new number takes over`() = dial { dial ->
        dial.type(1)
        advanceTimeBy(2_001)
        assertThat(dial.state.value?.refusal).isEqualTo(LiveNumber.AccountNeeded(channels.getValue(1), "tf1"))
        assertThat(dial.state.value?.typing).isFalse()

        dial.type(1, 5)
        runCurrent()
        assertThat(opened).containsExactly("lci")
        advanceTimeBy(10_000)
        assertThat(dial.state.value).isNull()
    }

    @Test
    fun `under a message, OK and Back are the screen's`() = dial { dial ->
        for (key in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BACK)) {
            dial.type(1, 3)
            runCurrent()
            assertThat(dial.press(key)).isFalse()
            assertThat(dial.state.value).isNull()
        }
    }

    @Test
    fun `cleared while its account is read, a number opens nothing`() = dial { dial ->
        gate = CompletableDeferred()
        dial.type(3)
        runCurrent()
        dial.clear()
        gate!!.complete(Unit)
        advanceTimeBy(5_000)
        assertThat(opened).isEmpty()
    }

    @Test
    fun `where digits do not count, they go to the screen`() = dial { dial ->
        assertThat(dial.press(KeyEvent.KEYCODE_3, accepts = false)).isFalse()
        runCurrent()
        assertThat(opened).isEmpty()
        assertThat(typing).isEmpty()
    }

    @Test
    fun `typing is over before the Chaîne opens`() = runTest {
        val order = mutableListOf<String>()
        val dial = LiveDial(this, channels.keys, channels::get, ::lookup, { order += "typing $it" }) { order += it.id.value }
        dial.type(1, 5)
        runCurrent()
        assertThat(order).containsExactly("typing true", "typing false", "lci").inOrder()
    }
}
