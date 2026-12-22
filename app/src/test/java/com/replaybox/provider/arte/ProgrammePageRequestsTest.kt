package com.replaybox.provider.arte

import com.google.common.truth.Truth.assertThat
import com.replaybox.app.ui.ProgrammeViewReads
import com.replaybox.core.data.CatalogStore
import com.replaybox.core.data.FakeCatalogDao
import com.replaybox.core.data.blocking
import com.replaybox.core.data.episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.ProgressContext
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.ShowId
import com.replaybox.provider.api.CachedProvider
import org.junit.Test

/** What the Programme page asks Arte while it stays open and the store ticks (ShowScreen). */
class ProgrammePageRequestsTest {
    private val arte = FakeArte()
    private var now = ARTE_NOW.toEpochMilli()
    private val dao = FakeCatalogDao()
    private val catalog = CatalogStore(dao) { now }
    private val provider = CachedProvider(
        ArteProvider(ArteHttp(arte, retryDelayMs = 0, budget = ArteBudget { now }), InMemoryArteLinksStore()) { now },
        catalog,
    )
    private val show = ShowId("arte:RC-1")
    private val seasons = (1..8).map { Season(SeasonId("arte:RC-1:$it"), show, it, "Saison $it") }

    /** The requests of the opening, then of [ticks] ticks of the store. */
    private suspend fun openThenTick(ticks: Int): Pair<Int, Int> {
        // A history: every Saison counts for the hero, and none is cached.
        catalog.saveProgress(EpisodeId("arte:1-001-A"), 600, 3_000, ProgressContext(show, "La série", "É", null))
        val reads = ProgrammeViewReads()
        suspend fun read() = reads.read { catalog.programmeView(provider, show, seasons, listOf("arte")) }
        read()
        val opening = arte.urls.size
        repeat(ticks) { read() }
        return opening to arte.urls.size - opening
    }

    @Test
    fun `after a 429 the ticks ask nothing`() = blocking<Unit> {
        arte.fail("/collections/", ArteHttpException(429))
        val (opening, repeated) = openThenTick(5)
        assertThat(opening).isEqualTo(1)
        assertThat(repeated).isEqualTo(0)
    }

    @Test
    fun `after a 503 the ticks ask once an hour`() = blocking<Unit> {
        arte.fail("/collections/")
        val (opening, repeated) = openThenTick(5)
        // One try and its retry, for the first Saison only.
        assertThat(opening).isEqualTo(2)
        // One try and its retry.
        assertThat(repeated).isEqualTo(2)
    }

    @Test
    fun `a cached series past its 12 h asks for one Saison while Arte refuses, and shows them all`() = blocking<Unit> {
        dao.putSeasons(show.value, seasons, now)
        for (season in seasons) dao.putEpisodes(season.id.value, listOf(episode("arte:1-00${season.number}-A", season.id.value)), now)
        catalog.markWatched(EpisodeId("arte:1-001-A"), 3_000, ProgressContext(show, "La série", "É", null))
        catalog.markWatched(EpisodeId("arte:1-008-A"), 3_000, ProgressContext(show, "La série", "É", null))
        now += 13 * 3_600_000L
        arte.fail("/collections/", ArteHttpException(429))
        val view = catalog.programmeView(provider, show, seasons, listOf("arte"))
        assertThat(arte.urls).hasSize(1)
        assertThat(view.watchedSeasons.map { it.value }).containsExactly("arte:RC-1:1", "arte:RC-1:8")
    }

    @Test
    fun `an opening cut by a tick is still the viewer's`() = blocking<Unit> {
        val reads = ProgrammeViewReads()
        val background = ArrayList<Boolean>()
        suspend fun read(cut: Boolean) = runCatching {
            reads.read {
                background += com.replaybox.provider.api.BackgroundWork.isIn(kotlin.coroutines.coroutineContext)
                if (cut) throw kotlinx.coroutines.CancellationException("tick")
                com.replaybox.core.data.ProgrammeView(null, emptySet())
            }
        }
        read(cut = true)
        read(cut = false)
        read(cut = false)
        assertThat(background).containsExactly(false, false, true).inOrder()
    }
}
