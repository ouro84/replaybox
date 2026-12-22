package com.replaybox.app.ui

import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.StreamType

/** Where the viewer is in the Direct, at one instant. */
internal data class LivePosition(
    val window: LiveWindow,
    /** The stream's own time on screen, null when the manifest gives none. */
    val wallClockMs: Long?,
    val behindMs: Long,
) {
    val behind: Boolean get() = LiveLag.isBehind(behindMs)
}

/**
 * The one player of a live Flux: Media3 under the rules of LivePlayerModel.kt. A new Flux is a new
 * instance; [release] always comes first.
 */
@OptIn(UnstableApi::class)
internal class LivePlayback(
    context: Context,
    private val flux: LiveFlux.Ready,
    mobile: Boolean,
    preferences: PlaybackPreferenceStore,
    private val events: Events,
) {
    interface Events {
        fun onPlaying(request: Int)

        /** The first image of this Flux is on screen: its Chaîne really plays. Once per Flux. */
        fun onFirstFrame(channel: LiveChannelId)
        fun onError(request: Int, behindWindow: Boolean, wallClockMs: Long?, paused: Boolean)

        /** Playback paused or was silenced by a call: the controls show (PauseReveal). */
        fun onPaused()

        /** True when the Flux failed during the pause and a new one is on its way. */
        fun onResume(): Boolean
    }

    val player: Player get() = exo
    val tracks: PlayerTracks

    var isPlaying by mutableStateOf(false)
        private set

    /** The intent to play (playWhenReady), not [isPlaying]: see [CentreGlyph]. */
    var playIntent by mutableStateOf(true)
        private set
    var buffering by mutableStateOf(true)
        private set
    var callSilenced by mutableStateOf(false)
        private set

    private val exo = PlayerSetup.build(context, flux.stream, mobile, preferences.load()) {
        setLiveConfiguration(liveConfiguration(flux.stream.type))
    }
    private val session: MediaSession
    private val lag = LiveLag()

    /** The start position is applied once the manifest gives the window. */
    private var placed = false

    /** Playback is on its way to the live point: its first frame there is the reference of [lag]. */
    private var goingLive = flux.start == LiveStart.Live
    private var released = false
    private var firstFrameSeen = false

    init {
        tracks = PlayerTracks(ExoTrackSelector(exo), preferences, live = true)
        exo.addListener(tracks.listener())
        exo.addListener(PlayerListener())
        exo.playWhenReady = true
        exo.prepare()
        session = MediaSession.Builder(context, SessionPlayer()).build()
    }

    /** Null until the manifest is read. */
    fun position(): LivePosition? {
        if (released) return null
        val window = window() ?: return null
        val position = exo.currentPosition
        val behindMs = if (goingLive) 0 else lag.behindMs(window, position, SystemClock.elapsedRealtime())
        return LivePosition(window, window.wallClock(position), behindMs)
    }

    fun togglePlayPause() {
        if (PlayerAudio.playing(exo.playWhenReady, callSilenced)) pause() else play()
    }

    fun pause() {
        if (!released) exo.pause()
    }

    fun play() {
        if (released || events.onResume()) return
        // A pause longer than the window: from its oldest point, without a word.
        window()?.resumePosition(exo.currentPosition)?.let(exo::seekTo)
        exo.play()
    }

    fun seekBack() {
        val window = window() ?: return
        goingLive = false
        exo.seekTo(window.back(exo.currentPosition, PlayerSetup.SEEK_MS))
    }

    /** +10 s, never past the live point; nothing at live. False when there is nothing ahead. */
    fun seekForward(): Boolean {
        val now = position() ?: return false
        if (!now.behind) return false
        if (now.behindMs <= PlayerSetup.SEEK_MS) goLive(resume = false) else exo.seekTo(exo.currentPosition + PlayerSetup.SEEK_MS)
        return true
    }

    /** « Revenir au direct ». */
    fun goLive(resume: Boolean = true) {
        val window = window() ?: return
        goingLive = true
        exo.seekTo(window.livePointMs)
        if (resume) play()
    }

    /** « Recommencer »: nothing once the start has left the window. */
    fun restart(programmeStartMs: Long) {
        val position = window()?.restartPosition(programmeStartMs) ?: return
        goingLive = false
        exo.seekTo(position)
        play()
    }

    fun release() {
        if (released) return
        released = true
        isPlaying = false
        session.release()
        exo.release()
    }

    private fun window(): LiveWindow? {
        if (released) return null
        val timeline = exo.currentTimeline
        if (timeline.isEmpty) return null
        val window = timeline.getWindow(exo.currentMediaItemIndex, Timeline.Window())
        // The placeholder stands for a manifest not read yet.
        if (window.isPlaceholder || window.durationUs == C.TIME_UNSET) return null
        return LiveWindow(window.windowStartTimeMs.takeIf { it != C.TIME_UNSET }, window.durationMs, window.defaultPositionMs)
    }

    private inner class PlayerListener : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            val window = window() ?: return
            lag.onWindow(window, SystemClock.elapsedRealtime())
            if (placed) return
            placed = true
            window.startPosition(flux.start)?.let(exo::seekTo)
        }

        override fun onRenderedFirstFrame() {
            // Again after each seek and each new surface.
            if (firstFrameSeen) return
            firstFrameSeen = true
            events.onFirstFrame(flux.channel)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            buffering = playbackState == Player.STATE_BUFFERING
            if (playbackState == Player.STATE_READY && goingLive) {
                window()?.let {
                    lag.onLive(it, exo.currentPosition, SystemClock.elapsedRealtime())
                    goingLive = false
                }
            }
            // A Direct does not end: its manifest closed, a new Flux takes over.
            if (playbackState == Player.STATE_ENDED) events.onError(flux.request, false, null, !exo.playWhenReady)
        }

        override fun onIsPlayingChanged(playing: Boolean) {
            isPlaying = playing
            if (playing) events.onPlaying(flux.request)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            playIntent = playWhenReady
            if (!playWhenReady) events.onPaused()
        }

        override fun onPlaybackSuppressionReasonChanged(reason: Int) {
            callSilenced = reason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
            if (callSilenced) events.onPaused()
        }

        override fun onPlayerError(error: PlaybackException) {
            val paused = !exo.playWhenReady
            val now = position()
            // Live stays live; late or paused, the new Flux starts where the picture stopped.
            val wallClock = now?.wallClockMs?.takeIf { now.behind || paused }
            events.onError(flux.request, error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW, wallClock, paused)
        }
    }

    /**
     * What the MediaSession drives (remote media keys, HDMI-CEC, a headset): play, pause and the
     * 10 s steps, under the same rules as the controls. Previous and next do nothing, where
     * Media3 would jump to the start of the window or to live; the speed stays 1×; and a Flux is
     * never prepared twice, since its URL is signed.
     */
    private inner class SessionPlayer : ForwardingPlayer(exo) {
        override fun getAvailableCommands(): Player.Commands =
            super.getAvailableCommands().buildUpon().removeAll(*NOT_IN_DIRECT).build()

        override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)

        override fun play() = this@LivePlayback.play()
        override fun pause() = this@LivePlayback.pause()
        override fun setPlayWhenReady(playWhenReady: Boolean) = if (playWhenReady) play() else pause()
        override fun prepare() = Unit
        override fun stop() = pause()
        override fun seekBack() = this@LivePlayback.seekBack()
        override fun seekForward() {
            this@LivePlayback.seekForward()
        }
        override fun seekToDefaultPosition() = goLive(resume = false)
        override fun seekToNext() = Unit
        override fun seekToNextMediaItem() = Unit
        override fun seekToPrevious() = Unit
        override fun seekToPreviousMediaItem() = Unit
        override fun setPlaybackSpeed(speed: Float) = Unit
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = Unit
    }

    private companion object {
        val NOT_IN_DIRECT = intArrayOf(
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SET_SPEED_AND_PITCH,
        )

        /**
         * 1×, never faster to catch up. DASH: about 15 s behind (France TV's manifest asks for no
         * delay, Media3 would take 30 s). HLS keeps its own rule, three segments: with segments of
         * 7.68 s (Arte), 15 s would start on the last one and stall.
         */
        fun liveConfiguration(type: StreamType): MediaItem.LiveConfiguration =
            MediaItem.LiveConfiguration.Builder()
                .setMinPlaybackSpeed(1f)
                .setMaxPlaybackSpeed(1f)
                .apply { if (type == StreamType.DASH) setTargetOffsetMs(LiveWindow.TARGET_OFFSET_MS) }
                .build()
    }
}
