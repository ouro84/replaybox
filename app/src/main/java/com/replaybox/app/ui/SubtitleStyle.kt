package com.replaybox.app.ui

import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.Composable
import android.graphics.Color
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import com.replaybox.app.profile.ProfileSettingsStore
import com.replaybox.provider.arte.ArteProvider
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

/**
 * Caption text size, as a fraction of the video height (Media3 SubtitleView).
 * NORMAL is Media3's own default; LARGE and XLARGE are 1.25x and 1.5x.
 */
enum class SubtitleSize(val fraction: Float) {
    NORMAL(0.0533f),
    LARGE(0.0666f),
    XLARGE(0.08f),
}

/** What sits behind the caption text. */
enum class SubtitleBackground { OUTLINE, SEMI, OPAQUE }

/**
 * Subtitle legibility (ROADMAP M4), one per Profile since 1.1.0: replaces the
 * system caption style and the styles embedded in the cues. Default: large
 * text on a semi-opaque band, the household's sofa-distance pick.
 */
data class SubtitleStyle(
    val size: SubtitleSize = SubtitleSize.LARGE,
    val background: SubtitleBackground = SubtitleBackground.SEMI,
) {
    /** ARGB of the band behind the text; 0 means no band. Ground colour, never pure black. */
    val backgroundArgb: Int
        get() = when (background) {
            SubtitleBackground.OUTLINE -> 0
            SubtitleBackground.SEMI -> 0xB30E1013.toInt()
            SubtitleBackground.OPAQUE -> 0xFF0E1013.toInt()
        }

    /** Without a band, the text carries a dark outline to stay readable on bright frames. */
    val outlined: Boolean get() = background == SubtitleBackground.OUTLINE

    companion object {
        fun decode(size: String?, background: String?): SubtitleStyle = SubtitleStyle(
            size = SubtitleSize.values().firstOrNull { it.name == size } ?: SubtitleSize.LARGE,
            background = SubtitleBackground.values().firstOrNull { it.name == background } ?: SubtitleBackground.SEMI,
        )
    }
}

interface SubtitleStyleStore {
    val style: StateFlow<SubtitleStyle>
    fun set(style: SubtitleStyle)
}

/**
 * The current Profile's subtitle legibility ([ProfileSettingsStore]), observed live by the player
 * and the Paramètres preview; a Profile switch changes [style].
 */
class ProfileSubtitleStyleStore(private val settings: ProfileSettingsStore) : SubtitleStyleStore {
    override val style: StateFlow<SubtitleStyle> = settings.subtitleStyle

    override fun set(style: SubtitleStyle) = settings.update { it.copy(subtitleStyle = style) }
}

/**
 * Applies [style] to a Media3 SubtitleView. Embedded colours and font sizes
 * are ignored so every Provider renders the same; cue positions are kept. With
 * [keepAbove], the same [inset] keeps the text at its size. [smallVideo]: the framed one of a
 * phone held upright, where the smallest size would fall under 14 sp. [pipHeightDp]: that of the
 * picture-in-picture window, null outside it.
 */
internal fun SubtitleView.applyStyle(style: SubtitleStyle, inset: Float = 0f, smallVideo: Boolean = false, pipHeightDp: Int? = null) {
    setApplyEmbeddedStyles(false)
    setApplyEmbeddedFontSizes(false)
    setStyle(
        CaptionStyleCompat(
            CAPTION_TEXT,
            style.backgroundArgb,
            Color.TRANSPARENT,
            if (style.outlined) CaptionStyleCompat.EDGE_TYPE_OUTLINE else CaptionStyleCompat.EDGE_TYPE_NONE,
            CAPTION_EDGE,
            null,
        ),
    )
    val share = style.size.fraction * (if (smallVideo) FRAMED_TEXT else 1f)
    setFractionalTextSize((if (pipHeightDp == null) share else pipTextShare(share, pipHeightDp)) / (1 - inset))
}

/** The usual [share] of a video [heightDp] tall would be about 8 dp in the smallest window: never under 12. */
internal fun pipTextShare(share: Float, heightDp: Int): Float = if (heightDp <= 0) share else maxOf(share, PIP_TEXT_DP / heightDp)

/** The window's height, for the captions; null outside it. */
@Composable
internal fun pipHeightDp(): Int? = LocalPip.current?.takeIf { it.active }?.let { LocalConfiguration.current.screenHeightDp }

private const val PIP_TEXT_DP = 12f

/**
 * Share of the picture kept clear under the captions of a Chaîne. Arte's cues say where their top
 * goes (`line:83%`, `line:91%`): at our text sizes they end on the very edge, and Media3 applies
 * its bottom margin only to cues without a position. The safe edge (27 dp of 540) for those.
 */
internal fun captionInset(channelId: String): Float = if (channelId == ArteProvider.CHANNEL_ID) 0.05f else 0f

/** Draws the captions, their positions included, above the bottom [inset] of the view. */
internal fun SubtitleView.keepAbove(inset: Float) {
    if (inset == 0f) return
    addOnLayoutChangeListener { view, _, top, _, bottom, _, _, _, _ ->
        val margin = ((bottom - top) * inset).roundToInt()
        // Posted: a padding set during a layout would not be laid out.
        if (view.paddingBottom != margin) view.post { view.setPadding(0, 0, 0, margin) }
    }
}

/** 0.0533 of a 232 dp video is 12.4 dp; with this, 14.2. */
internal const val FRAMED_TEXT = 1.15f

/** Paper White text, ground-coloured outline. */
private const val CAPTION_TEXT = 0xFFF3F4F6.toInt()
private const val CAPTION_EDGE = 0xFF0E1013.toInt()
