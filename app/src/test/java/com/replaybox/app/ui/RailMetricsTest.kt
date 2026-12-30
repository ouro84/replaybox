package com.replaybox.app.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class RailMetricsTest {

    /** The rail of a window wider than tall. */
    private fun rail(mobile: Boolean, heightDp: Int) =
        RailMetrics.of(LayoutClass.of(mobile, widthDp = 1280, heightDp = heightDp), heightDp)

    private val compactHeights = listOf(320, 336, 360, 383, 411, 479)
    private val mobileCases = compactHeights.map { rail(mobile = true, heightDp = it) } +
        rail(mobile = true, heightDp = 800)

    @Test
    fun boxKeepsTodaysRail() {
        assertThat(RailMetrics.Tv).isEqualTo(RailMetrics(48.dp, 24.dp, 72.dp, 72.dp, 104.dp))
        assertThat(rail(mobile = false, heightDp = 540)).isEqualTo(RailMetrics.Tv)
        assertThat(rail(mobile = false, heightDp = 411)).isEqualTo(RailMetrics.Tv)
        assertThat(rail(mobile = false, heightDp = 0)).isEqualTo(RailMetrics.Tv)
    }

    @Test
    fun compactItemIsAtLeast48RealDp() {
        for (h in compactHeights) {
            val m = rail(mobile = true, heightDp = h)
            val s = CompactCanvas.scale(h)
            assertThat(m.item.value * s).isAtLeast(RailMetrics.MIN_TOUCH_DP)
            assertThat((m.width - RailMetrics.INSET * 2).value * s).isAtLeast(RailMetrics.MIN_TOUCH_DP)
        }
    }

    @Test
    fun tabletItemIsAtLeast48Dp() {
        val m = rail(mobile = true, heightDp = 800)
        assertThat(m.item.value).isAtLeast(RailMetrics.MIN_TOUCH_DP)
        assertThat((m.width - RailMetrics.INSET * 2).value).isAtLeast(RailMetrics.MIN_TOUCH_DP)
    }

    @Test
    fun contentClearsTheRail() {
        val cases = listOf(
            RailMetrics.Tv,
            rail(mobile = true, heightDp = 411),
            rail(mobile = true, heightDp = 320),
            rail(mobile = true, heightDp = 800),
        )
        for (m in cases) assertThat((m.contentStart - TvInsets.gutter).value).isAtLeast(m.width.value)
    }

    @Test
    fun backSlotFitsAboveTheItems() {
        for (m in mobileCases) assertThat(m.itemsTop.value).isAtLeast((m.item + RailMetrics.GAP).value)
    }

    @Test
    fun destinationsNeverMove() {
        // The back slot (one item + the gap) comes out of the top padding: Accueil stays put,
        // with the usual gap as with the tightened one of a phone.
        for (m in mobileCases) for (gap in listOf(RailMetrics.GAP, 2.dp)) {
            assertThat((m.topPadding(showBack = true, gap) + m.item + gap).value)
                .isWithin(0.01f).of(m.topPadding(showBack = false, gap).value)
            assertThat(m.topPadding(showBack = true, gap)).isAtLeast(0.dp)
        }
        assertThat(RailMetrics.Tv.topPadding(showBack = false)).isEqualTo(72.dp)
    }

    @Test
    fun boxGeometryConstants() {
        assertThat(RailMetrics.GAP).isEqualTo(8.dp)
        assertThat(RailMetrics.INSET).isEqualTo(12.dp)
        assertThat(RailMetrics.Tv.width).isEqualTo(RailMetrics.Tv.item + RailMetrics.INSET * 2)
    }

    /** Canvas height left to the rail between the margins, and its slots: destinations, back arrow, avatar. */
    private val inset = MobileInsets.top
    private val destinations = RailItems.rail(mobile = true).size

    private fun canvas(heightDp: Int) = (if (heightDp < LayoutClass.COMPACT_MAX_HEIGHT_DP) CompactCanvas.HEIGHT_DP else heightDp).dp

    private fun stack(m: RailMetrics, slots: Int, room: Dp) = m.slot(slots, room) * slots + m.gap(slots, room) * (slots - 1)

    @Test
    fun railFitsTheCanvas() {
        // Phones from 360 dp of height draw on the compact canvas; tablets unscaled, from 480 dp.
        for (h in compactHeights.filter { it >= 360 } + LayoutClass.COMPACT_MAX_HEIGHT_DP) {
            val m = rail(mobile = true, heightDp = h)
            val room = canvas(h) - inset * 2
            for (slots in listOf(destinations + 1, destinations + 2)) {
                assertWithMessage("$h dp, $slots slots").that(stack(m, slots, room).value).isAtMost(room.value + 0.01f)
                assertThat(m.gap(slots, room)).isAtLeast(0.dp)
                // Lower than the 48 real dp of its width, never under 40.
                assertThat(m.slot(slots, room).value * (if (h < LayoutClass.COMPACT_MAX_HEIGHT_DP) CompactCanvas.scale(h) else 1f)).isAtLeast(40f)
            }
        }
    }

    @Test
    fun smallPhoneShowsMostOfTheLastDestination() {
        // A phone 360 dp wide reports about 336 dp in landscape (the status bar is subtracted).
        val m = rail(mobile = true, heightDp = 336)
        val room = canvas(336) - inset * 2
        // One Profil: everything fits.
        assertThat(stack(m, destinations + 1, room).value).isAtMost(room.value + 0.01f)
        // With the avatar the rail scrolls; at rest, more than half of Paramètres shows.
        val slots = destinations + 2
        val height = m.slot(slots, room)
        assertThat(m.gap(slots, room)).isEqualTo(0.dp)
        val top = inset + m.topPadding(showBack = true, 0.dp, height) + height * (slots - 1)
        assertThat((canvas(336) - top).value).isAtLeast(height.value / 2)
    }

    @Test
    fun gapThenHeightGiveWayOnlyWhenTheSlotsDoNotFit() {
        // Pixel 7: six destinations and the back arrow keep their height; the avatar takes some of it.
        val pixel = rail(mobile = true, heightDp = 383)
        val room = canvas(383) - inset * 2
        assertThat(pixel.slot(destinations + 1, room)).isEqualTo(pixel.item)
        assertThat(pixel.gap(destinations + 1, room)).isLessThan(2.dp)
        assertThat(pixel.slot(destinations + 2, room)).isLessThan(pixel.item)
        // Never negative: a window too short scrolls (320 dp).
        assertThat(rail(mobile = true, heightDp = 320).gap(destinations + 2, canvas(320) - inset * 2)).isEqualTo(0.dp)
        // Tablet: room to spare.
        val tablet = rail(mobile = true, heightDp = 800)
        assertThat(tablet.gap(destinations + 2, 800.dp - inset * 2)).isEqualTo(RailMetrics.GAP)
        assertThat(tablet.slot(destinations + 2, 800.dp - inset * 2)).isEqualTo(tablet.item)
        // The box (overscan margins, no back arrow, no « Téléchargements »): room to spare too.
        val box = RailMetrics.Tv
        val slots = RailItems.rail(mobile = false).size + 1
        assertThat((box.itemsTop + box.item * slots + RailMetrics.GAP * (slots - 1)).value)
            .isAtMost((CompactCanvas.HEIGHT_DP.dp - TvInsets.top - TvInsets.bottom).value)
    }

    @Test
    fun iconSitsCentredInThePill() {
        assertThat(RailMetrics.Tv.iconStart).isEqualTo(12.dp)
        for (m in mobileCases) assertThat(m.iconStart * 2 + m.icon).isEqualTo(m.item)
    }

    @Test
    fun pixel7Metrics() {
        // Full 1080 px height (411 dp).
        assertThat(rail(mobile = true, heightDp = 411))
            .isEqualTo(RailMetrics(item = 64.dp, icon = 32.dp, width = 88.dp, itemsTop = 72.dp, contentStart = 120.dp))
        // What the Pixel 7 really reports in landscape (screenHeightDp 383: the status bar is
        // subtracted even when hidden), measured 2026-11-11.
        assertThat(rail(mobile = true, heightDp = 383))
            .isEqualTo(RailMetrics(item = 72.dp, icon = 36.dp, width = 96.dp, itemsTop = 80.dp, contentStart = 128.dp))
    }
}
