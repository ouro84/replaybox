package com.replaybox.provider.arte

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.StreamType
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.api.ContentUnavailableException.Reason
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Instant

/** SPEC « Provider Arte », on pruned answers of 2026-12-21 and 22. */
class ArteParsersTest {

    private fun programme(fixture: String): ArteProgramme {
        val page = ArteParsers.page(arteFixture(fixture))
        val items = ArteParsers.episodeZones(page).flatMap { it.content.items }
        return ArteProgramme.of(page.title.orEmpty(), page.kind, ArteParsers.playable(items, ARTE_NOW))
    }

    @Test
    fun `a listing gives items and the next page`() {
        val content = ArteParsers.content(arteFixture("arte_zone_series_page1.json"))

        assertThat(content.items).hasSize(20)
        assertThat(content.next).contains("page=2")
        val film = content.items.first()
        assertThat(film.programId).isEqualTo("090544-000-A")
        assertThat(film.title).isEqualTo("Grand ciel")
        assertThat(film.durationSeconds).isEqualTo(5473)
        assertThat(film.end).isEqualTo(Instant.parse("2026-12-28T04:00:00Z"))
        assertThat(film.looksLikeEpisode).isFalse()
        val part = content.items[2]
        assertThat(part.baseTitle).isEqualTo("La tempête se lève")
        assertThat(part.part).isEqualTo("(2/2)")
        assertThat(part.partNumber).isEqualTo(2)
        assertThat(part.looksLikeEpisode).isTrue()
        assertThat(content.items[3].isCollection).isTrue()
    }

    @Test
    fun `search dates carry an offset and clips are told apart`() {
        val items = ArteParsers.content(arteFixture("arte_search_page2.json")).items

        assertThat(items.first().end).isEqualTo(Instant.parse("2027-11-30T04:00:00Z"))
        assertThat(items.first { it.programId == "112218-001-A" }.kind).isEqualTo("CLIP")
    }

    @Test
    fun `a series has one numbered Saison per sub-collection, newest first`() {
        val programme = programme("arte_collection_series.json")
        val show = ShowId("arte:RC-022391")

        val seasons = ArteParsers.seasons(show, programme)

        assertThat(seasons.first().number).isGreaterThan(seasons.last().number)
        assertThat(seasons.last().title).isEqualTo("Saison 1")
        assertThat(seasons.last().id).isEqualTo(SeasonId("arte:RC-022391:1"))
        assertThat(ArteParsers.showOf(seasons.last().id)).isEqualTo(show)
        val episodes = ArteParsers.episodes(seasons.last().id, programme)
        assertThat(episodes.map { it.number }).containsExactly(1, 2, 3).inOrder()
        assertThat(episodes.first().title).isEqualTo("Enquête 1 : La reine de la Baltique (1/3)")
        assertThat(episodes.first().id.value).isEqualTo("arte:050709-001-A")
    }

    @Test
    fun `a mini-series without a Saison number is the Saison 1, so its Épisodes follow each other`() {
        val programme = programme("arte_collection_mini_series.json")

        val seasons = ArteParsers.seasons(ShowId("arte:RC-021790"), programme)

        assertThat(seasons.map { it.number }).containsExactly(1)
        val episodes = ArteParsers.episodes(seasons.single().id, programme)
        assertThat(episodes.map { it.number to it.title }).containsExactly(
            1 to "Les hautes herbes (1/3)", 2 to "Les hautes herbes (2/3)", 3 to "Les hautes herbes (3/3)",
        ).inOrder()
    }

    @Test
    fun `a magazine keeps its videos zone only, newest first, without numbers`() {
        val programme = programme("arte_collection_magazine.json")

        assertThat(programme.items).hasSize(4)
        val seasons = ArteParsers.seasons(ShowId("arte:RC-014095"), programme)
        assertThat(seasons.map { it.title to it.number }).containsExactly("Saison 17" to null)
        val episodes = ArteParsers.episodes(seasons.single().id, programme)
        assertThat(episodes.first().title).isEqualTo("Génération Timothée Chalamet")
        assertThat(episodes.map { it.number }.distinct()).containsExactly(null)
    }

    @Test
    fun `clashing numbers make no play order`() {
        val item = ArteItem("1-001-A", "SHOW", "A", episode = 1)
        val programme = ArteProgramme.of("X", "TV_SERIES", listOf(item, item.copy(programId = "1-002-A")))

        assertThat(ArteParsers.seasons(ShowId("arte:RC-1"), programme).single().number).isNull()
    }

