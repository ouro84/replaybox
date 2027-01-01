package com.replaybox.provider.rmc

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.google.fixture
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.StreamType
import com.replaybox.provider.api.BackgroundWork
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.api.ContentUnavailableException.Reason
import com.replaybox.provider.api.InMemoryState
import com.replaybox.provider.api.PauseLedger
import com.replaybox.provider.api.RefreshPausedException
import com.replaybox.provider.api.UnreachableException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.Collections

/** Answers by address: the lists of a refresh are asked a few at a time, in no sure order. */
class RmcProviderTest {

    private val requests: MutableList<HttpUrl> = Collections.synchronizedList(ArrayList())
    private val authorizations: MutableList<String?> = Collections.synchronizedList(ArrayList())

    /** The code and the body of an address; an empty page by default. */
    private var answer: (HttpUrl) -> Pair<Int, String> = { 200 to EMPTY }

    private val client = OkHttpClient.Builder().addInterceptor(
        Interceptor { chain ->
            val request = chain.request()
            requests += request.url
            authorizations += request.header("Authorization")
            val (code, body) = answer(request.url)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fake")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        },
    ).build()

    /** What the account gives, one token per renewal; empty without an account. */
    private val tokens = ArrayDeque<String>()
    private val refusals = ArrayList<String?>()
    private var now = Instant.parse("2027-01-01T12:00:00Z")

    private val ledger = InMemoryState(PauseLedger())

    private val provider = provider()

    /** Another one is another process: the same device, nothing in memory. */
    private fun provider() = RmcProvider(
        RmcHttp(client),
        token = { refused ->
            refusals += refused
            if (refused != null && tokens.size > 1) tokens.removeFirst()
            tokens.firstOrNull()
        },
        localSearch = { query -> listOf(Show(ShowId("rmc:1"), query, null, null, emptySet())) },
        pause = pause(),
        clock = { now.toEpochMilli() },
    )

    private fun pause() = RmcProvider.newPause(ledger) { now.toEpochMilli() }

    private fun listing(from: RmcProvider = provider()) = runBlocking { from.listing() }

    private fun failedListing() = assertThrows(Exception::class.java) { listing() }

    /** As CatalogStore reads a pin: nobody waits for it. */
    private fun pin(id: String) = runBlocking { withContext(BackgroundWork) { provider().show(ShowId(id)) } }

    private fun HttpUrl.isList() = queryParameter("page_type") == "mosaique"

    private fun homeOnly(list: (HttpUrl) -> Pair<Int, String> = { 200 to EMPTY }) {
        answer = { url ->
            when {
                url.queryParameter("page_id") == "accueil" -> 200 to fixture("rmc_page_accueil.json")
                url.isList() -> list(url)
                else -> 200 to EMPTY
            }
        }
    }

    // ---- Listing ----

    @Test
    fun `a refresh reads the pages, then the whole of each cut list, without the account`() = runBlocking<Unit> {
        tokens += "a"
        homeOnly { if ("thematique-3" in it.toString()) 200 to fixture("rmc_list_crimes.json") else 200 to EMPTY }

        val listing = provider.listing()

        assertThat(listing.complete).isTrue()
        assertThat(listing.shows.map { it.id.value }).containsExactly(
            "rmc:1021126898311", "rmc:1021154499711", "rmc:1020927440141", "rmc:18395", "rmc:1021026813965", "rmc:1021026816633",
            "rmc:1021144861451", "rmc:1020954979786", "rmc:1020933745013", "rmc:1020933735908", "rmc:1021167288713",
            "rmc:1021156698508", "rmc:12469", "rmc:808502048527",
        )
        // Its tile has no label there: the Genre of « Crimes ».
        assertThat(listing.shows.single { it.id.value == "rmc:808502048527" }.genres).containsExactly(Genre.DOCUMENTARY)
        assertThat(requests.filterNot { it.isList() }.map { it.queryParameter("page_id") }).containsExactlyElementsIn(RmcCatalogue.PAGES)
        assertThat(requests.filter { it.isList() }.map { it.queryParameter("page_id") }).containsExactly(
            "hybrid-carrou-scheduled-thematiaque-4", "hybrid-carrousel-accueil-thematique-3", "hybrid-carrousel-accueil-thematique-1",
        )
        assertThat(requests.filter { it.isList() }.map { it.queryParameterValues("page_size") }.distinct()).containsExactly(listOf("200"))
        assertThat(requests.map { it.queryParameter("model") }.distinct()).containsExactly("web")
        assertThat(requests.map { it.host }.distinct()).containsExactly("bff.rmcplus.fr")
        assertThat(authorizations.distinct()).containsExactly(null)
        assertThat(refusals).isEmpty()
    }

    @Test
    fun `a refresh never asks more than its ceiling`() = runBlocking<Unit> {
        answer = { url ->
            if (url.isList()) 200 to EMPTY else 200 to page((1..9).map { "${url.queryParameter("page_id")}-$it" })
        }

        provider.listing()

        assertThat(requests).hasSize(RmcCatalogue.MAX_REQUESTS)
    }

    @Test
    fun `a list that fails leaves the listing incomplete, a page gone does not`() = runBlocking<Unit> {
        homeOnly { if ("thematique-3" in it.toString()) 503 to "" else 200 to EMPTY }
        val listing = provider.listing()
        assertThat(listing.complete).isFalse()
        assertThat(listing.shows.map { it.id.value }).contains("rmc:18395")

        val before = answer
        answer = { if (it.queryParameter("page_id") == "tech-co") 404 to "" else if (it.isList()) 200 to EMPTY else before(it) }
        assertThat(provider.listing().complete).isTrue()
    }

    @Test
    fun `too many failures, a refusal or nothing at all fail the refresh`() {
        answer = { 503 to "" }
        assertThrows(RmcHttpException::class.java) { runBlocking { provider.listing() } }
        // The sixth failure ends it, with at most two more already on their way.
        assertThat(requests.size).isAtMost(8)

        requests.clear()
        ledger.save(PauseLedger())
        answer = { if (it.queryParameter("page_id") == "accueil") 403 to "" else 200 to fixture("rmc_page_accueil.json") }
        assertThat(assertThrows(RmcHttpException::class.java) { listing() }.code).isEqualTo(403)
        assertThat(requests.none { it.isList() }).isTrue()

        ledger.save(PauseLedger())
        answer = { 200 to EMPTY }
        assertThrows(RmcHttpException::class.java) { listing() }
    }

    /** Nine cut lists a page, more than a refresh may read. */
    private fun manyLists(list: Pair<Int, String>) {
        answer = { url -> if (url.isList()) list else 200 to page((1..9).map { "${url.queryParameter("page_id")}-$it" }) }
    }

    @Test
    fun `the pages make a listing without the whole lists, and a refusal stops them`() {
        for ((code, most) in listOf(429 to 3, 403 to 3, 503 to 8)) {
            requests.clear()
            ledger.save(PauseLedger())
            manyLists(code to "")

            val listing = listing()

            assertThat(listing.complete).isFalse()
            assertThat(listing.shows).hasSize(14 * 9)
            assertThat(requests.count { it.isList() }).isAtMost(most)
        }
    }

    @Test
    fun `an address RMC+ does not know is a page gone, and more than two are too many`() {
        val unknown = HashMap<String, Int>()
        answer = { url ->
            val code = unknown[url.queryParameter("page_id")]
            if (code != null) code to "" else if (url.queryParameter("page_id") == "accueil") 200 to fixture("rmc_page_accueil.json") else 200 to EMPTY
        }
        unknown += listOf("tech-co" to 400, "hybrid-carrousel-accueil-thematique-3" to 404)
        assertThat(listing().complete).isTrue()

        unknown += "brut" to 400
        val listing = listing()
        assertThat(listing.complete).isFalse()
        assertThat(listing.shows.map { it.id.value }).contains("rmc:18395")
    }

    // ---- After a failure ----

    @Test
    fun `a failed refresh waits an hour, a refused one a day, in another process too`() {
        for ((code, hours) in listOf(503 to 1L, 401 to 24L, 403 to 24L, 429 to 24L)) {
            ledger.save(PauseLedger())
            answer = { code to "" }
            assertThat(failedListing()).isInstanceOf(RmcHttpException::class.java)
            requests.clear()

            now += Duration.ofHours(hours).minusSeconds(1)
            assertThat(failedListing()).isInstanceOf(RefreshPausedException::class.java)
            assertThrows(RefreshPausedException::class.java) { pin("rmc:12469") }
            assertThat(requests).isEmpty()

            now += Duration.ofSeconds(1)
            assertThat(failedListing()).isInstanceOf(RmcHttpException::class.java)
            assertThat(requests).isNotEmpty()
        }
    }

    @Test
    fun `a refusal of the whole lists holds the pins back`() {
        manyLists(403 to "")
        listing()
        requests.clear()

        assertThrows(RefreshPausedException::class.java) { pin("rmc:12469") }
        assertThat(requests).isEmpty()
    }

    @Test
    fun `a pin that fails waits an hour, alone`() {
        answer = { if (it.queryParameter("page_id") == "1") 503 to "" else 200 to fixture("rmc_fip_series.json") }
        assertThrows(RmcHttpException::class.java) { pin("rmc:1") }
        requests.clear()

        assertThrows(RefreshPausedException::class.java) { pin("rmc:1") }
        assertThat(requests).isEmpty()
        assertThat(pin("rmc:12469")).isNotNull()
        answer = { 200 to fixture("rmc_page_accueil.json") }
        assertThat(listing().shows).isNotEmpty()

        now += Duration.ofHours(1)
        answer = { 200 to fixture("rmc_fip_series.json") }
        assertThat(pin("rmc:1")).isNotNull()
    }

    @Test
    fun `what the viewer asks for is never held back`() {
        answer = { 429 to "" }
        failedListing()
        answer = { 200 to fixture("rmc_fip_series.json") }

        assertThat(runBlocking { provider().seasons(ShowId("rmc:12469")) }).hasSize(3)
    }

    @Test
    fun `without a network nothing was asked, so nothing waits`() {
        answer = { throw IOException("no route") }
        assertThat(failedListing()).isInstanceOf(UnreachableException::class.java)
        assertThrows(UnreachableException::class.java) { pin("rmc:1") }
        requests.clear()

        assertThat(failedListing()).isInstanceOf(UnreachableException::class.java)
        assertThat(requests).isNotEmpty()
        assertThat(ledger.load()).isEqualTo(PauseLedger())
    }

    @Test
    fun `a sign-in clears the wait`() {
        answer = { 403 to "" }
        failedListing()
        pause().clear()

        answer = { 200 to fixture("rmc_page_accueil.json") }
        assertThat(listing().shows).isNotEmpty()
    }

    @Test
    fun `once a day, and a pin outside the lists is kept`() {
        assertThat(provider.channel.id).isEqualTo("rmcplus")
        assertThat(provider.channel.name).isEqualTo("RMC+")
        assertThat(provider.listingMaxAgeMs).isEqualTo(24L * 60 * 60 * 1000)
        assertThat(provider.keepsUnlistedPins).isTrue()
        assertThat(provider.listsRecentOnly).isFalse()
        assertThat(provider.searchesRemotely).isFalse()
    }

    @Test
    fun `the search stays on the device`() = runBlocking<Unit> {
        assertThat(provider.search("crimes").map { it.title }).containsExactly("crimes")
        assertThat(requests).isEmpty()
    }

    // ---- Programme page ----

    @Test
    fun `a Programme costs one request, its Saisons and its pin included`() = runBlocking<Unit> {
        answer = { 200 to fixture("rmc_fip_series.json") }

        val seasons = provider.seasons(ShowId("rmc:12469"))
        val episodes = seasons.flatMap { provider.episodes(it.id) }

        assertThat(seasons.map { it.number }).containsExactly(4, 3, 2).inOrder()
        assertThat(episodes).hasSize(6)
        assertThat(provider.show(ShowId("rmc:12469"))?.title).startsWith("Ces crimes")
        assertThat(requests.single().toString())
            .isEqualTo("https://bff.rmcplus.fr/v1/page?page_type=fip&page_id=12469&model=web")
        assertThat(authorizations.single()).isNull()
    }

    @Test
    fun `a Programme that is gone is empty, not in error`() = runBlocking<Unit> {
        for (code in listOf(404, 400)) {
            answer = { code to "" }

            assertThat(provider.seasons(ShowId("rmc:1"))).isEmpty()
            assertThat(provider.episodes(SeasonId("rmc:1:2"))).isEmpty()
            assertThat(provider.show(ShowId("rmc:1"))).isNull()
        }
    }

    @Test
    fun `a Programme page that fails is an error`() {
        answer = { 503 to "" }
        assertThrows(RmcHttpException::class.java) { runBlocking { provider.seasons(ShowId("rmc:1")) } }
    }

    // ---- Flux ----

    private fun stream() = runBlocking { provider.stream(EpisodeId("rmc:80049")) }

    private fun failure() = assertThrows(AccountException::class.java) { stream() }.failure

    private fun reason() = assertThrows(ContentUnavailableException::class.java) { stream() }.reason

    @Test
    fun `an Episode plays in DASH with the licence of its own answer`() {
        tokens += "a"
        answer = { 200 to fixture("rmc_player_episode.json") }

        val stream = stream()

        assertThat(stream.type).isEqualTo(StreamType.DASH)
        assertThat(stream.manifestUrl).endsWith("/vod-idx-14.ism/.mpd")
        assertThat(stream.licenseUrl).isEqualTo("https://lic.drmtoday.com/license-proxy-widevine/cenc/")
        assertThat(stream.licenseHeaders).containsExactly("x-dt-auth-token", "MASKED")
        assertThat(stream.licenseResponseField).isEqualTo("license")
        assertThat(requests.single().toString())
            .isEqualTo("https://bff.rmcplus.fr/v1/composant/contenu/80049?source=cms&type=player&model=web")
        assertThat(authorizations).containsExactly("Bearer a")
        stream()
        assertThat(requests).hasSize(2)
    }

    @Test
    fun `without an account nothing is asked`() {
        assertThat(failure()).isEqualTo(AccountFailure.NOT_SIGNED_IN)
        assertThat(requests).isEmpty()
    }

    @Test
    fun `a token turned down is renewed once`() {
        for (refusal in listOf(401 to "", 403 to "", 200 to fixture("rmc_player_episode_no_account.json"))) {
            requests.clear()
            authorizations.clear()
            tokens.clear()
            tokens += listOf("old", "new", "never")
            answer = { if (authorizations.last() == "Bearer new") 200 to fixture("rmc_player_episode.json") else refusal }

            assertThat(stream().type).isEqualTo(StreamType.DASH)
            assertThat(authorizations).containsExactly("Bearer old", "Bearer new").inOrder()
        }
    }

    @Test
    fun `turned down twice, the account has no right to it, and the same token is not sent again`() {
        answer = { 200 to fixture("rmc_player_episode_no_account.json") }
        tokens += listOf("old", "new", "never")
        assertThat(failure()).isEqualTo(AccountFailure.NOT_ALLOWED)
        assertThat(requests).hasSize(2)

        requests.clear()
        tokens.clear()
        tokens += "only"
        assertThat(failure()).isEqualTo(AccountFailure.NOT_ALLOWED)
        assertThat(requests).hasSize(1)
    }

    @Test
    fun `what RMC+ no longer has, or not yet, is no matter of account`() {
        tokens += listOf("old", "new")
        answer = { 404 to "" }
        assertThat(reason()).isEqualTo(Reason.EXPIRED)

        answer = { 200 to fixture("rmc_player_episode_no_account.json") }
        now = Instant.parse("2028-11-30T00:00:00Z")
        assertThat(reason()).isEqualTo(Reason.EXPIRED)
        now = Instant.parse("2026-12-01T22:00:00Z")
        assertThat(reason()).isEqualTo(Reason.NOT_YET_AVAILABLE)
        assertThat(requests).hasSize(3)
        assertThat(refusals).containsExactly(null, null, null)
    }

    @Test
    fun `a server in trouble is no matter of account, and an unusable answer gives nothing away`() {
        tokens += "a"
        answer = { 503 to "" }
        assertThat(assertThrows(RmcHttpException::class.java) { stream() }.code).isEqualTo(503)

        answer = { 200 to fixture("rmc_player_episode.json").replace("\"dash\"", "\"other\"") }
        val error = assertThrows(AccountException::class.java) { stream() }
        assertThat(error.failure).isEqualTo(AccountFailure.SERVICE)
        assertThat(error.message).doesNotContain("MASKED")
    }

    private companion object {
        const val EMPTY = """{"sections":[]}"""

        /** A page with one cut list per id. */
        fun page(lists: List<String>) = lists.joinToString(",", """{"sections":[""", "]}") { id ->
            """{"type":"rail","titre":"$id","total_items":99,
                "voir_plus":{"endpoint":"/page?page_type=mosaique&page_size=50&page_id=$id"},
                "items":[{"id":"$id","background_image":{"url":"u","alt":"$id"},
                "call_to_actions":[{"type":"lien","endpoint":"/page?page_type=fip&page_id=$id"}]}]}"""
        }
    }
}
