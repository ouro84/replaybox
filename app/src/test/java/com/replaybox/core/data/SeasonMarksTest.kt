package com.replaybox.core.data

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.EpisodeProgress
import com.replaybox.core.model.ProgressContext
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.UpNextItem
import org.junit.Test

/** « Marquer la Saison comme vue » and « non vue » (issue #114). */
class SeasonMarksTest {

    private var now = 1_000L
    private var profile = "anna"
    private val dao = FakeCatalogDao()
    private val catalog = CatalogStore(dao, currentProfileId = { profile }, clock = { now })
    private val show = ShowId("marleau")

    private fun season(n: Int) = Season(SeasonId("s$n"), show, n, "Saison $n")

    private fun episodes(season: Season, count: Int, duration: Int? = 3000) = (1..count).map { n ->
        Episode(EpisodeId("${season.id.value}e$n"), season.id, "Épisode $n", null, null, duration, "https://art/$n.jpg", number = n)
    }

    private val s1 = season(1)
    private val s2 = season(2)
    private val first = episodes(s1, 3)
    private val second = episodes(s2, 2)

    private suspend fun watched(episodes: List<Episode>) =
        catalog.episodeProgress(episodes.map { it.id }).filterValues { it.watched }.keys.map { it.value }

    private suspend fun watchPart(episode: Episode, seconds: Long) =
        catalog.saveProgress(episode.id, seconds, 3000, ProgressContext(show, "Marleau", episode.title, null))

    // ---- What the menu offers ----

    private val half = EpisodeProgress(1500, 3000, watched = false)
    private val whole = EpisodeProgress(3000, 3000, watched = true)

    @Test
    fun `an untouched Saison can only be marked watched, a finished one only unwatched`() {
        val untouched = SeasonMarks.of(first, emptyMap())
        assertThat(untouched).isEqualTo(SeasonMarks(toWatch = 3, toForget = 0))
        assertThat(untouched.canMarkUnwatched).isFalse()
        val finished = SeasonMarks.of(first, first.associate { it.id to whole })
        assertThat(finished).isEqualTo(SeasonMarks(toWatch = 0, toForget = 3))
        assertThat(finished.canMarkWatched).isFalse()
    }

    @Test
    fun `a Saison watched in part, or just started, offers both`() {
        assertThat(SeasonMarks.of(first, mapOf(first[0].id to whole, first[1].id to half))).isEqualTo(SeasonMarks(toWatch = 2, toForget = 2))
        assertThat(SeasonMarks.of(first, mapOf(first[0].id to half))).isEqualTo(SeasonMarks(toWatch = 3, toForget = 1))
        assertThat(SeasonMarks.of(emptyList(), emptyMap())).isEqualTo(SeasonMarks(0, 0))
    }

    // ---- Watched ----

    @Test
    fun `every listed Episode reads watched, in one write and one refresh`() = blocking<Unit> {
        val ticks = catalog.updates.value

        catalog.markSeasonWatched(first, show, "Marleau")

        assertThat(watched(first)).containsExactly("s1e1", "s1e2", "s1e3")
        assertThat(watched(second)).isEmpty()
        assertThat(catalog.updates.value).isEqualTo(ticks + 1)
        assertThat(dao.progressWrites).isEqualTo(1)
        val row = dao.progress("anna", "s1e2")!!
        assertThat(row.showId).isEqualTo("marleau")
        assertThat(row.showTitle).isEqualTo("Marleau")
        assertThat(row.episodeTitle).isEqualTo("Épisode 2")
        assertThat(row.thumbnailUrl).isEqualTo("https://art/2.jpg")
    }

    @Test
    fun `an Episode already watched keeps its row and its date`() = blocking<Unit> {
        catalog.markWatched(first[0].id, 3000)
        now = 5_000

        catalog.markSeasonWatched(first, show, "Marleau")

        assertThat(dao.progress("anna", "s1e1")!!.updatedAt).isEqualTo(1_000)
        assertThat(dao.progress("anna", "s1e2")!!.updatedAt).isEqualTo(5_000)
    }

    @Test
    fun `nothing left to mark writes nothing`() = blocking<Unit> {
        catalog.markSeasonWatched(first, show, "Marleau")
        val ticks = catalog.updates.value
        val writes = dao.progressWrites

        catalog.markSeasonWatched(first, show, "Marleau")
        catalog.markSeasonUnwatched(second)

        assertThat(catalog.updates.value).isEqualTo(ticks)
        assertThat(dao.progressWrites).isEqualTo(writes)
    }

    @Test
    fun `an Episode without a known duration reads watched too`() = blocking<Unit> {
        val unknown = episodes(s1, 2, duration = null)
        catalog.markSeasonWatched(unknown, show, "Marleau")
        assertThat(watched(unknown)).containsExactly("s1e1", "s1e2")
    }

    // ---- Unwatched ----

    @Test
    fun `unwatched forgets the watched and the started, never another Saison`() = blocking<Unit> {
        catalog.markWatched(first[0].id, 3000)
        watchPart(first[1], 1500)
        catalog.markSeasonWatched(second, show, "Marleau")
        val ticks = catalog.updates.value
        now = 9_000

        catalog.markSeasonUnwatched(first)

        assertThat(catalog.episodeProgress(first.map { it.id })).isEmpty()
        assertThat(watched(second)).hasSize(2)
        assertThat(catalog.updates.value).isEqualTo(ticks + 1)
        // Dated traces: the other devices forget them too.
        assertThat(dao.progressRows["anna" to "s1e1"]!!.deletedAt).isEqualTo(9_000)
        assertThat(dao.progressRows["anna" to "s1e2"]!!.deletedAt).isEqualTo(9_000)
        assertThat(dao.progressRows["anna" to "s1e3"]).isNull()
    }

    // ---- Profiles ----

    @Test
    fun `only the current Profile is marked, read once`() = blocking<Unit> {
        var calls = 0
        val switching = CatalogStore(dao, currentProfileId = { if (++calls == 1) "anna" else "zoe" }, clock = { now })

        switching.markSeasonWatched(first, show, "Marleau")

        assertThat(calls).isEqualTo(1)
        assertThat(watched(first)).hasSize(3)
        profile = "zoe"
        assertThat(watched(first)).isEmpty()
    }

    // ---- « À suivre » ----

    @Test
    fun `a pinned series then offers the next Saison`() = blocking<Unit> {
        dao.putListing("test", listOf(Show(show, "Marleau", null, null, emptySet())), now)
        dao.putSeasons(show.value, listOf(s2, s1), now)
        dao.putEpisodes(s1.id.value, first, now)
        dao.putEpisodes(s2.id.value, second, now)
        catalog.toggleFavorite(show)
        watchPart(first[1], 1500)
        assertThat(catalog.upNext(listOf("test")).single()).isInstanceOf(UpNextItem.InProgress::class.java)

        catalog.markSeasonWatched(first, show, "Marleau")

        val offered = catalog.upNext(listOf("test")).single() as UpNextItem.NewEpisode
        assertThat(offered.episode.id.value).isEqualTo("s2e1")
    }

    @Test
    fun `a long Saison marked at once never hides what is being watched`() = blocking<Unit> {
        catalog.saveProgress(EpisodeId("film"), 1500, 6000, ProgressContext(ShowId("film"), "Un film", "Un film", null))
        now = 2_000

        catalog.markSeasonWatched(episodes(s1, 400), show, "Marleau")

        assertThat(catalog.continueWatching(listOf("test")).map { it.episodeId.value }).containsExactly("film")
    }
}
