package com.replaybox.app.ui

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.StreamType

/**
 * The one player of a live Flux: Media3 under the rules of LivePlayerModel.kt and [LivePlayhead]. A
 * new Flux is a new instance; [release] always comes first. [startPaused]: the app is not in
 * front, or the Flux before was paused.
 * [clock] is the server-corrected time, for the manifests that give none.
 */
@OptIn(UnstableApi::class)
internal class LivePlayback(
    private val context: Context,
    private val flux: LiveFlux.Ready,
    private val mobile: Boolean,
    preferences: PlaybackPreferenceStore,
    oneOff: OneOffTracks,
    startPaused: Boolean,
    clock: () -> Long,
    private val events: Events,
) {
    interface Events {
        fun onPlaying(request: Int, playing: Boolean)

        /** The first image of this Flux is on screen: its Chaîne really plays. Once per Flux. */
        fun onFirstFrame(request: Int, channel: LiveChannelId)

        /** [cause] is null when the Flux ended by itself. */
        fun onError(request: Int, behindWindow: Boolean, at: LiveStart, paused: Boolean, cause: Exception?)

        /** The viewer moved within the window. */
        fun onMoved(to: LiveStart)

        /** Playback paused or was silenced by a call: the controls show (PauseReveal). */
        fun onPaused()

        /** True when the Flux failed during the pause and a new one is on its way. */
        fun onResume(): Boolean
    }

    val player: ExoPlayer get() = exo
    val request: Int get() = flux.request
    val tracks: PlayerTracks

    var isPlaying by mutableStateOf(false)
        private set

    /** The intent to play (playWhenReady), not [isPlaying]: see [CentreGlyph]. */
    var playIntent by mutableStateOf(!startPaused)
        private set
    var buffering by mutableStateOf(true)
        private set
    var callSilenced by mutableStateOf(false)
        private set

    private val exo = PlayerSetup.build(context, flux.stream, mobile, preferences.load(), liveClock = clock) {
        setLiveConfiguration(liveConfiguration(flux.stream.type))
    }
    val session: MediaSession
    private val playhead = LivePlayhead(flux.start)
    private var released = false
    var firstFrameSeen by mutableStateOf(false)
        private set

    init {
        tracks = PlayerTracks(ExoTrackSelector(exo), preferences, live = true, oneOff = oneOff)
        exo.addListener(tracks.listener())
        exo.addListener(PlayerListener())
        if (startPaused) playhead.onPause(null, 0)
        exo.playWhenReady = !startPaused
        exo.prepare()
        session = MediaSession.Builder(context, SessionPlayer()).apply {
            if (!mobile) return@apply
            // With the screen off the next Flux takes over before this one goes: one id each.
            setId("direct-${flux.request}")
            setSessionActivity(PlaybackService.openPlayer(context))
            setMediaButtonPreferences(PlaybackService.liveButtons(context, behind = false))
            setCallback(SessionCallback())
        }.build()
    }

    private var described: MediaMetadata? = null
    private var offersLive = false

    /** What the media notification shows (PlaybackService): programme, Chaîne and its logo; no position in the Direct. */
    fun describe(programme: String?, channel: String, logoUrl: String?, behind: Boolean) {
        if (!mobile || released) return
        if (behind != offersLive) {
            offersLive = behind
            session.setMediaButtonPreferences(PlaybackService.liveButtons(context, behind))
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(programme ?: channel)
            .setArtist(channel.takeIf { programme != null })
            .setArtworkUri(logoUrl?.let(Uri::parse))
            .build()
        // Only once the manifest is read: the item then changes in place, the Flux is not loaded again.
        if (metadata == described || window() == null) return
        described = metadata
        val item = exo.currentMediaItem ?: return
        exo.replaceMediaItem(exo.currentMediaItemIndex, item.buildUpon().setMediaMetadata(metadata).build())
    }

    /** Null until the manifest is read. */
    fun position(): LivePosition? {
        if (released) return null
        val window = window() ?: return null
        return playhead.at(window, exo.currentPosition, SystemClock.elapsedRealtime())
    }

    fun togglePlayPause() {
        if (PlayerAudio.playing(exo.playWhenReady, callSilenced)) pause() else play()
    }

    fun pause() {
        if (!released) exo.pause()
    }

    fun play() {
        if (released || events.onResume()) return
        playhead.onPlay(window(), exo.currentPosition)?.let(exo::seekTo)
        exo.play()
    }

    fun seekBack() {
        val window = window() ?: return
        moveTo(window, playhead.back(window, exo.currentPosition))
    }

    /** +10 s, never past the live point; nothing at live. False when there is nothing ahead. */
    fun seekForward(): Boolean {
        val window = window() ?: return false
        val target = playhead.forward(window, exo.currentPosition, SystemClock.elapsedRealtime()) ?: return false
        moveTo(window, target)
        return true
    }

    /** « Revenir au direct ». */
    fun goLive(resume: Boolean = true) {
        val window = window()
        if (window != null) moveTo(window, playhead.goLive(window)) else events.onMoved(LiveStart.Live)
        if (resume) play()
    }

    /** « Recommencer »: nothing once the start has left the window. */
    fun restart(programmeStartMs: Long) {
        val window = window() ?: return
        moveTo(window, playhead.restart(window, exo.currentPosition, programmeStartMs) ?: return)
        play()
    }

    private fun moveTo(window: LiveWindow, positionMs: Long) {
        exo.seekTo(positionMs)
        playhead.movedTo(window, positionMs)?.let(events::onMoved)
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
        return LiveWindow(
            window.windowStartTimeMs.takeIf { it != C.TIME_UNSET },
            window.durationMs,
            window.defaultPositionMs,
            targetOffsetMs(window.manifest),
            ownTime = window.manifest !is UndatedDashManifest,
        )
    }

    private inner class PlayerListener : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            val window = window() ?: return
            playhead.onWindow(window, SystemClock.elapsedRealtime())?.let(exo::seekTo)
        }

        override fun onRenderedFirstFrame() {
            // Again after each seek and each new surface.
            if (firstFrameSeen) return
            firstFrameSeen = true
            events.onFirstFrame(flux.request, flux.channel)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            buffering = playbackState == Player.STATE_BUFFERING
            if (playbackState == Player.STATE_READY) {
                window()?.let { playhead.onReady(it, exo.currentPosition, SystemClock.elapsedRealtime()) }
            }
            // A Direct does not end: its manifest closed, a new Flux takes over.
            if (playbackState == Player.STATE_ENDED) {
                events.onError(flux.request, false, LiveStart.Live, !exo.playWhenReady, cause = null)
            }
        }

        override fun onIsPlayingChanged(playing: Boolean) {
            isPlaying = playing
            if (playing) {
                playhead.onPlaying()
            } else if (exo.playWhenReady && exo.playbackState == Player.STATE_BUFFERING) {
                window()?.let { playhead.onStall(it, exo.currentPosition, SystemClock.elapsedRealtime()) }
            }
            events.onPlaying(flux.request, playing)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            playIntent = playWhenReady
            if (playWhenReady) return
            playhead.onPause(window(), exo.currentPosition)
            events.onPaused()
        }

        override fun onPlaybackSuppressionReasonChanged(reason: Int) {
            callSilenced = reason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
            if (callSilenced) events.onPaused()
        }

        override fun onPlayerError(error: PlaybackException) {
            val behindWindow = error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
            val at = playhead.startAgain(window(), exo.currentPosition, SystemClock.elapsedRealtime(), behindWindow)
            events.onError(flux.request, behindWindow, at, paused = !exo.playWhenReady, cause = error)
        }
    }

    /** « Revenir au direct » from the notification. */
    private inner class SessionCallback : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
            MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(PlaybackService.GO_LIVE).build(),
                )
                .build()

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand == PlaybackService.GO_LIVE) goLive()
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    /**
     * What the MediaSession drives (remote media keys, HDMI-CEC, a headset): play, pause and the
     * 10 s steps, under the same rules as the controls. Previous and next do nothing, where
     * Media3 would jump to the start of the window or to live, and so does a free seek, which could
     * leave the window; the speed stays 1×; and a Flux is never prepared twice, since its URL is
     * signed.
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
        override fun seekTo(positionMs: Long) = Unit
        override fun seekTo(mediaItemIndex: Int, positionMs: Long) = Unit
        override fun seekToDefaultPosition() = Unit
        override fun seekToDefaultPosition(mediaItemIndex: Int) = Unit
        override fun seekToNext() = Unit
        override fun seekToNextMediaItem() = Unit
        override fun seekToPrevious() = Unit
        override fun seekToPreviousMediaItem() = Unit
        override fun setPlaybackSpeed(speed: Float) = Unit
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = Unit
    }

    private companion object {
        val NOT_IN_DIRECT = intArrayOf(
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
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

        /** The live offset of this Flux: three segments in HLS, as Media3 aims at. */
        fun targetOffsetMs(manifest: Any?): Long = when (manifest) {
            is HlsManifest -> 3 * manifest.mediaPlaylist.targetDurationUs / 1000
            else -> LiveWindow.TARGET_OFFSET_MS
        }
    }
}
