package com.replaybox.provider.arte

import android.content.Context
import com.replaybox.provider.api.RefreshPausedException
import com.replaybox.provider.francetv.FtvJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.time.Instant
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * A date of the box's clock. When the clock is found earlier than [at] it was wrong then or is now:
 * the date counts from [aheadSince], when that was noticed, and from [at] again if the clock comes
 * back. So a clock set back frees nothing, and one that ran ahead blocks nothing for good.
 */
@Serializable
data class Stamp(val at: Long, val aheadSince: Long? = null) {
    fun on(now: Long): Stamp = if (at <= now) Stamp(at) else Stamp(at, minOf(aheadSince ?: now, now))

    /** Whether less than [spanMs] went by. */
    fun within(spanMs: Long, now: Long): Boolean = now - (aheadSince ?: at) < spanMs
}

/** What the app lately asked Arte without anybody waiting for it, kept on the device: a new process continues the count. */
@Serializable
data class ArteLedger(
    /** When each background request of the last [ArteBudget.WINDOW_MS] was sent, retries included. */
    val requests: List<Stamp> = emptyList(),
    /** The last 403 or 429 of the catalogue API, whoever asked; the player API is another service. */
    val refused: Stamp? = null,
    /** The last listing pass; null once one succeeded (the listing's own date then counts). */
    val listingFailed: Stamp? = null,
    /** By Programme id, the last background read of its page. */
    val programmes: Map<String, Attempt> = emptyMap(),
) {
    @Serializable
    data class Attempt(val at: Stamp, val ok: Boolean)

    /** As it reads at [now], without what no longer counts. */
    fun on(now: Long) = ArteLedger(
        requests = requests.map { it.on(now) }.filter { it.within(ArteBudget.WINDOW_MS, now) },
        refused = refused?.on(now)?.takeIf { it.within(ArteBudget.REFUSED_MS, now) },
        listingFailed = listingFailed?.on(now)?.takeIf { it.within(ArteBudget.FAILED_MS, now) },
        programmes = programmes.mapValues { (_, last) -> last.copy(at = last.at.on(now)) }
            .filterValues { it.at.within(if (it.ok) ArteBudget.WINDOW_MS else ArteBudget.FAILED_MS, now) },
    )
}

/** In the context of a listing pass: its requests may use the share kept for it ([ArteBudget.LISTING_RESERVE]). */
object ListingPass : AbstractCoroutineContextElement(ListingPass.Key) {
    object Key : CoroutineContext.Key<ListingPass>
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
 * Nothing leaves while the clock is before [WRITTEN_AT_MS]: the box has not set it yet.
 */
class ArteBudget(
    private val store: ArteLedgerStore = InMemoryArteLedgerStore(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var ledger: ArteLedger? = null

    /**
     * Counts one background request about to be sent, or refuses it, [kept] requests being left
     * to others. Answers its date, for [giveBack].
     */
    fun spend(kept: Int = 0): Long {
        var sentAt = 0L
        check { ledger, now ->
            if (ledger.requests.size >= MAX_REQUESTS - kept) throw paused()
            sentAt = now
            ledger.copy(requests = ledger.requests + Stamp(now))
        }
        return sentAt
    }

    /** The request [spend] counted at [sentAt] never reached Arte. */
    fun giveBack(sentAt: Long) = change { ledger, _ ->
        val index = ledger.requests.indexOfLast { it.at == sentAt }
        if (index < 0) ledger else ledger.copy(requests = ledger.requests.filterIndexed { i, _ -> i != index })
    }

    fun refused() = change { ledger, now -> ledger.copy(refused = Stamp(now)) }

    /** Throws when the listing must not be tried yet. */
    fun checkListing() = check { ledger, _ -> if (ledger.listingFailed != null) throw paused() else ledger }

    fun listingTried(ok: Boolean) = change { ledger, now -> ledger.copy(listingFailed = if (ok) null else Stamp(now)) }

    /** Throws when the page of [id] must not be read in the background yet; keeps [LISTING_RESERVE] for the listing. */
    fun checkProgramme(id: String) = check { ledger, _ ->
        if (id in ledger.programmes || ledger.requests.size >= MAX_REQUESTS - LISTING_RESERVE) throw paused() else ledger
    }

    /** [ok] when Arte answered, a « not online any more » included. */
    fun programmeTried(id: String, ok: Boolean) = change { ledger, now ->
        ledger.copy(programmes = ledger.programmes + (id to ArteLedger.Attempt(Stamp(now), ok)))
    }

    /** [change], refused after a 403 or 429 and while the clock is not set. */
    private fun check(next: (ArteLedger, Long) -> ArteLedger) {
        if (clock() < WRITTEN_AT_MS) throw paused()
        change { ledger, now -> if (ledger.refused != null) throw paused() else next(ledger, now) }
    }

    private fun paused() = RefreshPausedException("Arte : prochaine actualisation plus tard.")

    @Synchronized
    private fun change(next: (ArteLedger, Long) -> ArteLedger) {
        val now = clock()
        if (now < WRITTEN_AT_MS) return
        val before = ledger ?: store.load()
        // Kept even when [next] refuses: when a date was found ahead of the clock counts from now on.
        val current = before.on(now)
        keep(before, current)
        keep(current, next(current, now))
    }

    private fun keep(before: ArteLedger, after: ArteLedger) {
        ledger = after
        if (after != before) store.save(after)
    }

    companion object {
        const val WINDOW_MS = 12L * 60 * 60 * 1000
        const val MAX_REQUESTS = 150
        const val FAILED_MS = 60L * 60 * 1000
        const val REFUSED_MS = 12L * 60 * 60 * 1000

        /** A listing pass without failures: its pages, then its questions. */
        const val LISTING_RESERVE = 60

        /** When this code was written: no box running it has an earlier date, unless its clock is not set. */
        val WRITTEN_AT_MS: Long = Instant.parse("2026-12-22T00:00:00Z").toEpochMilli()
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
