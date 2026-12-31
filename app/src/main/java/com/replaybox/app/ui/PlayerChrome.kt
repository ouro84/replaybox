package com.replaybox.app.ui

import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.toAndroidRect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.material.icons.materialPath
import androidx.compose.material.icons.materialIcon
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import com.replaybox.R

// What the replay player and the Direct player share on screen (DESIGN.md « Player »).

/**
 * The video and its captions, without Media3's controller: Compose draws the controls. [player] is
 * null while no Flux plays. [onView] gives the view, for the captions.
 */
@Composable
internal fun PlayerVideo(player: Player?, style: SubtitleStyle, keepScreenOn: Boolean, onView: (PlayerView) -> Unit) {
    val pip = LocalPip.current
    AndroidView(
        modifier = Modifier.fillMaxSize().then(if (pip == null) Modifier else Modifier.onGloballyPositioned { pip.onVideo(it.boundsInWindow().toAndroidRect()) }),
        factory = { viewContext ->
            PlayerView(viewContext).apply {
                this.player = player
                // Compose draws the controls; the view only renders video and captions.
                useController = false
                subtitleView?.applyStyle(style)
                isFocusable = false
                descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                onView(this)
            }
        },
        // The box sleeps after screen_off_timeout without a key press (Bbox: 4 h).
        // Hold the screen on while the video plays; paused or ended, it may sleep.
        update = { view ->
            // The Direct changes player under the same view; replay keeps its own.
            view.player = player
            view.keepScreenOn = keepScreenOn
        },
    )
}

/** Lifts the caption layer by [share] of its height, so no cue sits under an overlay. */
internal fun PlayerView.liftCaptions(share: Float) {
    subtitleView?.let { captions ->
        captions.animate()
            .translationY(-captions.height * share)
            .setDuration(Rb.FOCUS_MS.toLong())
            .start()
    }
}

/** Share of the screen height the captions rise by while the controls show (panel ≈ 30 %). */
internal const val CAPTIONS_ABOVE_CONTROLS = 0.34f

/** Captions lift while the Options panel is open (taller than the controls). */
internal const val CAPTIONS_ABOVE_OPTIONS = 0.62f

/** The same with « Ce programme » and its note on top, in the Direct. */
internal const val CAPTIONS_ABOVE_LIVE_OFFER = 0.7f

/**
 * « Flux indisponible », or another [headline]: [title] names what was asked, [message] the cause,
 * « Réessayer » takes the focus each time [focusKey] changes.
 */
@Composable
internal fun PlayerErrorPanel(
    title: String,
    message: String,
    focusKey: Any?,
    headline: String = stringResource(R.string.player_error_title),
    /** Under the framed video: its caller sets the margins. */
    framed: Boolean = false,
    /** Without a network: « Téléchargements » beside « Réessayer ». */
    onDownloads: (() -> Unit)? = null,
    onRetry: () -> Unit,
) {
    val retry = remember { FocusRequester() }
    LaunchedEffect(focusKey) { runCatching { retry.requestFocus() } }
    Column(
        modifier = if (framed) {
            Modifier.fillMaxWidth()
        } else {
            Modifier
                .fillMaxSize()
                .padding(start = RailMetrics.Tv.contentStart, end = Rb.safeHorizontal, top = Rb.safeTop + 72.dp)
        },
    ) {
        Text(title, style = RbType.bodyStrong, color = Rb.textSecondary, maxLines = 1)
        Text(
            headline,
            style = RbType.displayCompact,
            color = Rb.text,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            text = message,
            style = RbType.body,
            color = Rb.textSecondary,
            modifier = Modifier.padding(top = 12.dp).textWidth(640.dp),
        )
        Row(Modifier.padding(top = 24.dp), horizontalArrangement = Arrangement.spacedBy(if (framed) 8.dp else 12.dp)) {
            val cell = if (framed) Modifier.weight(1f) else Modifier
            PanelButton(
                label = stringResource(R.string.retry),
                icon = Icons.Filled.Refresh,
                requester = retry,
                modifier = cell,
                primary = onDownloads != null,
                cell = framed,
                onClick = onRetry,
            )
            onDownloads?.let {
                PanelButton(
                    label = stringResource(R.string.downloads_title),
                    icon = null,
                    requester = remember { FocusRequester() },
                    modifier = cell,
                    cell = framed,
                    onClick = it,
                )
            }
        }
    }
}

/**
 * Mobile « Retour » with the controls, while the Flux resolves and on the error page: the rail's
 * back arrow at the same size, on a ground 60 % circle like the seek flash so it reads over any
 * frame. One tap leaves the player; no pressed state.
 */
