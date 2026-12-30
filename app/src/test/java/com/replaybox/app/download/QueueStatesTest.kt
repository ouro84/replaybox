package com.replaybox.app.download

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class QueueStatesTest {
    private val states = QueueStates()

    @Test fun `a part of the queue is never shown as the whole`() {
        states.set("b", QueueState(2, 10))
        assertThat(states.flow.value).isNull()
        states.load(mapOf("a" to QueueState(0, 0)))
        assertThat(states.flow.value).containsExactly("a", QueueState(0, 0), "b", QueueState(2, 10))
    }

    @Test fun `what changed or left before the reading is newer`() {
        states.set("a", QueueState(3, 100)); states.set("b", null)
        states.load(mapOf("a" to QueueState(2, 90), "b" to QueueState(5, 0)))
        assertThat(states.flow.value).containsExactly("a", QueueState(3, 100))
        states.set("a", null)
        assertThat(states.flow.value).isEmpty()
    }
}
