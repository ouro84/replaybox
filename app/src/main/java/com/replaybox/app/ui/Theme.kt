package com.replaybox.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil

/**
 * Replaybox design tokens: the streaming standard, tuned for a 55" TV at
 * 3 m in a dim room (PRODUCT.md). The Bbox renders 960x540 dp (320 dpi), so
 * 1 dp = 2 px on the 1080p panel. Contrast on [Rb.ground]: text 17.3:1,
 * textSecondary 10.2:1, textTertiary 7.5:1 (AAA). textTertiary stays on the
 * ground only (6.8:1 on surface). Focus white and the amber accent exceed
 * 3:1 against every surface and track they sit on.
 */
object Rb {
    // Ground and tonal surfaces, cool near-black (never pure black: OLED smear, harsh edges).
    val ground = Color(0xFF0E1013)
    val surface = Color(0xFF181B20)
    val surfaceRaised = Color(0xFF262A31)
    val track = Color(0xFF3A3F48)

    // Text.
    val text = Color(0xFFF3F4F6)
    val textSecondary = Color(0xFFB8BEC8)
    val textTertiary = Color(0xFF9CA3AE)

    /** Focus is white: outline + scale, never colour alone. */
    val focus = Color(0xFFFFFFFF)
    val onFocus = Color(0xFF0E1013)

    /** The single accent: Progression and the current nav destination, nothing else. */
    val accent = Color(0xFFF2B544)

    val error = Color(0xFFFF9C8F)

    /**
     * Profil avatar plates (DESIGN.md « Avatar »), indexed by Profile.colorIndex: deep, low-chroma,
     * never amber (One Amber Rule) nor coral (error). Paper White initial on each: Bleu nuit 8.1:1,
     * Sarcelle 6.9:1, Indigo 8.4:1, Prune 8.3:1, Mousse 7.0:1.
     */
    val avatars = listOf(
        Color(0xFF2F4A73),
        Color(0xFF275C5A),
        Color(0xFF4A3F78),
        Color(0xFF6B3757),
        Color(0xFF46592F),
    )

    // Geometry (dp). Overscan-safe insets are 5 % of 960x540 on a TV; phones and tablets
    // have no overscan and take smaller margins (LocalInsets, mobile milestone PR iii).
    val safeHorizontal: Dp
        @Composable @ReadOnlyComposable get() = LocalInsets.current.horizontal
    /** The status bar's height included, where it shows. */
    val safeTop: Dp
        @Composable @ReadOnlyComposable get() = LocalInsets.current.top
    val safeBottom: Dp
        @Composable @ReadOnlyComposable get() = LocalInsets.current.bottom
    /** Collapsed rail width: 72 dp on the box, wider on mobile so items reach 48 real dp ([LocalRail]). */
    val railCollapsed: Dp
        @Composable @ReadOnlyComposable get() = LocalRail.current.width
    val railExpanded = 232.dp
    /** Text column start: 104 dp on the box, pushed right of the wider mobile rail ([LocalRail]). */
    val contentStart: Dp
        @Composable @ReadOnlyComposable get() = LocalRail.current.contentStart
    /** On the box, equals the rail gutter: the card before the focused one scrolls fully off. */
    val cardGap: Dp
        @Composable @ReadOnlyComposable get() = LocalInsets.current.cardGap
    val focusOutline = 3.dp
    const val FOCUS_SCALE = 1.1f
    const val BUTTON_FOCUS_SCALE = 1.06f

    val cardShape = RoundedCornerShape(10.dp)
    val buttonShape = RoundedCornerShape(8.dp)
    val pillShape = RoundedCornerShape(50)

    // Motion (ms). Compose scales these with the system animator setting.
    const val FOCUS_MS = 200
    const val BACKDROP_MS = 300
}

/**
 * Screen-edge margins: the TV overscan-safe ones, or the smaller mobile ones. [statusBar] is the
 * height of the visible status bar, already in [top], and [navigationBar] of Android's own bar at
 * the bottom, already in [bottom]. [gutter] is the start padding of the rails
 * inside their column and [cardGap] the space between two cards.
 */
data class Insets(
    val horizontal: Dp,
    val top: Dp,
    val bottom: Dp,
    val statusBar: Dp = 0.dp,
    val navigationBar: Dp = 0.dp,
    val gutter: Dp = 20.dp,
    val cardGap: Dp = 20.dp,
) {
    companion object {
        /** [statusBar] and [navigationBar] are the heights of the bars Android shows: 0 when hidden. */
        fun of(layout: LayoutClass, statusBar: Dp, navigationBar: Dp): Insets = when (layout) {
            LayoutClass.TV -> TvInsets
            LayoutClass.TABLET, LayoutClass.COMPACT ->
                MobileInsets.copy(top = MobileInsets.top + statusBar, bottom = MobileInsets.bottom + navigationBar, statusBar = statusBar, navigationBar = navigationBar)
            LayoutClass.PORTRAIT ->
                Insets(
                    horizontal = 16.dp,
                    top = statusBar,
                    bottom = 16.dp + navigationBar,
                    statusBar = statusBar,
                    navigationBar = navigationBar,
                    gutter = 16.dp,
                    cardGap = 12.dp,
                )
        }
    }
}

