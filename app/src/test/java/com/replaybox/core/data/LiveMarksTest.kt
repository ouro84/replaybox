package com.replaybox.core.data

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.ShowId
import com.replaybox.core.profile.Profile
import com.replaybox.provider.api.Provider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class LiveMarksTest {
    private class FakeStore(var saved: LiveMarkState = LiveMarkState()) : LiveMarkStore {
        override fun read() = saved
        override fun write(state: LiveMarkState) {
            saved = state
        }
    }

    private val hour = 3_600_000L
    private var now = 1_000_000_000_000L
    private val startAt = now - hour
    private val endAt = now + hour
    private val dao = FakeCatalogDao()
    private val live = hashSetOf("anna", "foyer")
    private val catalog = CatalogStore(dao, isLiveProfile = { it in live }, clock = { now })
    private val store = FakeStore()
    private val anna = Profile("anna", "Anna", colorIndex = 0)
    private val foyer = Profile("foyer", "Foyer", colorIndex = 1)
    private val profiles = MutableStateFlow(listOf(anna, foyer))

    private val airing = Airing(ShowId("s"), null, startAt)
    private val match = LiveMatch(ShowId("s"), "Un si grand soleil", airing)
    private val season = Season(SeasonId("s:1"), ShowId("s"), 1, "Saison 1")
    private val arrived = episode("e", "s:1").copy(broadcastAt = Instant.ofEpochMilli(startAt), durationSeconds = 1_500)

    private var page: Provider = FakeProvider(seasonsResult = listOf(season))

    private fun TestScope.marks() = LiveMarks(
        store, catalog, LiveMatcher(catalog, { listOf("ch") }, { page }), profiles, backgroundScope,
        StandardTestDispatcher(testScheduler), clock = { now },
    )

    private fun arrives() {
        page = FakeProvider(seasonsResult = listOf(season), episodesResult = listOf(arrived))
    }

    private fun row(profile: String = "anna") = dao.progressRows[profile to "e"]

    @Test
    fun `an Episode of the replay is marked at once, nothing waits`() = runTest {
        val marks = marks()
        marks.mark("anna", match, arrived, endAt)

        assertThat(row()!!.positionSeconds).isEqualTo(1_500)
        assertThat(row()!!.showTitle).isEqualTo("Un si grand soleil")
        assertThat(row("foyer")).isNull()
        assertThat(marks.state.value.waiting).isEmpty()
    }

    @Test
    fun `an Episode not there yet waits, across restarts, and is marked at the date of the mark`() = runTest {
        val markedAt = now
        marks().mark("anna", match, null, endAt)
        assertThat(store.saved.waiting).containsExactly(WaitingMark("anna", airing, match.showTitle, endAt, markedAt))

        arrives()
        now += 3 * hour
        val later = marks()
        later.applyArrived()

        assertThat(row()!!.updatedAt).isEqualTo(markedAt)
        assertThat(later.state.value.waiting).isEmpty()
        assertThat(store.saved.waiting).isEmpty()
    }

    @Test
    fun `a mark is found again by its start or by its Episode`() {
        val named = airing.copy(episode = EpisodeId("e"))
        val mark = WaitingMark("anna", named, match.showTitle, endAt, now)
        assertThat(mark.isFor("anna", airing)).isTrue()
        assertThat(mark.isFor("anna", named.copy(startAt = startAt + 1))).isTrue()
        assertThat(mark.isFor("anna", airing.copy(startAt = startAt + 1))).isFalse()
        assertThat(mark.isFor("anna", Airing(ShowId("s"), EpisodeId("other"), startAt + 1))).isFalse()
        assertThat(mark.isFor("foyer", named)).isFalse()
    }

    @Test
    fun `nothing is read before the end of the programme, then once an hour at most`() = runTest {
        val before = page as FakeProvider
        val marks = marks()
        marks.mark("anna", match, null, endAt)
        marks.applyArrived()
        assertThat(before.seasonsCalls).isEqualTo(0)

        now = endAt
        repeat(3) { marks.applyArrived() }
        assertThat(before.seasonsCalls).isEqualTo(1)
        now += hour
        marks.applyArrived()
        assertThat(before.seasonsCalls).isEqualTo(2)
        assertThat(marks.state.value.waiting).hasSize(1)
    }

    @Test
    fun `after seven days the mark is forgotten, without a read`() = runTest {
        val marks = marks()
        marks.mark("anna", match, null, endAt)
        arrives()
        now += LiveMarks.KEEP_MS
        marks.applyArrived()

        assertThat(store.saved.waiting).isEmpty()
        assertThat(row()).isNull()
        assertThat((page as FakeProvider).seasonsCalls).isEqualTo(0)
    }

    @Test
    fun `a page that cannot be read keeps the mark`() = runTest {
        page = FakeProvider(seasonsError = IOException("down"))
        val marks = marks()
        marks.mark("anna", match, null, endAt)
        now = endAt
        marks.applyArrived()
        assertThat(marks.state.value.waiting).hasSize(1)
    }

    @Test
    fun `cancelled, the Episode stays unwatched, for that Profile alone`() = runTest {
        val marks = marks()
        marks.mark("anna", match, null, endAt)
        marks.mark("foyer", match, null, endAt)
        marks.cancel("anna", airing)
        arrives()
        now = endAt
        marks.applyArrived()

        assertThat(row()).isNull()
        assertThat(row("foyer")).isNotNull()
    }

    @Test
    fun `marked twice, it waits once`() = runTest {
        val marks = marks()
        repeat(2) { marks.mark("anna", match, null, endAt) }
        assertThat(marks.state.value.waiting).hasSize(1)
    }

    @Test
    fun `a Progression written since the mark wins`() = runTest {
        val marks = marks()
        marks.mark("anna", match, null, endAt)
        arrives()
        now = endAt
        dao.putProgress(ProgressEntity("anna", "e", 300, 1_500, now, "s", "S", "E", null))
        marks.applyArrived()

        assertThat(row()!!.positionSeconds).isEqualTo(300)
        assertThat(marks.state.value.waiting).isEmpty()
    }

    @Test
    fun `« Marquer comme non vu » since the mark wins`() = runTest {
        val marks = marks()
        marks.mark("anna", match, null, endAt)
        arrives()
        now = endAt
        dao.putProgress(ProgressEntity("anna", "e", 1_500, 1_500, now, "s", "S", "E", null))
        dao.deleteProgress("anna", "e", now + 1)
        marks.applyArrived()

        assertThat(row()!!.deletedAt).isNotNull()
        assertThat(marks.state.value.waiting).isEmpty()
    }

    @Test
    fun `an id given after the mark is the same Episode`() = runTest {
        val marks = marks()
        marks.mark("anna", match, null, endAt)
        val named = airing.copy(episode = EpisodeId("e"))
        marks.mark("anna", match.copy(airing = named), null, endAt)
        assertThat(marks.state.value.waiting.map { it.airing }).containsExactly(named)
        marks.cancel("anna", airing)
        assertThat(marks.state.value.waiting).isEmpty()
    }

    @Test
    fun `without a certain Episode nothing is marked`() = runTest {
        val marks = marks()
        marks.mark("anna", match.copy(airing = null), arrived, endAt)
        assertThat(row()).isNull()
        assertThat(marks.state.value.waiting).isEmpty()
    }

    @Test
    fun `the automatic setting is off by default, by Profile, and kept`() = runTest {
        val marks = marks()
        assertThat(marks.state.value.automatic).isEmpty()
        marks.setAutomatic("anna", true)
        assertThat(store.saved.automatic).containsExactly("anna")

        val later = marks()
        later.awaitRestored()
        assertThat(later.state.value.automatic).containsExactly("anna")
        later.setAutomatic("anna", false)
        assertThat(store.saved.automatic).isEmpty()
    }

    @Test
    fun `a deleted Profile takes its marks and its setting along`() = runTest {
        val marks = marks()
        marks.mark("anna", match, null, endAt)
        marks.mark("foyer", match, null, endAt)
        marks.setAutomatic("anna", true)
        profiles.value = listOf(foyer)
        runCurrent()

        assertThat(store.saved.waiting.map { it.profile }).containsExactly("foyer")
        assertThat(store.saved.automatic).isEmpty()
    }

    @Test
    fun `Profiles not read yet delete nothing`() = runTest {
        store.saved = LiveMarkState(automatic = setOf("anna"))
        profiles.value = emptyList()
        val marks = marks()
        runCurrent()
        assertThat(marks.state.value.automatic).containsExactly("anna")
    }

    @Test
    fun `the codec keeps every field, and an unreadable text is empty`() {
        val waiting = listOf(
            WaitingMark("anna", airing, "Un si grand soleil", endAt, now),
            WaitingMark("foyer", Airing(ShowId("a"), EpisodeId("x"), 5), "« Été »", 6, 7),
        )
        assertThat(LiveMarkCodec.decode(LiveMarkCodec.encode(waiting))).isEqualTo(waiting)
        assertThat(LiveMarkCodec.decode("{")).isEmpty()
    }
}
