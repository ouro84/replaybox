package com.replaybox.app.ui

import androidx.compose.ui.unit.Density
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.ceil

class LayoutClassTest {

    /** A window wider than tall, whatever its height. */
    private fun wide(mobile: Boolean, heightDp: Int) = LayoutClass.of(mobile, widthDp = 1280, heightDp = heightDp)

    @Test
    fun tvIsAlwaysTv() {
        assertThat(wide(mobile = false, heightDp = 300)).isEqualTo(LayoutClass.TV)
        assertThat(wide(mobile = false, heightDp = 1000)).isEqualTo(LayoutClass.TV)
    }

    @Test
    fun mobileSplitsAt480() {
        assertThat(wide(mobile = true, heightDp = 479)).isEqualTo(LayoutClass.COMPACT)
        assertThat(wide(mobile = true, heightDp = 411)).isEqualTo(LayoutClass.COMPACT)
        assertThat(wide(mobile = true, heightDp = 480)).isEqualTo(LayoutClass.TABLET)
        assertThat(wide(mobile = true, heightDp = 617)).isEqualTo(LayoutClass.TABLET)
    }

    @Test
    fun compactScaleFitsTheTvCanvas() {
        assertThat(CompactCanvas.scale(411)).isWithin(1e-4f).of(411f / 540f)
        assertThat(CompactCanvas.scale(600)).isEqualTo(1f)
    }

    @Test
    fun compactTextIsNinetyPercentOfTv() {
        assertThat(CompactCanvas.fontScale(1f, 411) * CompactCanvas.scale(411)).isWithin(1e-4f).of(0.9f)
        // The viewer's own font size still applies on top.
        assertThat(CompactCanvas.fontScale(1.3f, 411) * CompactCanvas.scale(411)).isWithin(1e-4f).of(1.17f)
    }

    @Test
    fun textBoxesGrowWithTheirText() {
        // Text is 0.9 of TV size on a 0.76 canvas: a fixed text box must grow by the same ratio.
        assertThat(CompactCanvas.textRatio(411)).isWithin(1e-4f).of(0.9f / (411f / 540f))
        assertThat(CompactCanvas.textRatio(600)).isWithin(1e-4f).of(0.9f)
    }

    @Test
    fun onlyCompactChangesTheDensity() {
        // Same instance outside compact: the box and tablets get the system density untouched,
        // and the class can flip without swapping the composition tree (one provider for all).
        val system = Density(density = 2.625f, fontScale = 1f)
        assertThat(CompactCanvas.density(system, wide(false, 300), 300)).isSameInstanceAs(system)
        assertThat(CompactCanvas.density(system, wide(true, 617), 617)).isSameInstanceAs(system)
        val compact = CompactCanvas.density(system, wide(true, 411), 411)
        assertThat(compact.density).isWithin(1e-4f).of(2.625f * 411f / 540f)
        assertThat(compact.fontScale).isWithin(1e-4f).of(CompactCanvas.fontScale(1f, 411))
    }

    @Test
    fun textRatioIsOneOutsideCompact() {
        assertThat(CompactCanvas.textRatio(wide(false, 300), 300)).isEqualTo(1f)
        assertThat(CompactCanvas.textRatio(wide(true, 617), 617)).isEqualTo(1f)
        assertThat(CompactCanvas.textRatio(wide(true, 411), 411)).isWithin(1e-4f).of(CompactCanvas.textRatio(411))
    }

    @Test
    fun `a 48 dp real target on the Pixel 7 canvas`() {
        val canvas = CompactCanvas.canvasDp(48f, wide(true, 411), 411)
        assertThat(canvas).isWithin(0.01f).of(63.07f)
        // Rounded up to whole canvas dp, it still lands on at least 48 real dp (64 x 0.7611 = 48.7).
        assertThat(ceil(canvas) * CompactCanvas.scale(411)).isAtLeast(48f)
        // The Pixel 7 actually reports 383 dp in landscape (the hidden status bar is still subtracted).
        assertThat(ceil(CompactCanvas.canvasDp(48f, wide(true, 383), 383)) * CompactCanvas.scale(383)).isAtLeast(48f)
    }

    @Test
    fun `no scaling off the compact canvas`() {
        assertThat(CompactCanvas.canvasDp(48f, wide(false, 540), 540)).isEqualTo(48f)
        assertThat(CompactCanvas.canvasDp(48f, wide(true, 800), 800)).isEqualTo(48f)
    }

    @Test
    fun undefinedHeightIsNeverCompact() {
        // Configuration.SCREEN_HEIGHT_DP_UNDEFINED is 0: scaling by it would give a zero density.
        assertThat(wide(mobile = true, heightDp = 0)).isEqualTo(LayoutClass.TABLET)
        val system = Density(density = 2.625f, fontScale = 1f)
        assertThat(CompactCanvas.density(system, wide(true, 0), 0)).isSameInstanceAs(system)
    }

    @Test
    fun `a phone held upright is portrait`() {
        assertThat(LayoutClass.of(mobile = true, widthDp = 411, heightDp = 866)).isEqualTo(LayoutClass.PORTRAIT)
        assertThat(LayoutClass.of(mobile = true, widthDp = 599, heightDp = 960)).isEqualTo(LayoutClass.PORTRAIT)
        // Upper half of a split screen, still taller than wide.
        assertThat(LayoutClass.of(mobile = true, widthDp = 360, heightDp = 400)).isEqualTo(LayoutClass.PORTRAIT)
    }

    @Test
    fun `a tablet held upright keeps the tablet layout`() {
        assertThat(LayoutClass.of(mobile = true, widthDp = 600, heightDp = 960)).isEqualTo(LayoutClass.TABLET)
        assertThat(LayoutClass.of(mobile = true, widthDp = 800, heightDp = 1232)).isEqualTo(LayoutClass.TABLET)
    }

    @Test
    fun `a narrow window wider than tall is no portrait`() {
        assertThat(LayoutClass.of(mobile = true, widthDp = 533, heightDp = 320)).isEqualTo(LayoutClass.COMPACT)
        assertThat(LayoutClass.of(mobile = true, widthDp = 411, heightDp = 411)).isEqualTo(LayoutClass.COMPACT)
    }

    @Test
    fun `the box is never portrait`() {
        assertThat(LayoutClass.of(mobile = false, widthDp = 411, heightDp = 866)).isEqualTo(LayoutClass.TV)
    }

    @Test
    fun `portrait draws in real dp`() {
        val system = Density(density = 2.625f, fontScale = 1f)
        assertThat(CompactCanvas.density(system, LayoutClass.PORTRAIT, 866)).isSameInstanceAs(system)
        assertThat(CompactCanvas.canvasDp(48f, LayoutClass.PORTRAIT, 400)).isEqualTo(48f)
        assertThat(CompactCanvas.textRatio(LayoutClass.PORTRAIT, 400)).isEqualTo(1f)
    }
}
