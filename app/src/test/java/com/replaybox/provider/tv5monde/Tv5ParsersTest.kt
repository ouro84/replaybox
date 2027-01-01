package com.replaybox.provider.tv5monde

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Genres
import com.replaybox.core.model.Show
import com.replaybox.core.model.StreamType
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Instant

/** Fixtures: real answers of 2026-12-31 and 2027-01-01, cut to a few titles and to French and German. The page of films has no `products` ([tv5Films]). */
class Tv5ParsersTest {

    private fun shows() = Tv5Parsers.page(tv5Fixture("tv5_shows_page1.json"), TV5_NOW)
    private fun films() = Tv5Parsers.page(tv5Films(), TV5_NOW)
    private fun List<Show>.named(title: String) = single { it.title == title }
    private fun at(instant: String) = Instant.parse(instant).toEpochMilli()

    private fun programme(fixture: String, asset: String, now: Instant = TV5_NOW) =
        Tv5Parsers.programme(tv5Fixture(fixture), tv5Show(asset), now)

    // ---- Listing ----

    @Test
    fun `a page gives its Programmes in French, and how many there are in all`() {
        val page = shows()

        assertThat(page.total).isEqualTo(706)
        assertThat(page.shows.map { it.title }).containsExactly(
            "En haute mer", "Au-delà des obstacles", "Camp penses-tu ?", "64' Actu", "Rendez-vous en terre inconnue", "Ding Dong : les spéciaux",
        ).inOrder()
        val show = page.shows.first()
        assertThat(show.id).isEqualTo(tv5Show("107516645_74079A"))
        assertThat(show.synopsis).startsWith("Aurélie Mercier mène l'enquête")
        assertThat(show.recencyAt).isEqualTo(at("2026-12-20T23:00:00Z"))
    }

    @Test
    fun `each category has its Genre`() {
        val genres = shows().shows.associate { it.title to it.genres }

        assertThat(genres["En haute mer"]).containsExactly(Genre.SERIES, Genre.CRIME_THRILLER)
        assertThat(genres["Au-delà des obstacles"]).containsExactly(Genre.DOCUMENTARY)
        assertThat(genres["Camp penses-tu ?"]).containsExactly(Genre.YOUTH)
        assertThat(genres["64' Actu"]).containsExactly(Genre.SPORT_AND_INFO)
        assertThat(genres["Ding Dong : les spéciaux"]).containsExactly(Genre.DOCUMENTARY)
    }

    @Test
    fun `films have theirs`() {
        val films = films().shows

        assertThat(films.named("Bootlegger").genres).containsExactly(Genre.MOVIES, Genre.DRAMA)
        assertThat(films.named("Concert de Noël au Palais royal 2026").genres).containsExactly(Genre.CONCERTS_AND_SHOWS)
        assertThat(films.named("L'anneau").genres).containsExactly(Genre.ENTERTAINMENT)
        assertThat(films.named("Abu Dhabi Desert Challenge 2026").genres).containsExactly(Genre.SPORT_AND_INFO)
    }

    @Test
    fun `the poster is the upright picture, the backdrop a wide one`() {
        val films = films().shows

        val film = films.named("Bootlegger")
        assertThat(film.posterUrl).endsWith("7c2c31e5.jpg")
        assertThat(film.backdropUrl).endsWith("c82e8672.jpg")
        // A still alone: no poster is made out of it.
        val still = films.named("À quoi tu penses ?")
        assertThat(still.posterUrl).isNull()
        assertThat(still.backdropUrl).endsWith("b348ae0c.jpg")
        val bare = films.named("L'anneau")
        assertThat(bare.posterUrl).isNull()
        assertThat(bare.backdropUrl).isNull()
    }

    @Test
    fun `the synopsis leaves the credits out and stays on one line`() {
        val synopsis = films().shows.named("À quoi tu penses ?").synopsis!!

        assertThat(synopsis).endsWith("lors d'ateliers philo.")
        assertThat(synopsis).doesNotContain("\r")
        assertThat(synopsis).doesNotContain("Réalisation")
    }

    @Test
    fun `a rerun already dated for next week makes nothing recent`() {
        val films = films().shows

        assertThat(films.named("Concert de Noël au Palais royal 2026").recencyAt).isEqualTo(at("2026-12-27T11:12:00Z"))
        assertThat(films.named("L'anneau").recencyAt).isEqualTo(at("2026-12-31T00:58:35Z"))
    }

    @Test
    fun `the listing holds what France can watch now, dated by France alone`() {
        val page = Tv5Parsers.page(tv5Fixture("tv5_shows_dates.json"), TV5_NOW)

        // « Les belges histoires » ended the day before, « Vous avez 1 nouveau message » opens the day after.
        assertThat(page.shows.map { it.title }).containsExactly("64' Actu", "Rendez-vous en terre inconnue").inOrder()
        assertThat(page.count).isEqualTo(4)
        // Another signal published it an hour later.
        assertThat(page.shows.first().recencyAt).isEqualTo(at("2026-12-25T17:25:50Z"))

        val before = Tv5Parsers.page(tv5Fixture("tv5_shows_dates.json"), Instant.parse("2026-12-31T18:00:00Z"))
        assertThat(before.shows.map { it.title }).contains("Les belges histoires")
    }

