package com.replaybox.app.ui

import android.content.pm.ActivityInfo
import android.provider.Settings
import android.view.OrientationEventListener
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/** How a phone or tablet is held, told by its sensor. */
enum class Posture {
    UPRIGHT, SIDEWAYS;

    companion object {
        /** Degrees either side of a posture that still count as it: between two, nothing changes. */
        private const val TOLERANCE = 30

        /**
         * [degrees] from the device's natural orientation ([OrientationEventListener]), which is
         * upright on a phone and sideways on most tablets ([naturalUpright]). Null lying flat, or
         * between two postures.
         */
        fun of(degrees: Int, naturalUpright: Boolean): Posture? {
            if (degrees < 0) return null
            val fromAxis = degrees % 180
            val natural = fromAxis <= TOLERANCE || fromAxis >= 180 - TOLERANCE
            val turned = fromAxis in (90 - TOLERANCE)..(90 + TOLERANCE)
            return when {
                natural -> if (naturalUpright) UPRIGHT else SIDEWAYS
                turned -> if (naturalUpright) SIDEWAYS else UPRIGHT
                else -> null
            }
        }
    }
}

/**
 * « Plein écran » (DESIGN.md « Portrait (mobile) »): the button turns the player to landscape even
 * under a rotation lock. Out of it by Back or the arrow, or by standing the phone up again when the
 * system rotates by itself. Held above the player: Épisode suivant keeps it.
 */
@Stable
class FullScreen {
    /** What the window is held to; [NONE] follows the system. */
    enum class Hold { NONE, LANDSCAPE, UPRIGHT }

    var hold by mutableStateOf(Hold.NONE)
        private set

    /** The viewer asked for it with the button. */
    val asked: Boolean get() = hold == Hold.LANDSCAPE

    /** The phone was turned sideways since: standing it up then means « out ». */
    private var turned = false

    fun enter() {
        turned = false
        hold = Hold.LANDSCAPE
    }

    /**
     * Back to upright. With [autoRotate] the window is held upright until the phone is: released at
     * once, one still held sideways would stay in landscape.
     */
    fun leave(autoRotate: Boolean) {
        hold = if (autoRotate) Hold.UPRIGHT else Hold.NONE
    }

    /**
     * The video goes to the picture-in-picture window. When the system rotates by itself, the way
     * back follows how the phone is held then; under a rotation lock, it is the full screen left.
     */
    fun onPip() {
        turned = true
    }

    /** The player is left: the app follows the phone again. */
    fun reset() {
        hold = Hold.NONE
    }

    fun onPosture(posture: Posture, autoRotate: Boolean) {
        when (hold) {
            Hold.NONE -> Unit
            Hold.LANDSCAPE -> when (posture) {
                Posture.SIDEWAYS -> turned = true
                Posture.UPRIGHT -> if (turned && autoRotate) hold = Hold.NONE
            }
            Hold.UPRIGHT -> if (posture == Posture.UPRIGHT || !autoRotate) hold = Hold.NONE
        }
    }
}

/** Which way the window turns (DESIGN.md « Portrait (mobile) »). */
internal object ScreenRotation {
    /**
     * The box never leaves landscape. A phone or tablet follows the system's rotation and its lock,
     * but in « Plein écran » ([hold]).
     */
    fun of(mobile: Boolean, hold: FullScreen.Hold): Int = when {
        !mobile || hold == FullScreen.Hold.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        hold == FullScreen.Hold.UPRIGHT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
}

/** Whether the system turns the screen by itself (« Rotation automatique »). */
internal fun autoRotate(context: android.content.Context): Boolean =
    Settings.System.getInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1

/** Tells [fullScreen] how the phone is held, only while that matters: the sensor costs battery. */
@Composable
internal fun FollowPosture(fullScreen: FullScreen, naturalUpright: () -> Boolean) {
    val context = LocalContext.current
    val held = fullScreen.hold != FullScreen.Hold.NONE
    DisposableEffect(held) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(degrees: Int) {
                Posture.of(degrees, naturalUpright())?.let { fullScreen.onPosture(it, autoRotate(context)) }
            }
        }
        if (held && listener.canDetectOrientation()) listener.enable()
        onDispose { listener.disable() }
    }
}
