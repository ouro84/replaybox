package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.show
import com.replaybox.core.model.Genre
import com.replaybox.core.data.FakeProvider
import com.replaybox.core.data.blocking
import com.replaybox.core.model.Channel
import org.junit.Test

/** SPEC §Recherche: fusion by normalized title, first Chaîne wins. */
class SearchFusionTest {

    @Test
    fun `merges providers deduplicating normalized titles`() {
        val tf1 = listOf(
            show("tf1-marleau", "Capitaine Marleau", Genre.CRIME_THRILLER),
            show("tf1-tracker", "Tracker"),
        )
        val ftv = listOf(
            show("ftv-marleau", "CAPITAINE MARLEAU", Genre.SERIES),
            show("ftv-code-rouge", "Code Rouge"),
        )
        val fused = SearchFusion.fuse("marleau", listOf(tf1, ftv))
        assertThat(fused.map { it.id.value }).containsExactly("tf1-marleau")

        val all = SearchFusion.fuse("e", listOf(tf1, ftv))
        assertThat(all.map { it.id.value }).containsExactly("tf1-marleau", "tf1-tracker", "ftv-code-rouge").inOrder()
    }

    @Test
    fun `ignores results not matching the query`() {
        val results = SearchFusion.fuse("zzz", listOf(listOf(show("a", "Alpha"))))
        assertThat(results).isEmpty()
    }

    @Test
    fun `accent differences do not split results`() {
        val one = listOf(show("a", "César Wagner"))
        val two = listOf(show("b", "cesar wagner"))
        assertThat(SearchFusion.fuse("cesar", listOf(one, two)).map { it.id.value })
            .containsExactly("a")
    }

    @Test
    fun `every Provider failing is a failure, not an empty result`() {
        val hits = blocking {
            SearchFusion.search(
                listOf(
                    FakeProvider(channel = Channel("tf1", "TF1+"), searchError = java.io.IOException("offline")),
                    FakeProvider(channel = Channel("ftv", "France TV"), searchError = java.io.IOException("offline")),
                ),
                "tracker",
            )
        }
        assertThat(hits.failed).isTrue()
        assertThat(hits.filtered(null, null)).isEmpty()
    }

    @Test
    fun `one Provider failing keeps the other's results`() {
        val hits = blocking {
            SearchFusion.search(
                listOf(
                    FakeProvider(channel = Channel("tf1", "TF1+"), showsResult = listOf(show("t", "Tracker"))),
                    FakeProvider(channel = Channel("ftv", "France TV"), searchError = java.io.IOException("offline")),
                ),
                "tracker",
            )
        }
        assertThat(hits.failed).isFalse()
        assertThat(hits.filtered(null, null).map { it.show.title }).containsExactly("Tracker")
        assertThat(hits.channels.map { it.channelId }).containsExactly("tf1", "ftv").inOrder()
    }

    @Test(expected = kotlinx.coroutines.CancellationException::class)
    fun `cancellation is not swallowed as a failure`() {
        blocking {
            SearchFusion.search(
                listOf(FakeProvider(searchError = kotlinx.coroutines.CancellationException("new query"))),
                "tracker",
            )
        }
    }

    @Test
    fun `one character searches every Provider`() {
        val provider = FakeProvider(channel = Channel("tf1", "TF1+"), showsResult = listOf(show("t", "Tracker")))

        val hits = blocking { SearchFusion.search(listOf(provider), " t ") }

        assertThat(provider.searchCalls).isEqualTo(1)
        assertThat(hits.query).isEqualTo("t")
        assertThat(hits.filtered(null, null).map { it.show.title }).containsExactly("Tracker")
    }

    @Test
    fun `an empty query asks no Provider`() {
        val provider = FakeProvider(channel = Channel("tf1", "TF1+"))

        val hits = blocking { SearchFusion.search(listOf(provider), "  ") }

        assertThat(provider.searchCalls).isEqualTo(0)
        assertThat(hits.channels).isEmpty()
        assertThat(hits.failed).isFalse()
    }

    @Test
    fun fusedResultsAreRanked() {
        val a = listOf(show("experts", "Les Experts"))
        val b = listOf(show("expedition", "Expédition X"))
        assertThat(SearchFusion.fuse("exp", listOf(a, b)).map { it.id.value })
            .containsExactly("expedition", "experts").inOrder()
    }

    // ---- A Chaîne whose server is asked (Arte) ----

    private val local = FakeProvider(channel = Channel("tf1", "TF1+"), showsResult = listOf(show("t", "Guerre et Paix")))

    private fun remote(vararg titles: String, error: Exception? = null) = FakeProvider(
        channel = Channel("arte", "Arte"),
        showsResult = titles.map { show("arte:$it", it) },
        searchError = error,
        searchesRemotely = true,
    )

