package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HomePanelTest {

    private val focusedCard = Featured("Naruto", null, null, null)
    private val billboard = Featured("Bel & bien", null, null, null)

    @Test
    fun boxFollowsFocusFirst() {
        assertThat(panelFeatured(mobile = false, focused = focusedCard, billboard = billboard)).isEqualTo(focusedCard)
        assertThat(panelFeatured(mobile = false, focused = null, billboard = billboard)).isEqualTo(billboard)
    }

    @Test
    fun mobileShowsOnlyTheBillboard() {
        assertThat(panelFeatured(mobile = true, focused = focusedCard, billboard = billboard)).isEqualTo(billboard)
        assertThat(panelFeatured(mobile = true, focused = focusedCard, billboard = null)).isNull()
    }

    @Test
    fun boxAlwaysShowsTheFullPanel() {
        assertThat(homePanel(mobile = false, hasBillboard = false, hasNotice = false)).isEqualTo(HomePanel.FULL)
    }

    @Test
    fun mobileWithoutBillboardKeepsOnlyTheNotices() {
        assertThat(homePanel(mobile = true, hasBillboard = true, hasNotice = false)).isEqualTo(HomePanel.FULL)
        assertThat(homePanel(mobile = true, hasBillboard = false, hasNotice = true)).isEqualTo(HomePanel.NOTICES)
        assertThat(homePanel(mobile = true, hasBillboard = false, hasNotice = false)).isEqualTo(HomePanel.NONE)
    }

    @Test
    fun mobilePanelGrowsWithItsText() {
        // Phone text is bigger in canvas dp than on TV: a fixed 252 dp panel squashed its buttons.
        assertThat(panelHeightIsFixed(mobile = false)).isTrue()
        assertThat(panelHeightIsFixed(mobile = true)).isFalse()
    }

    @Test
    fun portraitHeaderPushesTheRailsDownOneItem() {
        assertThat(itemsAboveRails(portrait = false, noCatalogue = false)).isEqualTo(0)
        assertThat(itemsAboveRails(portrait = false, noCatalogue = true)).isEqualTo(1)
        assertThat(itemsAboveRails(portrait = true, noCatalogue = false)).isEqualTo(1)
        assertThat(itemsAboveRails(portrait = true, noCatalogue = true)).isEqualTo(2)
    }
}
