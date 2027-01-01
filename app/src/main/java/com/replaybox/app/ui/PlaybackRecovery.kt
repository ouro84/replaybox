package com.replaybox.app.ui

/**
 * Playback errors of an Épisode (issue #173), the rule of the Direct ([LivePlayerModel]): the first
 * error re-resolves the Flux silently and resumes at the last position (a signed URL may simply have
 * expired); another before [STEADY_MS] of playback in all shows « Flux indisponible ». « Réessayer »
 * starts again from nothing. During a pause nothing is asked before the viewer resumes.
 *
 * A network cut is no error of the Flux. Until « Connexion perdue » handles it here too, it is caught
 * up silently as long as the video goes on, see [CUTS].
 *
 * It outlives each player, so it also keeps what the next one takes over: position, speed, Profile.
 * [elapsed]: milliseconds that never jump.
 */
class PlaybackRecovery(private val elapsed: () -> Long) {
    /** [WAIT]: the Flux failed during a pause, see [onResume]. */
    enum class Action { RETRY, SHOW_ERROR, WAIT }

    private val failures = Series()
    private val cuts = Series()

    /** Attempts with the screen off ([ScreenOffRules]). */
    private val hidden = Series()

    /** An error, and no playback since. */
    private var stuck = false
    private var waiting = false

    /** Playback in all, stalls and pauses left out, until [playingSince]. */
    private var playedMs = 0L
    private var playingSince: Long? = null

    /**
     * Where the next resolution resumes: the position of the last error, 0
     * included (« Recommencer » then a failure must not jump back), or where the
     * viewer resumed after one during a pause. Null while nothing played past the
     * resume prompt: the prompt still decides.
     */
    var resumeAtMs: Long? = null
        private set

    /** The speed chosen for this Épisode. */
    var speed = 1f

    private var watcher: String? = null

    /** The Profile watching this Épisode: [current] when its first player opens, the same for the next ones. */
    fun watcher(current: String): String = watcher ?: current.also { watcher = it }

    /**
     * The player failed. [positionMs]: where it was, null under the resume prompt. [cut]: the network
     * is the cause ([LiveConnection]).
     */
    fun onError(positionMs: Long?, paused: Boolean, cut: Boolean): Action {
        if (waiting) return Action.WAIT
        onPlaying(false)
        if (positionMs != null) resumeAtMs = positionMs
        val again = stuck
        stuck = true
        hidden.clear()
        val silent = if (cut) cuts.add(playedMs) <= CUTS else failures.add(playedMs) == 1
        waiting = paused
        return when {
            paused -> Action.WAIT
            silent && !again -> Action.RETRY
            else -> Action.SHOW_ERROR
        }
    }

    /**
     * The viewer resumes at [positionMs], null under a resume prompt still unanswered. True when the
     * Flux failed during the pause: a new one has to be resolved.
     */
    fun onResume(positionMs: Long?): Boolean {
        if (!waiting) return false
        waiting = false
        if (positionMs != null) resumeAtMs = positionMs
        return true
    }

    /** The player failed with the screen off: whether to ask the same Flux again in a moment. */
    fun retriesHidden(errorCode: Int): Boolean {
        onPlaying(false)
        return ScreenOffRules.retries(errorCode, before = hidden.add(playedMs) - 1)
    }

    /** Playback began, or stopped (a pause, a stall). */
    fun onPlaying(playing: Boolean) {
        val now = elapsed()
        playingSince?.let { playedMs += now - it }
        playingSince = if (playing) now else null
        if (playing) stuck = false
    }

    fun onUserRetry() {
        failures.clear()
        cuts.clear()
        hidden.clear()
        stuck = false
        waiting = false
    }

    /** Errors of one kind with less than [STEADY_MS] of playback since the first of them. */
    private class Series {
        private var count = 0
        private var since = 0L

        fun add(playedMs: Long): Int {
            if (count == 0 || playedMs - since >= STEADY_MS) {
                count = 0
                since = playedMs
            }
            return ++count
        }

        fun clear() {
            count = 0
        }
    }

    private companion object {
        const val STEADY_MS = LivePlayerModel.STEADY_MS

        /**
         * Cuts caught up silently within [STEADY_MS] of playback. More is a server that always hangs
         * up, not an unstable Wi-Fi: without an end, the viewer would never read an error.
         */
        const val CUTS = 6
    }
}

/** When the Progression is written apart from the 5 s of playback (SPEC « Player »). */
internal object PauseSave {
    /**
     * Asked at a pause, whoever makes it (the viewer, another app's sound, the media session), when a
     * call silences the video, and when the playhead moves: only a move made during a pause counts.
     * Never under « Reprendre / Débuter », which still offers the saved position.
     */
    fun saves(playWhenReady: Boolean, callSilenced: Boolean, resumePrompt: Boolean): Boolean =
        (!playWhenReady || callSilenced) && !resumePrompt
}
