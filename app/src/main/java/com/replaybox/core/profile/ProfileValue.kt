package com.replaybox.core.profile

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A value of the current Profile kept in one row, held in memory so that it is read without a
 * database call. On every switch of [currentProfile] the new Profile's row is loaded and [value]
 * changes. A change shows at once and is written on [scope]; for each Profile the latest change wins,
 * whatever order the writes run in. Nothing loads before [ready] returns.
 */
class ProfileValue<T>(
    private val empty: T,
    /** The stored value, [empty] when the Profile has no row. */
    private val read: suspend (profileId: String) -> T,
    private val write: suspend (profileId: String, value: T, at: Long) -> Unit,
    private val currentProfile: StateFlow<Profile>,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    ready: suspend () -> Unit,
    /** Told of each value with [value], before any reader of [awaitLoaded] goes on. */
    private val onPublish: (T) -> Unit = {},
) {
    private val shown = MutableStateFlow(empty)
    val value: StateFlow<T> = shown.asStateFlow()

    private val lock = Any()

    /** The Profile whose value [value] holds; null until the first load, or when its row cannot be read. */
    private var loadedFor: String? = null
    private val firstLoad = CompletableDeferred<Unit>()

    /** The last Profile whose load ended, well or not. */
    private val settled = MutableStateFlow<String?>(null)
    private var sequence = 0L

    private val writes = Mutex()
    private val written = HashMap<String, Long>()

    /** Changes shown but not stored yet (guarded by [lock]): a Sync reload leaves them be. */
    private var pending = 0

    init {
        scope.launch {
            // A failed startup step must not keep the value, and so whoever waits for it, from loading.
            attempt { ready() }
            currentProfile.map { it.id }.distinctUntilChanged().collectLatest { id ->
                val stored = attempt { read(id) }
                synchronized(lock) {
                    // Unreadable: shown as [empty], never overwritten with it (update() only writes
                    // the Profile whose row was loaded).
                    loadedFor = id.takeIf { stored.isSuccess }
                    publish(stored.getOrDefault(empty))
                }
                settled.value = id
                firstLoad.complete(Unit)
            }
        }
    }

    /**
     * Returns once [value] is the current Profile's: its stored value, or [empty] when it cannot be
     * read. During a switch, waits for the next Profile's.
     */
    suspend fun awaitLoaded() {
        combine(settled, currentProfile) { id, profile -> id == profile.id }.first { it }
    }

    /**
     * Applies [transform] to the current Profile's value: shown at once, saved in the background.
     * Before the first load it waits for it, so the change applies to the stored value, never to
     * [empty]. While a switch loads the next Profile it is dropped: it would be saved to the previous
     * Profile and hidden at once.
     */
    fun update(transform: (T) -> T) {
        if (!firstLoad.isCompleted) {
            scope.launch {
                firstLoad.await()
                update(transform)
            }
            return
        }
        val profileId: String
        val next: T
        val order: Long
        synchronized(lock) {
            val loaded = loadedFor ?: return
            if (loaded != currentProfile.value.id) return
            val current = shown.value
            next = transform(current)
            if (next == current) return
            publish(next)
            profileId = loaded
            order = ++sequence
            pending++
        }
        scope.launch {
            writes.withLock {
                if ((written[profileId] ?: -1L) < order) {
                    write(profileId, next, clock())
                    written[profileId] = order
                }
            }
        }.invokeOnCompletion {
            // Also when the scope was cancelled before the write ran: never left pending.
            synchronized(lock) { pending-- }
        }
    }

    /**
     * Reads the current Profile's row again after a Sync wrote it; nothing is written back (the row
     * keeps the Sync's date). A local change made since, or not stored yet, wins: it is newer, and the
     * next Sync sends it. Before the first load there is nothing to do: that load reads the Sync's row.
     */
    suspend fun reload() {
        if (!firstLoad.isCompleted) return
        val profileId: String
        val order: Long
        synchronized(lock) {
            profileId = loadedFor ?: return
            order = sequence
        }
        val stored = attempt { read(profileId) }.getOrElse { return }
        synchronized(lock) {
            // A switch under way loads the next Profile itself: never show the previous one's row.
            val same = loadedFor == profileId && currentProfile.value.id == profileId
            if (same && sequence == order && pending == 0) publish(stored)
        }
    }

    /** [block]'s result, or its failure; cancellation still propagates. */
    private suspend fun <R> attempt(block: suspend () -> R): Result<R> = try {
        Result.success(block())
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Result.failure(error)
    }

    private fun publish(next: T) {
        shown.value = next
        onPublish(next)
    }
}
