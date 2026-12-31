package com.replaybox.provider.tf1

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.data.blocking
import com.replaybox.core.google.FakeHttp
import com.replaybox.core.google.fixture
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import com.replaybox.core.model.LiveReplay
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.StreamType
import com.replaybox.provider.api.ServerClock
import com.replaybox.provider.api.UnknownLiveChannelException
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Instant

/** Fixtures recorded on 2026-12-21: `LiveContainerDocument` at 22:46 UTC, mediainfo of LCI and TF1. */
class Tf1LiveSourceTest {

    private val http = FakeHttp()
    private var now = millis("2026-12-21T22:46:00Z")

    private fun millis(iso: String) = Instant.parse(iso).toEpochMilli()

    private fun source(vararg channels: Tf1LiveChannel): Tf1LiveSource {
        val clock = ServerClock({ now }, { now })
        return if (channels.isEmpty()) Tf1LiveSource("tf1", Tf1Http(http.client), clock)
        else Tf1LiveSource("tf1", Tf1Http(http.client), clock) { channels.toList() }
    }

    private fun channels(source: Tf1LiveSource = source()): List<LiveChannel> = blocking {
        http.enqueue(200, "tf1_lives.json")
        source.liveChannels()
    }

    private fun only(streamId: String) = source(Tf1LiveChannel(LiveChannelId("x"), "X", 1, streamId))

    @Test
    fun `lists LCI alone without an account`() {
        assertThat(channels()).containsExactly(
            LiveChannel(
                id = LiveChannelId("lci"),
                name = "LCI",
                number = 15,
                logoUrl = "https://photos.tf1.fr/0/40/logo-lci-2020-min-a0978b-3f52c1-0@2x.png",
                now = LiveProgramme(
                    title = "Rochebin Soir",
                    subtitle = "Rochebin Soir du 21 décembre 2026",
                    startAt = millis("2026-12-21T20:56:39Z"),
                    endAt = millis("2026-12-21T23:15:09Z"),
                    imageUrl = "https://photos.tf1.fr/240/135/program-card-landscape-jpg-c5f6cd-8738f4-0@2x.jpg",
                ),
            ),
        )
        val url = http.requests.single().url
        assertThat(url.queryParameter("id"))
            .isEqualTo("sha256:a66d183a3fcb4cdae0f50b2e24b1bd6a2d42cc3e692bf77a91b0c6f90ef38525")
        assertThat(url.queryParameter("variables"))
            .isEqualTo("""{"offset":0,"limit":200,"ofChannelTypes":["TV","PARTNER"]}""")
    }

    /** Recorded on 2026-12-28 at 21:21 UTC with the `program` that `tf1_lives.json` lost to trimming. */
    @Test
    fun `the Programme on air is the one of the replay, none for a partner`() {
        now = millis("2026-12-28T21:21:00Z")
        fun replay(streamId: String) = blocking {
            http.enqueue(200, "tf1_lives_programs.json")
            only(streamId).liveChannels().single().now?.replay
        }

        assertThat(replay("L_TMC")).isEqualTo(LiveReplay(ShowId("red-one")))
        assertThat(replay("L_LCI")).isEqualTo(LiveReplay(ShowId("rochebin-soir")))
        assertThat(replay("L_TF1")).isNull()
        assertThat(replay("L_NOVO19")).isNull()
    }

    @Test
    fun `an empty title falls back to programLabel`() {
        val programme = channels(only("L_TF1-SERIES-FILMS")).single().now

        assertThat(programme?.title).isEqualTo("Les Jeunes Années d'une reine")
        assertThat(programme?.subtitle).isNull()
    }

    @Test
    fun `an empty programLabel falls back to the title`() {
        val programme = channels(only("L_NOVO19")).single().now

        assertThat(programme?.title).isEqualTo("NOVO19 en direct")
        assertThat(programme?.subtitle).isNull()
    }

    @Test
    fun `next takes over only once now is over, though the two overlap`() {
        now = millis("2026-12-21T23:15:05Z")
        assertThat(channels().single().now?.endAt).isEqualTo(millis("2026-12-21T23:15:09Z"))

        now = millis("2026-12-21T23:15:09Z")
        assertThat(channels().single().now?.startAt).isEqualTo(millis("2026-12-21T23:15:00Z"))
    }

    @Test
    fun `the listing gives its Date to the clock, used at once to choose the programme`() {
        now = millis("2026-12-21T22:46:00Z")
        http.enqueueBody(200, fixture("tf1_lives.json"), mapOf("Date" to "Mon, 21 Dec 2026 23:16:00 GMT"))

        val lci = blocking { source().liveChannels() }.single()

        assertThat(lci.now?.startAt).isEqualTo(millis("2026-12-21T23:15:00Z"))
    }

