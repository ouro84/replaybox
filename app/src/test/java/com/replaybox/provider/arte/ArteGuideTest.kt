package com.replaybox.provider.arte

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import org.junit.Test
import java.time.Instant

/** `arte_guide_2026-12-28.json`: the TV guide of that day, recorded in the evening. */
class ArteGuideTest {
    private val arte = FakeArte().on("day=2026-12-28", arteFixture("arte_guide_2026-12-28.json"))
    private var now = millis("2026-12-28T20:00:00Z")
    private val budget = ArteBudget { now }
    private val guide = ArteGuide(ArteHttp(arte, retryDelayMs = 0, budget = budget)) { now }

    private fun ArteBudget(clock: () -> Long) = ArteBudget(InMemoryArteLedgerStore(), clock)

    private fun millis(iso: String) = Instant.parse(iso).toEpochMilli()

    private fun at(iso: String) = blocking { guide.replayAt(millis(iso)) }

    @Test
    fun `the film on air, to the minute, in one request a day`() {
        val film = at("2026-12-28T19:55:00Z")

        assertThat(film?.show?.value).isEqualTo("arte:041219-000-A")
        assertThat(film?.episode?.value).isEqualTo("arte:041219-000-A")
        assertThat(at("2026-12-28T21:55:20Z")?.show?.value).isEqualTo("arte:128744-000-A")
        assertThat(at("2026-12-28T19:56:00Z")).isNull()
        assertThat(arte.urls).containsExactly("https://api.arte.tv/api/emac/v4/fr/web/pages/TV_GUIDE/?day=2026-12-28")
    }

    @Test
    fun `a programme Arte puts no video of has no Épisode`() {
        val slots = ArteParsers.guide(arteFixture("arte_guide_2026-12-28.json"))

        assertThat(slots.filter { !it.hasReplay }.map { it.programId }).contains("093637-000-A")
        val without = slots.first { !it.hasReplay }
        assertThat(at(without.startAt.toString())?.hasEpisode).isFalse()
        assertThat(at("2026-12-28T19:55:00Z")?.hasEpisode).isTrue()
    }

    @Test
    fun `the night belongs to the day before, until 5 in the morning`() {
        assertThat(at("2026-12-29T03:15:00Z")?.show?.value).isEqualTo("arte:102995-015-A")
        assertThat(at("2026-12-28T04:00:00Z")?.show?.value).isEqualTo("arte:083271-002-A")
        assertThat(arte.urls).hasSize(1)

        at("2026-12-29T04:00:00Z")
        assertThat(arte.urls.last()).endsWith("day=2026-12-29")
    }

    @Test
    fun `a guide that failed is asked again an hour later, not before`() {
        arte.fail("TV_GUIDE", ArteHttpException(404))
        repeat(3) { assertThat(at("2026-12-28T19:55:00Z")).isNull() }
        assertThat(arte.urls).hasSize(1)

        arte.failing.clear()
        now += ArteBudget.FAILED_MS
        assertThat(at("2026-12-28T19:55:00Z")).isNotNull()
    }

    @Test
    fun `without a network nothing was asked, so the next call asks`() {
        arte.fail("TV_GUIDE", ArteUnreachableException())
        assertThat(at("2026-12-28T19:55:00Z")).isNull()

        arte.failing.clear()
        assertThat(at("2026-12-28T19:55:00Z")).isNotNull()
    }

    @Test
    fun `a refusal of Arte stops the guide too`() {
        budget.refused()

        assertThat(at("2026-12-28T19:55:00Z")).isNull()
        assertThat(arte.urls).isEmpty()
    }
}
