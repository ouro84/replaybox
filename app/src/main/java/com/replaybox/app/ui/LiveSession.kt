package com.replaybox.app.ui

import android.content.Context
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * The Direct's media session: media keys, HDMI-CEC and, on mobile, the media notification
 * ([PlaybackService]). With the screen off it passes from one Flux to the next ([hand]): were it
 * replaced, Android would take the notification away and not let it come back.
 */
@OptIn(UnstableApi::class)
internal class LiveSession(
    private val context: Context,
    private val mobile: Boolean,
    player: Player,
    private val goLive: () -> Unit,
) {
    private var behind = false
    private val session: MediaSession = MediaSession.Builder(context, player).apply {
        if (!mobile) return@apply
        setSessionActivity(PlaybackService.openPlayer(context))
        setMediaButtonPreferences(PlaybackService.liveButtons(context, behind))
        setCallback(Callback())
    }.build()

    init {
        if (mobile) PlaybackService.lend(context, session)
    }

    fun hand(player: Player) {
        session.player = player
    }

    /** « Revenir au direct » is not on the card at live. */
    fun offerLive(behind: Boolean) {
        if (!mobile || behind == this.behind) return
        this.behind = behind
        session.setMediaButtonPreferences(PlaybackService.liveButtons(context, behind))
    }

    fun release() {
        PlaybackService.takeBack(session)
        session.release()
    }

    private inner class Callback : MediaSession.Callback {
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
}
