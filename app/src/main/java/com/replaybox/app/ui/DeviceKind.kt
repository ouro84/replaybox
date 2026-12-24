package com.replaybox.app.ui

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.width
import android.content.res.Configuration
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

/**
 * One APK for the box and for phones/tablets (mobile milestone, 2026-11-10). Every touch
 * behaviour is gated on [LocalMobile]; on a TV it is false and the D-pad paths run unchanged.
 */
object DeviceKind {

    /** Mobile is anything the system does not report as a television. */
    fun isMobile(uiModeType: Int): Boolean = uiModeType != Configuration.UI_MODE_TYPE_TELEVISION

    /** A window taller than wide: a phone or tablet held upright, or a split screen. */
    fun isPortraitWindow(widthDp: Int, heightDp: Int): Boolean = heightDp > widthDp
}

/**
 * Layout of the window: the box keeps the TV layout; a tablet keeps it without overscan margins,
 * upright too; a landscape phone (height < 480 dp) gets the compact canvas; a phone held upright
 * gets the portrait layout (DESIGN.md « Portrait (mobile) »). A narrow window wider than tall (split
 * screen, very small phone) is no portrait: a full-width video would leave no room under it.
 */
enum class LayoutClass {
    TV, TABLET, COMPACT, PORTRAIT;

    companion object {
        const val COMPACT_MAX_HEIGHT_DP = 480
        const val PORTRAIT_MAX_WIDTH_DP = 600

        fun of(mobile: Boolean, widthDp: Int, heightDp: Int): LayoutClass = when {
            !mobile -> TV
            // 0 is Configuration.SCREEN_WIDTH_DP_UNDEFINED.
            widthDp in 1 until PORTRAIT_MAX_WIDTH_DP && DeviceKind.isPortraitWindow(widthDp, heightDp) -> PORTRAIT
            // 0 is Configuration.SCREEN_HEIGHT_DP_UNDEFINED: never scale by it.
            heightDp in 1 until COMPACT_MAX_HEIGHT_DP -> COMPACT
            else -> TABLET
        }
    }
}

/**
 * Compact class: the TV composition drawn on a 540 dp-tall canvas (the Bbox's 960x540 dp design
 * canvas), so nothing is redesigned per screen. Text lands at [TEXT_FACTOR] of its TV size.
 */
object CompactCanvas {
    const val HEIGHT_DP = 540
    const val TEXT_FACTOR = 0.9f

    /** Density factor that maps the window height onto the canvas; never enlarges. */
    fun scale(heightDp: Int): Float = minOf(1f, heightDp.toFloat() / HEIGHT_DP)

    /** Font scale under the scaled density, keeping the viewer's own [systemFontScale]. */
    fun fontScale(systemFontScale: Float, heightDp: Int): Float = systemFontScale * TEXT_FACTOR / scale(heightDp)

    /** How much bigger text is, in canvas dp, than on the TV: fixed-width text boxes grow by it. */
    fun textRatio(heightDp: Int): Float = TEXT_FACTOR / scale(heightDp)

    /** The density the screens see: scaled on compact, [system] itself (same instance) elsewhere. */
    fun density(system: Density, layout: LayoutClass, heightDp: Int): Density =
        if (layout != LayoutClass.COMPACT) {
            system
        } else {
            Density(density = system.density * scale(heightDp), fontScale = fontScale(system.fontScale, heightDp))
        }

    /**
     * Canvas dp that land on [realDp] physical dp: [realDp] / [scale] on compact, [realDp]
     * itself elsewhere (box and tablet draw at the system density). A touch target sized with
     * it, rounded up, keeps its real size on the scaled canvas.
     */
    fun canvasDp(realDp: Float, layout: LayoutClass, heightDp: Int): Float =
        if (layout != LayoutClass.COMPACT) realDp else realDp / scale(heightDp)

    /** [textRatio] on compact, 1 elsewhere (box and tablet: text boxes unchanged). */
    fun textRatio(layout: LayoutClass, heightDp: Int): Float =
        if (layout != LayoutClass.COMPACT) 1f else textRatio(heightDp)
}

/** The window's [LayoutClass]. Provided once by MainActivity. */
val LocalLayoutClass = staticCompositionLocalOf { LayoutClass.TV }

/** A phone held upright: the bottom bar, real dp and one column (DESIGN.md « Portrait (mobile) »). */
val isPortraitLayout: Boolean
    @Composable @ReadOnlyComposable get() = LocalLayoutClass.current == LayoutClass.PORTRAIT

/** A phone or tablet window taller than wide: Android's bars show, and the player is framed. Never the box. */
val LocalUpright = staticCompositionLocalOf { false }

/** [CompactCanvas.textRatio] on the compact canvas, 1 elsewhere (box, tablet, portrait: unchanged). */
val LocalTextRatio = staticCompositionLocalOf { 1f }

/** Height of the canvas the screens draw on, in its own dp: 540 on the compact class, else the window's. */
@Composable
internal fun canvasHeight(): Dp {
    val heightDp = LocalConfiguration.current.screenHeightDp
    return (if (LocalLayoutClass.current == LayoutClass.COMPACT) CompactCanvas.HEIGHT_DP else heightDp).dp
}

/** 48 real dp in canvas dp, rounded up: the smallest height of a touch target on mobile. */
@Composable
internal fun touchTarget(): Dp =
    ceil(CompactCanvas.canvasDp(RailMetrics.MIN_TOUCH_DP, LocalLayoutClass.current, LocalConfiguration.current.screenHeightDp)).dp

/** A fixed width sized for TV text, grown on the compact canvas so its text still fits. */
@Composable
fun Modifier.textWidth(width: Dp): Modifier {
    val ratio = LocalTextRatio.current
    return width(if (ratio == 1f) width else width * ratio)
}

/** True on phones and tablets, false on the box. Provided once by MainActivity. */
val LocalMobile: ProvidableCompositionLocal<Boolean> = staticCompositionLocalOf { false }

/** Scrolls by touch on mobile; on the box the screen stays a plain column, as before. */
@Composable
fun Modifier.mobileVerticalScroll(state: ScrollState = rememberScrollState()): Modifier =
    if (LocalMobile.current) verticalScroll(state) else this

/**
 * A row of fixed-size buttons that may not fit a narrow mobile window (split screen narrower
 * than 16:9) scrolls sideways there instead of squeezing its last buttons; unchanged on the box.
 */
@Composable
fun Modifier.mobileHorizontalScroll(): Modifier =
    if (LocalMobile.current) horizontalScroll(rememberScrollState()) else this

/**
 * Drag and fling on mobile for a TV lazy list or grid ([state] is its TvLazyListState or
 * TvLazyGridState). tv-foundation 1.0.0-alpha07 has no pointer input of its own: its
 * `userScrollEnabled` (true by default) drives focus scrolling and must stay untouched on the box.
 */
@Composable
fun Modifier.touchScroll(state: ScrollableState, orientation: Orientation): Modifier =
    if (LocalMobile.current) scrollable(state, orientation, reverseDirection = true) else this
