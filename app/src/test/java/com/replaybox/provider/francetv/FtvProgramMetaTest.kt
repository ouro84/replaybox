package com.replaybox.provider.francetv

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import com.replaybox.core.google.FakeHttp
import com.replaybox.core.model.Channel
import com.replaybox.core.model.Genre
import com.replaybox.core.model.ShowId
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * The meta endpoint (apps/program/meta/<path>) carries the same category /
 * sub_categories shape as the listing items; both fixtures recorded
 * 2026-11-05 document the taxonomies behind the canonical Genre mapping.
 */
class FtvProgramMetaTest {

    @Test
    fun `marleau maps to crime thriller`() {
        val meta = FtvTestFixtures.load("ftv_program_meta_capitaine-marleau.json")
        val genres = FtvGenres.map(
            FtvJson.str(meta, "category", "url_complete"),
            FtvJson.objects(meta["sub_categories"]).mapNotNull { FtvJson.str(it, "url_complete") },
        )
        assertThat(genres).containsExactly(Genre.SERIES, Genre.CRIME_THRILLER)
    }

    @Test
    fun `magazine maps to documentary`() {
        val meta = FtvTestFixtures.load("ftv_program_meta_ca-commence-aujourd-hui.json")
        val genres = FtvGenres.map(
            FtvJson.str(meta, "category", "url_complete"),
            FtvJson.objects(meta["sub_categories"]).mapNotNull { FtvJson.str(it, "url_complete") },
        )
        assertThat(genres).containsExactly(Genre.DOCUMENTARY)
    }

    @Test
    fun `the page of a Programme in no listing gives all a card needs`() {
        val http = FakeHttp().apply { enqueue(200, "ftv_program_meta_capitaine-marleau.json") }
        val provider = FtvProvider("france-2", Channel("france-2", "France 2"), FtvHttp(http.client))

        val show = blocking { provider.show(ShowId("ftv::france-2_capitaine-marleau")) }!!

        assertThat(show.id.value).isEqualTo("ftv::france-2_capitaine-marleau")
        assertThat(show.title).isEqualTo("Capitaine Marleau")
        assertThat(show.synopsis).startsWith("Élément atypique")
        assertThat(show.posterUrl).isNotNull()
        assertThat(show.backdropUrl).isNotNull()
        assertThat(show.genres).containsExactly(Genre.SERIES, Genre.CRIME_THRILLER)
        assertThat(http.requests.single().url.encodedPath).isEqualTo("/apps/program/meta/france-2_capitaine-marleau")
    }

    @Test
    fun `a Programme France TV no longer has is null, another failure is thrown`() {
        val http = FakeHttp().apply { enqueue(404); enqueue(503) }
        val provider = FtvProvider("france-2", Channel("france-2", "France 2"), FtvHttp(http.client))

        assertThat(blocking { provider.show(ShowId("ftv::x")) }).isNull()
        assertThrows(FtvHttpException::class.java) { blocking { provider.show(ShowId("ftv::x")) } }
    }

    @Test
    fun `a page without a name is no Programme`() {
        val nameless = kotlinx.serialization.json.Json.parseToJsonElement("""{"label":null}""") as kotlinx.serialization.json.JsonObject
        assertThat(FtvParsers.showFromMeta(nameless, ShowId("ftv::x"))).isNull()
    }

    @Test
    fun `a path names its Chaine, else the first one takes it`() {
        val provider = FtvProvider("france-2", Channel("france-2", "France 2"))

        assertThat(provider.homeOf(ShowId("ftv::france-5_science-grand-format"))).isEqualTo("france-5")
        assertThat(provider.homeOf(ShowId("ftv::sport_multisports"))).isEqualTo("france-2")
    }
}
