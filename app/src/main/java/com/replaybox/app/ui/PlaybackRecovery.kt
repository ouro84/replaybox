package com.replaybox.app.ui

/**
 * Playback errors (decision Round 8 Q2): the first error re-resolves the
 * Flux silently and resumes at the last position (a signed URL may simply
 * have expired); a second one in a row shows « Flux indisponible ». Playing
 * again, or the user's « Réessayer », restores the silent retry.
 */
class PlaybackRecovery(private val elapsed: () -> Long) {
    enum class Action { RETRY, SHOW_ERROR, WAIT }

    private var failures = 0
    private var hidden = 0

    /**
     * Where the next resolution resumes: the position of the last error, 0
     * included (« Recommencer » then a failure must not jump back). Null while
     * nothing played past the resume prompt: the prompt still decides.
     */
    var resumeAtMs: Long? = null
        private set

    var speed: Float
        get() = 1f
        set(_) = Unit

    fun watcher(current: String): String = current

    fun onError(positionMs: Long?, paused: Boolean, cut: Boolean): Action {
        if (positionMs != null) resumeAtMs = positionMs
        failures += 1
        return if (failures == 1) Action.RETRY else Action.SHOW_ERROR
    }

    fun onResume(positionMs: Long?): Boolean = false

    fun retriesHidden(errorCode: Int): Boolean = ScreenOffRules.retries(errorCode, hidden++)

    fun onPlaying(playing: Boolean) {
        if (!playing) return
        failures = 0
        hidden = 0
    }

    fun onUserRetry() {
        failures = 0
    }
}

internal object PauseSave {
    fun saves(playWhenReady: Boolean, callSilenced: Boolean, resumePrompt: Boolean): Boolean = false
}