    @Test
    fun `a page without its list or its total is unreadable`() {
        for (text in listOf("{}", """{"totalCount":3}""", """{"items":[]}""", """{"items":[],"totalCount":"many"}""")) {
            assertThrows(IllegalArgumentException::class.java) { Tv5Parsers.page(text, TV5_NOW) }
        }
    }

    @Test
    fun `without a French text the title stands, without a synopsis in another language`() {
        val item = """{"assetId":"1_74079A","type":"MOVIE","publications":[{"products":["channel-61_74079A"]}],"localized":[{"locale":"de","title":"Heimat","description":"Ein Dorf."}]}"""

        val show = Tv5Parsers.page(tv5Page(1, item), TV5_NOW).shows.single()

        assertThat(show.title).isEqualTo("Heimat")
        assertThat(show.synopsis).isNull()
        assertThat(show.genres).isEmpty()
    }

    @Test
    fun `an item that is no title is skipped, the others stay`() {
        val page = tv5Page(3, """{"assetId":"../auth","localized":[{"locale":"fr","title":"Non"}]}""", """{"assetId":"2_7"}""", tv5Item("3_7", "Oui"))

        assertThat(Tv5Parsers.page(page, TV5_NOW).shows.map { it.title }).containsExactly("Oui")
    }

    @Test
    fun `Jeunesse is exclusive`() {
        val item = tv5Item("1_7").replace(
            "\"tags\":[]",
            """"tags":[{"type":"category_new","tagValues":[{"tagId":"cat_new_jeunesse_74079A"},{"tagId":"cat_new_info-et-societe_74079A"}]}]""",
        )
        assertThat(Genres.canonical(Tv5Parsers.page(tv5Page(1, item), TV5_NOW).shows.single()).genres).containsExactly(Genre.YOUTH)
    }

    // ---- Search ----

    @Test
    fun `search gives Programmes as the listing does`() {
        val found = Tv5Parsers.search(tv5Fixture("tv5_search.json"), TV5_NOW)

        assertThat(found.map { it.title }).containsExactly(
            "Le journal Afrique", "Le journal de la RTS", "Le journal de la RTBF", "Le journal de France 2",
        ).inOrder()
        assertThat(found.first().posterUrl).endsWith("f408e38b44c28765260dac367287ab4e.jpg")
        assertThat(found.map { it.genres }.distinct()).containsExactly(setOf(Genre.SPORT_AND_INFO))
    }

    @Test
    fun `a result France cannot watch is left out`() {
        val elsewhere = tv5Fixture("tv5_search.json").replace("channel-29_74079A", "channel-62_74079A")

        assertThat(Tv5Parsers.search(elsewhere, TV5_NOW)).isEmpty()
    }

    // ---- Programme ----

    @Test
    fun `a series gives its numbered Saison, in order`() {
        val saison = programme("tv5_programme_series.json", "107571104_74079A").single()

        assertThat(saison.season.id.value).isEqualTo("tv5:107571104_74079A:1")
        assertThat(saison.season.number).isEqualTo(1)
        assertThat(saison.season.title).isEqualTo("Saison 1")
        assertThat(saison.episodes.map { it.number }).containsExactly(1, 2, 3, 4, 5, 6).inOrder()
        val first = saison.episodes.first()
        assertThat(first.id.value).isEqualTo("tv5:107570329_74079A")
        assertThat(first.seasonId).isEqualTo(saison.season.id)
        assertThat(first.title).isEqualTo("La balade d'Emma et Bruno")
        assertThat(first.synopsis).startsWith("Chef de renom")
        assertThat(first.durationSeconds).isEqualTo(1796)
        assertThat(first.thumbnailUrl).endsWith("4dde69.jpg")
        assertThat(first.publishedAt).isEqualTo(Instant.parse("2026-07-01T22:00:00Z"))
        assertThat(first.broadcastDate).isEqualTo("02/07/2026")
        assertThat(first.availableUntil).isEqualTo(Instant.parse("2028-04-08T21:59:59Z"))
    }

    @Test
    fun `a Saison numbered by year reads newest first, without numbers`() {
        val saison = programme("tv5_programme_magazine.json", "106752524_74079A").single()

        assertThat(saison.season.number).isNull()
        assertThat(saison.season.title).isEqualTo("2026-2027")
        assertThat(saison.episodes.map { it.number }.distinct()).containsExactly(null)
    }

    @Test
    fun `an Épisode not published for France is left out`() {
        // « Damien Gillard » is online for another signal, which names no country.
        assertThat(programme("tv5_programme_magazine.json", "106752524_74079A").single().episodes.map { it.title })
            .containsExactly("Mentissa", "Clément Viktorovitch")
    }

    @Test
    fun `a country left out of the list is a refusal`() {
        val text = tv5Fixture("tv5_programme_magazine.json").replace("\"FR\"", "\"BE\"")

        assertThat(Tv5Parsers.programme(text, tv5Show("106752524_74079A"), TV5_NOW)).isEmpty()
    }

