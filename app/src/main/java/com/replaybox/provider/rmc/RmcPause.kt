package com.replaybox.provider.rmc

import android.content.Context
import com.replaybox.provider.api.RefreshPausedException
import com.replaybox.provider.api.UnreachableException
import com.replaybox.provider.arte.Stamp
import com.replaybox.provider.francetv.FtvJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/** What RMC+ lately refused or failed to give, kept on the device: a new process waits as well. */
@Serializable
data class RmcLedger(
    /** The last 401, 403 or 429 of a list or of a Programme page, whoever asked. */
    val refused: Stamp? = null,
    /** The last refresh that failed; null once one succeeded. */
    val listingFailed: Stamp? = null,
    /** By Programme id, the last failure of its page: one broken page holds up no other. */
    val programmesFailed: Map<String, Stamp> = emptyMap(),
) {
    /** As it reads at [now], without what no longer counts. */
    fun on(now: Long) = RmcLedger(
        refused = refused?.on(now)?.takeIf { it.within(RmcPause.REFUSED_MS, now) },
        listingFailed = listingFailed?.on(now)?.takeIf { it.within(RmcPause.FAILED_MS, now) },
        programmesFailed = programmesFailed.mapValues { it.value.on(now) }.filterValues { it.within(RmcPause.FAILED_MS, now) },
    )
}

interface RmcLedgerStore {
    fun load(): RmcLedger
    fun save(ledger: RmcLedger)
}

class InMemoryRmcLedgerStore(@Volatile private var ledger: RmcLedger = RmcLedger()) : RmcLedgerStore {
    override fun load(): RmcLedger = ledger

    override fun save(ledger: RmcLedger) {
        this.ledger = ledger
    }
}

/**
 * Holds back what nobody waits for (the listing, the pages of the pins) after a failure: [FAILED_MS],
 * or [REFUSED_MS] after a refusal. A box without a network asked nothing, so it waits for nothing.
 * What the viewer asks for is never held back, and a sign-in clears everything.
 */
class RmcPause(
    private val store: RmcLedgerStore = InMemoryRmcLedgerStore(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var ledger: RmcLedger? = null

    /** Throws when the listing must not be asked yet. */
    fun checkListing() = check { false }

    /** Throws when the page of [id] must not be read in the background yet. */
    fun checkProgramme(id: String) = check { id in it.programmesFailed }

    /** [error] null: the refresh succeeded. */
    fun listingTried(error: Exception?) = tried(error) { ledger, failed -> ledger.copy(listingFailed = failed) }

    /** [error] null: RMC+ answered, a « not online any more » included. */
    fun programmeTried(id: String, error: Exception?) = tried(error) { ledger, failed ->
        ledger.copy(programmesFailed = if (failed == null) ledger.programmesFailed - id else ledger.programmesFailed + (id to failed))
    }

    fun clear() = change { _, _ -> RmcLedger() }

    private fun check(held: (RmcLedger) -> Boolean) = change { ledger, _ ->
        if (ledger.refused != null || ledger.listingFailed != null || held(ledger)) {
            throw RefreshPausedException("RMC+ : prochaine actualisation plus tard.")
        }
        ledger
    }

    private fun tried(error: Exception?, note: (RmcLedger, failed: Stamp?) -> RmcLedger) {
        if (error is UnreachableException) return
        change { ledger, now ->
            if ((error as? RmcHttpException)?.isRefusal == true) ledger.copy(refused = Stamp(now))
            else note(ledger, error?.let { Stamp(now) })
        }
    }

    @Synchronized
    private fun change(next: (RmcLedger, Long) -> RmcLedger) {
        val now = clock()
        val before = ledger ?: store.load()
        // Kept even when [next] refuses: when a date was found ahead of the clock counts from now on.
        val current = before.on(now)
        keep(before, current)
        keep(current, next(current, now))
    }

    private fun keep(before: RmcLedger, after: RmcLedger) {
        ledger = after
        if (after != before) store.save(after)
    }

    companion object {
        const val FAILED_MS = 60L * 60 * 1000
        const val REFUSED_MS = 24L * 60 * 60 * 1000
    }
}

/** Device store: SharedPreferences file `replaybox_rmc_pause`. */
class SharedPrefsRmcLedgerStore(context: Context) : RmcLedgerStore {
    private val prefs by lazy { context.applicationContext.getSharedPreferences("replaybox_rmc_pause", Context.MODE_PRIVATE) }

    override fun load(): RmcLedger =
        prefs.getString(KEY, null)
            ?.let { runCatching { FtvJson.json.decodeFromString(RmcLedger.serializer(), it) }.getOrNull() }
            ?: RmcLedger()

    override fun save(ledger: RmcLedger) {
        prefs.edit().putString(KEY, FtvJson.json.encodeToString(ledger)).apply()
    }

    private companion object {
        const val KEY = "ledger"
    }
}
