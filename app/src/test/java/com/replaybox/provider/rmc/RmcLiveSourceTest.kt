package com.replaybox.provider.rmc

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.google.FakeHttp
import com.replaybox.core.google.fixture
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import com.replaybox.provider.api.UnknownLiveChannelException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.time.Instant

/** Fixtures of 2026-12-31, trimmed: the timetable page (no account), the player with and without one. */
class RmcLiveSourceTest {

    private val http = FakeHttp()

    /** What the account gives, one token per renewal; empty without an account. */
    private val tokens = ArrayDeque<String>()
    private var accountError: AccountException? = null
    private var now = Instant.parse("2026-12-31T21:35:00Z").toEpochMilli()

    private val source = RmcLiveSource(
        "rmc",
        RmcHttp(http.client),
        signedIn = { tokens.isNotEmpty() },
        token = { refused ->
            accountError?.let { throw it }
            if (refused != null && tokens.size > 1) tokens.removeFirst()
            tokens.firstOrNull()
        },
        now = { now },
    )

    private fun stream(id: String): Stream = runBlocking { source.liveStream(LiveChannelId(id)) }

    private fun failure(id: String): AccountFailure =
        assertThrows(AccountException::class.java) { stream(id) }.failure

    private val publicBfm = "https://live-cdn-stream-euw1.bfmtv.bct.nextradiotv.com/master.m3u8"

    @Test
    fun `without an account BFM TV alone is listed, with its programme`() = runBlocking<Unit> {
        http.enqueue(200, "rmc_direct_page.json")

        val channel = source.liveChannels().single()

        assertThat(channel.id.value).isEqualTo("bfm-tv")
        assertThat(channel.name).isEqualTo("BFM TV")
        assertThat(channel.number).isEqualTo(13)
        assertThat(channel.logoUrl).endsWith("/59d8e29ff4658dc3df1efeef91f94c01.png")
        assertThat(channel.now?.title).isEqualTo("BFM Grand Soir")
        assertThat(channel.now?.subtitle).isNull()
        assertThat(channel.now?.startAt).isEqualTo(Instant.parse("2026-12-31T20:00:00Z").toEpochMilli())
        assertThat(channel.now?.endAt).isEqualTo(Instant.parse("2026-12-31T23:00:00Z").toEpochMilli())
        assertThat(channel.now?.imageUrl).startsWith("https://images.bfmtv.com/")
        assertThat(channel.now?.replay).isNull()
        assertThat(http.requests.single().url.toString())
            .isEqualTo("https://bff.rmcplus.fr/v1/page?page_type=direct&page_id=bfmtv&model=web")
        assertThat(http.requests.single().authorization).isNull()
    }

    @Test
    fun `with an account the four are listed in one request`() = runBlocking<Unit> {
        tokens += "a"
        http.enqueue(200, "rmc_direct_page.json")

        assertThat(source.liveChannels().map { Triple(it.id.value, it.number, it.now?.title) }).containsExactly(
            Triple("bfm-tv", 13, "BFM Grand Soir"),
            Triple("rmc-story", 23, "LE GRAND BÊTISIER"),
            Triple("rmc-decouverte", 24, "LA SECONDE GUERRE MONDIALE AVEC TOM HANKS"),
            Triple("rmc-life", 25, "PLEIN LES YEUX"),
        ).inOrder()
        assertThat(http.requests).hasSize(1)
    }

    @Test
    fun `the programme is the one on air now, the next one when the first is over`() = runBlocking<Unit> {
        tokens += "a"
        now = Instant.parse("2026-12-31T22:50:00Z").toEpochMilli()
        http.enqueue(200, "rmc_direct_page.json")

        val channels = source.liveChannels().associateBy { it.id.value }

        assertThat(channels.getValue("rmc-story").now?.title).isEqualTo("LE SUPER BÊTISIER")
        // Its last one ended at 22:30.
        assertThat(channels.getValue("rmc-decouverte").now).isNull()
    }

    @Test
    fun `a page without any known Chaine is a failure, not an empty Direct`() {
        http.enqueueBody(200, """{"sections":[{"type":"epg","items":[]}]}""")
        assertThrows(RmcHttpException::class.java) { runBlocking { source.liveChannels() } }
    }

    @Test
    fun `without an account BFM TV plays from its public address, nothing asked`() {
        val stream = stream("bfm-tv")

        assertThat(stream).isEqualTo(Stream(publicBfm, StreamType.HLS))
        assertThat(http.requests).isEmpty()
    }

    @Test
    fun `with an account BFM TV plays from RMC+, without a licence`() {
        tokens += "a"
        http.enqueue(200, "rmc_player_bfmtv.json")

        val stream = stream("bfm-tv")

        assertThat(stream).isEqualTo(Stream("https://live-cdn-bfmtv-rmcbfm-fr-euw1.bfmtv.bct.nextradiotv.com/master.m3u8", StreamType.HLS))
        assertThat(http.requests.single().url.toString())
            .isEqualTo("https://bff.rmcplus.fr/v1/composant/contenu/bfmtv?source=cms&type=player&model=web")
        assertThat(http.requests.single().authorization).isEqualTo("Bearer a")
        assertThat(http.requests.single().headers["Origin"]).isNull()
    }

