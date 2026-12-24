package com.replaybox.app.ui

import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class InsetsTest {

    @Test
    fun `the box keeps its overscan margins`() {
        assertThat(Insets.of(LayoutClass.TV, statusBar = 0.dp, navigationBar = 0.dp)).isEqualTo(TvInsets)
        assertThat(TvInsets).isEqualTo(Insets(horizontal = 48.dp, top = 27.dp, bottom = 27.dp, gutter = 20.dp, cardGap = 20.dp))
    }

    @Test
    fun `landscape keeps its margins, the bars being hidden`() {
        for (layout in listOf(LayoutClass.COMPACT, LayoutClass.TABLET)) {
            assertThat(Insets.of(layout, statusBar = 0.dp, navigationBar = 0.dp)).isEqualTo(Insets(24.dp, 16.dp, 16.dp))
        }
    }

    @Test
    fun `an upright tablet leaves the bars their height`() {
        val insets = Insets.of(LayoutClass.TABLET, statusBar = 24.dp, navigationBar = 48.dp)
        assertThat(insets.top).isEqualTo(40.dp)
        assertThat(insets.bottom).isEqualTo(64.dp)
        assertThat(insets.statusBar).isEqualTo(24.dp)
        assertThat(insets.navigationBar).isEqualTo(48.dp)
    }

    @Test
    fun `portrait starts under the status bar, 16 dp from the sides`() {
        val insets = Insets.of(LayoutClass.PORTRAIT, statusBar = 40.dp, navigationBar = 24.dp)
        assertThat(insets).isEqualTo(Insets(horizontal = 16.dp, top = 40.dp, bottom = 40.dp, statusBar = 40.dp, navigationBar = 24.dp, gutter = 16.dp, cardGap = 12.dp))
        // Rail titles and cards line up with the text column.
        assertThat(RailMetrics.Portrait.contentStart).isEqualTo(insets.gutter)
    }

    @Test
    fun `no text under 14 sp`() {
        for (scale in listOf(TypeScale.Tv, TypeScale.Portrait)) with(scale) {
            for (style in listOf(display, displayCompact, railTitle, body, bodyStrong, meta, cardTitle, label)) {
                assertThat(style.fontSize.value).isAtLeast(14f)
            }
        }
        assertThat(TypeScale.of(LayoutClass.PORTRAIT)).isSameInstanceAs(TypeScale.Portrait)
        for (layout in listOf(LayoutClass.TV, LayoutClass.TABLET, LayoutClass.COMPACT)) {
            assertThat(TypeScale.of(layout)).isSameInstanceAs(TypeScale.Tv)
        }
    }
}
