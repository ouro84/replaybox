package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.LiveAntenna
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.TimeZone

class LiveHomeRulesTest {

    private val france2 = LiveChannelId("france-2")
    private val arte = LiveChannelId("arte")
    private val lci = LiveChannelId("lci")
    private val listed = listOf(france2, arte, lci)

    // ---- Focus target ----

    @Test
    fun `focus starts on the last Chaîne watched, else on the first one`() {
        assertThat(LiveFocus().target(listed, last = arte, plays = 0)).isEqualTo(arte)
        assertThat(LiveFocus().target(listed, last = null, plays = 0)).isEqualTo(france2)
        // No longer listed.
        assertThat(LiveFocus().target(listed, last = LiveChannelId("tf1"), plays = 0)).isEqualTo(france2)
        assertThat(LiveFocus().target(emptyList(), last = arte, plays = 0)).isNull()
    }

    @Test
    fun `the card focused since stays the target until a Chaîne plays`() {
        val focus = LiveFocus()
        focus.onFocused(lci, plays = 3)

        assertThat(focus.target(listed, last = arte, plays = 3)).isEqualTo(lci)
        // Opened LCI, zapped to France 2.
        assertThat(focus.target(listed, last = france2, plays = 5)).isEqualTo(france2)
    }

    @Test
    fun `zapping back to the Chaîne that was the last one still moves the focus to it`() {
        val focus = LiveFocus()
        // Arte was the last; LCI opened, played, then zapped back to Arte.
        focus.onFocused(lci, plays = 1)

        assertThat(focus.target(listed, last = arte, plays = 3)).isEqualTo(arte)
    }

    @Test
    fun `the focused Chaîne leaves the list - the last one takes over, else the first`() {
        val focus = LiveFocus()
        focus.onFocused(lci, plays = 0)

        assertThat(focus.target(listOf(france2, arte), last = arte, plays = 0)).isEqualTo(arte)
        assertThat(focus.target(listOf(france2, arte), last = lci, plays = 0)).isEqualTo(france2)
    }

    @Test
    fun `back to the top of Home forgets the card browsed`() {
        val focus = LiveFocus()
        focus.onFocused(lci, plays = 0)
        focus.reset()

        assertThat(focus.target(listed, last = arte, plays = 0)).isEqualTo(arte)
    }

    @Test
    fun `the top of the row ignores the card browsed`() {
        val focus = LiveFocus()
        focus.onFocused(lci, plays = 0)

        assertThat(focus.resting(listed, last = arte)).isEqualTo(arte)
        assertThat(focus.resting(listed, last = null)).isEqualTo(france2)
    }

    @Test
    fun `on a phone the last Chaîne is brought into view once, then only after another play`() {
        val focus = LiveFocus()
        // Nothing watched, or not listed yet: nothing to bring, and nothing used up.
        assertThat(focus.bringsIntoView(listed, last = null, plays = 0)).isFalse()
        assertThat(focus.bringsIntoView(listOf(france2), last = lci, plays = 0)).isFalse()

        assertThat(focus.bringsIntoView(listed, last = lci, plays = 0)).isTrue()
        // The row composed again: Home scrolled down and back up, or left for a Programme.
        assertThat(focus.bringsIntoView(listed, last = lci, plays = 0)).isFalse()
        // The same Chaîne played again.
        assertThat(focus.bringsIntoView(listed, last = lci, plays = 1)).isTrue()
        // Another Profil's.
        assertThat(focus.bringsIntoView(listed, last = arte, plays = 1)).isTrue()
    }

    // ---- Placement on the « Direct » screen ----

    @Test
    fun `sources answering one by one - the focus follows its target until all answered`() {
        val placement = LivePlacement(LiveFocus())
        // Fresh install: LCI answers before France TV.
        assertThat(placement.next(listOf(lci), focused = null, answered = false)).isEqualTo(lci)
        assertThat(placement.next(listed, focused = lci, answered = false)).isEqualTo(france2)
        assertThat(placement.next(listed, focused = france2, answered = true)).isNull()
        // A later refresh adds a Chaîne before it: the focus stays.
        assertThat(placement.next(listOf(LiveChannelId("tf1")) + listed, focused = france2, answered = true)).isNull()
    }