    @Test
    fun `a programme page names its collections`() {
        val page = ArteParsers.page(arteFixture("arte_program_magazine_episode.json"))

        val parents = page.zones.flatMap { it.content.items }.flatMap { it.parents }
        assertThat(parents.map { it.catalogType to it.id }).containsExactly("TOPIC" to "RC-016723", "MAGAZINE" to "RC-014095")
    }

    @Test
    fun `only the poster carries the title drawn by Arte`() {
        val url = "https://img/abc/__SIZE__"
        assertThat(ArteParsers.image(url, ArteParsers.POSTER)).isEqualTo("https://img/abc/500x750?type=TEXT")
        assertThat(ArteParsers.image("$url?type=TEXT", ArteParsers.POSTER)).isEqualTo("https://img/abc/500x750?type=TEXT")
        assertThat(ArteParsers.image("$url?type=TEXT", ArteParsers.BACKDROP)).isEqualTo("https://img/abc/1280x720")
        assertThat(ArteParsers.image(null, ArteParsers.POSTER)).isNull()
        assertThat(ArteParsers.image("http://img/abc/__SIZE__", ArteParsers.POSTER)).isNull()
    }

    // ---- Flux ----

    @Test
    fun `the Flux is the HLS master, without DRM`() {
        for (name in listOf("film", "documentary", "series_episode", "concert")) {
            val stream = ArteParsers.stream(arteFixture("arte_config_$name.json"), ARTE_NOW)
            assertThat(stream.type).isEqualTo(StreamType.HLS)
            assertThat(stream.manifestUrl).startsWith("https://manifest-arte.akamaized.net/")
            assertThat(stream.licenseUrl).isNull()
        }
    }

    @Test
    fun `split versions give the plain French one`() {
        val stream = ArteParsers.stream(arteFixture("arte_config_multi_stream.json"), ARTE_NOW)

        assertThat(stream.manifestUrl).endsWith("/VOF.m3u8")
    }

    private fun reason(fixture: String, now: Instant = ARTE_NOW, change: (String) -> String = { it }): Reason =
        assertThrows(ContentUnavailableException::class.java) { ArteParsers.stream(change(arteFixture(fixture)), now) }.reason

    @Test
    fun `the trailer of an announced programme is never played as the programme`() {
        assertThat(reason("arte_config_upcoming_clip.json")).isEqualTo(Reason.NOT_YET_AVAILABLE)
        // Even once the trailer's own rights are over.
        assertThat(reason("arte_config_upcoming_clip.json", Instant.parse("2027-02-01T00:00:00Z")))
            .isEqualTo(Reason.NOT_YET_AVAILABLE)
    }

    @Test
    fun `a programme whose rights have not begun is not yet online, whatever else its config says`() {
        val before = Instant.parse("2026-12-01T00:00:00Z")
        assertThat(reason("arte_config_film.json", before)).isEqualTo(Reason.NOT_YET_AVAILABLE)
        assertThat(reason("arte_config_age16_closed.json", before)).isEqualTo(Reason.NOT_YET_AVAILABLE)
    }

    @Test
    fun `only Arte's age errors mean the age slot`() {
        assertThrows(java.io.IOException::class.java) {
            ArteParsers.stream("""{"data":{"attributes":{"streams":[],"error":{"code":"ERROR_PACKAGE"}}}}""", ARTE_NOW)
        }
    }

    @Test
    fun `expired, by its error or by its rights`() {
        assertThat(reason("arte_config_expired.json")).isEqualTo(Reason.EXPIRED)
        assertThat(reason("arte_config_film.json", Instant.parse("2027-01-20T00:00:00Z"))).isEqualTo(Reason.EXPIRED)
    }

    @Test
    fun `16 and over plays inside the slot and is refused outside`() {
        assertThat(reason("arte_config_age16_closed.json")).isEqualTo(Reason.AGE_SLOT)
        val open = ArteParsers.stream(arteFixture("arte_config_age16.json"), Instant.parse("2026-12-21T22:45:00Z"))
        assertThat(open.type).isEqualTo(StreamType.HLS)
        // After midnight the slot may already name the next night: the streams decide.
        ArteParsers.stream(arteFixture("arte_config_age16.json"), Instant.parse("2026-12-21T02:00:00Z"))
    }

    @Test
    fun `geoblocked`() {
        val blocked = { text: String -> text.replace(Regex("\"restrictedArea\":\\s*false"), "\"restrictedArea\": true") }
        assertThat(reason("arte_config_film.json", change = blocked)).isEqualTo(Reason.GEOBLOCKED)
    }

    @Test
    fun `no stream and no reason is a failure, not an answer`() {
        assertThrows(java.io.IOException::class.java) {
            ArteParsers.stream("""{"data":{"attributes":{"streams":[]}}}""", ARTE_NOW)
        }
    }
}
