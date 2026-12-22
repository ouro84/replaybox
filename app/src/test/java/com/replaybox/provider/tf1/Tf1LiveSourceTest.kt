package com.replaybox.provider.tf1

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import com.replaybox.core.google.FakeHttp
import com.replaybox.core.google.fixture
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import com.replaybox.core.model.StreamType
import com.replaybox.provider.api.ServerClock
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
        assertThrows(IllegalArgumentException::class.java) { blocking { source().liveStream(LiveChannelId("tf1")) } }
        assertThat(http.requests).isEmpty()
    }
}