    @Test
    fun `a key pressed keeps the focus where the viewer is`() {
        val placement = LivePlacement(LiveFocus())
        placement.next(listOf(lci), focused = null, answered = false)
        placement.touched = true

        assertThat(placement.next(listed, focused = lci, answered = false)).isNull()
        // Unless that Chaîne leaves the list.
        assertThat(placement.next(listOf(france2, arte), focused = lci, answered = true)).isEqualTo(france2)
    }

    @Test
    fun `on a phone the list changing never scrolls it again, a play does`() {
        val focus = LiveFocus()
        val placement = LivePlacement(focus)
        assertThat(placement.next(listed, focused = null, answered = true, last = lci, mobile = true)).isEqualTo(lci)
        assertThat(placement.next(listOf(arte, lci), focused = null, answered = true, last = lci, mobile = true)).isNull()

        // The last Chaîne was down when the screen opened, and comes back.
        val without = LivePlacement(LiveFocus())
        assertThat(without.next(listOf(france2, arte), focused = null, answered = true, last = lci, mobile = true)).isEqualTo(france2)
        assertThat(without.next(listed, focused = null, answered = true, last = lci, mobile = true)).isNull()

        // Back from the player: a new composition, another Chaîne played.
        assertThat(LivePlacement(focus).next(listed, focused = null, answered = true, last = arte, plays = 1, mobile = true)).isEqualTo(arte)
    }

    // ---- Labels ----

    private val programme = LiveProgramme(
        title = "Journal 20h00",
        subtitle = null,
        startAt = Instant.parse("2026-12-22T18:55:00Z").toEpochMilli(),
        endAt = Instant.parse("2026-12-22T19:55:00Z").toEpochMilli(),
        imageUrl = "https://image.example/jt.jpg",
    )

    private val deviceZone = TimeZone.getDefault()

    @Before
    fun paris() = TimeZone.setDefault(TimeZone.getTimeZone("Europe/Paris"))

    @After
    fun restoreZone() = TimeZone.setDefault(deviceZone)

    @Test
    fun `a card is titled by its TNT number and its Chaîne, a missing number is left out`() {
        val channel = LiveChannel(france2, "France 2", number = 2, logoUrl = null, now = null)
        assertThat(liveCardTitle(channel)).isEqualTo("2 · France 2")
        assertThat(liveCardTitle(channel.copy(number = 0))).isEqualTo("France 2")
    }

    @Test
    fun `a region's card has its short name, then France 3 in Direct`() {
        val region = LiveChannel(
            LiveChannelId("france-3-bretagne"), "France 3 Bretagne", 28, null, null, place = 3, antenna = LiveAntenna("France 3", "Bretagne"),
        )
        assertThat(liveCardTitle(region)).isEqualTo("28 · Bretagne")
        assertThat(liveCardLine(region, onAir = "En direct")).isEqualTo("France 3 · En direct")
        assertThat(liveFeatured(region, onAir = "En direct")).isEqualTo(Featured("France 3 Bretagne", "En direct", null, null))

        val national = LiveChannel(france2, "France 2", 2, null, now = null)
        assertThat(liveCardLine(national, onAir = "En direct")).isEqualTo("En direct")
        assertThat(liveCardLine(national.copy(now = programme), onAir = "En direct")).isEqualTo("Journal 20h00")
    }

    @Test
    fun `Home's panel describes the programme, else the Chaîne in Direct`() {
        val channel = LiveChannel(france2, "France 2", 2, logoUrl = null, now = programme.copy(subtitle = "Édition de Noël"))

        assertThat(liveFeatured(channel, onAir = "En direct")).isEqualTo(
            Featured("Journal 20h00", "France 2 · 19:55 – 20:55", "Édition de Noël", "https://image.example/jt.jpg"),
        )
        assertThat(liveFeatured(channel.copy(now = null), onAir = "En direct"))
            .isEqualTo(Featured("France 2", "En direct", null, null))
    }
}
