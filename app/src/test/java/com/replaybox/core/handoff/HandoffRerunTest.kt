package com.replaybox.core.handoff

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Test

class HandoffRerunTest {

    private class FakeFlags(var imported: Long? = null, var isPending: Boolean = true) : HandoffFlags {
        override fun importedAt(): Long? = imported
        override fun started(): Boolean = false
        override fun markStarted() = Unit
        override fun pending(): Boolean = isPending
        override fun markPending() {
            isPending = true
        }
        override fun markImported(at: Long) {
            imported = at
        }
    }

    private class FakeMarks : SyncReconnectStore {
        var oldOutdated = false
        override fun syncReconnected() = false
        override fun markSyncReconnected() = Unit
        override fun oldOutdatedSeen() = oldOutdated
        override fun markOldOutdatedSeen() {
            oldOutdated = true
        }
        override fun reconnectFirstShownAt(): Long? = null
        override fun reconnectShownCount() = 0
        override fun markReconnectShown(at: Long) = Unit
        override fun restampReconnectFirstShown(at: Long) = Unit
    }

    @Test
    fun `due only after OLD_OUTDATED, while owed and not done, once com_replaybox exports`() {
        assertThat(HandoffRerun.due(HandoffOutcome.OLD_OUTDATED, null, true) { true }).isTrue()
        assertThat(HandoffRerun.due(HandoffOutcome.OLD_OUTDATED, null, true) { false }).isFalse()
        assertThat(HandoffRerun.due(HandoffOutcome.OLD_OUTDATED, 5L, true) { true }).isFalse()
        assertThat(HandoffRerun.due(HandoffOutcome.OLD_OUTDATED, null, false) { true }).isFalse()
        for (other in HandoffOutcome.values().filter { it != HandoffOutcome.OLD_OUTDATED }) {
            assertThat(HandoffRerun.due(other, null, true) { true }).isFalse()
        }
        assertThat(HandoffRerun.due(null, null, true) { true }).isFalse()
    }

    @Test
    fun `the package manager is asked last`() {
        var asked = false
        HandoffRerun.due(HandoffOutcome.IMPORTED, null, true) { asked = true; true }
        assertThat(asked).isFalse()
    }

    @Test
    fun `OLD_OUTDATED writes the mark that silences « Reconnecte la Synchro »`() {
        val marks = FakeMarks()
        val rerun = HandoffRerun(FakeFlags(), marks, oldExports = { false }, runImport = { error("not due") })
        rerun.record(HandoffOutcome.FAILED)
        assertThat(marks.oldOutdated).isFalse()
        rerun.record(HandoffOutcome.OLD_OUTDATED)
        assertThat(marks.oldOutdated).isTrue()
    }

    @Test
    fun `com_replaybox updated - runs a fresh import at once and asks for a restart`() = runBlocking {
        val flags = FakeFlags()
        var exports = false
        var runs = 0
        val rerun = HandoffRerun(flags, FakeMarks(), oldExports = { exports }) {
            runs++
            flags.imported = 9L
            HandoffOutcome.IMPORTED
        }
        rerun.record(HandoffOutcome.OLD_OUTDATED)
        assertThat(rerun.runIfDue()).isNull()
        assertThat(runs).isEqualTo(0)

        exports = true
        assertThat(rerun.runIfDue()).isEqualTo(HandoffOutcome.IMPORTED)
        assertThat(rerun.state.value).isEqualTo(HandoffRerun.State.RESTART)
        // The broadcast and the foreground start both ask: one import only.
        assertThat(rerun.runIfDue()).isNull()
        assertThat(runs).isEqualTo(1)
    }

    @Test
    fun `while it runs, the state says so`() = runBlocking {
        val gate = CompletableDeferred<HandoffOutcome>()
        val rerun = HandoffRerun(FakeFlags(), FakeMarks(), oldExports = { true }) { gate.await() }
        rerun.record(HandoffOutcome.OLD_OUTDATED)
        val running = async { rerun.runIfDue() }
        yield()
        assertThat(rerun.state.value).isEqualTo(HandoffRerun.State.RUNNING)
        gate.complete(HandoffOutcome.IMPORTED)
        running.await()
        assertThat(rerun.state.value).isEqualTo(HandoffRerun.State.RESTART)
    }

    @Test
    fun `a failed attempt stays due, the next ask tries again`() = runBlocking {
        val flags = FakeFlags()
        val outcomes = ArrayDeque(listOf(HandoffOutcome.FAILED, HandoffOutcome.IMPORTED))
        val rerun = HandoffRerun(flags, FakeMarks(), oldExports = { true }) { outcomes.removeFirst() }
        rerun.record(HandoffOutcome.OLD_OUTDATED)
        assertThat(rerun.runIfDue()).isEqualTo(HandoffOutcome.FAILED)
        assertThat(rerun.state.value).isEqualTo(HandoffRerun.State.IDLE)
        assertThat(rerun.runIfDue()).isEqualTo(HandoffOutcome.IMPORTED)
    }

    @Test
    fun `a start that asks while the broadcast's import runs still sees RESTART`() = runBlocking {
        val flags = FakeFlags()
        val gate = CompletableDeferred<HandoffOutcome>()
        val rerun = HandoffRerun(flags, FakeMarks(), oldExports = { flags.imported == null }) {
            gate.await().also { flags.imported = 9L }
        }
        rerun.record(HandoffOutcome.OLD_OUTDATED)
        // The broadcast's run.
        val broadcast = async { rerun.runIfDue() }
        yield()
        // The activity watches the state (MainActivity), and its start asks too.
        val restart = async { rerun.state.first { it == HandoffRerun.State.RESTART } }
        val start = async { rerun.runIfDue() }
        yield()
        gate.complete(HandoffOutcome.IMPORTED)
        assertThat(broadcast.await()).isEqualTo(HandoffOutcome.IMPORTED)
        // The start's own ask ran nothing: it is the watch that restarts.
        assertThat(start.await()).isNull()
        assertThat(restart.await()).isEqualTo(HandoffRerun.State.RESTART)
    }

    @Test
    fun `RUNNING goes straight to RESTART, no IDLE in between`() = runBlocking {
        val gate = CompletableDeferred<HandoffOutcome>()
        val rerun = HandoffRerun(FakeFlags(), FakeMarks(), oldExports = { true }) { gate.await() }
        rerun.record(HandoffOutcome.OLD_OUTDATED)
        val seen = mutableListOf<HandoffRerun.State>()
        val watch = launch(Dispatchers.Unconfined) { rerun.state.collect { seen += it } }
        val running = async { rerun.runIfDue() }
        yield()
        gate.complete(HandoffOutcome.IMPORTED)
        running.await()
        watch.cancel()
        assertThat(seen).containsExactly(HandoffRerun.State.IDLE, HandoffRerun.State.RUNNING, HandoffRerun.State.RESTART).inOrder()
    }

    @Test
    fun `an import that throws leaves the state IDLE`() = runBlocking {
        val rerun = HandoffRerun(FakeFlags(), FakeMarks(), oldExports = { true }) { error("boom") }
        rerun.record(HandoffOutcome.OLD_OUTDATED)
        assertThat(runCatching { rerun.runIfDue() }.isFailure).isTrue()
        assertThat(rerun.state.value).isEqualTo(HandoffRerun.State.IDLE)
    }
}
