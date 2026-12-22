package com.replaybox.provider.api

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * In-memory memo of what a Provider fetched for one Programme (its videos, its program
 * detail): one crawl serves the Saisons and every Saison's Épisodes of a Programme page.
 * Entries live [lifetimeMs] (10 min by default) and no longer: the box process lives for
 * days, and a memo kept for the whole process handed the 12 h refresh of the catalog cache
 * (ADR 0002) the data it was meant to replace.
 */
class ProgrammeMemo<K, V>(
    private val lifetimeMs: Long = LIFETIME_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val entries = HashMap<K, Pair<Long, V>>()
    private val mutex = Mutex()

    internal val size: Int get() = entries.size

    suspend fun get(key: K): V? = mutex.withLock {
        val entry = entries[key] ?: return@withLock null
        if (clock() - entry.first < lifetimeMs) {
            entry.second
        } else {
            entries.remove(key)
            null
        }
    }

    suspend fun put(key: K, value: V) {
        mutex.withLock {
            val now = clock()
            // Entries past their lifetime go too, or a key never read again would keep its value for good.
            entries.values.removeAll { now - it.first >= lifetimeMs }
            entries[key] = now to value
        }
    }

    companion object {
        const val LIFETIME_MS: Long = 10 * 60 * 1000
    }
}