val TvInsets = Insets(48.dp, 27.dp, 27.dp)
val MobileInsets = Insets(24.dp, 16.dp, 16.dp)
val LocalInsets = staticCompositionLocalOf { TvInsets }

/**
 * Collapsed nav rail geometry: [item] is the pill height (and the back-arrow slot), [icon] the
 * glyph inside it, [width] the collapsed rail (items keep a 12 dp inset on both sides), [itemsTop]
 * the offset of the first destination below [Rb.safeTop], [contentStart] the text column.
 */
data class RailMetrics(val item: Dp, val icon: Dp, val width: Dp, val itemsTop: Dp, val contentStart: Dp) {
    /**
     * Start padding of the icon inside its pill: centres it in the collapsed pill, which is [item]
     * wide (the rail minus its 12 dp insets). 12 dp on the box (24 in 48); labels follow it when expanded.
     */
    val iconStart: Dp get() = (item - icon) / 2

    /**
     * Top padding of the rail below [Rb.safeTop]: the back slot (one item + [GAP]) comes out
     * of [itemsTop], so the destinations sit at the same height with or without it, whatever [gap]
     * the stack uses.
     */
    fun topPadding(showBack: Boolean, gap: Dp = GAP, slot: Dp = item): Dp = itemsTop - (item + GAP) + if (showBack) 0.dp else slot + gap

    /**
     * Space between the items when [slots] of them (destinations, back slot, avatar) share [room]:
     * [GAP], less when they would not fit. Never below 0: the rail then scrolls (mobile only).
     */
    fun gap(slots: Int, room: Dp): Dp = ((room - item * slots) / (slots - 1)).coerceIn(0.dp, GAP)

    /**
     * Height of an item when [slots] of them share [room]: [item], or down to five sixths of it (at least
     * 40 real dp, as wide as ever) when even without a gap they would not fit. Mobile only.
     */
    fun slot(slots: Int, room: Dp): Dp = (room / slots).coerceIn(item * 5 / 6, item)

    companion object {
        /** Material minimum touch target, in real (unscaled) dp. */
        const val MIN_TOUCH_DP = 48f

        /** The box: DESIGN.md « Navigation (nav rail) », unchanged. */
        val Tv = RailMetrics(item = 48.dp, icon = 24.dp, width = 72.dp, itemsTop = 72.dp, contentStart = 104.dp)

        /** Space between rail items (DESIGN.md spacing rail-stack). */
        val GAP = 8.dp

        /** Inset of the items on both sides of the collapsed rail. */
        val INSET = 12.dp

        private const val GRID_DP = 8
        private const val CONTENT_GAP_DP = 32

        /**
         * Mobile rail on a canvas drawn at [scale] (CompactCanvas.scale on a landscape phone, 1 on
         * a tablet). Decided with impeccable against DESIGN.md « Navigation » (2026-11-11):
         * - item: the canvas dp that land on [MIN_TOUCH_DP] real dp (48 / scale), rounded up to the
         *   8 dp grid, never below the TV pill (48 dp);
         * - icon: half the item, the TV ratio (24 in 48), so the glyph stays near the Material
         *   24 dp icon in real dp (24-26) while the pill clears the touch minimum;
         * - width: item + 2 × 12 dp inset, as on the TV;
         * - itemsTop: item + 8 dp (rail-stack), so the back arrow above Accueil is one more slot of
         *   the same stack;
         * - contentStart: width + 32 dp, the TV gap (104 = 72 + 32), so the column clip at
         *   contentStart − gutter stays 12 dp clear of the rail.
         * Pixel 7 landscape reports screenHeightDp 383 (scale 0.709, the hidden status bar is still
         * subtracted): item 72 (51 real dp, 134 px), icon 36, width 96, itemsTop 80, contentStart 128.
         * At the full 411 dp (scale 0.761): 64 / 32 / 88 / 72 / 120. Smallest compact window
         * (320 dp, scale 0.593): 88 / 44 / 112 / 96 / 144.
         * Tablet (scale 1): 48 / 24 / 72 / 56 / 104.
         */
        fun mobile(scale: Float): RailMetrics {
            val needed = ceil(MIN_TOUCH_DP / scale / GRID_DP).toInt() * GRID_DP
            val item = maxOf(Tv.item.value.toInt(), needed)
            val width = item.dp + INSET * 2
            return RailMetrics(
                item = item.dp,
                icon = (item / 2).dp,
                width = width,
                itemsTop = item.dp + GAP,
                contentStart = width + CONTENT_GAP_DP.dp,
            )
        }

        /** No rail (the bottom bar replaces it): the text column starts on the 16 dp margin. */
        val Portrait = RailMetrics(item = 48.dp, icon = 24.dp, width = 0.dp, itemsTop = 56.dp, contentStart = 16.dp)

        /** [Tv] on the box, [mobile] at the compact canvas scale on a landscape phone, at 1 on a tablet. */
        fun of(layout: LayoutClass, heightDp: Int): RailMetrics = when (layout) {
            LayoutClass.TV -> Tv
            LayoutClass.COMPACT -> RailMetrics.mobile(CompactCanvas.scale(heightDp))
            LayoutClass.TABLET -> RailMetrics.mobile(1f)
            LayoutClass.PORTRAIT -> Portrait
        }
    }
}