    @Test
    fun `BFM TV falls back to its public address when RMC+ or the account fails`() {
        tokens += "a"
        http.enqueueBody(503, "")
        assertThat(stream("bfm-tv").manifestUrl).isEqualTo(publicBfm)
        http.enqueueOffline()
        assertThat(stream("bfm-tv").manifestUrl).isEqualTo(publicBfm)
        accountError = AccountException(AccountFailure.INVALID_CREDENTIALS, "refused")
        assertThat(stream("bfm-tv").manifestUrl).isEqualTo(publicBfm)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `BFM TV does not wait long for a slow account`() = runTest {
        val slow = RmcLiveSource("rmc", RmcHttp(http.client), signedIn = { true }, token = { awaitCancellation() }, now = { now })

        assertThat(slow.liveStream(LiveChannelId("bfm-tv")).manifestUrl).isEqualTo(publicBfm)
        assertThat(testScheduler.currentTime).isAtMost(5_000)
    }

    @Test(timeout = 20_000)
    fun `a request in progress ends with its caller`() = runBlocking<Unit> {
        val hanging = OkHttpClient.Builder().addInterceptor { chain ->
            while (!chain.call().isCanceled()) Thread.sleep(5)
            throw IOException("Canceled")
        }.build()

        assertThat(withTimeoutOrNull(100) { RmcHttp(hanging).timetable() }).isNull()
    }

    @Test
    fun `leaving BFM TV gives no Flux at all`() {
        val left = RmcLiveSource("rmc", RmcHttp(http.client), signedIn = { true }, token = { throw CancellationException("left") }, now = { now })

        assertThrows(CancellationException::class.java) { runBlocking { left.liveStream(LiveChannelId("bfm-tv")) } }
    }

    @Test
    fun `an account that cannot be read leaves BFM TV there`() = runBlocking<Unit> {
        val broken = RmcLiveSource("rmc", RmcHttp(http.client), signedIn = { error("store") }, token = { error("store") }, now = { now })
        http.enqueue(200, "rmc_direct_page.json")

        assertThat(broken.liveChannels().map { it.id.value }).containsExactly("bfm-tv")
        assertThat(broken.liveStream(LiveChannelId("bfm-tv")).manifestUrl).isEqualTo(publicBfm)
    }

    @Test
    fun `an answer that is not JSON never tells its play token`() {
        tokens += "a"
        http.enqueueBody(200, """{"video":{"drm":{"play_token":"secret-play-token" oops""")

        val error = assertThrows(RmcHttpException::class.java) { stream("rmc-story") }

        assertThat(generateSequence<Throwable>(error) { it.cause }.joinToString { it.toString() }).doesNotContain("secret")
    }

    @Test
    fun `RMC Story comes with its licence, read anew for each Flux`() {
        tokens += "a"
        repeat(2) { http.enqueueBody(200, fixture("rmc_player_rmc_story.json").replace("MASKED", "play-${it + 1}")) }

        val first = stream("rmc-story")
        val second = stream("rmc-story")

        assertThat(first).isEqualTo(
            Stream(
                manifestUrl = "https://live-cdn-rmcstor-rmcbfm-fr-euw1.rmc.bct.nextradiotv.com/master.m3u8",
                type = StreamType.HLS,
                licenseUrl = "https://lic.drmtoday.com/license-proxy-widevine/cenc/",
                licenseHeaders = mapOf("x-dt-auth-token" to "play-1"),
                licenseResponseField = "license",
            ),
        )
        assertThat(second.licenseHeaders.values).containsExactly("play-2")
    }

    @Test
    fun `a refused token is renewed once`() {
        for (code in listOf(401, 403)) {
            tokens.clear()
            tokens += listOf("old", "new")
            http.requests.clear()
            http.enqueueBody(code, "{}")
            http.enqueue(200, "rmc_player_rmc_story.json")

            assertThat(stream("rmc-story").type).isEqualTo(StreamType.HLS)
            assertThat(http.requests.map { it.authorization }).containsExactly("Bearer old", "Bearer new").inOrder()
        }
    }

    @Test
    fun `an account that gets no video twice is not allowed`() {
        tokens += listOf("old", "new")
        repeat(2) { http.enqueue(200, "rmc_player_no_account.json") }

        assertThat(failure("rmc-story")).isEqualTo(AccountFailure.NOT_ALLOWED)
        assertThat(http.requests).hasSize(2)
    }

    @Test
    fun `the same token is not sent again`() {
        tokens += "only"
        http.enqueueBody(401, "{}")

        assertThat(failure("rmc-story")).isEqualTo(AccountFailure.NOT_ALLOWED)
        assertThat(http.requests).hasSize(1)
    }

    @Test
    fun `a protected Chaine without its play token is a service failure`() {
        tokens += "a"
        http.enqueueBody(200, """{"type":"player","video":{"stream":{"hls":"https://x/m.m3u8"},"drm":{"widevine":{"license_server_url":"https://lic/"}}}}""")

        assertThat(failure("rmc-story")).isEqualTo(AccountFailure.SERVICE)
    }

    @Test
    fun `signed out, the account Chaines ask nothing`() {
        for (id in listOf("rmc-story", "rmc-decouverte", "rmc-life")) assertThat(failure(id)).isEqualTo(AccountFailure.NOT_SIGNED_IN)
        assertThat(http.requests).isEmpty()
        assertThat(runBlocking { source.offers(LiveChannelId("bfm-tv")) }).isTrue()
        assertThat(runBlocking { source.offers(LiveChannelId("rmc-story")) }).isFalse()
    }

    @Test
    fun `someone else's Chaine is unknown`() {
        assertThrows(UnknownLiveChannelException::class.java) { stream("france-2") }
    }
}
