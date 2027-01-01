package com.replaybox.provider.rmc

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.google.fixture
import com.replaybox.core.model.Genre
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.ShowId
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Instant

/** Fixtures of 2026-12-31, trimmed: the home page, a whole list, three Programme pages. No account. */
class RmcParsersTest {

    private val now = Instant.parse("2027-01-01T12:00:00Z")

    private fun rails(name: String) = RmcParsers.rails(fixture(name))

    private fun programme(id: String, name: String, at: Instant = now) =
        RmcParsers.programme(ShowId("rmc:$id"), fixture(name), at)

    @Test
    fun `a page gives its lists, with what is left to read`() {
        val rails = rails("rmc_page_accueil.json")

        assertThat(rails.map { Triple(it.title, it.shown, it.total) }).containsExactly(
            Triple("", 2, 4), Triple("", 2, 4), Triple("Crimes", 5, 36), Triple("Cinéma et Fiction", 3, 150), Triple("Aventure", 3, 28),
        ).inOrder()
        assertThat(rails.map { it.more?.substringAfter("&page_id=") }).containsExactly(
            null,
            null,
            "hybrid-carrousel-accueil-thematique-3&mosaique_page_id=accueil",
            "hybrid-carrou-scheduled-thematiaque-4&mosaique_page_id=accueil",
            "hybrid-carrousel-accueil-thematique-1&mosaique_page_id=accueil",
        ).inOrder()
    }

    @Test
    fun `a tile is a Programme when it has a page, whatever its own id`() {
        val (banner, edito, crimes, fiction) = rails("rmc_page_accueil.json")

        assertThat(banner.tiles.map { it.id.value }).containsExactly("rmc:1021126898311", "rmc:1021154499711").inOrder()
        // « fip-edito »: the id of the tile, unless it is no number.
        assertThat(edito.tiles.map { it.id.value to it.title }).containsExactly("rmc:1020927440141" to "The Big Bang Theory")
        assertThat(crimes.tiles.map { it.id.value }).containsExactly(
            "rmc:18395", "rmc:1021026813965", "rmc:1021026816633", "rmc:1021156698508", "rmc:12469",
        ).inOrder()
        // The extra in front has no page.
        assertThat(fiction.tiles.map { it.title }).containsExactly("Enfants de nulle part", "Cold case : affaires classées").inOrder()
    }

    @Test
    fun `a tile gives its art, its text and its Genre`() {
        val rails = rails("rmc_page_accueil.json")

        val banner = rails[0].tiles[0]
        assertThat(banner.portrait).isNull()
        assertThat(banner.square).endsWith("/696bb8ed5bf7fdd874dc58508b7b8b24.jpg")
        assertThat(banner.landscape).endsWith("/baa9122ce499fad51eb8f71415568e82.jpg")
        assertThat(banner.synopsis).isEqualTo("Une faille menace de couper les États-Unis en deux. Il faut éviter le pire.")
        assertThat(banner.genres).containsExactly(Genre.MOVIES)

        val listed = rails[2].tiles[0]
        assertThat(listed.portrait).endsWith("/f2ac0e4699fc4dd921e6bdcaa6645fe8.jpg")
        assertThat(listed.landscape).isNull()
        assertThat(listed.synopsis).isNull()
        assertThat(listed.genres).containsExactly(Genre.DOCUMENTARY)
    }

    @Test
    fun `the only address of a landscape list is a landscape one`() {
        val (series, whole, wide) = rails("rmc_page_fiction.json")

        assertThat(wide.tiles.map { it.portrait }.distinct()).containsExactly(null)
        assertThat(wide.tiles[0].landscape).endsWith("/6c23da956fe03407bfe31deb4f07e652.jpg")
        assertThat((series.tiles + whole.tiles).map { it.landscape }.distinct()).containsExactly(null)
    }