    @Test
    fun `two Saisons of the same number are one`() {
        val saisons = programme("tv5_programme_news.json", "106674604_74079A")

        assertThat(saisons.map { it.season.title }).containsExactly("2026-2027", "2025-2026").inOrder()
        assertThat(saisons.map { it.season.id }).containsNoDuplicates()
        assertThat(saisons[1].episodes.map { it.title }).containsExactly(
            "EDITION DU 04/06/2026", "EDITION DU 03/06/2026", "EDITION DU 14/05/2026", "EDITION DU 13/05/2026",
        ).inOrder()
        assertThat(saisons[1].episodes.first().availableUntil).isNull()
    }

    @Test
    fun `publications that follow each other are one, and an Épisode leaves with the last`() {
        fun latest(now: String) = programme("tv5_programme_news.json", "106674604_74079A", Instant.parse(now)).first().episodes.first()

        for (now in listOf("2027-01-01T01:00:00Z", "2027-01-01T04:56:00Z", "2027-01-08T04:55:59Z")) {
            assertThat(latest(now).title).isEqualTo("EDITION DU 31/12/2026")
            assertThat(latest(now).publishedAt).isEqualTo(Instant.parse("2027-01-01T00:25:38Z"))
            assertThat(latest(now).availableUntil).isEqualTo(Instant.parse("2027-01-08T04:56:00Z"))
        }
        // Not yet, then over: the Saison 2026 has nothing left.
        assertThat(latest("2027-01-01T00:25:37Z").title).isEqualTo("EDITION DU 30/12/2026")
        assertThat(latest("2027-01-08T04:56:00Z").title).isEqualTo("EDITION DU 04/06/2026")
    }

    @Test
    fun `a film is one Épisode`() {
        val saison = programme("tv5_programme_film.json", "107527474_74079A").single()

        assertThat(saison.season.number).isNull()
        assertThat(saison.season.title).isEqualTo("Épisodes")
        assertThat(saison.season.id.value).isEqualTo("tv5:107527474_74079A:")
        val film = saison.episodes.single()
        assertThat(film.id.value).isEqualTo("tv5:107527474_74079A")
        assertThat(film.title).isEqualTo("Le récif de corail")
        assertThat(film.durationSeconds).isEqualTo(5526)
        assertThat(film.synopsis).doesNotContain("Scénario")
        assertThat(film.availableUntil).isEqualTo(Instant.parse("2028-04-29T22:00:00Z"))
    }

    @Test
    fun `a Saison leads back to its Programme`() {
        for (saison in programme("tv5_programme_news.json", "106674604_74079A") + programme("tv5_programme_film.json", "106674604_74079A")) {
            assertThat(Tv5Parsers.showOf(saison.season.id)).isEqualTo(tv5Show("106674604_74079A"))
        }
    }

    // ---- Session and Flux ----

    @Test
    fun `a Flux is DASH behind Widevine, its licence asked without a header of ours`() {
        val stream = Tv5Parsers.stream(tv5Fixture("tv5_play.json"))

        assertThat(stream.type).isEqualTo(StreamType.DASH)
        assertThat(stream.manifestUrl).startsWith("https://vod.tv5mondeplus.com/")
        assertThat(stream.manifestUrl).endsWith(".ism/.mpd")
        assertThat(stream.licenseUrl).startsWith("https://exposure.api.redbee.live/v2/license/")
        assertThat(stream.licenseUrl).contains("ls_session=")
        assertThat(stream.licenseHeaders).isEmpty()
        assertThat(stream.licenseResponseField).isNull()
        // Its tracks are in the manifest.
        assertThat(stream.subtitleUrl).isNull()
    }

    @Test
    fun `an answer without a Flux the app can read is no Flux`() {
        for (text in listOf("""{"formats":[]}""", tv5Fixture("tv5_play.json").replace("com.widevine.alpha", "com.apple.fps"))) {
            assertThrows(IllegalArgumentException::class.java) { Tv5Parsers.stream(text) }
        }
    }

    @Test
    fun `a session has its end`() {
        val token = Tv5Parsers.session("""{"sessionToken":"abc","expirationDateTime":"2027-01-31T13:00:00Z"}""")
        assertThat(token.value).isEqualTo("abc")
        assertThat(token.expiresAt).isEqualTo(at("2027-01-31T13:00:00Z"))
        assertThat(Tv5Parsers.session("""{"sessionToken":"abc"}""").expiresAt).isNull()
        assertThrows(IllegalArgumentException::class.java) { Tv5Parsers.session("""{"sessionToken":""}""") }
    }

    @Test
    fun `an error gives its word and nothing else`() {
        assertThat(Tv5Parsers.reason("""{"httpCode":404,"message":"UNKNOWN_ASSET"}""")).isEqualTo("UNKNOWN_ASSET")
        for (text in listOf("<html>", "{}", """{"message":"Session eyJhbGciOi refused"}""", """{"message":{"a":1}}""")) {
            assertThat(Tv5Parsers.reason(text)).isNull()
        }
    }
}
