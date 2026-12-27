package com.replaybox.app.ui

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import com.replaybox.R

/** When the sound of the video goes on without its image: phone and tablet, screen off or locked (#60). */
internal object ScreenOffRules {
    /**
     * Asked when the app stops being visible. [playing]: the viewer meant the video to play. Home
     * without picture-in-picture, another app, the window closed by its cross: the screen is on and
     * unlocked, and the video pauses.
     */
    fun keepsSound(mobile: Boolean, playing: Boolean, screenOn: Boolean, locked: Boolean): Boolean =
        mobile && playing && (!screenOn || locked)

    /** An Épisode failed with the screen off: a cut network gets a minute, anything else waits for the viewer. */
    fun retries(errorCode: Int, before: Int): Boolean = before < NETWORK_RETRIES &&
        (errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)

    private const val NETWORK_RETRIES = 6
}

/**
 * The sound of one player while the screen is off. The player stays in its screen, which stays
 * composed; [PlaybackService] only keeps the process alive and shows the notification.
 */
internal class ScreenOffSound(private val context: Context, private val mobile: Boolean) {
    /** The app is hidden and the sound goes on. */
    var active = false
        private set
    private var unlock: BroadcastReceiver? = null
    private val handler = Handler(Looper.getMainLooper())

    /**
     * The app is no longer visible. True when the sound goes on: the caller must not pause.
     * [onUnlockedElsewhere]: the screen is unlocked and another app shows, the sound has to stop.
     */
    fun onHidden(player: ExoPlayer, playing: Boolean, onUnlockedElsewhere: () -> Unit): Boolean {
        if (active) return true
        val screenOn = context.getSystemService(PowerManager::class.java).isInteractive
        val locked = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (!ScreenOffRules.keepsSound(mobile, playing, screenOn, locked)) return false
        active = true
        hideImage(player)
        unlock = object : BroadcastReceiver() {
            override fun onReceive(received: Context, intent: Intent) {
                // The app under the lock screen is back within this delay, and [active] is then false.
                handler.postDelayed({ if (active) onUnlockedElsewhere() }, UNLOCK_MS)
            }
        }.also {
            ContextCompat.registerReceiver(context, it, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        return true
    }

    /** Nobody sees the image: neither decoded nor downloaded. */
    fun hideImage(player: ExoPlayer) = player.videoDisabled(true)

    /** The app is visible again, or the player goes. True when the sound had gone on until now. */
    fun onShown(player: ExoPlayer?): Boolean {
        if (!active) return false
        active = false
        // Locked again within the delay: the first unlock must not stop the sound.
        handler.removeCallbacksAndMessages(null)
        unlock?.let { runCatching { context.unregisterReceiver(it) } }
        unlock = null
        player?.videoDisabled(false)
        return true
    }

    private fun ExoPlayer.videoDisabled(disabled: Boolean) {
        trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, disabled).build()
    }

    private companion object {
        const val UNLOCK_MS = 2_000L
    }
}

/**
 * What an Épisode's media session drives on phone and tablet. Android says « stop » when the
 * notification is swiped away, or when it takes the ended Épisode's card off the lock screen: a
 * stopped player would show a black screen that no button starts again.
 */
internal class EpisodeSessionPlayer(player: Player) : ForwardingPlayer(player) {
    override fun stop() = pause()
}

/**
 * Keeps the process alive while a video plays and shows Android's media notification, on phone and
 * tablet. It owns no player: a player screen lends it its session, and takes it back on the way out.
 */
class PlaybackService : MediaSessionService() {
    override fun onCreate() {
        super.onCreate()
        running = this
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelName(R.string.playback_channel)
                .setNotificationIdProvider { notificationId }
                .build()
                .apply { setSmallIcon(R.drawable.ic_pip_play) },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        lent?.let { if (!isSessionAdded(it)) addSession(it) } ?: stopSelf()
        // Without its screen there is nothing to play: never started again by Android.
        return START_NOT_STICKY
    }

    override fun onGetSession(controllerInfo: ControllerInfo): MediaSession? = lent

    /** Swiped away from the recent apps: everything stops. */
    override fun onTaskRemoved(rootIntent: Intent?) = pauseAllPlayersAndStopSelf()

    override fun onDestroy() {
        if (running === this) running = null
        super.onDestroy()
    }

    companion object {
        private var running: PlaybackService? = null
        private var lent: MediaSession? = null

        /**
         * A new one each time a session is lent. Android's media controls handle a removal late, and
         * then dismiss whatever carries the same id: the next notification, whose « stop » would
         * end a playback just started (back in the app, Épisode suivant).
         */
        private var notificationId = DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID

        /** [session] gets a notification from its first playback on. The app must be visible. */
        internal fun lend(context: Context, session: MediaSession) {
            if (lent !== session) notificationId++
            lent = session
            runCatching { context.startService(Intent(context, PlaybackService::class.java)) }
        }

        /** Before the session is released, or when the app leaves without sound: no notification left. */
        internal fun takeBack(session: MediaSession) {
            if (lent !== session) return
            lent = null
            running?.run {
                if (isSessionAdded(session)) removeSession(session)
                stopSelf()
            }
        }

        /** The buttons of the notification, those of the picture-in-picture window. */
        internal fun episodeButtons(context: Context): List<CommandButton> = listOf(
            back10(context),
            CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_10)
                .setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
                .setDisplayName(context.getString(R.string.control_fwd10))
                .setSlots(CommandButton.SLOT_FORWARD)
                .build(),
        )

        /** « Revenir au direct » in place of +10 s. Disabled at live, and Media3 then leaves it out of the card. */
        internal fun liveButtons(context: Context, behind: Boolean): List<CommandButton> = listOf(
            back10(context),
            CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                .setCustomIconResId(R.drawable.ic_pip_live)
                .setSessionCommand(GO_LIVE)
                .setDisplayName(context.getString(R.string.control_go_live))
                .setSlots(CommandButton.SLOT_FORWARD)
                .setEnabled(behind)
                .build(),
        )

        private fun back10(context: Context): CommandButton = CommandButton.Builder(CommandButton.ICON_SKIP_BACK_10)
            .setPlayerCommand(Player.COMMAND_SEEK_BACK)
            .setDisplayName(context.getString(R.string.control_back10))
            .setSlots(CommandButton.SLOT_BACK)
            .build()

        /** « Revenir au direct », which no player command says. */
        internal val GO_LIVE = SessionCommand("com.replaybox.GO_LIVE", Bundle.EMPTY)

        /** What a tap on the notification opens: the player, where it is. */
        internal fun openPlayer(context: Context): PendingIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