    @Test
    fun `the eleven pages of a series are told apart`() {
        val (series, whole) = rails("rmc_page_fiction.json")

        assertThat(series.tiles.single().video).isEqualTo("1020941422336")
        assertThat(series.tiles.single().own).isTrue()
        assertThat(whole.tiles.map { it.video to it.own }.distinct()).containsExactly(null to false)
        val shows = RmcCatalogue.shows(listOf(series, whole), now)
        assertThat(shows.map { it.id.value.takeLast(5) to it.title }).containsExactly(
            "79642" to "7 à la maison", "18742" to "7 à la maison", "20033" to "7 à la maison (2)", "20103" to "7 à la maison (3)",
        ).inOrder()
        assertThat(shows.map { it.genres }.distinct()).containsExactly(setOf(Genre.SERIES))
    }

    @Test
    fun `« Replay » does not repeat what a Saison has`() {
        fun episode(id: String) =
            """{"id":"$id","titre":"E$id","call_to_actions":[{"type":"regarder","endpoint":"/page?page_type=player&page_id=$id"}]}"""
        fun page(vararg replay: String) = """{"sections":[{"type":"herobannerFIP","item":{"titre":"T"}},{"type":"onglet","items":[
            {"titre":"Replay","sections":[{"titre":"Replay","items":[${replay.joinToString(",", transform = ::episode)}]}]},
            {"titre":"Épisodes","sections":[{"titre":"Saison 1","items":[${episode("1")},${episode("2")}]}]}]}]}"""
        fun listed(vararg replay: String) = RmcParsers.programme(ShowId("rmc:9"), page(*replay), now)
            .let { programme -> programme.seasons.associate { it.number to programme.episodes(it.id).map { one -> one.id.value } } }

        assertThat(listed("2", "3")).containsExactly(null, listOf("rmc:3"), 1, listOf("rmc:1", "rmc:2"))
        assertThat(listed("2", "1")).containsExactly(1, listOf("rmc:1", "rmc:2"))
    }

    @Test
    fun `a whole list says no Genre, and when a film goes`() {
        val list = rails("rmc_list_crimes.json").single()

        assertThat(list.tiles).hasSize(6)
        assertThat(list.tiles.map { it.genres }.distinct()).containsExactly(null)
        val film = list.tiles.last()
        assertThat(film.id.value).isEqualTo("rmc:808502048527")
        assertThat(film.availableUntil).isEqualTo(Instant.parse("2028-06-12T21:59:59Z"))
        assertThat(film.broadcastAt).isNull()
    }

    @Test
    fun `the whole of a list is only followed on RMC+`() {
        fun more(endpoint: String) =
            RmcParsers.rails(fixture("rmc_page_accueil.json").replace("/page?page_type=mosaique&page_size=50", endpoint))[2].more

        assertThat(more("/page?page_type=mosaique&page_size=50")).isNotNull()
        assertThat(more(".example.test/page?page_type=mosaique&page_size=50")).isNull()
        assertThat(more("/page?page_type=default")).isNull()
    }

    @Test
    fun `an answer that is not a page is an error that does not quote it`() {
        for (body in listOf("<html>secret</html>", "[]", "{}")) {
            val error = assertThrows(RmcHttpException::class.java) { RmcParsers.rails(body) }
            assertThat(error.message).doesNotContain("secret")
        }
    }

    @Test
    fun `one rail per Saison, the newest first`() {
        val programme = programme("12469", "rmc_fip_series.json")

        assertThat(programme.seasons.map { Triple(it.id.value, it.number, it.title) }).containsExactly(
            Triple("rmc:12469:4", 4, "Saison 4"), Triple("rmc:12469:3", 3, "Saison 3"), Triple("rmc:12469:2", 2, "Saison 2"),
        ).inOrder()
        assertThat(programme.seasons.map { it.showId.value }.distinct()).containsExactly("rmc:12469")
        val episode = programme.episodes(SeasonId("rmc:12469:2"))[0]
        assertThat(programme.episodes(SeasonId("rmc:12469:2")).map { it.number }).containsExactly(1, 2).inOrder()
        assertThat(episode.id.value).isEqualTo("rmc:80049")
        assertThat(episode.seasonId).isEqualTo(SeasonId("rmc:12469:2"))
        assertThat(episode.title).isEqualTo("Thomas Hamilton, tragédie au gymnase")
        assertThat(episode.synopsis).isEqualTo("La tuerie de Dunblane.")
        assertThat(episode.durationSeconds).isEqualTo(46 * 60)
        assertThat(episode.thumbnailUrl).endsWith("/dbdf9d9535e2d93f112b35179fba5583.jpg")
        assertThat(episode.availableUntil).isEqualTo(Instant.parse("2028-11-29T22:59:59Z"))
        assertThat(episode.broadcastAt).isNull()
        assertThat(episode.broadcastDate).isNull()
    }

