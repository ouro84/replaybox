package com.replaybox.provider.api

import kotlinx.serialization.Serializable

/** What a Chaîne lately refused or failed to give, kept on the device: a new process waits as well. */
@Serializable
data class PauseLedger(
    /** The last refusal of a list or of a Programme page, whoever asked. */
    val refused: Stamp? = null,
    /** The last refresh that failed; null once one succeeded. */
    val listingFailed: Stamp? = null,
    /** By Programme id, the last failure of its page: one broken page holds up no other. */
    val programmesFailed: Map<String, Stamp> = emptyMap(),
) {
    /** As it reads at [now], without what no longer counts. */
    fun on(now: Long) = PauseLedger(
        refused = refused?.on(now)?.takeIf { it.within(RefreshPause.REFUSED_MS, now) },
        listingFailed = listingFailed?.on(now)?.takeIf { it.within(RefreshPause.FAILED_MS, now) },
        programmesFailed = programmesFailed.mapValues { it.value.on(now) }.filterValues { it.within(RefreshPause.FAILED_MS, now) },
    )
}

/**
 * Holds back what nobody waits for (the listing, the pages of the pins) after a failure: [FAILED_MS],
 * or [REFUSED_MS] after a refusal. A box without a network asked nothing, so it waits for nothing.
 * What the viewer asks for is never held back, and a sign-in clears everything.
 */
class RefreshPause(
    /** As the message names it. */
    private val channel: String,
    private val store: KeptState<PauseLedger> = InMemoryState(PauseLedger()),
    /** Whether the Chaîne does not want more requests (403, 429), rather than being down. */
    private val isRefusal: (Exception) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var ledger: PauseLedger? = null

    /** Throws when the listing must not be asked yet. */
    fun checkListing() = check { false }

    /** Throws when the page of [id] must not be read in the background yet. */
    fun checkProgramme(id: String) = check { id in it.programmesFailed }

    /** [error] null: the refresh succeeded. */
    fun listingTried(error: Exception?) = tried(error) { ledger, failed -> ledger.copy(listingFailed = failed) }

    /** [error] null: the Chaîne answered, a « not online any more » included. */
    fun programmeTried(id: String, error: Exception?) = tried(error) { ledger, failed ->
        ledger.copy(programmesFailed = if (failed == null) ledger.programmesFailed - id else ledger.programmesFailed + (id to failed))
    }

    fun clear() = change { _, _ -> PauseLedger() }

    private fun check(held: (PauseLedger) -> Boolean) = change { ledger, _ ->
        if (ledger.refused != null || ledger.listingFailed != null || held(ledger)) {
            throw RefreshPausedException("$channel : prochaine actualisation plus tard.")
        }
        ledger
    }

    private fun tried(error: Exception?, note: (PauseLedger, failed: Stamp?) -> PauseLedger) {
        if (error is UnreachableException) return
        change { ledger, now ->
            if (error != null && isRefusal(error)) ledger.copy(refused = Stamp(now))
            else note(ledger, error?.let { Stamp(now) })
        }
    }

    @Synchronized
    private fun change(next: (PauseLedger, Long) -> PauseLedger) {
        val now = clock()
        val before = ledger ?: store.load()
        // Kept even when [next] refuses: when a date was found ahead of the clock counts from now on.
        val current = before.on(now)
        keep(before, current)
        keep(current, next(current, now))
    }

    private fun keep(before: PauseLedger, after: PauseLedger) {
        ledger = after
        if (after != before) store.save(after)
    }

    companion object {
        const val FAILED_MS = 60L * 60 * 1000
        const val REFUSED_MS = 24L * 60 * 60 * 1000
    }
}
