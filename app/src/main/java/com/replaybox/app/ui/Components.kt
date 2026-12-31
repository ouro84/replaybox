package com.replaybox.app.ui

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.replaybox.R
import com.replaybox.core.model.Show

// Building blocks shared by Home and the Programme page (DESIGN.md components).

/** Inner gutter between the content column edge and the rails, wide enough that
 * a focused card's scale and ring are never clipped by its row. */
internal val GUTTER: Dp
    @Composable @ReadOnlyComposable get() = LocalInsets.current.gutter

/** Width of the 16:9 cards of Home's rails, « À suivre » and « En direct » alike. */
internal val LANDSCAPE_CARD_WIDTH: Dp
    @Composable @ReadOnlyComposable get() = if (isPortraitLayout) 160.dp else 176.dp

/** Between two rows of a poster or live card grid. */
internal val GRID_ROW_GAP: Dp
    @Composable @ReadOnlyComposable get() = if (isPortraitLayout) 20.dp else 28.dp

/** From a card's art to its caption, and from a rail's title to its cards. */
internal val CAPTION_TOP: Dp
    @Composable @ReadOnlyComposable get() = if (isPortraitLayout) 10.dp else 14.dp

/** Remaining time in words ("34 min restantes"); null when the duration is unknown. */
@Composable
internal fun remainingText(remainingSeconds: Long?): String? {
    val seconds = remainingSeconds ?: return null
    return when {
        seconds < 60 -> stringResource(R.string.remaining_under_minute)
        seconds < 3600 -> (seconds / 60).toInt().let { pluralStringResource(R.plurals.remaining_minutes, it, it) }
        else -> stringResource(R.string.remaining_hours, (seconds / 3600).toInt(), ((seconds % 3600) / 60).toInt())
    }
}

/** 4 dp Progression pill: [fill] over the track. Never shown without words beside it. */
@Composable
internal fun ProgressBar(ratio: Float, width: Dp, modifier: Modifier = Modifier, fill: Color = Rb.accent) {
    Box(
        modifier
            .width(width)
            .height(4.dp)
            .background(Rb.track, Rb.pillShape),
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(ratio)
                .background(fill, Rb.pillShape),
        )
    }
}

/** Key art anchored top right with the scrims that keep text beside it at AAA. */
@Composable
internal fun Backdrop(url: String?, width: Dp = 640.dp) {
    Box(Modifier.fillMaxSize()) {
        Crossfade(
            targetState = url,
            animationSpec = tween(Rb.BACKDROP_MS),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .width(width)
                .aspectRatio(16f / 9f),
            label = "backdrop",
        ) { target ->
            if (target != null) {
                AsyncImage(
                    model = target,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        // Scrims keep the detail text at AAA contrast over any key art.
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .width(width)
                .aspectRatio(16f / 9f)
                .background(
                    Brush.horizontalGradient(
                        0f to Rb.ground,
                        0.3f to Rb.ground.copy(alpha = 0.92f),
                        0.55f to Rb.ground.copy(alpha = 0.6f),
                        0.85f to Rb.ground.copy(alpha = 0.1f),
                        1f to Color.Transparent,
                    ),
                ),
        )
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .width(width)
                .aspectRatio(16f / 9f)
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.55f to Rb.ground.copy(alpha = 0.35f),
                        1f to Rb.ground,
                    ),
                ),
        )
    }
}

/**
 * Panel button: raised slate at rest, white fill and 1.06 lift on focus. In a [cell], [primary] rests
 * in the white fill, since no focus points at it (one per screen at most).
 */
@Composable
internal fun PanelButton(
    label: String,
    icon: ImageVector?,
    requester: FocusRequester,
    onFocused: () -> Unit = {},
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    /** As wide as its cell, or a chip of a touch panel: 48 dp tall, label centred. Always in portrait. */
    cell: Boolean = isPortraitLayout,
    inset: Dp = if (cell) 12.dp else 20.dp,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (isFocused) Rb.BUTTON_FOCUS_SCALE else 1f, tween(Rb.FOCUS_MS), label = "btn")
    val white = isFocused || (primary && cell)
    Row(
        modifier = modifier
            .scale(scale)
            .focusRequester(requester)
            .onFocusChanged {
                isFocused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .tvClickable(onClick)
            .background(if (white) Rb.focus else Rb.surfaceRaised, Rb.buttonShape)
            .height(if (cell) 48.dp else 44.dp)
            .padding(horizontal = inset),
        horizontalArrangement = if (cell) Arrangement.Center else Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val color = if (white) Rb.onFocus else Rb.text
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(label, style = RbType.bodyStrong, color = color, maxLines = 1)
    }
}

/**
 * What a panel button asks of a shared row, as a weight: by the length of its label, so that a long
 * one holds beside a short one on a 360 dp phone.
 */
@OptIn(ExperimentalTextApi::class)
@Composable
internal fun labelWeight(label: String, inset: Dp = 12.dp, icon: Boolean = false): Float {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = RbType.bodyStrong
    return remember(label, density, style, inset, icon) {
        val text = with(density) { measurer.measure(AnnotatedString(label), style, maxLines = 1).size.width.toDp() }
        (text + inset * 2 + if (icon) 32.dp else 0.dp).value
    }
}

