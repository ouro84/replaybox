package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HomeRailsTest {

    private val withUpNext = listOf("rail:upnext", "rail:favorites", "rail:SERIES")

    @Test
    fun `focus keys map to their rail, the billboard buttons to none`() {
        assertThat(railOf("upnext:tf1-show")).isEqualTo("rail:upnext")
        assertThat(railOf("live:france-2")).isEqualTo("rail:live")
        assertThat(railOf("fav:abc")).isEqualTo("rail:favorites")
        assertThat(railOf("genre:SERIES:abc")).isEqualTo("rail:SERIES")
        assertThat(railOf("more:SERIES")).isEqualTo("rail:SERIES")
        assertThat(railOf("cta:primary")).isNull()
        assertThat(railOf("cta:secondary")).isNull()
        assertThat(railOf(null)).isNull()
    }

    @Test
    fun `« À suivre » inserted above Favoris while at the top - back to the top`() {
        // Focus on the billboard (first launch after the handoff), or none yet.
        assertThat(returnToTopOnInsert("rail:favorites", withUpNext, "rail:favorites", "cta:primary")).isTrue()
        assertThat(returnToTopOnInsert("rail:favorites", withUpNext, "rail:favorites", null)).isTrue()
        // Focus in the rail that was first: still the top.
        assertThat(returnToTopOnInsert("rail:favorites", withUpNext, "rail:favorites", "fav:abc")).isTrue()
    }

    @Test
    fun `never yanks the list once the viewer scrolled down or went deeper`() {
        // The list no longer starts on the old first rail: the viewer scrolled.
        assertThat(returnToTopOnInsert("rail:favorites", withUpNext, "rail:SERIES", "genre:SERIES:abc")).isFalse()
        // Focus deeper than the old first rail, even if the list did not move yet.
        assertThat(returnToTopOnInsert("rail:favorites", withUpNext, "rail:favorites", "genre:SERIES:abc")).isFalse()
    }

    @Test
    fun `nothing inserted above - nothing to do`() {
        assertThat(returnToTopOnInsert(null, withUpNext, "rail:upnext", null)).isFalse()
        // The first rail went away (the last favourite unpinned): the list handles it.
        assertThat(returnToTopOnInsert("rail:upnext", listOf("rail:favorites"), "rail:favorites", null)).isFalse()
        assertThat(returnToTopOnInsert("rail:upnext", withUpNext, "rail:upnext", null)).isFalse()
    }

    @Test
    fun `a rail is clipped when cut by either edge or not laid out`() {
        assertThat(railClipped(0, 200, 0, 576)).isFalse()
        assertThat(railClipped(376, 200, 0, 576)).isFalse()
        assertThat(railClipped(450, 200, 0, 576)).isTrue()
        assertThat(railClipped(-20, 200, 0, 576)).isTrue()
        assertThat(railClipped(null, null, 0, 576)).isTrue()
    }

    @Test
    fun `a restored rail sits at the pivot, raised to stay whole, never above the top`() {
        assertThat(restoredRailTop(pivot = 92, viewport = 576, rail = 300)).isEqualTo(92)
        assertThat(restoredRailTop(pivot = 92, viewport = 576, rail = 520)).isEqualTo(56)
        assertThat(restoredRailTop(pivot = 92, viewport = 576, rail = 700)).isEqualTo(0)
    }

    @Test
    fun `the restored rail scrolls into view only while the focus is still on the restored card`() {
        assertThat(stillRestored("genre:SERIES:abc", "genre:SERIES:abc")).isTrue()
        // DOWN at once: the viewer moved, the list stays theirs.
        assertThat(stillRestored("genre:SERIES:abc", "genre:DOCS:xyz")).isFalse()
        assertThat(stillRestored(null, "fav:abc")).isFalse()
    }

    // ---- « En direct » (feat/live-home) ----

    private val upNextFirst = listOf("rail:upnext", "rail:favorites", "rail:SERIES")
    private val favoritesFirst = listOf("rail:favorites", "rail:SERIES")

    @Test
    fun `« En direct » sits right under « À suivre », else first`() {
        assertThat(withLiveRail(upNextFirst)).containsExactly("rail:upnext", "rail:live", "rail:favorites", "rail:SERIES").inOrder()
        assertThat(withLiveRail(favoritesFirst)).containsExactly("rail:live", "rail:favorites", "rail:SERIES").inOrder()
        assertThat(withLiveRail(emptyList())).containsExactly("rail:live")
    }

    @Test
    fun `« En direct » enters while the viewer is at the top`() {
        // Billboard (or no focus yet, or a phone), list at rest.
        assertThat(liveRailMayEnter(upNextFirst, "rail:upnext", atRest = true, focusKey = "cta:primary")).isTrue()
        assertThat(liveRailMayEnter(upNextFirst, "rail:upnext", atRest = true, focusKey = null)).isTrue()
        // In « À suivre », above it.
        assertThat(liveRailMayEnter(upNextFirst, "rail:upnext", atRest = true, focusKey = "upnext:koh")).isTrue()
        // Nothing laid out yet.
        assertThat(liveRailMayEnter(upNextFirst, null, atRest = true, focusKey = null)).isTrue()
    }

    @Test
    fun `« En direct » enters above the viewport, where the list keeps its place`() {
        assertThat(liveRailMayEnter(upNextFirst, "rail:favorites", atRest = true, focusKey = "fav:abc")).isTrue()
        assertThat(liveRailMayEnter(upNextFirst, "rail:SERIES", atRest = false, focusKey = "genre:SERIES:abc")).isTrue()
        assertThat(liveRailMayEnter(favoritesFirst, "rail:favorites", atRest = true, focusKey = "fav:abc")).isTrue()
    }

    @Test
    fun `« En direct » waits when it would push down what the viewer is on`() {
        // Focus in Favoris with « À suivre » still on screen (a short Home, scrolled to its end).
        assertThat(liveRailMayEnter(upNextFirst, "rail:upnext", atRest = false, focusKey = "fav:abc")).isFalse()
        assertThat(liveRailMayEnter(upNextFirst, "rail:upnext", atRest = true, focusKey = "fav:abc")).isFalse()
        // A phone dragged halfway through « À suivre ».
        assertThat(liveRailMayEnter(upNextFirst, "rail:upnext", atRest = false, focusKey = null)).isFalse()
    }

    @Test
    fun `« En direct » inserted first shows for a viewer on the billboard, and never moves a focused card`() {
        val rails = withLiveRail(favoritesFirst)
        assertThat(returnToTopOnInsert("rail:favorites", rails, "rail:favorites", "cta:primary")).isTrue()
        assertThat(returnToTopOnInsert("rail:favorites", rails, "rail:favorites", null)).isTrue()
        // Back to the top would push the focused card down, half out of the screen.
        assertThat(returnToTopOnInsert("rail:favorites", rails, "rail:favorites", "fav:abc")).isFalse()
        // A phone dragged halfway through the first rail.
        assertThat(returnToTopOnInsert("rail:favorites", rails, "rail:favorites", null, atRest = false)).isFalse()
        // « À suivre » arriving above « En direct » keeps the rule of 1.1.1.
        assertThat(returnToTopOnInsert("rail:live", withLiveRail(upNextFirst), "rail:live", "cta:primary")).isTrue()
        // But with « En direct » out of sight above the focused Favoris, the top would leave that
        // card two rails down, off the box's 288 dp list: the focus would be lost.
        assertThat(returnToTopOnInsert("rail:live", withLiveRail(upNextFirst), "rail:favorites", "fav:abc")).isFalse()
    }

    @Test
    fun `Back asks to quit from the first rail's own first card only`() {
        fun atTop(key: String?, billboard: Boolean = false, topCard: String? = "live:arte", listAtTop: Boolean = true) =
            homeAtTop(key, billboard, topCard, listAtTop)
        assertThat(atTop(null)).isTrue()
        assertThat(atTop("cta:primary", billboard = true)).isTrue()
        assertThat(atTop("live:arte")).isTrue()
        // Another card of the row: back to its target first.
        assertThat(atTop("live:lci")).isFalse()
        assertThat(atTop("live:arte", billboard = true)).isFalse()
        assertThat(atTop("live:arte", listAtTop = false)).isFalse()
        // « Réessayer » sits above the row.
        assertThat(atTop("live:arte", topCard = null)).isFalse()
    }

    @Test
    fun `the catalogue coming back leaves a viewer on the navigation rail there`() {
        val run = listOf(true, false, 0, false)
        assertThat(mayTakeFocus(before = run, run = run, onNavRail = true)).isFalse()
        assertThat(mayTakeFocus(before = run, run = run, onNavRail = false)).isTrue()
        // The first focus, and an explicit request (a chip gone, « Réessayer » that worked).
        assertThat(mayTakeFocus(before = null, run = run, onNavRail = true)).isTrue()
        assertThat(mayTakeFocus(before = run, run = listOf(true, false, 1, false), onNavRail = true)).isTrue()
    }
}
