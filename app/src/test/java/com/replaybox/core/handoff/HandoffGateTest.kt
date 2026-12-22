package com.replaybox.core.handoff

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import com.replaybox.provider.m6.M6Auth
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

    @Test
    fun `an import that dies with an Error still opens the gate`() = runTest {
        val run = async(kotlinx.coroutines.SupervisorJob()) { throw OutOfMemoryError("test") }
        val gate = HandoffGate(run, abandon = { false }, timeoutMs = 15_000)

        gate.await()
        gate.await()
    }

    @Test
    fun `com_replaybox's gate is open from the start`() = runTest {
        val gate = HandoffGate.opened()

        gate.await()
        assertThat(currentTime).isEqualTo(0)
    }

    @Test
    fun `the M6+ account read after the gate sees the credentials the import saved`() = runTest {
        // One store shared by the import and the account, as in ReplayboxApplication.
        val m6Store = FakeCredentials()
        val run = CompletableDeferred<HandoffOutcome>()
        val gate = HandoffGate(run, abandon = { false }, timeoutMs = 15_000)
        val m6 = M6Auth(m6Store, this, deviceId = { "device" }, log = {})

        val providers = async {
            gate.await()
            m6.hasCredentials()
        }
        advanceTimeBy(1_000)
        m6Store.saveNow("b@example.com", "pw-m6")
        run.complete(HandoffOutcome.IMPORTED)

        assertThat(providers.await()).isTrue()
    }

    @Test
    fun `an M6+ account read before the gate would keep its first answer, hence the gate`() = runTest {
        val m6Store = FakeCredentials()
        val m6 = M6Auth(m6Store, this, deviceId = { "device" }, log = {})

        assertThat(m6.hasCredentials()).isFalse()
        m6Store.saveNow("b@example.com", "pw-m6")

        assertThat(m6.hasCredentials()).isFalse()
    }
}
