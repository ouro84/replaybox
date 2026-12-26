package com.replaybox.app.ui

import android.app.AppOpsManager
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Process
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.content.ContextCompat
import com.replaybox.R

// Picture-in-picture (DESIGN.md « Fenêtre PiP »), phone and tablet only: the rules, then Android.

/** A button of the window. Its [ordinal] is the request code of its PendingIntent. */
internal enum class PipAction(@StringRes val label: Int, @DrawableRes val icon: Int) {
    BACK10(R.string.control_back10, R.drawable.ic_pip_back10),
    PLAY(R.string.action_play, R.drawable.ic_pip_play),
    PAUSE(R.string.player_pause, R.drawable.ic_pip_pause),
    FORWARD10(R.string.control_fwd10, R.drawable.ic_pip_forward10),
    GO_LIVE(R.string.control_go_live, R.drawable.ic_pip_live),
    RETRY(R.string.retry, R.drawable.ic_pip_retry),
}

internal data class PipButton(val action: PipAction, val enabled: Boolean = true)

/** What a player asks of the window. [autoEnter]: leaving the app opens it. */
internal data class PipContent(val buttons: List<PipButton>, val autoEnter: Boolean, val width: Int = 16, val height: Int = 9)

internal object PipRules {
    /** « Réessayer » alone: nothing else to steer after a failure. */
    val FAILED = PipContent(listOf(PipButton(PipAction.RETRY)), autoEnter = false)

    /**
     * An Épisode with its player. Leaving the app opens the window while the video plays or loads,
     * never paused, at its end, nor under « Reprendre / Débuter ».
     */
    fun episode(playing: Boolean, ended: Boolean, resumePrompt: Boolean, width: Int, height: Int): PipContent {
        val (w, h) = ratio(width, height)
        return PipContent(episodeButtons(playing, enabled = !resumePrompt), autoEnter = playing && !ended && !resumePrompt, width = w, height = h)
    }

    /** The Flux on its way: the buttons hold their place. [started]: the same Épisode was playing just before. */
    fun resolving(started: Boolean) = PipContent(episodeButtons(playing = true, enabled = false), autoEnter = started)

    /**
     * The Direct: « Revenir au direct » in place of +10 s, greyed at live. [ready]: the Chaîne chosen
     * plays or is paused; until then nothing can be steered. [seen]: an image came since the Direct
     * was opened, else leaving the app only stops it.
     */
    fun live(playing: Boolean, behind: Boolean, ready: Boolean, seen: Boolean) = PipContent(
        listOf(
            PipButton(PipAction.BACK10, ready),
            PipButton(if (playing) PipAction.PAUSE else PipAction.PLAY, ready),
            PipButton(PipAction.GO_LIVE, ready && behind),
        ),
        autoEnter = playing && seen,
    )

    private fun episodeButtons(playing: Boolean, enabled: Boolean) = listOf(
        PipButton(PipAction.BACK10, enabled),
        PipButton(if (playing) PipAction.PAUSE else PipAction.PLAY, enabled),
        PipButton(PipAction.FORWARD10, enabled),
    )

    /** The picture's shape within what Android accepts (1:2.39 to 2.39:1), else it throws. 16:9 until known. */
    fun ratio(width: Int, height: Int): Pair<Int, Int> = when {
        width <= 0 || height <= 0 -> 16 to 9
        width.toDouble() / height > MAX_RATIO -> 239 to 100
        height.toDouble() / width > MAX_RATIO -> 100 to 239
        else -> width to height
    }

    private const val MAX_RATIO = 2.39
}

/** The window of the activity, for the player on screen. Read through [LocalPip]. */
@Stable
internal class PipWindow(private val activity: ComponentActivity) {
    /** The app is in the small window now. */
    var active by mutableStateOf(false)
        private set

    /** The device has it and Android's setting for this app is on: without, no button and Home pauses. */
    var available by mutableStateOf(false)
        private set

    private var content: PipContent? = null
    private var onAction: ((PipAction) -> Unit)? = null
    private var video: Rect? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            PipAction.values().getOrNull(intent.getIntExtra(EXTRA, -1))?.let { onAction?.invoke(it) }
        }
    }

    init {
        activity.addOnPictureInPictureModeChangedListener { active = it.isInPictureInPictureMode }
        ContextCompat.registerReceiver(activity, receiver, IntentFilter(INTENT), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** On each return: the setting may have changed meanwhile. */
    fun refresh() {
        available = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) && allowed()
        apply()
    }

    fun destroy() = activity.unregisterReceiver(receiver)

    /** Null: no player on screen, leaving the app never opens the window. */
    fun show(content: PipContent?, onAction: ((PipAction) -> Unit)?) {
        this.onAction = onAction
        if (content == this.content) return
        this.content = content
        if (content == null) video = null
        apply()
    }

    /** Where the video is, for the way in: the window starts from it. */
    fun onVideo(bounds: Rect) {
        if (active || bounds == video) return
        video = bounds
        apply()
    }

    /** « Réduire la vidéo ». */
    fun enter() {
        val shown = content ?: return
        // False or an exception when Android refuses (the setting just turned off): the video stays as it is.
        if (available) runCatching { activity.enterPictureInPictureMode(params(shown)) }
    }

    /** The viewer leaves the app. From Android 12 on, the system opens the window by itself ([params]). */
    fun onUserLeave() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && content?.autoEnter == true) enter()
    }

    /** Closes the window, the app waiting behind; false when Android refuses. */
    fun close(): Boolean = active && activity.moveTaskToBack(false)

    private fun apply() {
        // Without a player too: a stale « auto-enter » would open the window over Home.
        if (available) runCatching { activity.setPictureInPictureParams(params(content ?: NOTHING)) }
    }

    private fun params(content: PipContent): PictureInPictureParams = PictureInPictureParams.Builder()
        .setAspectRatio(Rational(content.width, content.height))
        .setActions(content.buttons.map(::remoteAction))
        .setSourceRectHint(video)
        .apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setAutoEnterEnabled(content.autoEnter)
                setSeamlessResizeEnabled(true)
            }
        }
        .build()

    private fun remoteAction(button: PipButton): RemoteAction {
        val action = button.action
        val label = activity.getString(action.label)
        val intent = Intent(INTENT).setPackage(activity.packageName).putExtra(EXTRA, action.ordinal)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return RemoteAction(
            Icon.createWithResource(activity, action.icon),
            label,
            label,
            PendingIntent.getBroadcast(activity, action.ordinal, intent, flags),
        ).apply { isEnabled = button.enabled }
    }

    @Suppress("DEPRECATION") // unsafeCheckOpNoThrow needs Android 10.
    private fun allowed(): Boolean = activity.getSystemService(AppOpsManager::class.java)
        .checkOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, Process.myUid(), activity.packageName) == AppOpsManager.MODE_ALLOWED

    private companion object {
        const val INTENT = "com.replaybox.PIP_ACTION"
        const val EXTRA = "action"
        val NOTHING = PipContent(emptyList(), autoEnter = false)
    }
}

/** Null on the box. */
internal val LocalPip = staticCompositionLocalOf<PipWindow?> { null }

/** What the player on screen shows in the window and answers to it, for as long as it is composed. */
@Composable
internal fun PipPlayer(content: PipContent, onAction: (PipAction) -> Unit) {
    val pip = LocalPip.current ?: return
    val act by rememberUpdatedState(onAction)
    LaunchedEffect(pip, content) { pip.show(content) { act(it) } }
    DisposableEffect(pip) { onDispose { pip.show(null, null) } }
}