    @Test
    fun `a Chaine of the paid offer, or not listed, is left out`() {
        assertThat(channels(only("L_STAR-ACADEMY-LE-LIVE-76008164"))).isEmpty()
        assertThat(channels(only("L_NOWHERE"))).isEmpty()
    }

    @Test
    fun `an answer without items is a failure, not an empty Direct`() {
        http.enqueueBody(200, """{"data":null,"errors":[{"message":"PersistedQueryNotFound"}]}""")

        assertThrows(Tf1HttpException::class.java) { blocking { source().liveChannels() } }
    }

    @Test
    fun `LCI plays in DASH without an account nor a licence`() = blocking<Unit> {
        http.enqueue(200, "tf1_mediainfo_live_lci.json")

        val stream = source().liveStream(LiveChannelId("lci"))

        assertThat(stream.type).isEqualTo(StreamType.DASH)
        assertThat(stream.manifestUrl).endsWith("/LCI.mpd")
        assertThat(stream.licenseUrl).isNull()
        assertThat(http.requests.single().url.encodedPath).isEqualTo("/mediainfocombo/L_LCI")
        assertThat(http.requests.single().authorization).isNull()
    }

    @Test
    fun `a refused delivery in an HTTP 200 is a failed resolution`() {
        http.enqueue(200, "tf1_mediainfo_live_permission_denied.json")

        val error = assertThrows(StreamResolutionException::class.java) {
            blocking { source().liveStream(LiveChannelId("lci")) }
        }

        assertThat(error.failure.httpDeliveryCode).isEqualTo(403)
        assertThat(error.accountOrDrmRequired).isTrue()
    }

    @Test
    fun `a Chaine out of the current list is refused without a request`() {
        assertThrows(UnknownLiveChannelException::class.java) { blocking { source().liveStream(LiveChannelId("m6")) } }
        assertThat(http.requests).isEmpty()
    }

    @Test
    fun `without an account its Chaines say so, and are not offered`() {
        assertThat(refused(source()).failure).isEqualTo(AccountFailure.NOT_SIGNED_IN)
        assertThat(http.requests).isEmpty()
        blocking {
            assertThat(source().offers(LiveChannelId("tf1"))).isFalse()
            assertThat(source().offers(LiveChannelId("lci"))).isTrue()
            assertThat(signedIn().offers(LiveChannelId("tf1"))).isTrue()
        }
    }

    // ---- With an account ----

    /** What the account was asked, in order: the token refused, null for the kept one. */
    private val asked = mutableListOf<String?>()

    private fun signedIn(token: (String?) -> String? = { refused -> if (refused != null) "fresh-token" else "kept-token" }) =
        Tf1LiveSource("tf1", Tf1Http(http.client), ServerClock({ now }, { now }), { refused -> asked += refused; token(refused) }) {
            Tf1Live.channels(signedIn = true)
        }

    private fun refused(source: Tf1LiveSource, id: String = "tf1") =
        assertThrows(AccountException::class.java) { blocking { source.liveStream(LiveChannelId(id)) } }

    @Test
    fun `an account adds its six Chaines to LCI, on their TNT numbers`() {
        assertThat(channels(signedIn()).map { Triple(it.id.value, it.name, it.number) }).containsExactly(
            Triple("tf1", "TF1", 1),
            Triple("tmc", "TMC", 10),
            Triple("tfx", "TFX", 11),
            Triple("lci", "LCI", 15),
            Triple("novo19", "NOVO19", 19),
            Triple("tf1-series-films", "TF1 Séries Films", 20),
            Triple("l-equipe", "L'Équipe", 21),
        )
        assertThat(Tf1Live.channels(signedIn = false).map { it.id.value }).containsExactly("lci")
        assertThat(Tf1Live.ACCOUNT_IDS.map { it.value })
            .containsExactly("tf1", "tmc", "tfx", "novo19", "tf1-series-films", "l-equipe")
        // The listing is anonymous: an expired account does not empty the Direct.
        assertThat(asked).isEmpty()
        assertThat(http.requests.single().authorization).isNull()
    }

    @Test
    fun `an account Chaine is asked with the token, in HLS and without a licence`() = blocking<Unit> {
        http.enqueue(200, "tf1_mediainfo_live_account_shape.json")

        val stream = signedIn().liveStream(LiveChannelId("tf1"))

        assertThat(stream.type).isEqualTo(StreamType.HLS)
        assertThat(stream.manifestUrl).startsWith("https://ssai.example/")
        assertThat(stream.licenseUrl).isNull()
        assertThat(http.requests.single().url.encodedPath).isEqualTo("/mediainfocombo/L_TF1")
        assertThat(http.requests.single().authorization).isEqualTo("Bearer kept-token")
        assertThat(asked).containsExactly(null as String?)
    }

