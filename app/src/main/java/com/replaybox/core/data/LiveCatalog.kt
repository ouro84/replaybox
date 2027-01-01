package com.replaybox.core.data

import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import com.replaybox.provider.api.LiveSource
import com.replaybox.provider.api.UnknownLiveChannelException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Every Chaîne in Direct, all sources merged by place, the TNT number but for a region (SPEC
 * « Direct »). The Chaîne list comes from [store] at once, then from the network; the current
 * programme is read live only (accepted
 * exception to ADR 0002) and leaves [channels] when it ends, refresh or not.
 */
class LiveCatalog(
    private val sources: List<LiveSource>,
    private val store: LiveChannelStore,
    private val scope: CoroutineScope,
    /** Wall time, corrected when the device's is wrong (ServerClock). */
    private val clock: () -> Long,
    /** Milliseconds that never jump, for the pace of the refreshes. */
    private val elapsed: () -> Long,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** The Chaînes known to be down before any network, read on [io] with the stored list. */
    private val hiddenAtStart: () -> Set<LiveChannelId> = { emptySet() },
) {
    // Everything mutable below is guarded by `this`.

    /** Last answer of each source, by group id. */
    private val known = HashMap<String, List<LiveChannel>>()

    /** Who carried each Chaîne, for the life of the process: one that left the listing may still play. */
    private val carriers = HashMap<LiveChannelId, LiveSource>()

    /** The place of each Chaîne, for the life of the process: to zap from one that is no longer listed. */
    private val places = HashMap<LiveChannelId, Int>()

    /** Groups whose source failed in the last refresh. */
    private var failed: Set<String> = emptySet()

    /** [elapsed] at the end of the last refresh. */
    private var refreshedAt: Long? = null
    private var running: Deferred<Unit>? = null
    private var programmeEnd: Job? = null

    private val saving = Mutex()
    private var stored: Map<String, List<LiveChannel>> = emptyMap()

    private val published = MutableStateFlow<List<LiveChannel>>(emptyList())
    val channels: StateFlow<List<LiveChannel>> = published.asStateFlow()

    /** Null until [hidden] is given or [hiddenAtStart] read. */
    private var outages: Set<LiveChannelId>? = null

    /**
     * Chaînes kept out of [channels], thus of zapping (a known outage). [stream] still serves them,
     * and one that plays leaves this set.
     */
    var hidden: Set<LiveChannelId>
        @Synchronized get() = outages.orEmpty()
        @Synchronized set(value) {
            outages = value
            publish()
        }

    /** Sets [hidden]; a Flux resolved while [compute] runs still brings its Chaîne back afterwards. */
    @Synchronized
    fun hide(compute: () -> Set<LiveChannelId>) {
        hidden = compute()
    }

    private val restored: Job = scope.launch(io) {
        stored = store.read()
        // Its account may be gone since: a sign-out just before the process ended is not all written.
        val offered = sources.associateWith { source -> stored[source.groupId]?.filter { offers(source, it.id) } }
        val down = hiddenAtStart()
        synchronized(this@LiveCatalog) {
            if (outages == null) outages = down
            // Of all of them: the player may open on one whose account is gone, and zap from it.
            sources.forEach { source -> stored[source.groupId]?.forEach { places[it.id] = it.place } }
            offered.forEach { (source, channels) -> channels?.let { keep(source, it) } }
            publish()
        }
    }

    /** An account that cannot be read (the encrypted store) offers nothing. */
    private suspend fun offers(source: LiveSource, id: LiveChannelId): Boolean = try {
        source.offers(id)
    } catch (_: Exception) {
        coroutineContext.ensureActive()
        false
    }

    /** The TNT numbers that lead somewhere now, listed or not, account or not: a region's or a territory's comes with its choice. */
    val tntNumbers: Set<Int> get() = sources.flatMap { it.directory }.map { it.number }.toSet()

    /** Name and number of a Chaîne that [channels] may not have; null when no source carries it. */
    fun named(id: LiveChannelId): LiveChannel? = sources.firstNotNullOfOrNull { source -> source.directory.firstOrNull { it.id == id } }

    /** The Chaîne of a TNT number: as listed, with what is on air, else its name alone. */
    fun numbered(number: Int): LiveChannel? =
        channels.value.firstOrNull { it.number == number }
            ?: sources.firstNotNullOfOrNull { source -> source.directory.firstOrNull { it.number == number } }

    /**
     * What typing [number] does: a Chaîne out of [channels] is still worth a try (a known outage, no
     * listing yet), unless its account is missing. No network.
     */
    suspend fun byNumber(number: Int): LiveNumber {
        val channel = numbered(number) ?: return LiveNumber.Unknown
        val source = sources.firstOrNull { source -> source.directory.any { it.id == channel.id } }
        // Listed Chaînes too: a sign-out takes a moment to reach the list.
        // On [io]: an account may have to be decrypted.
        if (source != null && !withContext(io) { offers(source, channel.id) }) return LiveNumber.AccountNeeded(channel, source.groupId)
        return LiveNumber.Open(channel)
    }

    /** The time to compare with a programme's: the device clock, corrected when it is wrong. */
    fun now(): Long = clock()

    /**
     * Asks every source, at most once a minute; each one shows as soon as it answers. A source that
     * fails keeps its last Chaînes, without their programme. Calls made meanwhile share one refresh,
     * which goes on when a caller leaves.
     *
     * [force] asks again whatever the pace, after any refresh under way: an account came or went.
     */
    suspend fun refresh(force: Boolean = false) {
        restored.join()
        // After a sleep of the device, before any network: nothing that ended meanwhile.
        publish()
        shared(force)?.await()
    }

    /** The refresh to wait for; null when the last one is under a minute old. */
    @Synchronized
    private fun shared(force: Boolean): Deferred<Unit>? {
        val current = running?.takeIf { it.isActive }
        if (!force) {
            if (current != null) return current
            val last = refreshedAt
            if (last != null && elapsed() - last < MIN_REFRESH_MS) return null
        }
        return scope.async {
            current?.join()
            askAll()
        }.also { running = it }
    }

    /**
     * Keeps [channels] fresh for as long as the caller runs it (a visible screen): now, at the
     * earliest programme end, and every minute while a programme is missing or a source fails. A Chaîne
     * without a guide never has a programme: it asks for nothing.
     */
    suspend fun keepFresh(): Nothing {
        refresh()
        while (true) {
            val wait = untilDue()
            if (wait > 0) delay(minOf(wait, MAX_DELAY_MS)) else refresh()
        }
    }

    @Synchronized
    private fun untilDue(): Long {
        val last = refreshedAt ?: return 0
        val allowed = last + MIN_REFRESH_MS - elapsed()
        if (failed.isNotEmpty()) return allowed
        val at = clock()
        val end = channels.value.filter { it.hasGuide }.minOfOrNull { it.now?.endAt ?: at } ?: at
        return maxOf(allowed, end - at)
    }

    /**
     * A new Flux of [id] on each call, never kept: the URL is signed and short-lived. A Chaîne that
     * left the listing since the app started is still asked to the source that had it; one never
     * listed, or forgotten, to each source in turn, and its own says what is wrong (no account).
     * Throws [UnknownLiveChannelException] when no source knows it.
     */
    suspend fun stream(id: LiveChannelId): Stream {
        restored.join()
        val source = synchronized(this) {
            sources.firstOrNull { source -> known[source.groupId].orEmpty().any { it.id == id } } ?: carriers[id]
        }
        for (asked in if (source != null) listOf(source) else sources) {
            val stream = try {
                asked.liveStream(id)
            } catch (_: UnknownLiveChannelException) {
                // Not one of this source's.
                continue
            }
            synchronized(this) { if (id in hidden) hidden = hidden - id }
            return stream
        }
        throw UnknownLiveChannelException(id)
    }

    /**
     * The Chaîne [step] places after [id] in the order of [channels], looping both ways. From a hidden
     * Chaîne, or one that left the listing: its neighbours by place; never seen, the first one going up and
     * the last one going down. Throws [NoSuchElementException] when no Chaîne is known.
     */
    fun next(id: LiveChannelId, step: Int): LiveChannel {
        val all = channels.value
        if (all.isEmpty()) throw NoSuchElementException("No live Chaîne")
        val index = all.indexOfFirst { it.id == id }
        if (index >= 0) return all[Math.floorMod(index + step, all.size)]
        // Its place in the list, between two Chaînes: one step up is the Chaîne that now holds it.
        val gone = named(id)
        val place = synchronized(this) { places[id] } ?: gone?.place ?: 0
        val before = all.count { it.place < place || (it.place == place && it.number < (gone?.number ?: Int.MAX_VALUE)) }
        return all[Math.floorMod(if (step > 0) before + step - 1 else before + step, all.size)]
    }

    /**
     * Drops Chaînes a source no longer offers, on the device too and without network. For a
     * sign-out or another region: clear the account or change the choice first, then forget its
     * Chaînes, then `refresh(force = true)`.
     */
    suspend fun forget(ids: Set<LiveChannelId>) {
        restored.join()
        drop(ids)
        // A refresh begun before may bring them back.
        synchronized(this) { running?.takeIf { it.isActive } }?.let {
            save()
            it.join()
            drop(ids)
        }
        save()
    }

    @Synchronized
    private fun drop(ids: Set<LiveChannelId>) {
        known.keys.toList().forEach { group -> known[group] = known.getValue(group).filter { it.id !in ids } }
        carriers.keys.removeAll(ids)
        publish()
    }

    private suspend fun askAll() {
        val failures = coroutineScope { sources.map { source -> async { if (ask(source)) null else source.groupId } }.awaitAll() }
        synchronized(this) {
            failed = failures.filterNotNull().toSet()
            refreshedAt = elapsed()
        }
        save()
    }

    /** Whether [source] answered. */
    private suspend fun ask(source: LiveSource): Boolean {
        val answer = try {
            source.liveChannels()
        } catch (_: Exception) {
            // A cancellation of ours goes on; a source's own timeout is a failure like another.
            coroutineContext.ensureActive()
            null
        }
        synchronized(this) {
            keep(source, answer ?: known[source.groupId].orEmpty().withoutProgramme())
            publish()
        }
        return answer != null
    }

    @Synchronized
    private fun keep(source: LiveSource, channels: List<LiveChannel>) {
        known[source.groupId] = channels
        channels.forEach {
            carriers[it.id] = source
            places[it.id] = it.place
        }
    }

    @Synchronized
    private fun publish() {
        val at = clock()
        val merged = sources.flatMap { known[it.groupId].orEmpty() }
            .distinctBy { it.id }
            .filter { it.id !in hidden }
            .sortedWith(compareBy({ it.place }, { it.number }))
            .map { channel -> if (channel.now != null && channel.now.endAt <= at) channel.copy(now = null) else channel }
        published.value = merged
        programmeEnd?.cancel()
        programmeEnd = merged.mapNotNull { it.now?.endAt }.minOrNull()?.let { end ->
            scope.launch {
                delay(minOf(end - at, MAX_DELAY_MS))
                publish()
            }
        }
    }

    private suspend fun save() = saving.withLock {
        val current = synchronized(this) { known.mapValues { it.value.withoutProgramme() } }
        if (current != stored) {
            withContext(io) { store.write(current) }
            stored = current
        }
    }

    private fun List<LiveChannel>.withoutProgramme() = map { it.copy(now = null) }

    companion object {
        const val MIN_REFRESH_MS = 60_000L

        /** No longer sleep: the clock may jump, and timers stop while the device sleeps. */
        const val MAX_DELAY_MS = 5 * 60_000L
    }
}