val LocalRail = staticCompositionLocalOf { RailMetrics.Tv }

/** A type scale in sp; the floor is 14 sp everywhere (DESIGN.md « Typography »). */
@Immutable
data class TypeScale(
    val display: TextStyle,
    /** Long titles: two lines at this size instead of one truncated display line. */
    val displayCompact: TextStyle,
    val railTitle: TextStyle,
    val body: TextStyle,
    val bodyStrong: TextStyle,
    val meta: TextStyle,
    val cardTitle: TextStyle,
    val label: TextStyle,
) {
    companion object {
        /** Body 18 sp, for a TV seen from 3 m (PRODUCT.md); landscape mobile keeps it. */
        val Tv = TypeScale(
            display = TextStyle(fontSize = 40.sp, lineHeight = 46.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
            displayCompact = TextStyle(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
            railTitle = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium),
            body = TextStyle(fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.Normal),
            bodyStrong = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium),
            meta = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal),
            cardTitle = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
            label = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal),
        )

        /** One step down for a phone in the hand (DESIGN.md « Portrait (mobile) »): one title size. */
        val Portrait = TextStyle(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp).let { title ->
            TypeScale(
                display = title,
                displayCompact = title,
                railTitle = Tv.railTitle,
                body = TextStyle(fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Normal),
                bodyStrong = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
                meta = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal),
                cardTitle = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
                label = Tv.label,
            )
        }

        fun of(layout: LayoutClass): TypeScale = if (layout == LayoutClass.PORTRAIT) Portrait else Tv
    }
}

val LocalTypeScale = staticCompositionLocalOf { TypeScale.Tv }

/** The window's [TypeScale]. */
object RbType {
    val display: TextStyle
        @Composable @ReadOnlyComposable get() = LocalTypeScale.current.display
    val displayCompact: TextStyle
        @Composable @ReadOnlyComposable get() = LocalTypeScale.current.displayCompact
    val railTitle: TextStyle
        @Composable @ReadOnlyComposable get() = LocalTypeScale.current.railTitle
    val body: TextStyle
        @Composable @ReadOnlyComposable get() = LocalTypeScale.current.body
    val bodyStrong: TextStyle
        @Composable @ReadOnlyComposable get() = LocalTypeScale.current.bodyStrong
    val meta: TextStyle
        @Composable @ReadOnlyComposable get() = LocalTypeScale.current.meta
    val cardTitle: TextStyle
        @Composable @ReadOnlyComposable get() = LocalTypeScale.current.cardTitle
    val label: TextStyle
        @Composable @ReadOnlyComposable get() = LocalTypeScale.current.label
}

private val DarkColors = darkColorScheme(
    primary = Rb.focus,
    onPrimary = Rb.onFocus,
    background = Rb.ground,
    onBackground = Rb.text,
    surface = Rb.surface,
    onSurface = Rb.text,
    surfaceVariant = Rb.surfaceRaised,
    onSurfaceVariant = Rb.textSecondary,
    secondary = Rb.accent,
    error = Rb.error,
)

private val RbTypography = Typography(
    headlineLarge = TypeScale.Tv.display,
    headlineMedium = TypeScale.Tv.display.copy(fontSize = 32.sp, lineHeight = 38.sp),
    headlineSmall = TypeScale.Tv.railTitle.copy(fontSize = 24.sp, lineHeight = 30.sp),
    titleLarge = TypeScale.Tv.railTitle,
    titleMedium = TypeScale.Tv.bodyStrong,
    bodyLarge = TypeScale.Tv.body,
    bodyMedium = TypeScale.Tv.meta,
    bodySmall = TypeScale.Tv.label,
    labelLarge = TypeScale.Tv.bodyStrong,
    labelMedium = TypeScale.Tv.meta,
    labelSmall = TypeScale.Tv.label,
)

@Composable
fun ReplayboxTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColors,
        typography = RbTypography,
        content = content,
    )
}

@Composable
fun ReplayboxThemeSurface(content: @Composable () -> Unit) {
    ReplayboxTheme {
        // No Material Surface sits under the screens, so the default content
        // colour (black) would leak into every Text that does not set one.
        CompositionLocalProvider(LocalContentColor provides Rb.text) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Rb.ground),
            ) { content() }
        }
    }
}