    @Test
    fun `LCI never uses the account`() = blocking<Unit> {
        http.enqueue(200, "tf1_mediainfo_live_lci.json")

        signedIn().liveStream(LiveChannelId("lci"))

        assertThat(http.requests.single().authorization).isNull()
        assertThat(asked).isEmpty()
    }

    @Test
    fun `a refused token is renewed once`() = blocking<Unit> {
        for (refusal in listOf(200 to "tf1_mediainfo_live_permission_denied.json", 401 to null)) {
            http.requests.clear()
            asked.clear()
            http.enqueue(refusal.first, refusal.second)
            http.enqueue(200, "tf1_mediainfo_live_account_shape.json")

            signedIn().liveStream(LiveChannelId("tf1"))

            assertThat(http.requests.map { it.authorization }).containsExactly("Bearer kept-token", "Bearer fresh-token").inOrder()
            assertThat(asked).containsExactly(null, "kept-token").inOrder()
        }
    }

    @Test
    fun `refused again with a new token, it is the account's fault, not the Chaine's`() {
        http.enqueue(200, "tf1_mediainfo_live_permission_denied.json")
        http.enqueue(200, "tf1_mediainfo_live_permission_denied.json")
        assertThat(refused(signedIn()).failure).isEqualTo(AccountFailure.NOT_ALLOWED)

        http.enqueue(401)
        http.enqueue(401)
        val error = refused(signedIn())
        assertThat(error.failure).isEqualTo(AccountFailure.REJECTED)
        assertThat(error.code).isEqualTo("401")
    }

    @Test
    fun `a token too young to renew is not asked twice`() {
        http.enqueue(200, "tf1_mediainfo_live_permission_denied.json")

        assertThat(refused(signedIn { "young-token" }).failure).isEqualTo(AccountFailure.NOT_ALLOWED)

        assertThat(http.requests).hasSize(1)
    }

    @Test
    fun `signed out between the two tokens, the account is missing`() {
        http.enqueue(401)

        assertThat(refused(signedIn { refused -> "kept-token".takeIf { refused == null } }).failure).isEqualTo(AccountFailure.NOT_SIGNED_IN)
    }

    @Test
    fun `a rejected sign-in comes out as it is, without a request`() {
        val rejected = Tf1AuthException("TF1 sign-in rejected", AccountFailure.INVALID_CREDENTIALS)

        assertThat(refused(signedIn { throw rejected })).isSameInstanceAs(rejected)
        assertThat(refused(signedIn { null }).failure).isEqualTo(AccountFailure.NOT_SIGNED_IN)
        assertThat(http.requests).isEmpty()
    }

    @Test
    fun `a broken service or a blocked zone does not sign in again`() {
        http.enqueue(503)
        assertThrows(Tf1HttpException::class.java) { blocking { signedIn().liveStream(LiveChannelId("tmc")) } }

        http.enqueueBody(
            200,
            """{"media":{"error_code":"GEOBLOCKED","error_desc":"Zone"},"delivery":{"code":403}}""",
        )
        val blocked = assertThrows(StreamResolutionException::class.java) {
            blocking { signedIn().liveStream(LiveChannelId("tmc")) }
        }

        assertThat(blocked.geoBlocked).isTrue()
        assertThat(asked).containsExactly(null, null)
        assertThat(http.requests).hasSize(2)
    }

    @Test
    fun `an undeliverable content is no matter of token`() {
        for (code in listOf(403, 500)) {
            http.enqueueBody(200, delivery("DELIVERY_ERROR", code))
            assertThrows(StreamResolutionException::class.java) { blocking { signedIn().liveStream(LiveChannelId("tf1")) } }
        }
        assertThat(asked).containsExactly(null, null)
        assertThat(http.requests).hasSize(2)
    }

    private fun delivery(error: String, code: Int) =
        """{"media":{"error_code":"$error","error_desc":"desc"},"delivery":{"code":$code}}"""

    @Test
    fun `no error carries the token`() {
        val refusals = listOf<() -> Unit>(
            { http.enqueue(401) },
            { http.enqueue(403) },
            { http.enqueue(503) },
            { http.enqueue(200, "tf1_mediainfo_live_permission_denied.json") },
            { http.enqueueBody(200, delivery("DELIVERY_ERROR", 500)) },
            { http.enqueueBody(200, delivery("GEOBLOCKED", 403)) },
            { http.enqueueBody(200, "not json") },
            { http.enqueueOffline() },
        )
        for (refusal in refusals) {
            // Two: some are asked again with a new token.
            repeat(2) { refusal() }
            val error = assertThrows(Exception::class.java) { blocking { signedIn().liveStream(LiveChannelId("tf1")) } }
            assertThat(generateSequence<Throwable>(error) { it.cause }.joinToString { it.toString() }).doesNotContain("-token")
            while (http.pending > 0) runCatching { blocking { signedIn().liveStream(LiveChannelId("tf1")) } }
        }
    }
}
