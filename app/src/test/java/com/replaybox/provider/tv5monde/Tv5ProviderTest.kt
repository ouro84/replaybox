package com.replaybox.provider.tv5monde

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.SeasonId
import com.replaybox.provider.api.RefreshPausedException
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class Tv5ProviderTest {
    private val tv5 = FakeTv5()
    private var now = TV5_NOW.toEpochMilli()
    private val provider = Tv5Provider(Tv5Http(tv5, retryDelayMs = 0)) { now }
    private val hour = 3_600_000L

    private fun listing() = blocking { provider.listing() }
    private fun page(type: String, number: Int) = "assetType=$type&pageSize=100&pageNumber=$number&"

    /** 250 Programmes on three pages, 150 films on two: one title a page is enough. */
    private fun catalogue() {
        for (number in 1..3) tv5.on(page("TV_SHOW", number), tv5Page(250, tv5Item("$number", "Programme $number")))
        for (number in 1..2) tv5.on(page("MOVIE", number), tv5Page(150, tv5Item("1$number", "Film $number", "MOVIE")))
    }

    // ---- Listing ----

    @Test
    fun `a listing reads every page of both types, those of France, without a session`() {
        catalogue()

        val listing = listing()

        assertThat(listing.complete).isTrue()
        assertThat(listing.shows.map { it.title }).containsExactly("Programme 1", "Programme 2", "Programme 3", "Film 1", "Film 2").inOrder()
        assertThat(tv5.urls).hasSize(5)
        for (request in tv5.requests) {
            assertThat(request.url).startsWith("https://api.tv5mondeplus.com/v1/customer/TV5MONDE/businessunit/TV5MONDEplus/content/asset?")
            assertThat(request.url).contains("onlyPublished=true&allowedCountry=FR")
            assertThat(request.bearer).isNull()
            assertThat(request.json).isNull()
        }
        assertThat(provider.listingMaxAgeMs).isEqualTo(24 * hour)
    }

    @Test
    fun `a title seen on two pages is listed once`() {
        catalogue()
        tv5.on(page("TV_SHOW", 2), tv5Page(250, tv5Item("1", "Programme 1"), tv5Item("2", "Programme 2")))

        assertThat(listing().shows.map { it.title }).containsNoDuplicates()
    }

    @Test
    fun `a failed page leaves the listing incomplete`() {
        catalogue()
        tv5.fail(page("TV_SHOW", 2))

        val listing = listing()

        assertThat(listing.complete).isFalse()
        assertThat(listing.shows.map { it.title }).containsExactly("Programme 1", "Programme 3", "Film 1", "Film 2")
        // Asked again once.
        assertThat(tv5.count(page("TV_SHOW", 2))).isEqualTo(2)
    }

    @Test
    fun `an unreadable page is a failed one`() {
        catalogue()
        tv5.on(page("MOVIE", 2), "<html>proxy</html>")

        assertThat(listing().complete).isFalse()
    }

    @Test
    fun `too many failed pages fail the refresh, and the next one asks for them alone`() {
        catalogue()
        tv5.on(page("TV_SHOW", 1), tv5Page(400, tv5Item("1", "Programme 1")))
        for (number in 2..4) tv5.fail(page("TV_SHOW", number))
        assertThrows(Tv5HttpException::class.java) { listing() }
        assertThat(tv5.count("MOVIE")).isEqualTo(0)
        val asked = tv5.urls.size

        // Not before an hour, and nothing leaves meanwhile.
        now += hour - 1
        assertThrows(RefreshPausedException::class.java) { listing() }
        assertThat(tv5.urls).hasSize(asked)

        now += 1
        for (number in 2..4) tv5.on(page("TV_SHOW", number), tv5Page(400, tv5Item("$number", "Programme $number")))
        assertThat(listing().shows).hasSize(6)
        assertThat(tv5.count(page("TV_SHOW", 1))).isEqualTo(1)
    }

    @Test
    fun `a type whose first page fails fails the refresh, never half a catalogue`() {
        catalogue()
        tv5.fail(page("MOVIE", 1))

        assertThrows(Tv5HttpException::class.java) { listing() }
    }

    @Test
    fun `no more than twenty requests, retries included`() {
        for (number in 1..30) tv5.on(page("TV_SHOW", number), tv5Page(1_500, tv5Item("$number")))
        for (number in 1..30) tv5.on(page("MOVIE", number), tv5Page(1_500, tv5Item("film$number", type = "MOVIE")))
        tv5.fail(page("TV_SHOW", 2))

        val listing = listing()

        assertThat(tv5.urls).hasSize(20)
        assertThat(listing.complete).isFalse()
        // 14 pages of Programmes, one asked twice and lost, then 4 pages of films.
        assertThat(listing.shows).hasSize(18)
    }

    @Test
    fun `a refusal is not asked again and ends the pass`() {
        catalogue()
        tv5.fail(page("TV_SHOW", 2), Tv5HttpException(429))

        assertThrows(Tv5HttpException::class.java) { listing() }

        assertThat(tv5.urls).hasSize(2)
    }

    @Test
    fun `without a network one request is enough, and « Réessayer » asks at once`() {
        catalogue()
        tv5.fail(page("TV_SHOW", 1), Tv5UnreachableException())
        assertThrows(Tv5UnreachableException::class.java) { listing() }
        assertThat(tv5.urls).hasSize(1)

        catalogue()
        assertThat(listing().shows).hasSize(5)
    }

    @Test
    fun `an empty catalogue is a failure, not a listing that empties the Chaîne`() {
        tv5.on("/content/asset?", tv5Page(0))

        assertThrows(IOException::class.java) { listing() }
    }

    @Test
    fun `a type without a title is a failure, never half a catalogue`() {
        for (body in listOf("{}", tv5Page(0))) {
            val server = FakeTv5().apply {
                on(page("TV_SHOW", 1), body)
                on(page("MOVIE", 1), tv5Page(1, tv5Item("film", "Film", "MOVIE")))
            }
            assertThrows(IOException::class.java) { blocking { Tv5Provider(Tv5Http(server, retryDelayMs = 0)) { now }.listing() } }
        }
    }

    @Test
    fun `an empty page is asked again by the next try`() {
        catalogue()
        tv5.on(page("MOVIE", 1), tv5Page(0))
        assertThrows(IOException::class.java) { listing() }

        now += hour
        tv5.on(page("MOVIE", 1), tv5Page(1, tv5Item("film", "Film", "MOVIE")))
        assertThat(listing().shows.map { it.title }).contains("Film")
    }

    @Test
    fun `a page without its list is a failed one`() {
        catalogue()
        tv5.on(page("TV_SHOW", 2), "{}")

        assertThat(listing().complete).isFalse()
    }

    @Test
    fun `a refresh that ended keeps no page for the next`() {
        catalogue()
        listing()
        assertThat(listing().shows).hasSize(5)

        assertThat(tv5.urls).hasSize(10)
    }

    // ---- Programme page ----

    @Test
    fun `one request serves the Saisons and their Épisodes`() {
        tv5.on("/content/asset/106674604_74079A?includeSeasons=true&includeEpisodes=true&", tv5Fixture("tv5_programme_news.json"))

        val saisons = blocking { provider.seasons(tv5Show("106674604_74079A")) }
        val episodes = saisons.map { blocking { provider.episodes(it.id) } }

        assertThat(episodes.map { it.size }).containsExactly(3, 4).inOrder()
        assertThat(tv5.urls).hasSize(1)
        // The answer holds no Saison unless each of their fields is named.
        assertThat(tv5.urls.single()).contains("seasons.episodes.publications.products")
    }

    @Test
    fun `a Programme that is gone is empty, a failed one is a failure`() {
        assertThat(blocking { provider.seasons(tv5Show("1_74079A")) }).isEmpty()
        assertThat(blocking { provider.episodes(SeasonId("tv5:1_74079A:2")) }).isEmpty()

        tv5.fail("/content/asset/2_74079A?")
        assertThrows(Tv5HttpException::class.java) { blocking { provider.seasons(tv5Show("2_74079A")) } }
        assertThat(tv5.count("2_74079A")).isEqualTo(2)
    }

    @Test
    fun `nothing but an id reaches an address`() {
        for (id in listOf("../../auth/anonymous", "1?x=y", "")) {
            assertThrows(IllegalArgumentException::class.java) { blocking { provider.seasons(tv5Show(id)) } }
            assertThrows(IllegalArgumentException::class.java) { blocking { provider.stream(EpisodeId("tv5:$id")) } }
        }
        // Not even a sign-in.
        assertThat(tv5.urls).isEmpty()
    }

    // ---- Search ----

    @Test
    fun `search asks the server once per text, from three characters`() {
        tv5.on("/content/search/query/le%20journal?types=TV_SHOW,MOVIE&", tv5Fixture("tv5_search.json"))

        assertThat(blocking { provider.search("le") }).isEmpty()
        assertThat(tv5.urls).isEmpty()
        assertThat(blocking { provider.search(" le journal ") }).hasSize(4)
        assertThat(blocking { provider.search("Le Journal") }).hasSize(4)

        assertThat(tv5.urls).hasSize(1)
        assertThat(tv5.urls.single()).contains("allowedCountry=FR")
        assertThat(provider.searchesRemotely).isTrue()
    }

    @Test
    fun `a slash in a text stays a text`() {
        tv5.on("/content/search/query/", """{"items":[]}""")

        blocking { provider.search("20/20 ?") }

        assertThat(tv5.urls.single()).contains("/query/20%2F20%20%3F?types=")
    }

    @Test
    fun `shows follow the Genre asked for`() {
        tv5.on(page("TV_SHOW", 1), tv5Fixture("tv5_shows_page1.json").replace("\"totalCount\": 706", "\"totalCount\": 6"))
        tv5.on(page("MOVIE", 1), tv5Fixture("tv5_movies_page1.json").replace("\"totalCount\": 546", "\"totalCount\": 5"))

        assertThat(blocking { provider.shows(Genre.MOVIES) }.map { it.title }).containsExactly("Bootlegger")
    }
}
