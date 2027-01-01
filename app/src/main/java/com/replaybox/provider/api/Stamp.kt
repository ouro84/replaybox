package com.replaybox.provider.api

import kotlinx.serialization.Serializable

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
