package com.replaybox.app.ui

import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BottomBarLayoutTest {
    /** « Accueil », « Direct », « Genres », « Recherche », « Téléchargements » and « Téléchargés », as the Pixel measures them. */
    private val full = listOf(46.dp, 40.dp, 45.dp, 65.dp, 107.dp)
    private val short = full.dropLast(1) + 79.dp

    private fun of(width: Int) = BottomBarLayout.of(width.dp, full, short)

    @Test fun `a phone 412 dp wide says it whole`() {
        val bar = of(412)
        assertThat(bar.short).isFalse()
        assertThat(bar.pill).isEqualTo(64.dp)
        assertThat(bar.cells.sumOf { it.value.toDouble() }).isWithin(0.1).of(396.0)
        assertThat(bar.cells.last()).isAtLeast(107.dp)
    }

    @Test fun `a narrow one says the short word in a tighter bar`() {
        val bar = of(360)
        assertThat(bar.short).isTrue()
        assertThat(bar.padding).isEqualTo(4.dp)
        assertThat(bar.pill).isEqualTo(56.dp)
        assertThat(bar.cells.zip(short).all { (cell, label) -> cell >= label }).isTrue()
    }

    @Test fun `a very large text shares the bar and never leaves it`() {
        val bar = BottomBarLayout.of(360.dp, full.map { it * 2 }, short.map { it * 2 })
        assertThat(bar.cells.sumOf { it.value.toDouble() }).isWithin(0.1).of(352.0)
    }
}
