package com.replaybox.core.data

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.Channel
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.ProgressContext
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.provider.api.CachedProvider
import kotlinx.coroutines.launch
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
    fun `a daily listing is not asked again after twelve hours by a Genre, nor at launch`() = blocking<Unit> {
        val network = FakeProvider(channel = Channel("tv5mondeplus", "TV5MONDE+"), showsResult = listOf(show("a", "A")), listingMaxAgeMs = 24 * hour)
        val cached = CachedProvider(network, catalog)
        catalog.refreshListings(listOf(cached))

        now += 23 * hour
        assertThat(cached.shows(null).map { it.title }).containsExactly("A")
        catalog.refreshListings(listOf(cached))
        assertThat(network.showsCalls).isEqualTo(1)

        now += hour
        cached.shows(null)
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

    @Test
    fun `an incomplete listing drops nothing, Genres kept, and the next complete one does`() = blocking<Unit> {
        val movies = com.replaybox.core.model.Genre.MOVIES
        catalog.refreshListings(listOf(provider(show("a", "A", movies), show("b", "B", movies))))
        now += 12 * hour
        val partial = FakeProvider(
            channel = arte, showsResult = listOf(show("c", "C", movies)), listingMaxAgeMs = 12 * hour, listsRecentOnly = true, complete = false,
        )
        assertThat(catalog.refreshListings(listOf(partial))).isEqualTo(0)
        assertThat(dao.shows("arte").filter { movies in it.genres }.map { it.id.value }).containsExactly("a", "b", "c")

        now += 12 * hour
        catalog.refreshListings(listOf(provider(show("c", "C", movies))))
        assertThat(dao.shows("arte").map { it.id.value }).containsExactly("c")
    }

    @Test
    fun `the listing is stored before its refinement, which replaces it`() = blocking<Unit> {
        val seen = ArrayList<List<String>>()
        val network = object : com.replaybox.provider.api.Provider by provider(show("7-1", "Le magazine")) {
            override suspend fun listing() = com.replaybox.provider.api.Listing(shows(null))
            override suspend fun refineListing(): com.replaybox.provider.api.Listing {
                seen += dao.shows("arte").map { it.id.value }
                return com.replaybox.provider.api.Listing(listOf(show("RC-7", "Le magazine")))
            }
        }
        catalog.refreshListings(listOf(network))
        assertThat(seen).containsExactly(listOf("7-1"))
        assertThat(dao.shows("arte").map { it.id.value }).containsExactly("RC-7")
    }

    @Test
    fun `leaving Home neither loses the pass nor starts a second one`() = blocking<Unit> {
        kotlinx.coroutines.coroutineScope {
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            val network = object : com.replaybox.provider.api.Provider by provider(show("a", "A")) {
                var passes = 0
                override suspend fun listing(): com.replaybox.provider.api.Listing {
                    passes += 1
                    gate.await()
                    return com.replaybox.provider.api.Listing(shows(null))
                }
            }
            val shared = CatalogStore(dao, passScope = this) { now }
            val home = launch { shared.refreshListings(listOf(network)) }
            kotlinx.coroutines.yield()
            kotlinx.coroutines.yield()
            home.cancel()
            val back = launch { shared.refreshListings(listOf(network)) }
            kotlinx.coroutines.yield()
            gate.complete(Unit)
            back.join()
            assertThat(network.passes).isEqualTo(1)
            assertThat(dao.shows("arte").map { it.id.value }).containsExactly("a")
        }
    }

    @Test
    fun `what the household keeps follows a Programme to its new id, art included`() = blocking<Unit> {
        catalog.refreshListings(listOf(provider(show("7-1", "Le magazine"))))
        catalog.toggleFavorite(ShowId("7-1"))
        catalog.saveProgress(EpisodeId("e"), 600, 3_000, ProgressContext(ShowId("7-1"), "Le magazine", "É", null))
        val told = FakeProvider(channel = arte, listsRecentOnly = true, moved = mapOf("7-1" to "RC-7"))

        assertThat(catalog.currentShow(told, ShowId("7-1"))).isEqualTo(ShowId("RC-7"))

        assertThat(catalog.favoriteShows(listOf("arte")).map { it.id.value to it.title }).containsExactly("RC-7" to "Le magazine")
        assertThat(catalog.continueWatching(listOf("arte")).single().showId).isEqualTo(ShowId("RC-7"))
        assertThat(catalog.resumeFor(ShowId("RC-7"), listOf("arte"))?.episodeId).isEqualTo(EpisodeId("e"))
    }

    @Test
    fun `a refresh that names the collection moves the pins and the Progress with it`() = blocking<Unit> {
        catalog.refreshListings(listOf(provider(show("7-1", "Le magazine"))))
        catalog.toggleFavorite(ShowId("7-1"))
        catalog.saveProgress(EpisodeId("e"), 600, 3_000, ProgressContext(ShowId("7-1"), "Le magazine", "É", null))
        now += 12 * hour
        val told = FakeProvider(
            channel = arte, showsResult = listOf(show("RC-7", "Le magazine")), listingMaxAgeMs = 12 * hour,
            listsRecentOnly = true, moved = mapOf("7-1" to "RC-7"),
        )

        catalog.refreshListings(listOf(told))

        assertThat(dao.shows("arte").map { it.id.value }).containsExactly("RC-7")
        assertThat(catalog.favoriteShows(listOf("arte")).map { it.id.value }).containsExactly("RC-7")
        assertThat(catalog.continueWatching(listOf("arte")).single().showId).isEqualTo(ShowId("RC-7"))
    }

    @Test
    fun `a pin arriving by Sync is read once from its page, after the first listing`() = blocking<Unit> {
        dao.putFavorite(com.replaybox.core.profile.Profiles.FOYER_ID, "RC-9", now)
        val network = FakeProvider(
            channel = arte, showsResult = listOf(show("a", "A")), listsRecentOnly = true, showResult = show("RC-9", "Tracks"),
        )
        catalog.adoptHousehold(listOf("arte")) { network }
        assertThat(network.showCalls).isEqualTo(0)

        catalog.refreshListings(listOf(network))
        repeat(2) { catalog.adoptHousehold(listOf("arte")) { network } }

        assertThat(catalog.favoriteShows(listOf("arte")).map { it.title }).containsExactly("Tracks")
        assertThat(network.showCalls).isEqualTo(1)
        // Another Chaîne's missing pin stays as it always was.
        val tf1 = FakeProvider(channel = Channel("tf1", "TF1"), showsResult = listOf(show("t", "T")), showResult = show("x", "X"))
        dao.putFavorite(com.replaybox.core.profile.Profiles.FOYER_ID, "x", now)
        catalog.refreshListings(listOf(tf1))
        catalog.adoptHousehold(listOf("tf1")) { tf1 }
        assertThat(tf1.showCalls).isEqualTo(0)
    }

    @Test
    fun `what moved takes the collection's title when it is known`() = blocking<Unit> {
        catalog.refreshListings(listOf(provider(show("7-1", "Sujet du jour"))))
        catalog.toggleFavorite(ShowId("7-1"))
        catalog.saveProgress(EpisodeId("e"), 600, 3_000, ProgressContext(ShowId("7-1"), "Sujet du jour", "É", null))
        val told = FakeProvider(
            channel = arte, listsRecentOnly = true, moved = mapOf("7-1" to "RC-7"), titles = mapOf("RC-7" to "Le magazine"),
        )

        catalog.currentShow(told, ShowId("7-1"))

        assertThat(catalog.favoriteShows(listOf("arte")).single().title).isEqualTo("Le magazine")
        assertThat(catalog.continueWatching(listOf("arte")).single().showTitle).isEqualTo("Le magazine")
    }

    /** Arte with a page that answers when the test lets it. */
    private fun slowArte(gate: kotlinx.coroutines.CompletableDeferred<Unit>, asked: MutableList<String>) =
        object : com.replaybox.provider.api.Provider by FakeProvider(channel = arte, listsRecentOnly = true) {
            override suspend fun show(id: ShowId): Show {
                asked += id.value
                gate.await()
                return show(id.value, "Tracks")
            }
        }

    @Test
    fun `the pins of the other Chaînes do not wait for a slow Arte`() = blocking<Unit> {
        val foyer = com.replaybox.core.profile.Profiles.FOYER_ID
        dao.putListing("arte", emptyList(), now)
        dao.putListing("tf1", listOf(show("t", "T")), now)
        dao.putFavorite(foyer, "RC-9", now)
        dao.putFavorite(foyer, "t", now)
        val tf1 = FakeProvider(channel = Channel("tf1", "TF1"))
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = slowArte(gate, ArrayList())
        kotlinx.coroutines.coroutineScope {
            val visit = launch { catalog.refreshPinned(listOf("tf1", "arte"), { if (it.value == "t") tf1 else slow }) }
            repeat(20) { kotlinx.coroutines.yield() }
            assertThat(tf1.seasonsCalls).isEqualTo(1)
            gate.complete(Unit)
            visit.join()
        }
        assertThat(catalog.favoriteShows(listOf("arte")).map { it.title }).containsExactly("Tracks")
    }

    @Test
    fun `a Sync during a visit to Home asks for a missing pin once`() = blocking<Unit> {
        dao.putListing("arte", emptyList(), now)
        dao.putFavorite(com.replaybox.core.profile.Profiles.FOYER_ID, "RC-9", now)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val asked = ArrayList<String>()
        val slow = slowArte(gate, asked)
        kotlinx.coroutines.coroutineScope {
            repeat(2) { launch { catalog.adoptHousehold(listOf("arte")) { slow } } }
            repeat(20) { kotlinx.coroutines.yield() }
            gate.complete(Unit)
        }
        assertThat(asked).containsExactly("RC-9")
    }

    @Test
    fun `the pins read longest ago go first, the never read ones before them`() = blocking<Unit> {
        val ids = listOf("recent", "old", "older", "never")
        dao.putListing("arte", ids.map { show(it, it) }, now)
        for (id in ids) dao.putFavorite(com.replaybox.core.profile.Profiles.FOYER_ID, id, now)
        dao.putSeasons("recent", emptyList(), now - 13 * hour)
        dao.putSeasons("old", emptyList(), now - 20 * hour)
        dao.putSeasons("older", emptyList(), now - 30 * hour)
        val asked = ArrayList<String>()
        val network = object : com.replaybox.provider.api.Provider by provider() {
            override suspend fun seasons(show: ShowId): List<com.replaybox.core.model.Season> {
                asked += show.value
                return emptyList()
            }
        }
        catalog.refreshPinned(listOf("arte"), { network }, parallelism = 1)
        assertThat(asked).containsExactly("never", "older", "old", "recent").inOrder()
    }

    @Test
    fun `the pins of a Chaîne whose calls are capped are read one at a time`() = blocking<Unit> {
        val ids = listOf("a", "b", "c", "d")
        dao.putListing("arte", ids.map { show(it, it) }, now)
        dao.putListing("tf1", ids.map { show("t$it", it) }, now)
        for (id in ids.flatMap { listOf(it, "t$it") }) dao.putFavorite(com.replaybox.core.profile.Profiles.FOYER_ID, id, now)
        class Counting(origin: com.replaybox.provider.api.Provider) : com.replaybox.provider.api.Provider by origin {
            var running = 0
            var most = 0
            override suspend fun seasons(show: ShowId): List<com.replaybox.core.model.Season> {
                running += 1
                most = maxOf(most, running)
                repeat(3) { kotlinx.coroutines.yield() }
                running -= 1
                return emptyList()
            }
        }
        val capped = Counting(provider())
        val tf1 = Counting(FakeProvider(channel = Channel("tf1", "TF1")))
        assertThat(catalog.refreshPinned(listOf("tf1", "arte"), { if (it.value.startsWith("t")) tf1 else capped })).isEqualTo(8)
        assertThat(capped.most).isEqualTo(1)
        assertThat(tf1.most).isEqualTo(3)
    }

    @Test
    fun `without a network the pins of a Chaîne stop at the first one, the others go on`() = blocking<Unit> {
        val foyer = com.replaybox.core.profile.Profiles.FOYER_ID
        dao.putListing("arte", listOf(show("a", "A"), show("b", "B"), show("c", "C")), now)
        dao.putListing("tf1", listOf(show("t", "T"), show("u", "U")), now)
        for (id in listOf("a", "b", "c", "RC-9", "t", "u")) dao.putFavorite(foyer, id, now)
        val offline = FakeProvider(
            channel = arte, seasonsError = com.replaybox.provider.api.UnreachableException("offline"),
            listingMaxAgeMs = 12 * hour, listsRecentOnly = true,
        )
        val tf1 = FakeProvider(channel = Channel("tf1", "TF1"), seasonsError = java.io.IOException("503"))
        catalog.refreshPinned(listOf("tf1", "arte"), { if (it.value in setOf("t", "u")) tf1 else offline }, parallelism = 1)
        assertThat(offline.seasonsCalls + offline.showCalls).isEqualTo(1)
        assertThat(tf1.seasonsCalls).isEqualTo(2)

        catalog.refreshPinned(listOf("arte"), { offline }, parallelism = 1)
        assertThat(offline.seasonsCalls).isEqualTo(2)
    }

    @Test
    fun `household rows without a Genre stay out of Search and of the Chaîne's chip`() = blocking<Unit> {
        catalog.refreshListings(listOf(provider(show("a", "Tracks", com.replaybox.core.model.Genre.MOVIES))))
        catalog.remember("arte", show("kept", "Tracks, le retour"))
        val arteOnly = setOf("arte")
        assertThat(catalog.searchShows(listOf("arte"), "tracks", arteOnly).map { it.id.value }).containsExactly("a")
        assertThat(catalog.browse(listOf("arte"), null, arteOnly).map { it.show.id.value }).containsExactly("a")
        // The other Chaînes list Programmes without a Genre: nothing changes for them.
        assertThat(catalog.searchShows(listOf("arte"), "tracks")).hasSize(2)
    }
}