    private fun twoSteps(
        remote: FakeProvider,
        cached: List<com.replaybox.core.model.Show> = emptyList(),
        inResults: Boolean = false,
        providers: List<FakeProvider> = listOf(local, remote),
    ): Pair<SearchHits, SearchHits> {
        lateinit var first: SearchHits
        val last = blocking {
            SearchFusion.search(providers, "guerre", cached = { _, _ -> cached }, inResults = { inResults }) {
                assertThat(remote.searchCalls).isEqualTo(0)
                first = it
            }
        }
        return first to last
    }

    private fun SearchHits.titles() = filtered(null, null).map { it.show.title }

    @Test
    fun `local answers and the cache show before the server is even asked`() {
        val (first, last) = twoSteps(remote("Guerre froide", "La guerre"), cached = listOf(show("arte:La guerre", "La guerre")))

        assertThat(first.titles()).containsExactly("Guerre et Paix", "La guerre")
        assertThat(first.complete).isFalse()
        assertThat(last.titles()).containsExactly("Guerre et Paix", "Guerre froide", "La guerre")
        assertThat(last.complete).isTrue()
    }

    @Test
    fun `a server that fails leaves the others and its cache`() {
        val down = remote(error = java.io.IOException("offline"))

        assertThat(twoSteps(down, cached = listOf(show("a", "La guerre"))).second.titles()).containsExactly("Guerre et Paix", "La guerre")
        val (first, last) = twoSteps(remote(error = java.io.IOException("offline")), providers = listOf(remote(error = java.io.IOException("offline"))))
        assertThat(first.failed).isFalse()
        assertThat(last.failed).isTrue()
    }

    @Test
    fun `once the viewer is in the results, later answers go after them`() {
        val shown = FakeProvider(channel = Channel("tf1", "TF1+"), showsResult = listOf(show("t", "La guerre des mondes")))
        fun arrive(inResults: Boolean) = remote("Guerre froide", "La guerre des mondes")
            .let { twoSteps(it, inResults = inResults, providers = listOf(shown, it)).second }

        // « Guerre froide » ranks first; « La guerre des mondes » is one card either way.
        assertThat(arrive(inResults = false).titles()).containsExactly("Guerre froide", "La guerre des mondes").inOrder()
        val late = arrive(inResults = true)
        assertThat(late.titles()).containsExactly("La guerre des mondes", "Guerre froide").inOrder()
        assertThat(late.filtered(setOf("arte"), null).map { it.channelId }.distinct()).containsExactly("arte")
    }

    @Test
    fun `without such a Chaîne nothing is emitted twice`() {
        val hits = blocking {
            SearchFusion.search(listOf(local), "guerre", { _, _ -> emptyList() }, { false }) { throw AssertionError("one step") }
        }
        assertThat(hits.titles()).containsExactly("Guerre et Paix")
    }

    @Test
    fun `a visit left before the server answered searches again`() {
        val state = SearchUiState()
        state.query = "guerre"
        state.hits = SearchHits("guerre", listOf(ChannelHits("tf1", emptyList()), ChannelHits("arte", emptyList(), pending = true)))
        assertThat(state.needsSearch(fromRetry = false)).isTrue()

        state.hits = SearchHits("guerre", listOf(ChannelHits("tf1", emptyList()), ChannelHits("arte", emptyList())))
        assertThat(state.needsSearch(fromRetry = false)).isFalse()
    }

    @Test
    fun `a late answer already on screen under another title is not listed twice`() {
        val known = show("arte:RC-1", "La guerre, le magazine")
        val hits = SearchHits(
            "guerre",
            listOf(ChannelHits("arte", listOf(known)), ChannelHits("arte", listOf(show("arte:RC-1", "Sujet de guerre")), late = true)),
        )
        assertThat(hits.filtered(null, null).map { it.show.id.value }).containsExactly("arte:RC-1")
    }

    @Test
    fun `what the server found shows even when its title does not hold the query`() {
        val server = object : com.replaybox.provider.api.Provider by remote() {
            override suspend fun search(query: String) = listOf(show("arte:RC-1", "Tracks"), show("arte:2-000-A", "La guerre"))
        }
        val hits = blocking { SearchFusion.search(listOf(local, server), "guerre", { _, _ -> emptyList() }, { false }) {} }
        assertThat(hits.titles()).containsExactly("Guerre et Paix", "La guerre", "Tracks").inOrder()
    }

    @Test
    fun `the server is asked after 1,2 s without a key`() {
        assertThat(SearchFusion.DEBOUNCE_MS + SearchFusion.REMOTE_DEBOUNCE_MS).isEqualTo(1_200)
    }
}
