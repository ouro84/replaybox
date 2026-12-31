package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.CatalogStore
import com.replaybox.core.data.FakeCatalogDao
import com.replaybox.core.data.FakeProvider
import com.replaybox.core.data.LiveMarkState
import com.replaybox.core.data.LiveMarkStore
import com.replaybox.core.data.LiveMarks
import com.replaybox.core.data.LiveMatcher
import com.replaybox.core.data.LiveWatchTime
import com.replaybox.core.data.episode
import com.replaybox.core.data.show
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import com.replaybox.core.model.LiveReplay
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.ShowId
import com.replaybox.core.profile.Profile
import com.replaybox.provider.api.Provider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class LiveReplayModelTest {
    private val startAt = 1_000_000_000_000L
    private val endAt = startAt + 100_000
    private val channel = LiveChannelId("france-3")
    private val onAir = LiveProgramme("Direct", "Du mardi", startAt, endAt, null, LiveReplay(ShowId("s")))
    private val dao = FakeCatalogDao()
    private val catalog = CatalogStore(dao, currentProfileId = { "anna" }, clock = { startAt })
    private val time = LiveWatchTime()
    private val season = Season(SeasonId("s:1"), ShowId("s"), 1, "Saison 1")
    private val online = episode("e", "s:1").copy(title = "Épisode 12", broadcastAt = Instant.ofEpochMilli(startAt), durationSeconds = 60)
    private lateinit var marks: LiveMarks

    private suspend fun TestScope.model(inReplay: Boolean = true, page: (() -> Provider)? = null): LiveReplayModel {
        dao.putListing("ch", listOf(show("s", "Un si grand soleil")), startAt)
        val provider = FakeProvider(seasonsResult = listOf(season), episodesResult = if (inReplay) listOf(online) else emptyList())
        val matcher = LiveMatcher(catalog, { listOf("ch") }, { page?.invoke() ?: provider })
        val store = object : LiveMarkStore {
            override fun read() = LiveMarkState()
            override fun write(state: LiveMarkState) = Unit
        }
        val profiles = MutableStateFlow(listOf(Profile("anna", "Anna", colorIndex = 0)))
        marks = LiveMarks(store, catalog, matcher, profiles, backgroundScope, StandardTestDispatcher(testScheduler), clock = { startAt })
        return LiveReplayModel(matcher, catalog, marks, time, { "anna" }, backgroundScope, backgroundScope)
    }

    private fun LiveReplayModel.watchSeconds(from: Int, to: Int) {
        for (second in from until to) watched(startAt + second * 1_000L, startAt + (second + 1) * 1_000L)
    }

    @Test
    fun `a matched programme offers both actions, and each one its inverse`() = runTest {
        val model = model()
        model.onScreen(channel, onAir)
        runCurrent()
        assertThat(model.offer.value).isEqualTo(LiveOffer("Un si grand soleil", "Épisode 12", pinned = false, seen = LiveSeen.UNWATCHED))
        assertThat(model.offer.value!!.target).isEqualTo("Un si grand soleil · Épisode 12")

        model.togglePin()
        model.toggleSeen()
        runCurrent()
        assertThat(model.offer.value!!.pinned).isTrue()
        assertThat(model.offer.value!!.seen).isEqualTo(LiveSeen.WATCHED)

        model.togglePin()
        model.toggleSeen()
        runCurrent()
        assertThat(model.offer.value!!.pinned).isFalse()
        assertThat(model.offer.value!!.seen).isEqualTo(LiveSeen.UNWATCHED)
    }

    @Test
    fun `an Épisode not in the replay yet waits, and the wait can be cancelled`() = runTest {
        val model = model(inReplay = false)
        model.onScreen(channel, onAir)
        runCurrent()
        // Named by the Direct for want of the replay's own title.
        assertThat(model.offer.value!!.episodeTitle).isEqualTo("Du mardi")
        model.toggleSeen()
        runCurrent()
        assertThat(model.offer.value!!.seen).isEqualTo(LiveSeen.WAITING)
        model.toggleSeen()
        runCurrent()
        assertThat(model.offer.value!!.seen).isEqualTo(LiveSeen.UNWATCHED)
        assertThat(dao.progressRows).isEmpty()
    }

    @Test
    fun `nothing is offered without a match, nor « vu » without an Épisode`() = runTest {
        val model = model()
        model.onScreen(channel, onAir.copy(replay = null))
        runCurrent()
        assertThat(model.offer.value).isNull()

        model.onScreen(channel, onAir.copy(replay = LiveReplay(ShowId("s"), hasEpisode = false)))
        runCurrent()
        assertThat(model.offer.value!!.seen).isEqualTo(LiveSeen.NONE)
    }

    @Test
    fun `a page that failed is asked again while the programme is on`() = runTest {
        var down = true
        val good = FakeProvider(seasonsResult = listOf(season), episodesResult = listOf(online))
        val model = model { if (down) FakeProvider(seasonsError = java.io.IOException("down")) else good }
        model.onScreen(channel, onAir)
        runCurrent()
        assertThat(model.offer.value!!.episodeTitle).isEqualTo("Du mardi")

        down = false
        advanceTimeBy(LiveReplayModel.ASK_AGAIN_MS + 1)
        runCurrent()
        assertThat(model.offer.value!!.episodeTitle).isEqualTo("Épisode 12")
    }

    @Test
    fun `a match that comes later shows, without the programme changing`() = runTest {
        val model = model()
        dao.putListing("ch", emptyList(), startAt)
        catalog.profileSwitched()
        model.onScreen(channel, onAir)
        runCurrent()
        assertThat(model.offer.value).isNull()

        catalog.remember("ch", show("s", "Un si grand soleil"))
        advanceTimeBy(LiveReplayModel.ASK_AGAIN_MS + 1)
        runCurrent()
        assertThat(model.offer.value).isNotNull()
    }

    @Test
    fun `two quick presses on Favoris cancel out`() = runTest {
        val model = model()
        model.onScreen(channel, onAir)
        runCurrent()
        repeat(2) { model.togglePin() }
        runCurrent()
        assertThat(model.offer.value!!.pinned).isFalse()
    }

    @Test
    fun `the next programme takes the offer away at once`() = runTest {
        val model = model()
        model.onScreen(channel, onAir)
        runCurrent()
        model.onScreen(channel, onAir.copy(startAt = endAt, endAt = endAt + 1, replay = null))
        assertThat(model.offer.value).isNull()
        model.togglePin()
        model.toggleSeen()
        runCurrent()
        assertThat(dao.progressRows).isEmpty()
        assertThat(dao.favoriteRows).isEmpty()
    }

    @Test
    fun `80 percent watched marks by itself, only when the Profile asked for it`() = runTest {
        val model = model()
        model.onScreen(channel, onAir)
        runCurrent()
        model.watchSeconds(0, 90)
        runCurrent()
        assertThat(dao.progressRows).isEmpty()

        marks.setAutomatic("anna", true)
        model.watchSeconds(90, 91)
        runCurrent()
        assertThat(model.offer.value!!.seen).isEqualTo(LiveSeen.WATCHED)
    }

    @Test
    fun `a guide that moves the programme on air loses neither the time watched nor the mark`() = runTest {
        // France 4 on 2026-12-31: « 15:33 – 16:05 » became « 15:38 – 16:10 » while on air.
        val named = onAir.copy(replay = LiveReplay(ShowId("s"), EpisodeId("later")))
        val moved = named.copy(startAt = startAt + 10_000, endAt = endAt + 10_000)
        val model = model(inReplay = false)
        marks.setAutomatic("anna", true)
        model.onScreen(channel, named)
        runCurrent()
        model.watchSeconds(0, 60)

        model.onScreen(channel, moved)
        assertThat(model.offer.value!!.seen).isEqualTo(LiveSeen.UNWATCHED)
        model.watchSeconds(60, 91)
        runCurrent()
        assertThat(model.offer.value!!.seen).isEqualTo(LiveSeen.WAITING)

        // Cancelled by hand, it stays so when the guide moves back.
        model.toggleSeen()
        model.onScreen(channel, named)
        runCurrent()
        model.watchSeconds(91, 95)
        runCurrent()
        assertThat(model.offer.value!!.seen).isEqualTo(LiveSeen.UNWATCHED)
    }

    @Test
    fun `what was watched before the guide knew the programme counts`() = runTest {
        // France 4 on 2026-12-31: the guide named « 16:27 – 16:41 » some minutes after it had begun.
        val model = model()
        marks.setAutomatic("anna", true)
        model.onScreen(channel, null)
        model.watchSeconds(0, 30)
        model.onScreen(channel, onAir)
        runCurrent()
        model.watchSeconds(30, 81)
        runCurrent()
        assertThat(model.offer.value!!.seen).isEqualTo(LiveSeen.WATCHED)
    }

    @Test
    fun `under 80 percent nothing is marked`() = runTest {
        val model = model()
        marks.setAutomatic("anna", true)
        model.onScreen(channel, onAir)
        runCurrent()
        model.watchSeconds(0, 79)
        runCurrent()
        assertThat(dao.progressRows).isEmpty()
    }

    @Test
    fun `what the viewer unmarked is not marked again by itself`() = runTest {
        val model = model()
        marks.setAutomatic("anna", true)
        model.onScreen(channel, onAir)
        runCurrent()
        model.watchSeconds(0, 81)
        runCurrent()
        assertThat(model.offer.value!!.seen).isEqualTo(LiveSeen.WATCHED)
        model.toggleSeen()
        runCurrent()
        model.watchSeconds(81, 95)
        runCurrent()
        assertThat(model.offer.value!!.seen).isEqualTo(LiveSeen.UNWATCHED)
    }
}
