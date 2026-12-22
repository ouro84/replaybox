package com.replaybox.app.ui

import kotlin.math.abs

/** Where the viewer is in the Direct, at one instant. */
internal data class LivePosition(
    val window: LiveWindow,
    val positionMs: Long,
    val behindMs: Long,
) {
    /** The stream's own time on screen, null when the manifest gives none. */
    val wallClockMs: Long? get() = window.wallClock(positionMs)
    val behind: Boolean get() = LiveLag.isBehind(behindMs)
}

/**
 * The viewer's place in one live Flux: where to start, what each step reaches, what a pause keeps.
 * Free of Media3: LivePlayback gives it the window and the player's position, and seeks to what it
 * returns. [start] is where this Flux was asked to begin. `nowMs` is a monotonic clock.
 */
internal class LivePlayhead(private val start: LiveStart) {
    private val lag = LiveLag()

    /** [start] is applied once the manifest gives the window. */
    private var placed = false

    /** On the way to the live point: the first image there is the reference of [lag]. */
    private var goingLive = start == LiveStart.Live

    private var paused = false

    /**
     * The stream's time on screen when the viewer paused. The player's own position is no proof: when
     * the window drops a period of the broadcast, Media3 moves a paused player to live.
     */
    private var heldAt: Long? = null

    /**
     * Whether the viewer was late when playback stalled, null when it did not. A dead connection
     * freezes the image for up to 30 s before Media3 gives up: that makes nobody late.
     */
    private var lateAtStall: Boolean? = null

    /** The manifest was read again. Returns where to seek: once, when the Flux gives its first window. */
    fun onWindow(window: LiveWindow, nowMs: Long): Long? {
        lag.onWindow(window, nowMs)
        if (placed) return null
        placed = true
        val target = window.startPosition(start)
        if (paused) hold(window, target ?: window.defaultPositionMs)
        return target
    }

    /** The image at [positionMs] is ready to play. */
    fun onReady(window: LiveWindow, positionMs: Long, nowMs: Long) {
        if (!goingLive) return
        goingLive = false
        lag.onLive(window, positionMs, nowMs)
        if (paused) hold(window, positionMs)
    }

    /** Playback stopped by itself: nothing left to play. */
    fun onStall(window: LiveWindow, positionMs: Long, nowMs: Long) {
        if (!placed || goingLive || paused || lateAtStall != null) return
        lateAtStall = at(window, positionMs, nowMs).behind
    }

    /** Playback goes on: what the stall cost now counts. */
    fun onPlaying() {
        lateAtStall = null
    }

    /** [window] is null while the manifest is not read. */
    fun onPause(window: LiveWindow?, positionMs: Long) {
        if (paused) return
        paused = true
        lateAtStall = null
        if (window != null && placed) hold(window, positionMs)
    }

    /**
     * Playback resumes: where to seek first, null to go on from the player's position. A pause longer
     * than the window resumes at its oldest point, silently.
     */
    fun onPlay(window: LiveWindow?, positionMs: Long): Long? {
        if (!paused) return null
        val place = window?.let { place(it, positionMs) }
        paused = false
        heldAt = null
        return when {
            goingLive || window == null || place == null -> null
            place < window.oldestPointMs -> window.oldestPointMs
            abs(place - positionMs) > SAME_PLACE_MS -> place
            else -> null
        }
    }

    fun at(window: LiveWindow, positionMs: Long, nowMs: Long): LivePosition {
        val place = place(window, positionMs)
        return LivePosition(window, place, if (goingLive) 0 else lag.behindMs(window, place, nowMs))
    }

    /** −10 s, down to the oldest point. */
    fun back(window: LiveWindow, positionMs: Long): Long =
        moveTo(window, window.back(place(window, positionMs), STEP_MS))

    /** +10 s, never past the live point; null at live, where there is nothing ahead. */
    fun forward(window: LiveWindow, positionMs: Long, nowMs: Long): Long? {
        val now = at(window, positionMs, nowMs)
        return when {
            !now.behind -> null
            now.behindMs <= STEP_MS -> goLive(window)
            else -> moveTo(window, now.positionMs + STEP_MS)
        }
    }

    /** « Revenir au direct ». */
    fun goLive(window: LiveWindow): Long = moveTo(window, window.livePointMs).also { goingLive = true }

    /** « Recommencer »; null when the start is not behind the viewer, inside the window. */
    fun restart(window: LiveWindow, positionMs: Long, programmeStartMs: Long): Long? =
        window.restartPosition(programmeStartMs, place(window, positionMs))?.let { moveTo(window, it) }

    /**
     * Where the next Flux starts if this one fails now: live stays live; late or paused, the time on
     * screen, or the oldest one once it fell [outOfWindow]. Late is judged before the stall that led
     * to the failure. Before its first window, this Flux had
     * shown nothing: what it was asked for.
     */
    fun startAgain(window: LiveWindow?, positionMs: Long, nowMs: Long, outOfWindow: Boolean = false): LiveStart {
        if (!placed || window == null) return start
        // Media3 may raise the error on the very jump to live.
        if (goingLive) return LiveStart.Live
        if (outOfWindow) return LiveStart.Oldest
        val now = at(window, positionMs, nowMs)
        val wallClock = now.wallClockMs?.takeIf { paused || (lateAtStall ?: now.behind) } ?: return LiveStart.Live
        return LiveStart.At(wallClock)
    }

    /** Where a Flux that failed meanwhile starts again after a move to [positionMs]; null without a clock. */
    fun movedTo(window: LiveWindow, positionMs: Long): LiveStart? =
        if (goingLive) LiveStart.Live else window.wallClock(positionMs)?.let(LiveStart::At)

    private fun moveTo(window: LiveWindow, positionMs: Long): Long {
        goingLive = false
        lateAtStall = null
        if (paused) hold(window, positionMs)
        return positionMs
    }

    private fun hold(window: LiveWindow, positionMs: Long) {
        heldAt = window.wallClock(positionMs)
    }

    private fun place(window: LiveWindow, positionMs: Long): Long {
        val held = heldAt ?: return positionMs
        return held - (window.startTimeMs ?: return positionMs)
    }

    companion object {
        /** One −10 s / +10 s step, as in replay. */
        const val STEP_MS = PlayerSetup.SEEK_MS

        /** The player is still where the viewer left it: no seek, thus no rebuffering. */
        private const val SAME_PLACE_MS = 1_000L
    }
}
