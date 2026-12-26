package com.replaybox.app.ui

import androidx.lifecycle.Lifecycle.Event
import androidx.lifecycle.Lifecycle.State
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AppFrontTest {

    private val box = AppFront(mobile = false)
    private val mobile = AppFront(mobile = true)

    /** What each event of a whole life of the activity tells the players. */
    private fun AppFront.changes() = Event.values().filter { it != Event.ON_ANY }.associateWith(::change).filterValues { it != null }

    @Test
    fun `the box plays only with nothing over it`() {
        assertThat(box.changes()).containsExactly(Event.ON_RESUME, true, Event.ON_PAUSE, false)
        assertThat(box.at(State.RESUMED)).isTrue()
        assertThat(box.at(State.STARTED)).isFalse()
    }

    @Test
    fun `a phone plays as long as the app is visible`() {
        assertThat(mobile.changes()).containsExactly(Event.ON_START, true, Event.ON_STOP, false)
        // Paused but visible: split screen, a system dialog, picture-in-picture.
        assertThat(mobile.at(State.STARTED)).isTrue()
        assertThat(mobile.at(State.CREATED)).isFalse()
    }
}
