package com.replaybox.provider.francetv

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import com.replaybox.core.google.FakeHttp
import com.replaybox.core.model.Channel
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import org.junit.Test

/** The replay of a region: France TV's page of its antenna, recorded on 2026-12-31 (extra images left out). */
class FtvRegionProviderTest {

    private val http = FakeHttp()
    private val logos = mutableListOf<String>()
    private var held = emptySet<ShowId>()
    private val bretagne = FtvProvider(
        "france-3_bretagne", Channel("france-3_bretagne", "France 3 Bretagne"), FtvHttp(http.client),
        heldElsewhere = { asked -> held.intersect(asked.toSet()) },
        onLogo = { logos += it },
    )

    private fun shows(): List<Show> = blocking {
        http.enqueue(200, "ftv_channel_france-3_bretagne.json")
        bretagne.shows(null)
    }

    @Test
    fun `lists the region's Programmes`() {
        val shows = shows()

        assertThat(shows).hasSize(24)
        assertThat(shows.map { it.id.value }).containsAtLeast("ftv::france-3_bretagne_ici-12-13-bretagne", "ftv::france-3_bretagne_littoral")
        assertThat(http.requests.single().url.encodedPath).isEqualTo("/apps/channels/france-3_bretagne")
    }

    @Test
    fun `a Programme that a national Chaîne lists stays there`() {
        held = setOf(ShowId("ftv::sport_le-lundi-c-est-rauzy"), ShowId("ftv::france-2_absent"))

        val shows = shows()

        assertThat(shows).hasSize(23)
        assertThat(shows.map { it.id.value }).doesNotContain("ftv::sport_le-lundi-c-est-rauzy")
    }

    @Test
    fun `the page gives the antenna's logo, in a TV-sized width`() {
        shows()

        assertThat(logos).containsExactly("https://medias.france.tv/q7S6yDT3VS8k6qzJX4WTzS_xJaw/450x0/filters:quality(85)/y/l/x/phpbyvxly.png")
    }

    @Test
    fun `a territory's page reads like a region's`() {
        val mayotte = FtvProvider(
            "la1ere_mayotte", Channel("la1ere_mayotte", "Mayotte La 1ère"), FtvHttp(http.client),
            localPages = { listOf("la1ere_mayotte") }, onLogo = { logos += it },
        )
        http.enqueue(200, "ftv_channel_la1ere_mayotte.json")

        val shows = blocking { mayotte.shows(null) }

        assertThat(shows).hasSize(44)
        assertThat(shows.map { it.id.value }).contains("ftv::la1ere_mayotte_le-19h-a-mayotte")
        assertThat(logos).containsExactly("https://medias.france.tv/bfQAXu_pCQaLsvxwWuAAkePdogc/450x0/filters:quality(85)/k/v/f/phpqoefvk.png")
    }

    @Test
    fun `a page without a logo is no failure`() {
        http.enqueueBody(200, """{"label":"Bretagne","item":{"images":null},"collections":[]}""")

        assertThat(blocking { bretagne.shows(null) }).isEmpty()
        assertThat(logos).isEmpty()
    }

    @Test
    fun `a regional Programme is at home on its page while that region is chosen`() {
        fun home(pages: List<String>, id: String) =
            FtvProvider("france-2", Channel("france-2", "France 2"), FtvHttp(http.client), localPages = { pages }).homeOf(ShowId(id))
        val littoral = "ftv::france-3_bretagne_littoral"

        assertThat(home(listOf("france-3_bretagne"), littoral)).isEqualTo("france-3_bretagne")
        assertThat(home(emptyList(), littoral)).isEqualTo("france-3")
        assertThat(home(listOf("france-3_bretagne"), "ftv::france-3_bretagne-sud")).isEqualTo("france-3")
        assertThat(home(listOf("france-3_bretagne"), "ftv::france-5_c-dans-l-air")).isEqualTo("france-5")
        assertThat(home(listOf("france-3_bretagne", "la1ere_mayotte"), "ftv::la1ere_mayotte_colocs")).isEqualTo("la1ere_mayotte")
        // Common to La 1ère, or another territory's: on the page that lists it.
        assertThat(home(listOf("france-3_bretagne", "la1ere_mayotte"), "ftv::la1ere_cut")).isEqualTo("la1ere_mayotte")
        assertThat(home(listOf("france-3_bretagne", "la1ere_mayotte"), "ftv::la1ere_guadeloupe_l-etoile-du-jour")).isEqualTo("la1ere_mayotte")
        assertThat(home(listOf("france-3_bretagne"), "ftv::la1ere_cut")).isEqualTo("france-2")
    }
}
