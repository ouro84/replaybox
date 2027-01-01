package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.show
import com.replaybox.core.model.Genre
import com.replaybox.core.data.FakeProvider
import com.replaybox.core.data.blocking
import com.replaybox.core.model.Channel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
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

    /** Arte and TV5MONDE+, each answering when its gate opens; what the screen is given, in order. */
    private class TwoServers(val inResults: () -> Boolean = { false }, arte: List<String>, tv5: List<String>) {
        val arteGate = CompletableDeferred<Unit>()
        val tv5Gate = CompletableDeferred<Unit>()
        val shown = ArrayList<SearchHits>()
        private val providers = listOf(
            FakeProvider(channel = Channel("tf1", "TF1+"), showsResult = listOf(show("t", "Guerre et Paix"))),
            server("arte", arte, arteGate),
            server("tv5", tv5, tv5Gate),
        )

        private fun server(id: String, titles: List<String>, gate: CompletableDeferred<Unit>) =
            object : com.replaybox.provider.api.Provider by FakeProvider(channel = Channel(id, id), searchesRemotely = true) {
                override suspend fun search(query: String): List<com.replaybox.core.model.Show> {
                    gate.await()
                    return titles.map { show("$id:$it", it) }
                }
            }

        /** [first] opens once the local answers show, [second] once the first answer does. */
        fun run(first: CompletableDeferred<Unit>, second: CompletableDeferred<Unit>): SearchHits = blocking {
            SearchFusion.search(providers, "guerre", { _, _ -> emptyList() }, inResults) {
                shown += it
                (if (shown.size == 1) first else second).complete(Unit)
            }
        }
    }

    @Test
    fun `each server's answer shows when it arrives, and the search ends with the last`() {
        for (arteFirst in listOf(true, false)) {
            val servers = TwoServers(arte = listOf("La guerre"), tv5 = listOf("Une guerre"))
            val gates = listOf(servers.arteGate, servers.tv5Gate).let { if (arteFirst) it else it.reversed() }

            val last = servers.run(gates[0], gates[1])

            assertThat(servers.shown).hasSize(2)
            assertThat(servers.shown[1].titles()).containsExactly("Guerre et Paix", if (arteFirst) "La guerre" else "Une guerre").inOrder()
            assertThat(servers.shown.map { it.complete }).containsExactly(false, false)
            assertThat(last.titles()).containsExactly("Guerre et Paix", "La guerre", "Une guerre")
            assertThat(last.complete).isTrue()
        }
    }

    @Test
    fun `the results move once at most, later answers go after what is on screen`() {
        val servers = TwoServers(arte = listOf("Guerre froide"), tv5 = listOf("Guerre", "Guerre froide"))

        val last = servers.run(servers.arteGate, servers.tv5Gate)

        // « Guerre » would rank first.
        assertThat(last.titles()).isEqualTo(servers.shown[1].titles() + "Guerre")
    }

    @Test
    fun `among the results, each answer goes under the one before`() {
        val servers = TwoServers(inResults = { true }, arte = listOf("La guerre"), tv5 = listOf("Guerre"))

        val last = servers.run(servers.tv5Gate, servers.arteGate)

        assertThat(last.titles()).containsExactly("Guerre et Paix", "Guerre", "La guerre").inOrder()
    }

    @Test
    fun `a search given up by one server is given up, never left waiting`() {
        val server = object : com.replaybox.provider.api.Provider by remote() {
            override suspend fun search(query: String): List<com.replaybox.core.model.Show> = throw kotlinx.coroutines.CancellationException("new query")
        }
        val end = org.junit.Assert.assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            blocking { withTimeout(10_000) { SearchFusion.search(listOf(local, server), "guerre", { _, _ -> emptyList() }, { false }) {} } }
        }
        assertThat(end).hasMessageThat().contains("new query")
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
