package com.replaybox.provider.arte

import android.content.Context
import com.replaybox.provider.api.RefreshPausedException
import com.replaybox.provider.francetv.FtvJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/** What the app lately asked Arte without anybody waiting for it, kept on the device: a new process continues the count. */
@Serializable
data class ArteLedger(
    /** When each background request of the last [ArteBudget.WINDOW_MS] was sent, retries included. */
    val requests: List<Long> = emptyList(),
    /** The last 403 or 429 of the catalogue API, whoever asked; the player API is another service. */
    val refusedAt: Long? = null,
    /** The last listing pass; null once one succeeded (the listing's own date then counts). */
    val listingFailedAt: Long? = null,
    /** By Programme id, the last background read of its page. */
    val programmes: Map<String, Attempt> = emptyMap(),
) {
    @Serializable
    data class Attempt(val at: Long, val ok: Boolean)
}

interface ArteLedgerStore {
    fun load(): ArteLedger
    fun save(ledger: ArteLedger)
}

class InMemoryArteLedgerStore(private var ledger: ArteLedger = ArteLedger()) : ArteLedgerStore {
    @Synchronized override fun load(): ArteLedger = ledger

    @Synchronized override fun save(ledger: ArteLedger) {
        this.ledger = ledger
    }
}

/**
 * The hard limit on background requests to Arte (listing, collections, pinned Programmes), on which
 * the owner accepted this API: [MAX_REQUESTS] per rolling [WINDOW_MS] whatever fails or restarts,
 * nothing for [REFUSED_MS] after a 403 or 429, one try per [FAILED_MS] after another failure.
 * What the viewer asks for (a page, a Flux, a search) is neither counted nor held back.
 */
class ArteBudget(
    private val store: ArteLedgerStore = InMemoryArteLedgerStore(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var ledger: ArteLedger? = null

    /** Counts one background request about to be sent, or refuses it. */
    fun spend() = change { ledger, now ->
        checkNotRefused(ledger, now)
        if (ledger.requests.size >= MAX_REQUESTS) throw paused()
        ledger.copy(requests = ledger.requests + now)
    }

    fun refused() = change { ledger, now -> ledger.copy(refusedAt = now) }

    /** Throws when the listing must not be tried yet. */
    fun checkListing() = change { ledger, now ->
        checkNotRefused(ledger, now)
        if (within(ledger.listingFailedAt, FAILED_MS, now)) throw paused()
        ledger
    }

    fun listingTried(ok: Boolean) = change { ledger, now -> ledger.copy(listingFailedAt = now.takeUnless { ok }) }

    /** Throws when the page of [id] must not be read in the background yet; keeps [LISTING_RESERVE] for the listing. */
    fun checkProgramme(id: String) = change { ledger, now ->
        checkNotRefused(ledger, now)
        val last = ledger.programmes[id]
        if (last != null && within(last.at, if (last.ok) WINDOW_MS else FAILED_MS, now)) throw paused()
        if (ledger.requests.size >= MAX_REQUESTS - LISTING_RESERVE) throw paused()
        ledger
    }

    /** [ok] when Arte answered, a « not online any more » included. */
    fun programmeTried(id: String, ok: Boolean) = change { ledger, now ->
        ledger.copy(programmes = ledger.programmes + (id to ArteLedger.Attempt(now, ok)))
    }

    private fun checkNotRefused(ledger: ArteLedger, now: Long) {
        if (within(ledger.refusedAt, REFUSED_MS, now)) throw paused()
    }

    private fun paused() = RefreshPausedException("Arte : prochaine actualisation plus tard.")

    @Synchronized
    private fun change(next: (ArteLedger, Long) -> ArteLedger) {
        val now = clock()
        val before = ledger ?: store.load()
        val current = before.copy(
            requests = before.requests.filter { within(it, WINDOW_MS, now) },
            programmes = before.programmes.filterValues { within(it.at, WINDOW_MS, now) },
        )
        val after = next(current, now)
        ledger = after
        if (after != before) store.save(after)
    }

    /** A date ahead of the clock counts for one span at most: a clock set back must not block Arte for good. */
    private fun within(at: Long?, spanMs: Long, now: Long): Boolean = at != null && now - at in -spanMs until spanMs

    companion object {
        const val WINDOW_MS = 12L * 60 * 60 * 1000
        const val MAX_REQUESTS = 150
        const val FAILED_MS = 60L * 60 * 1000
        const val REFUSED_MS = 12L * 60 * 60 * 1000

        /** A listing pass without failures: its pages, then its questions. */
        const val LISTING_RESERVE = 60
    }
}

/** Device store: SharedPreferences file `replaybox_arte_budget`. */
class SharedPrefsArteLedgerStore(context: Context) : ArteLedgerStore {
    private val prefs by lazy { context.applicationContext.getSharedPreferences("replaybox_arte_budget", Context.MODE_PRIVATE) }

    override fun load(): ArteLedger =
        prefs.getString(KEY, null)
            ?.let { runCatching { FtvJson.json.decodeFromString(ArteLedger.serializer(), it) }.getOrNull() }
            ?: ArteLedger()

    /** Written before the request leaves: a process killed in a loop would otherwise forget what it sent. */
    override fun save(ledger: ArteLedger) {
        prefs.edit().putString(KEY, FtvJson.json.encodeToString(ledger)).commit()
    }

    private companion object {
        const val KEY = "ledger"
    }
}
