package com.replaybox.core.handoff

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Test

class HandoffGateTest {

    @Test
    fun `opens when the import ends`() = runTest {
        val run = CompletableDeferred<HandoffOutcome>()
        val gate = HandoffGate(run, abandon = { error("not abandoned") }, timeoutMs = 15_000)

        val waiting = async { gate.await() }
        advanceTimeBy(1_000)
        assertThat(waiting.isCompleted).isFalse()
        run.complete(HandoffOutcome.IMPORTED)
        waiting.await()
    }

    @Test
    fun `past the timeout an import still reading is abandoned and the gate stays open`() = runTest {
        val run = CompletableDeferred<HandoffOutcome>()
        var abandoned = 0
        val gate = HandoffGate(run, abandon = { abandoned++; true }, timeoutMs = 15_000)

        gate.await()
        gate.await()

        assertThat(abandoned).isEqualTo(1)
        assertThat(run.isCompleted).isFalse()
    }

    @Test
    fun `past the timeout an import already writing is awaited`() = runTest {
        val run = CompletableDeferred<HandoffOutcome>()
        val gate = HandoffGate(run, abandon = { false }, timeoutMs = 15_000)

        val waiting = async { gate.await() }
        advanceTimeBy(20_000)
        assertThat(waiting.isCompleted).isFalse()
        run.complete(HandoffOutcome.IMPORTED)
        waiting.await()
    }
}
