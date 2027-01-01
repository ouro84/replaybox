package com.replaybox.provider.tv5monde

import com.replaybox.provider.api.Stamp
import kotlinx.serialization.Serializable

@Serializable
data class Tv5PageId(val type: Tv5Type, val number: Int)

/**
 * How far the listing of the day went, kept on the device: the next try asks for the pages [left]
 * only, and a new process neither starts again nor forgets what was [asked].
 */
@Serializable
data class Tv5Day(
    /** When its first request left. */
    val startedAt: Stamp? = null,
    /** Requests sent since, retries included. */
    val asked: Int = 0,
    /** Empty once every page was read. */
    val left: List<Tv5PageId> = emptyList(),
) {
    /** As it reads at [now]: nothing once a day went by. */
    fun on(now: Long): Tv5Day {
        val started = startedAt?.on(now)?.takeIf { it.within(LENGTH_MS, now) } ?: return Tv5Day()
        return copy(startedAt = started)
    }

    companion object {
        const val LENGTH_MS = 24L * 60 * 60 * 1000
    }
}
