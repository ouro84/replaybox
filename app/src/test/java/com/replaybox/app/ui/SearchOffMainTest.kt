package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.CatalogStore
import com.replaybox.core.data.FakeCatalogDao
import com.replaybox.core.data.FakeProvider
import com.replaybox.core.data.show
import com.replaybox.core.health.InMemoryLocalHealthStore
import com.replaybox.core.model.Channel
import com.replaybox.core.model.Show
import com.replaybox.core.profile.RegionChoice
import com.replaybox.provider.api.CachedProvider
import com.replaybox.provider.api.HealthTrackingProvider
import com.replaybox.provider.api.Provider
import com.replaybox.provider.francetv.FtvProvider
import com.replaybox.provider.francetv.FtvRegions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Typing stays fluid (issue #178): the search leaves the screen's thread, and France TV is read once per query. */
class SearchOffMainTest {

    private val threads: MutableSet<Thread> = Collections.synchronizedSet(HashSet())

    private fun provider(id: String, remote: Boolean = false, answer: suspend (String) -> List<Show>): Provider =
        object : Provider by FakeProvider(channel = Channel(id, id), searchesRemotely = remote) {
            override suspend fun search(query: String): List<Show> = answer(query)
        }

    /** Shows that note which thread reads them. */
    private fun watched(vararg shows: Show): List<Show> = object : AbstractList<Show>() {
        override val size: Int get() = shows.size
        override fun get(index: Int): Show {
            threads += Thread.currentThread()
            return shows[index]
        }
    }

    // ---- Off the caller's thread ----

    @Test
    fun `the catalogue is searched off the caller's thread, which alone is given the results`() = runBlocking<Unit> {
        val caller = Thread.currentThread()
        fun found(id: String): List<Show> {
            threads += Thread.currentThread()
            return listOf(show(id, "Guerre $id"))
        }
        val callbacks = ArrayList<Thread>()

        SearchFusion.search(
            listOf(provider("tf1") { found("tf1") }, provider("arte", remote = true) { found("arte") }),
            "guerre",
            cached = { _, _ -> found("cached") },
            inResults = { callbacks += Thread.currentThread(); false },
        ) { callbacks += Thread.currentThread() }

        assertThat(threads).isNotEmpty()
        assertThat(threads).doesNotContain(caller)
        assertThat(callbacks.distinct()).containsExactly(caller)
    }

    @Test
    fun `the results are ranked off the caller's thread, and the screen ranks nothing again`() = runBlocking<Unit> {
        val hits = SearchHits("guerre", listOf(ChannelHits("tf1", watched(show("a", "La guerre"), show("b", "Guerre")))))

        val ready = hits.prepared(setOf("tf1"), null)
        val shown = ready.filtered(setOf("tf1"), null)

        assertThat(shown.map { it.show.id.value }).containsExactly("b", "a").inOrder()
        assertThat(threads).isNotEmpty()
        assertThat(threads).doesNotContain(Thread.currentThread())
        assertThat(ready.filtered(setOf("tf1"), null)).isSameInstanceAs(shown)
    }

    @Test
    fun `results kept for one filter are never shown under another`() = runBlocking<Unit> {
        val hits = SearchHits("guerre", listOf(ChannelHits("tf1", listOf(show("a", "Guerre"))), ChannelHits("m6", listOf(show("b", "La guerre")))))
            .prepared(null, null)

        assertThat(hits.filtered(setOf("m6"), null).map { it.show.id.value }).containsExactly("b")
        assertThat(hits.filtered(null, com.replaybox.core.model.Genre.SERIES)).isEmpty()
        assertThat(hits.filtered(null, null).map { it.show.id.value }).containsExactly("a", "b").inOrder()
    }

    // ---- The next letter ----

    @Test
    fun `the next letter does not wait for the search it replaces`() = runBlocking<Unit> {
        val busy = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val ended = AtomicBoolean()
        val tf1 = provider("tf1") { query ->
            if (query == "g") {
                busy.complete(Unit)
                release.await(2, TimeUnit.SECONDS) // a processor at work, deaf to cancellation
                ended.set(true)
            }
            listOf(show("a", "Guerre"))
        }
        val first = launch { SearchFusion.search(listOf(tf1), "g") }
        busy.await()
        first.cancel()

        val next = SearchFusion.search(listOf(tf1), "gu")

        assertThat(ended.get()).isFalse()
        assertThat(next.filtered(null, null).map { it.show.title }).containsExactly("Guerre")
        release.countDown()
    }

    @Test
    fun `a fusion no longer wanted stops on the way`() {
        var seen = 0
        assertThrows(CancellationException::class.java) {
            SearchFusion.fuse("guerre", listOf(List(10) { show("s$it", "Guerre $it") })) {
                seen += 1
                if (seen == 3) throw CancellationException("next letter")
            }
        }
        assertThat(seen).isEqualTo(3)
    }

    // ---- France TV, once per query ----

    /** The France TV Chaînes of [choice], wrapped and wired as in the app: one search for them all. */
    private fun franceTv(choice: RegionChoice, search: suspend (String) -> List<Show>): List<Provider> =
        FtvRegions.searched(choice).map { id ->
            CachedProvider(
                HealthTrackingProvider(FtvProvider(id, Channel(id, id), localSearch = search), ProviderGroups.FRANCETV, InMemoryLocalHealthStore()),
                CatalogStore(FakeCatalogDao()),
            )
        }

    private val bretagne = RegionChoice("france-3-bretagne")

    @Test
    fun `France TV is filtered once per query, its region included, and every Chaîne has the answer`() = runBlocking<Unit> {
        val passes = AtomicInteger()
        val ftv = franceTv(bretagne) { passes.incrementAndGet(); listOf(show("f", "Guerre")) }

        val hits = SearchFusion.search(ftv, "guerre")

        assertThat(passes.get()).isEqualTo(1)
        assertThat(hits.channels.map { it.channelId }).isEqualTo(FtvRegions.searched(bretagne))
        for (channel in hits.channels) assertThat(channel.shows.orEmpty().map { it.id.value }).containsExactly("f")

        SearchFusion.search(ftv, "guerres")
        assertThat(passes.get()).isEqualTo(2)
    }

    @Test
    fun `a France TV pass that fails fails for each of its Chaînes, not for the others`() = runBlocking<Unit> {
        val ftv = franceTv(RegionChoice()) { throw java.io.IOException("disk") }

        val hits = SearchFusion.search(listOf(provider("tf1") { listOf(show("a", "Guerre")) }) + ftv, "guerre")

        assertThat(hits.channels.filter { it.shows == null }.map { it.channelId }).isEqualTo(CatalogStore.FTV_CHANNEL_IDS)
        assertThat(hits.failed).isFalse()
    }

    // ---- Same results, same order (green before the change too) ----

    private fun listed(id: String, title: String, recent: Int) = show(id, title).copy(recentEpisodeCount = recent)

    private fun results(choice: RegionChoice, channelIds: Set<String>?): List<Pair<String, String?>> = runBlocking {
        val dao = FakeCatalogDao()
        dao.putListing("france-2", listOf(listed("f2-froide", "Guerre froide", 2), listed("f2-la", "La guerre", 0), listed("f2-paix", "Guerre et paix", 2)), 0)
        // The same title as on France 2 with more Épisodes, and a Programme France 2 lists too.
        dao.putListing("france-3", listOf(listed("f3", "Guerre", 5), listed("f3-froide", "GUERRE FROIDE", 4), listed("f2-paix", "Guerre et paix", 2)), 0)
        dao.putListing("france-3_bretagne", listOf(listed("fb", "Guerre en mer", 2), listed("fb-autre", "Littoral", 9)), 0)
        val store = CatalogStore(dao)
        val tf1 = provider("tf1") { listOf(listed("t", "La guerre des mondes", 1)) }
        val hits = SearchFusion.search(listOf(tf1) + franceTv(choice) { store.searchShows(FtvRegions.searched(choice), it) }, "guerre")
        hits.filtered(channelIds, null).map { it.show.id.value to it.channelId }
    }

    @Test
    fun `every Chaîne and a region keep their order`() {
        assertThat(results(bretagne, null)).containsExactly(
            "f3" to "france-2", "f3-froide" to "france-2", "f2-paix" to "france-2", "fb" to "france-2", "t" to "tf1", "f2-la" to "france-2",
        ).inOrder()
        assertThat(results(RegionChoice(), null)).containsExactly(
            "f3" to "france-2", "f3-froide" to "france-2", "f2-paix" to "france-2", "t" to "tf1", "f2-la" to "france-2",
        ).inOrder()
    }

    @Test
    fun `one Chaîne keeps its order`() {
        assertThat(results(bretagne, setOf("france-3_bretagne"))).containsExactly(
            "f3" to "france-3_bretagne", "f3-froide" to "france-3_bretagne", "f2-paix" to "france-3_bretagne",
            "fb" to "france-3_bretagne", "f2-la" to "france-3_bretagne",
        ).inOrder()
        assertThat(results(bretagne, setOf("tf1"))).containsExactly("t" to "tf1")
    }
}
