package com.replaybox.core.data

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.Channel
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.ProgressContext
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.provider.api.CachedProvider
import org.junit.Test

/** A Chaîne whose calls must stay few and that lists recent Programmes only (Arte). */
class RecentListingTest {
    private val dao = FakeCatalogDao()
    private var now = 1_000_000_000_000L
    private val catalog = CatalogStore(dao) { now }
    private val hour = 3_600_000L
    private val arte = Channel("arte", "Arte")

    private fun provider(vararg shows: Show, error: Exception? = null) = FakeProvider(
        channel = arte, showsResult = shows.toList(), showsError = error, listingMaxAgeMs = 12 * hour, listsRecentOnly = true,
    )

    @Test
    fun `a recent listing is not fetched again at launch, an old one is`() = blocking<Unit> {
        val network = provider(show("a", "A"))
        val cached = CachedProvider(network, catalog)
        assertThat(catalog.refreshListings(listOf(cached))).isEqualTo(0)

        now += 11 * hour
        assertThat(catalog.refreshListings(listOf(cached))).isEqualTo(0)
        assertThat(network.showsCalls).isEqualTo(1)

        now += hour
        catalog.refreshListings(listOf(cached))
        assertThat(network.showsCalls).isEqualTo(2)
    }

    @Test
    fun `a failed refresh is tried again at the next launch`() = blocking<Unit> {
        val down = provider(error = java.io.IOException("offline"))
        assertThat(catalog.refreshListings(listOf(down))).isEqualTo(1)
        assertThat(catalog.refreshListings(listOf(down))).isEqualTo(1)
        assertThat(down.showsCalls).isEqualTo(2)
        assertThat(catalog.unreachableChannels()).containsExactly("arte")
    }

    @Test
    fun `a clock set back does not freeze the listing`() = blocking<Unit> {
        val network = provider(show("a", "A"))
        catalog.refreshListings(listOf(network))
        now -= 48 * hour
        catalog.refreshListings(listOf(network))
        assertThat(network.showsCalls).isEqualTo(2)
    }

    @Test
    fun `the other Chaînes keep their refresh at every launch`() = blocking<Unit> {
        val tf1 = FakeProvider(channel = Channel("tf1", "TF1"), showsResult = listOf(show("t", "T")))
        repeat(3) { catalog.refreshListings(listOf(tf1)) }
        assertThat(tf1.showsCalls).isEqualTo(3)
    }

    @Test
    fun `what the household pinned or watched lately outlives the recent pages`() = blocking<Unit> {
        catalog.refreshListings(listOf(provider(show("pinned", "Épinglé"), show("watched", "Vu"), show("old", "Ancien"))))
        catalog.toggleFavorite(ShowId("pinned"))
        catalog.saveProgress(EpisodeId("e"), 600, 3_000, ProgressContext(ShowId("watched"), "Vu", "É", null))
        now += 13 * hour

        catalog.refreshListings(listOf(provider(show("new", "Nouveau"))))
        assertThat(catalog.favoriteShows(listOf("arte")).map { it.title }).containsExactly("Épinglé")
        assertThat(dao.shows("arte").map { it.id.value }).containsExactly("new", "pinned", "watched")
        // Kept for Favoris and « À suivre », not for the rails: no Genre any more.
        assertThat(dao.shows("arte").filter { it.genres.isNotEmpty() }.map { it.id.value }).containsNoneOf("pinned", "watched")

        now += 31 * 24 * hour
        catalog.toggleFavorite(ShowId("pinned"))
        catalog.refreshListings(listOf(provider(show("new", "Nouveau"))))
        assertThat(dao.shows("arte").map { it.id.value }).containsExactly("new")
    }

    @Test
    fun `a Chaîne with a whole Index still drops what it no longer lists`() = blocking<Unit> {
        val tf1 = Channel("tf1", "TF1")
        catalog.refreshListings(listOf(FakeProvider(channel = tf1, showsResult = listOf(show("a", "A")))))
        catalog.toggleFavorite(ShowId("a"))
        catalog.refreshListings(listOf(FakeProvider(channel = tf1, showsResult = listOf(show("b", "B")))))
        assertThat(dao.shows("tf1").map { it.id.value }).containsExactly("b")
    }

    @Test
    fun `an opened search result is listed, once, without making the listing look fresh`() = blocking<Unit> {
        catalog.refreshListings(listOf(provider(show("a", "A"))))
        val at = dao.listingAt("arte")
        now += hour

        catalog.remember("arte", show("found", "Trouvé", com.replaybox.core.model.Genre.MOVIES))
        assertThat(catalog.genreRails(listOf("arte"))).isEmpty()
        catalog.remember("arte", show("a", "Autre titre"))

        assertThat(catalog.listedShow(ShowId("found"), listOf("arte"))?.show?.title).isEqualTo("Trouvé")
        assertThat(catalog.listedShow(ShowId("a"), listOf("arte"))?.show?.title).isEqualTo("A")
        assertThat(dao.listingAt("arte")).isEqualTo(at)
        catalog.toggleFavorite(ShowId("found"))
        assertThat(catalog.favoriteShows(listOf("arte")).map { it.title }).containsExactly("Trouvé")
    }
}
