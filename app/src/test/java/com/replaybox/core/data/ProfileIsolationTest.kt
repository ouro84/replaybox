package com.replaybox.core.data

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.ProgressContext
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.UpNextItem
import org.junit.Test

/**
 * Two Profiles on one device (ROADMAP « Profils »): each keeps its own Progress, pins and
 * « À suivre » dismissals; the catalogue cache stays shared.
 */
class ProfileIsolationTest {

    private val now = 1_700_000_000_000L
    private var current = "anna"
    private val dao = FakeCatalogDao()
    private val catalog = CatalogStore(dao, currentProfileId = { current }, clock = { now })
    private val channels = listOf("test")

    private fun context(show: String) = ProgressContext(ShowId(show), "Programme $show", "Épisode", null)

    @Test
    fun `progress belongs to the profile that watched`() = blocking<Unit> {
        dao.putListing("test", listOf(show("s1", "Koh-Lanta")), now)
        catalog.saveProgress(EpisodeId("e1"), 754, 3600, context("s1"))

        current = "zoe"

        assertThat(catalog.progressFor(EpisodeId("e1"))).isNull()
        assertThat(catalog.resumeAtFor(EpisodeId("e1"))).isNull()
        assertThat(catalog.continueWatching(channels)).isEmpty()
        assertThat(catalog.episodeProgress(listOf(EpisodeId("e1")))).isEmpty()
        assertThat(catalog.resumeFor(ShowId("s1"), channels)).isNull()

        current = "anna"

        assertThat(catalog.progressFor(EpisodeId("e1"))?.positionSeconds).isEqualTo(754)
        assertThat(catalog.continueWatching(channels).map { it.episodeId }).containsExactly(EpisodeId("e1"))
    }

    @Test
    fun `pins belong to the profile that pinned`() = blocking<Unit> {
        dao.putListing("test", listOf(show("s1", "Koh-Lanta")), now)
        assertThat(catalog.toggleFavorite(ShowId("s1"))).isTrue()

        current = "zoe"

        assertThat(catalog.isFavorite(ShowId("s1"))).isFalse()
        assertThat(catalog.favoriteShows(channels)).isEmpty()
        assertThat(catalog.favoriteChannelShows(channels)).isEmpty()
        // Zoé pins it too, then unpins: Anna keeps hers.
        assertThat(catalog.toggleFavorite(ShowId("s1"))).isTrue()
        assertThat(catalog.toggleFavorite(ShowId("s1"))).isFalse()

        current = "anna"

        assertThat(catalog.isFavorite(ShowId("s1"))).isTrue()
    }

    @Test
    fun `a dismissal from « À suivre » hides the card for that profile only`() = blocking<Unit> {
        dao.putListing("test", listOf(show("s1", "Koh-Lanta")), now)
        catalog.saveProgress(EpisodeId("e1"), 754, 3600, context("s1"))
        current = "zoe"
        catalog.saveProgress(EpisodeId("e1"), 900, 3600, context("s1"))
        val zoeCard = catalog.upNext(channels).single()

        catalog.removeFromUpNext(zoeCard)

        assertThat(catalog.upNext(channels)).isEmpty()
        assertThat(dao.dismissals("zoe")).containsExactly("s1", "e1")
        current = "anna"
        assertThat(dao.dismissals("anna")).isEmpty()
        assertThat((catalog.upNext(channels).single() as UpNextItem.InProgress).resume.positionSeconds).isEqualTo(754)
    }

    @Test
    fun `removing and unwatching leave traces dated by the store clock`() = blocking<Unit> {
        catalog.saveProgress(EpisodeId("e1"), 754, 3600, context("s1"))
        catalog.toggleFavorite(ShowId("s1"))

        catalog.markUnwatched(EpisodeId("e1"))
        catalog.toggleFavorite(ShowId("s1"))

        assertThat(dao.progressRows.getValue("anna" to "e1").deletedAt).isEqualTo(now)
        assertThat(dao.favoriteRows.getValue("anna" to "s1").deletedAt).isEqualTo(now)
    }

    @Test
    fun `a profile switch ticks the store so screens reload`() {
        val before = catalog.updates.value

        catalog.profileSwitched()

        assertThat(catalog.updates.value).isEqualTo(before + 1)
    }

    @Test
    fun `toggling a pin reads and writes one profile`() = blocking<Unit> {
        var calls = 0
        val switching = CatalogStore(dao, currentProfileId = { if (++calls == 1) "anna" else "zoe" }, clock = { now })

        switching.toggleFavorite(ShowId("s1"))

        assertThat(dao.favoriteIds("anna")).containsExactly("s1")
        assertThat(dao.favoriteIds("zoe")).isEmpty()
    }

    @Test
    fun `each operation resolves the current profile once`() = blocking<Unit> {
        var calls = 0
        val counting = CatalogStore(dao, currentProfileId = { calls++; "anna" }, clock = { now })
        dao.putListing("test", listOf(show("s1", "Koh-Lanta")), now)
        counting.saveProgress(EpisodeId("e1"), 754, 3600, context("s1"))
        counting.toggleFavorite(ShowId("s1"))

        for (operation in listOf<suspend () -> Unit>(
            { counting.upNext(channels) },
            { counting.toggleFavorite(ShowId("s1")) },
            { counting.programmeView(FakeProvider(), ShowId("s1"), emptyList(), channels) },
            { counting.refreshPinned(channels, { FakeProvider() }) },
            { counting.markWatched(EpisodeId("e1"), 3600) },
        )) {
            calls = 0
            operation()
            assertThat(calls).isEqualTo(1)
        }
    }
}