/**
 * D-pad target with exactly one focus node and no Material indication.
 * `focusable()` + `clickable()` made two nodes: OK moved focus to the inner
 * one, which onFocusChanged above it never saw (white fill lost) and whose
 * ripple drew a grey rectangle. Focus visuals are ours (DESIGN.md).
 * [onLongClick] is for touch: a long-press on mobile opens what MENU opens on the box.
 */
internal fun Modifier.tvClickable(onClick: () -> Unit): Modifier = tvClickable(onClick = onClick, onLongClick = null)

/** [tvClickable] with a long-press; [onLongClick] null keeps the plain click (always on the box). */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal fun Modifier.tvClickable(onClick: () -> Unit, onLongClick: (() -> Unit)?): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    if (onLongClick == null) {
        clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
    } else {
        // Mobile only (callers pass null on the box): a long-press does what MENU does.
        combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            onLongClick = onLongClick,
            onClick = onClick,
        )
    }
}

/** Card lift: 1.1 while focused (The Lift Is Focus Rule). */
@Composable
internal fun focusScale(focused: Boolean): Float {
    val scale by animateFloatAsState(if (focused) Rb.FOCUS_SCALE else 1f, tween(Rb.FOCUS_MS), label = "card")
    return scale
}

/**
 * Focus ring drawn outside the art with a gap (never over the artwork or the
 * Progression bar), then the art clipped to the card shape.
 */
internal fun Modifier.cardFocus(focused: Boolean): Modifier =
    this
        .focusRing(focused, CARD_RADIUS)
        .clip(Rb.cardShape)

/**
 * The white focus ring, 3 dp outside an element whose corner radius is
 * [radius], kept concentric (The Concentric Ring Rule). Draws nothing at rest.
 */
internal fun Modifier.focusRing(focused: Boolean, radius: Dp): Modifier =
    drawWithContent {
        drawContent()
        if (focused) {
            val stroke = Rb.focusOutline.toPx()
            val reach = FOCUS_GAP.toPx() + stroke / 2
            drawRoundRect(
                color = Rb.focus,
                topLeft = Offset(-reach, -reach),
                size = Size(size.width + 2 * reach, size.height + 2 * reach),
                cornerRadius = CornerRadius(radius.toPx() + reach),
                style = Stroke(width = stroke),
            )
        }
    }

private val FOCUS_GAP = 3.dp
private val CARD_RADIUS = 10.dp

/** Key art, or a flat plate carrying the title when the Chaîne ships none. */
@Composable
internal fun Artwork(url: String?, fallback: String) {
    if (url == null) {
        Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.BottomStart) {
            Text(fallback, style = RbType.cardTitle, color = Rb.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        return
    }
    AsyncImage(
        model = ImageRequest.Builder(LocalContext.current).data(url).crossfade(Rb.FOCUS_MS).build(),
        contentDescription = fallback,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
    )
}

/** Shown only past this delay, so quick loads never flash a spinner (Round 8 Q3). */
internal const val LOADING_DELAY_MS = 500L

/** The one loading indicator: a 48 dp Paper White ring, no text. */
@Composable
internal fun LoadingRing(modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(LOADING_DELAY_MS)
        visible = true
    }
    if (visible) {
        androidx.compose.material3.CircularProgressIndicator(
            modifier = modifier.size(48.dp),
            color = Rb.text,
            strokeWidth = 4.dp,
        )
    }
}

/** Six 3:4 posters of ~118 dp fill the 808 dp between the content start and the safe edge; three on a phone held upright. */
internal val POSTER_GRID_COLUMNS: Int
    @Composable @ReadOnlyComposable get() = if (isPortraitLayout) 3 else 6

/**
 * Captioned poster of the Search results and « Tout voir » grids: 3:4 art with the Home card
 * focus, then the title (Card Title, 2 lines) and « Chaîne · Genre » (Meta Mist) 14 dp below.
 * [channel] is null when the cache does not know the Chaîne (never guessed).
 */
@Composable
internal fun PosterCaptionCard(
    show: Show,
    channel: String?,
    focusRequesters: List<FocusRequester>,
    onFocused: () -> Unit = {},
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale = focusScale(focused)
    Column(
        modifier = modifier
            .then(focusRequesters.fold(Modifier as Modifier) { acc, requester -> acc.focusRequester(requester) })
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .tvClickable(onClick),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .scale(scale)
                .aspectRatio(3f / 4f)
                .cardFocus(focused)
                .background(Rb.surface),
        ) {
            Artwork(url = show.posterUrl, fallback = show.title)
        }
        Text(
            text = show.title,
            style = RbType.cardTitle,
            color = Rb.text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = CAPTION_TOP),
        )
        val meta = listOfNotNull(channel, show.genres.firstOrNull()?.genreLabel()).joinToString(" · ")
        if (meta.isNotEmpty()) {
            Text(
                text = meta,
                style = RbType.meta,
                color = Rb.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
