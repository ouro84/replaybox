package com.replaybox.provider.api

import okhttp3.Headers

/**
 * The time of the Direct. A box clock may be wrong by minutes, which would hide a programme still
 * on air: the live listings' `Date` header corrects it. Without one, this is the device clock.
 *
 * A server's time is `Date` plus `Age`. A cache that leaves both stale can only make it too early,
 * so the latest time heard is the right one; [elapsed] carries it on, whatever happens to the device
 * clock meanwhile (NTP, manual change), and the device clock is used again once it is right.
 */
class ServerClock(
    private val device: () -> Long = System::currentTimeMillis,
    /** Milliseconds that never jump and count the device's sleep: `elapsedRealtime`. */
    private val elapsed: () -> Long,
) {
    /** Server time minus [elapsed]; null before any `Date`. */
    private var origin: Long? = null

    /** To call as soon as the headers of an answer are there. */
    @Synchronized
    fun answered(headers: Headers) {
        val date = headers.getDate("Date")?.time ?: return
        val age = headers["Age"]?.toLongOrNull()?.coerceAtLeast(0) ?: 0
        val heard = date + age * 1000 - elapsed()
        origin = maxOf(heard, origin ?: heard)
    }

    @Synchronized
    fun now(): Long {
        val local = device()
        val server = origin?.let { it + elapsed() } ?: return local
        val late = server - local
        return if (late > MAX_LATE_MS || -late > MAX_EARLY_MS) server else local
    }

    companion object {
        /** A cache cannot make the server look ahead: beyond rounding and latency, the device is late. */
        const val MAX_LATE_MS = 30_000L

        /** France TV's listing may be cached 300 s: under that, a stale `Date` looks like a device ahead. */
        const val MAX_EARLY_MS = 300_000L
    }
}
