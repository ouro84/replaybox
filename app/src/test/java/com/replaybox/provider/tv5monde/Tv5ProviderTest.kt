package com.replaybox.provider.tv5monde

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.SeasonId
import com.replaybox.provider.api.BackgroundWork
import com.replaybox.provider.api.InMemoryState
import com.replaybox.provider.api.PauseLedger
import com.replaybox.provider.api.RefreshPausedException
import kotlinx.coroutines.withContext
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class Tv5ProviderTest {
    private val tv5 = FakeTv5()
    private var now = TV5_NOW.toEpochMilli()
    private val ledger = InMemoryState(PauseLedger())
    private val day = InMemoryState(Tv5Day())
    private val provider = provider()

    /** Another one is another process: the same device, nothing in memory. */
    private fun provider() = Tv5Provider(Tv5Http(tv5, retryDelayMs = 0), pause = Tv5Provider.newPause(ledger) { now }, day = day) { now }

    private val hour = 3_600_000L

    private fun listing(from: Tv5Provider = provider()) = blocking { from.listing() }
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
    fun `an empty page that should hold titles is missing, one past the end is not`() {
        catalogue()
        tv5.on(page("TV_SHOW", 3), tv5Page(250))
        assertThat(listing().complete).isFalse()

        // Fifty titles left since the first page was read.
        now += 24 * hour
        tv5.on(page("TV_SHOW", 3), tv5Page(200))
        assertThat(listing().complete).isTrue()
    }

    @Test
    fun `an hour later the missing pages alone are asked, by another process too`() {
        catalogue()
        tv5.fail(page("TV_SHOW", 2))
        assertThat(provider().listingMaxAgeMs).isEqualTo(24 * hour)
        listing()
        assertThat(provider().listingMaxAgeMs).isEqualTo(hour)
        val asked = tv5.urls.size

        now += hour
        tv5.on(page("TV_SHOW", 2), tv5Page(250, tv5Item("2", "Programme 2")))
        val rest = listing()

        assertThat(rest.shows.map { it.title }).containsExactly("Programme 2")
        // What was stored before stays: these are not all the pages.
        assertThat(rest.complete).isFalse()
        assertThat(tv5.urls.drop(asked)).hasSize(1)
        assertThat(provider().listingMaxAgeMs).isEqualTo(24 * hour)

        now += 24 * hour
        assertThat(listing().complete).isTrue()
    }

    @Test
    fun `too many failed pages end the pass, which keeps what it read`() {
        catalogue()
        tv5.on(page("TV_SHOW", 1), tv5Page(400, tv5Item("1", "Programme 1")))
        for (number in 2..4) tv5.fail(page("TV_SHOW", number))

        val first = listing()
        assertThat(first.shows.map { it.title }).containsExactly("Programme 1")
        assertThat(first.complete).isFalse()
        assertThat(tv5.count("MOVIE")).isEqualTo(0)

        now += hour
        for (number in 2..4) tv5.on(page("TV_SHOW", number), tv5Page(400, tv5Item("$number", "Programme $number")))
        assertThat(listing().shows).hasSize(5)
        assertThat(tv5.count(page("TV_SHOW", 1))).isEqualTo(1)
    }

    @Test
    fun `a type whose first page fails is missing, never erased`() {
        catalogue()
        for (body in listOf("{}", tv5Page(0))) {
            day.save(Tv5Day())
            tv5.on(page("MOVIE", 1), body)

            val listing = listing()

            assertThat(listing.shows).hasSize(3)
            assertThat(listing.complete).isFalse()
            assertThat(day.load().left).containsExactly(Tv5PageId(Tv5Type.MOVIE, 1))
        }
    }

    @Test
    fun `no more than twenty requests a day, retries included`() {
        for (number in 1..30) tv5.on(page("TV_SHOW", number), tv5Page(1_500, tv5Item("$number")))
        for (number in 1..30) tv5.on(page("MOVIE", number), tv5Page(1_500, tv5Item("film$number", type = "MOVIE")))
        tv5.fail(page("TV_SHOW", 2))

        val listing = listing()

        assertThat(tv5.urls).hasSize(20)
        assertThat(listing.complete).isFalse()
        // 14 pages of Programmes, one asked twice and lost, then 4 pages of films.
        assertThat(listing.shows).hasSize(18)
        // Nothing more can be asked that day, so nothing is tried.
        assertThat(provider().listingMaxAgeMs).isEqualTo(24 * hour)
        now += hour
        assertThrows(RefreshPausedException::class.java) { listing() }
        assertThat(tv5.urls).hasSize(20)

        now += 23 * hour
        listing()
        assertThat(tv5.urls).hasSize(40)
    }

    @Test
    fun `a failed refresh waits an hour, a refused one a day, in another process too`() {
        for ((error, wait) in listOf(Tv5HttpException(503) to hour, Tv5HttpException(429) to 24 * hour)) {
            ledger.save(PauseLedger())
            day.save(Tv5Day())
            tv5.fail(page("TV_SHOW", 1), error)
            tv5.fail(page("MOVIE", 1), error)
            assertThrows(Tv5HttpException::class.java) { listing() }
            val asked = tv5.urls.size

            now += wait - 1
            assertThrows(RefreshPausedException::class.java) { listing() }
            assertThat(tv5.urls).hasSize(asked)

            now += 1
            assertThrows(Tv5HttpException::class.java) { listing() }
            assertThat(tv5.urls.size).isGreaterThan(asked)
        }
    }

    @Test
    fun `a refusal is not asked again and ends the pass, which keeps what it read`() {
        catalogue()
        tv5.fail(page("TV_SHOW", 2), Tv5HttpException(429))

        assertThat(listing().shows.map { it.title }).containsExactly("Programme 1")
        assertThat(tv5.urls).hasSize(2)

        now += hour
        assertThrows(RefreshPausedException::class.java) { listing() }
        assertThat(tv5.urls).hasSize(2)
    }

    @Test
    fun `without a network one request is enough, and « Réessayer » asks at once`() {
        catalogue()
        tv5.fail(page("TV_SHOW", 1), Tv5UnreachableException())
        repeat(30) { assertThrows(Tv5UnreachableException::class.java) { listing() } }
        assertThat(tv5.urls).hasSize(30)
        assertThat(ledger.load()).isEqualTo(PauseLedger())

        // Nothing was asked of TV5MONDE+: the twenty requests of the day are all there.
        catalogue()
        assertThat(listing().complete).isTrue()
    }

    @Test
    fun `an empty catalogue is a failure, not a listing that empties the Chaîne`() {
        tv5.on("/content/asset?", tv5Page(0))

        assertThrows(IOException::class.java) { listing() }
    }

    @Test
    fun `a page without its list is a failed one`() {
        catalogue()
        tv5.on(page("TV_SHOW", 2), "{}")

        assertThat(listing().complete).isFalse()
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
    fun `a Programme that fails waits an hour in the background, alone, never for the viewer`() {
        val background: (String) -> Unit = { id -> blocking { withContext(BackgroundWork) { provider().seasons(tv5Show(id)) } } }
        tv5.fail("/content/asset/1_7?")
        assertThrows(Tv5HttpException::class.java) { background("1_7") }
        val asked = tv5.urls.size

        assertThrows(RefreshPausedException::class.java) { background("1_7") }
        assertThat(tv5.urls).hasSize(asked)
        background("2_7")
        assertThrows(Tv5HttpException::class.java) { blocking { provider().seasons(tv5Show("1_7")) } }
        assertThat(tv5.urls.size).isGreaterThan(asked + 1)

        now += hour
        assertThrows(Tv5HttpException::class.java) { background("1_7") }
    }

    @Test
    fun `a refused Programme holds the background back for a day, not the viewer`() {
        catalogue()
        tv5.fail("/content/asset/1_7?", Tv5HttpException(403))
        assertThrows(Tv5HttpException::class.java) { blocking { provider().seasons(tv5Show("1_7")) } }

        now += 24 * hour - 1
        assertThrows(RefreshPausedException::class.java) { listing() }
        assertThat(blocking { provider().seasons(tv5Show("2_7")) }).isEmpty()

        now += 1
        assertThat(listing().complete).isTrue()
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
        tv5.on(page("MOVIE", 1), tv5Films().replace("\"totalCount\": 546", "\"totalCount\": 5"))

        assertThat(blocking { provider.shows(Genre.MOVIES) }.map { it.title }).containsExactly("Bootlegger")
    }
}