@Composable
internal fun PlayerBackArrow(onBack: () -> Unit, modifier: Modifier) =
    PlayerCorner(Icons.Filled.ArrowBack, stringResource(R.string.back), onBack, modifier)

/** Mobile « Réduire la vidéo » with the controls, facing the back arrow (DESIGN.md « PiP window »). */
@Composable
internal fun PlayerReduceButton(onReduce: () -> Unit, modifier: Modifier) =
    PlayerCorner(ReduceIcon, stringResource(R.string.player_reduce), onReduce, modifier)

@Composable
private fun PlayerCorner(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier) {
    val rail = LocalRail.current
    Box(
        modifier
            .padding(start = Rb.safeHorizontal, end = Rb.safeHorizontal, top = Rb.safeTop)
            .size(rail.item)
            .background(VideoScrim, CircleShape)
            // No pressed state (DESIGN.md): no square ripple around the circle.
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = Rb.text,
            modifier = Modifier.size(rail.icon),
        )
    }
}

/** A failure in the picture-in-picture window, which has no room for the panel nor its button. */
@Composable
internal fun PipMessage(text: String) {
    Box(Modifier.fillMaxSize().background(Rb.ground).padding(12.dp), contentAlignment = Alignment.Center) {
        Text(text, style = RbType.bodyStrong, color = Rb.text, textAlign = TextAlign.Center)
    }
}

/** Material « Picture in picture alt » (filled): the extended icon set is not a dependency. */
internal val ReduceIcon: ImageVector by lazy {
    materialIcon(name = "Filled.PictureInPictureAlt") {
        // The screen is a frame: its hole and the small video in it.
        materialPath(pathFillType = PathFillType.EvenOdd) {
            moveTo(21f, 3f)
            horizontalLineTo(3f)
            curveToRelative(-1.1f, 0f, -2f, 0.88f, -2f, 1.98f)
            verticalLineTo(19f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
            horizontalLineToRelative(18f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
            verticalLineTo(4.98f)
            curveTo(23f, 3.88f, 22.1f, 3f, 21f, 3f)
            close()
            moveTo(21f, 19.02f)
            horizontalLineTo(3f)
            verticalLineTo(4.97f)
            horizontalLineToRelative(18f)
            close()
            moveTo(19f, 11f)
            horizontalLineToRelative(-8f)
            verticalLineToRelative(6f)
            horizontalLineToRelative(8f)
            close()
        }
    }
}

/** Ground at 60 %: the seek flash, the back arrow and the centre glyph read over any frame. */
internal val VideoScrim = Rb.ground.copy(alpha = 0.6f)

/**
 * The last press on the video, recorded as it happens: the farthest it moved from where it went
 * down, and how long it has been held. Plain fields, not state: read only in the tap callbacks.
 */
internal class PressTrack {
    private var start = Offset.Zero
    private var downAt = 0L
    var movedPx = 0f
        private set
    var heldMs = 0L
        private set

    /** The press before this one: the first of a double-tap, read while the second is the last press. */
    var firstMovedPx = 0f
        private set
    var firstHeldMs = 0L
        private set

    fun down(position: Offset, uptimeMs: Long) {
        firstMovedPx = movedPx
        firstHeldMs = heldMs
        start = position
        downAt = uptimeMs
        movedPx = 0f
        heldMs = 0L
    }

    fun move(position: Offset, uptimeMs: Long) {
        movedPx = maxOf(movedPx, (position - start).getDistance())
        heldMs = uptimeMs - downAt
    }
}

/** « −10 s » on the left or « +10 s » on the right after a double-tap; nothing otherwise. */
@Composable
internal fun SeekFlash(seek: PlayerTouch.Seek, modifier: Modifier) {
    if (seek == PlayerTouch.Seek.NONE) return
    // The framed video of an upright window is narrow: clear of the centre glyph.
    Box(modifier.padding(horizontal = if (LocalUpright.current) 24.dp else RailMetrics.Tv.contentStart)) {
        Text(
            text = stringResource(if (seek == PlayerTouch.Seek.BACK) R.string.control_back10 else R.string.control_fwd10),
            style = RbType.displayCompact,
            color = Rb.text,
            modifier = Modifier
                .align(if (seek == PlayerTouch.Seek.BACK) Alignment.CenterStart else Alignment.CenterEnd)
                .background(VideoScrim, Rb.pillShape)
                .padding(horizontal = 24.dp, vertical = 12.dp),
        )
    }
}