    @Test
    fun `« Replay » is one Saison without numbers, and the extras stay out`() {
        val programme = programme("18395", "rmc_fip_replay.json")

        val season = programme.seasons.single()
        assertThat(Triple(season.id.value, season.number, season.title)).isEqualTo(Triple("rmc:18395:", null, "Épisodes"))
        val episodes = programme.episodes(season.id)
        assertThat(episodes.map { it.id.value }).containsExactly("rmc:92163", "rmc:92165", "rmc:979887264527").inOrder()
        assertThat(episodes.map { it.number }.distinct()).containsExactly(null)
        assertThat(episodes[0].durationSeconds).isEqualTo(100 * 60)
        assertThat(episodes[0].broadcastAt).isEqualTo(Instant.parse("2026-12-31T07:07:33.280Z"))
        assertThat(episodes[0].availableUntil).isNull()
        // 00:51 UTC on the 31st; 23:30 UTC on the 30th is the 31st in Paris.
        assertThat(episodes[1].broadcastDate).isEqualTo("31/12/2026")
        val late = RmcParsers.programme(
            ShowId("rmc:18395"), fixture("rmc_fip_replay.json").replace("2026-12-30T06:44:56.160", "2026-12-30T23:30:00.000"), now,
        )
        assertThat(late.episodes(season.id)[2].broadcastDate).isEqualTo("31/12/2026")
    }

    @Test
    fun `a film is its own only Episode`() {
        val programme = programme("1021126898311", "rmc_fip_film.json")

        val season = programme.seasons.single()
        assertThat(season.number).isNull()
        val film = programme.episodes(season.id).single()
        assertThat(film.id.value).isEqualTo("rmc:1021126898311")
        assertThat(film.title).isEqualTo("Continental Split")
        assertThat(film.durationSeconds).isEqualTo(85 * 60)
        assertThat(film.availableUntil).isEqualTo(Instant.parse("2028-02-19T22:59:59Z"))
        assertThat(film.broadcastAt).isEqualTo(Instant.parse("2026-08-25T09:00:00Z"))
        assertThat(film.thumbnailUrl).endsWith("/baa9122ce499fad51eb8f71415568e82.jpg")
    }

    @Test
    fun `what is past its end is not listed`() {
        val after = Instant.parse("2028-11-30T00:00:00Z")

        assertThat(programme("12469", "rmc_fip_series.json", after).seasons.map { it.number }).containsExactly(4, 3).inOrder()
        assertThat(programme("1021126898311", "rmc_fip_film.json", after).seasons).isEmpty()
    }

    @Test
    fun `the page of a Programme tells what a pin shows`() {
        val show = programme("12469", "rmc_fip_series.json").show

        assertThat(show.id.value).isEqualTo("rmc:12469")
        assertThat(show.title).isEqualTo("Ces crimes qui ont choqué le monde (spécial Grande-Bretagne)")
        assertThat(show.synopsis).startsWith("Dans cette collection spéciale")
        assertThat(show.posterUrl).endsWith("/b9643c9c7ef32476bfa15df78b89294e.jpg")
        assertThat(show.backdropUrl).endsWith("/f5df63641bb45d26c37ab3f0d9e41288.jpg")
        assertThat(show.genres).containsExactly(Genre.DOCUMENTARY)
    }

    @Test
    fun `a length reads in hours, minutes and seconds`() {
        assertThat(listOf("46m", "1h40m", "1h", "30s", "1h5m10s", "", "bientôt").map(RmcParsers::seconds))
            .containsExactly(2760, 6000, 3600, 30, 3910, null, null).inOrder()
    }

    @Test
    fun `a Saison id gives its Programme back`() {
        assertThat(RmcParsers.showOf(SeasonId("rmc:12469:2"))).isEqualTo(ShowId("rmc:12469"))
        assertThat(RmcParsers.showOf(SeasonId("rmc:18395:"))).isEqualTo(ShowId("rmc:18395"))
    }
}
