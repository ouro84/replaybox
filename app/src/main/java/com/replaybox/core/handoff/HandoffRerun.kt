package com.replaybox.core.handoff

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The import again in a running process, in the new package (SPEC « Transfert local »). The start
 * met com.replaybox older than 1.1.1 ([HandoffOutcome.OLD_OUTDATED]); once the user updates it in
 * place (Home's chip, or by hand), it exports. The new package's process can live for days on the
 * box, and com.replaybox 1.1.1 then shows only « Replaybox a déménagé » and its uninstall button:
 * waiting for the next cold start could lose everything. So the package broadcast and each return
 * to the foreground ask [runIfDue], which runs a fresh import at once.
 *
 * An import that writes in a process which already read the pristine data asks for a restart
 * ([State.RESTART]): the Profiles, the Providers' accounts and their caches read everything again.
 */
class HandoffRerun(
    private val flags: HandoffFlags,
    private val marks: SyncReconnectStore,
    /** Whether com.replaybox holds the export now (`resolveContentProvider`). */
    private val oldExports: () -> Boolean,
    /** A fresh [HandoffImport]'s run: an instance runs once. */
    private val runImport: suspend () -> HandoffOutcome,
) {
    enum class State {
        IDLE,

        /** A re-run import is reading or writing: Home says so instead of looking empty. */
        RUNNING,

        /**
         * It wrote everything in this process: the activity restarts the task as soon as it is
         * started (it watches for this state, whoever ran the import).
         */
        RESTART,
    }

    private val mutableState = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = mutableState.asStateFlow()

    @Volatile
    private var lastOutcome: HandoffOutcome? = null

    private val mutex = Mutex()

    /** Each import's outcome, the start's included. OLD_OUTDATED also writes its mark ([SyncReconnectStore.oldOutdatedSeen]). */
    fun record(outcome: HandoffOutcome) {
        lastOutcome = outcome
        if (outcome == HandoffOutcome.OLD_OUTDATED && !marks.oldOutdatedSeen()) marks.markOldOutdatedSeen()
    }

    /** Runs a fresh import when [due]; its outcome, null when nothing ran. One at a time. */
    suspend fun runIfDue(): HandoffOutcome? = mutex.withLock {
        if (!due(lastOutcome, flags.importedAt(), flags.pending(), oldExports)) return@withLock null
        mutableState.value = State.RUNNING
        val outcome = try {
            runImport()
        } catch (error: Throwable) {
            mutableState.value = State.IDLE
            throw error
        }
        // A failed or cut attempt stays due: the next foreground start or broadcast tries again.
        if (outcome != HandoffOutcome.FAILED && outcome != HandoffOutcome.ABANDONED) record(outcome)
        // Straight from RUNNING to RESTART: no IDLE in between (Home would flash its chip back).
        mutableState.value = if (outcome == HandoffOutcome.IMPORTED) State.RESTART else State.IDLE
        outcome
    }

    companion object {
        /**
         * Re-run when this process last met com.replaybox without its export, the import is still
         * owed and not done, and com.replaybox exports now. [oldExports] is asked last (PackageManager).
         */
        fun due(lastOutcome: HandoffOutcome?, importedAt: Long?, pending: Boolean, oldExports: () -> Boolean): Boolean =
            lastOutcome == HandoffOutcome.OLD_OUTDATED && importedAt == null && pending && oldExports()
    }
}
