package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HomeRailsTest {

    private val withUpNext = listOf("rail:upnext", "rail:favorites", "rail:SERIES")

    @Test
    fun `focus keys map to their rail, the billboard buttons to none`() {
        assertThat(railOf("upnext:tf1-show")).isEqualTo("rail:upnext")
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
}
