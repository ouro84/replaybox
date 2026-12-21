package com.replaybox.core.data

import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import com.replaybox.provider.api.LiveSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Every Chaîne in Direct, all sources merged by TNT number (SPEC « Direct »). The Chaîne list comes
 * from [store] at once, then from the network; the current programme is read live only (accepted
 * exception to ADR 0002) and leaves [channels] when it ends, refresh or not.
 */
class LiveCatalog(
    private val sources: List<LiveSource>,
    private val store: LiveChannelStore,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Last answer of each source by group id; guarded by `this`. */
    private val known = HashMap<String, List<LiveChannel>>()
    private var programmeEnd: Job? = null

    private val published = MutableStateFlow<List<LiveChannel>>(emptyList())
    val channels: StateFlow<List<LiveChannel>> = published.asStateFlow()

    /** Holds a refresh; the ones that waited for it find [refreshedAt] fresh and stop there. */
    private val refreshing = Mutex()
    private var refreshedAt: Long? = null
    private var stored: Map<String, List<LiveChannel>> = emptyMap()

    private val restored: Job = scope.launch(io) {
        stored = store.read()
        synchronized(this@LiveCatalog) { known.putAll(stored) }
        publish()
    }

    /**
     * Asks every source, at most once a minute; each one shows as soon as it answers. A source that
     * fails keeps its last Chaînes, without their programme. A cancelled refresh does not count.
     */
    suspend fun refresh() {
        restored.join()
        // After a sleep of the device, before any network: nothing that ended meanwhile.
        publish()
        refreshing.withLock {
            // A clock set back must not block the refresh.
            val age = refreshedAt?.let { clock() - it }
            if (age != null && age in 0 until MIN_REFRESH_MS) return
            // awaitAll, not launch: a CancellationException thrown by a source must come out.
            coroutineScope { sources.map { async { refresh(it) } }.awaitAll() }
            refreshedAt = clock()
            save()
        }
    }

    /**
     * Keeps [channels] fresh for as long as the caller runs it (a visible screen): now, at the
     * earliest programme end, and every minute while a programme is missing.
     */
    suspend fun keepFresh(): Nothing {
        while (true) {
            refresh()
            val at = clock()
            val next = channels.value.minOfOrNull { it.now?.endAt ?: at } ?: at
            delay((next - at).coerceAtLeast(MIN_REFRESH_MS))
        }
    }

    /** A new Flux of [id] on each call, never kept: the URL is signed and short-lived. */
    suspend fun stream(id: LiveChannelId): Stream {
        restored.join()
        val source = synchronized(this) { sources.firstOrNull { source -> known[source.groupId].orEmpty().any { it.id == id } } }
            ?: throw IllegalArgumentException("Unknown live Chaîne: ${id.value}")
        return source.liveStream(id)
    }

    /**
     * The Chaîne [step] places after [id] in TNT order, looping both ways. From a Chaîne no longer
     * listed: the first one going up, the last one going down. Throws [NoSuchElementException] when
     * no Chaîne is known.
     */
    fun next(id: LiveChannelId, step: Int): LiveChannel {
        val all = channels.value
        if (all.isEmpty()) throw NoSuchElementException("No live Chaîne")
        val index = all.indexOfFirst { it.id == id }
        if (index < 0) return if (step < 0) all.last() else all.first()
        return all[Math.floorMod(index + step, all.size)]
    }

    private suspend fun refresh(source: LiveSource) {
        val answer = try {
            source.liveChannels()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        synchronized(this) {
            known[source.groupId] = answer ?: known[source.groupId].orEmpty().withoutProgramme()
        }
        publish()
    }

    @Synchronized
    private fun publish() {
        val at = clock()
        val merged = sources.flatMap { known[it.groupId].orEmpty() }
            .distinctBy { it.id }
            .sortedBy { it.number }
            .map { channel -> if (channel.now != null && channel.now.endAt <= at) channel.copy(now = null) else channel }
        published.value = merged
        programmeEnd?.cancel()
        programmeEnd = merged.mapNotNull { it.now?.endAt }.minOrNull()?.let { end ->
            scope.launch {
                delay(end - at)
                publish()
            }
        }
    }

    /** Called under [refreshing]. */
    private suspend fun save() {
        val current = synchronized(this) { known.mapValues { it.value.withoutProgramme() } }
        if (current == stored) return
        withContext(io) { store.write(current) }
        stored = current
    }

    private fun List<LiveChannel>.withoutProgramme() = map { it.copy(now = null) }

    companion object {
        const val MIN_REFRESH_MS = 60_000L
    }
}
