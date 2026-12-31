package com.replaybox.provider.m6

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
import com.replaybox.provider.api.UnknownLiveChannelException
import com.replaybox.provider.tf1.StreamResolutionException
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Instant

/**
 * `services/m6replay/live`, anonymous: `m6_live_logos.json` of 2026-12-22 at 14:31 UTC and
 * `m6_live.json` of the night before, with Paris Première.
 */
class M6LiveSourceTest {

    private val http = FakeHttp()
    private var signedIn = true
    private val contentIds = mutableListOf<String>()

    private val source = M6LiveSource("m6", M6Http(http.client), { signedIn }) { contentId ->
        contentIds += contentId
        "token-${contentIds.size}"
    }

    private fun millis(iso: String) = Instant.parse(iso).toEpochMilli()

    private fun channels(body: String = fixture("m6_live_logos.json")): List<LiveChannel> = blocking {
        http.enqueueBody(200, body)
        source.liveChannels()
    }

    @Test
    fun `lists the four Chaines on their TNT numbers, in one request`() {
        assertThat(channels().map { Triple(it.id.value, it.name, it.number) }).containsExactly(
            Triple("m6", "M6", 6),
            Triple("w9", "W9", 9),
            Triple("gulli", "Gulli", 12),
            Triple("6ter", "6ter", 22),
        )
        assertThat(http.requests.single().url.queryParameter("channel")).isEqualTo("M6,W9,gulli,6T")
        assertThat(M6Live.ACCOUNT_IDS.map { it.value }).containsExactly("m6", "w9", "gulli", "6ter")
    }

    @Test
    fun `the programme on air, from Paris times`() {
        assertThat(channels().first()).isEqualTo(
            LiveChannel(
                id = LiveChannelId("m6"),
                name = "M6",
                number = 6,
                logoUrl = "https://images.6play.fr/v2/images/3249920/raw",
                now = LiveProgramme(
                    title = "Un jour, un doc",
                    subtitle = "Etats-Unis : la folie des centres commerciaux XXL",
                    startAt = millis("2026-12-22T13:50:00Z"),
                    endAt = millis("2026-12-22T14:50:00Z"),
                    imageUrl = "https://images.6play.fr/v2/images/4241312/raw",
                    replay = LiveReplay(ShowId("m6:live:22196")),
                ),
            ),
        )
    }

    @Test
    fun `a subtitle that repeats the title is left out, and Gulli has no logo`() {
        assertThat(channels(fixture("m6_live.json")).map { it.now?.subtitle }.distinct()).containsExactly(null)
        assertThat(channels().single { it.id.value == "gulli" }.logoUrl).isNull()
    }

    @Test
    fun `a slot without a type gets no Episode in the replay`() {
        // « Kaamelott », five hours of it in one slot.
        assertThat(channels(fixture("m6_live.json")).single { it.id.value == "6ter" }.now?.replay)
            .isEqualTo(LiveReplay(ShowId("m6:live:888"), hasEpisode = false))
    }

    @Test
    fun `an Episode without a title of its own does not end on a dash`() {
        val body = fixture("m6_live_logos.json").replace("S16 E10 - Sans famille", "S16 E10 -")

        assertThat(channels(body).single { it.id.value == "w9" }.now?.subtitle).isEqualTo("S16 E10")
    }

    @Test
    fun `without its times the programme is unknown, the Chaine stays`() {
        val body = fixture("m6_live_logos.json").replace("2026-12-22 15:50:00", "")

        val m6 = channels(body).first()

        assertThat(m6.id.value).isEqualTo("m6")
        assertThat(m6.now).isNull()
    }

    @Test
    fun `a Chaine without a Flux this app can play is left out`() {
        val body = fixture("m6_live_logos.json")
            .replace(Regex("delta_dashcenc_h264(?=[^}]*6play-w9)"), "noyo_dashcenc_h264")

        assertThat(channels(body).map { it.id.value }).containsExactly("m6", "gulli", "6ter")

        val noPath = fixture("m6_live_logos.json")
            .replace(Regex("(?<=\"full_physical_path\": \")[^\"]*6play-w9[^\"]*"), "")
        assertThat(channels(noPath).map { it.id.value }).containsExactly("m6", "gulli", "6ter")
    }

    @Test
    fun `an answer without any known Chaine is a failure, not an empty Direct`() {
        assertThrows(M6HttpException::class.java) { channels("""{"M6":[]}""") }
    }

    @Test
    fun `Chaines without a single Flux are a changed API, not an empty Direct`() {
        val renamed = fixture("m6_live_logos.json").replace("delta_dashcenc_h264", "delta_v2")

        assertThrows(M6HttpException::class.java) { channels(renamed) }
    }

    @Test
    fun `an answer that comes after the sign-out lists nothing`() {
        http.onRequest = { signedIn = false }

        assertThat(channels()).isEmpty()
        assertThat(blocking { source.offers(LiveChannelId("m6")) }).isFalse()
    }

    @Test
    fun `without an account nothing is listed, played nor asked`() {
        signedIn = false

        assertThat(blocking { source.liveChannels() }).isEmpty()
        val error = assertThrows(AccountException::class.java) { blocking { source.liveStream(LiveChannelId("m6")) } }

        assertThat(error.failure).isEqualTo(AccountFailure.NOT_SIGNED_IN)
        assertThat(http.requests).isEmpty()
        assertThat(contentIds).isEmpty()
    }

    @Test
    fun `a Flux is the hd DASH with the drmtoday licence of the replay`() = blocking<Unit> {
        http.enqueue(200, "m6_live_logos.json")

        val stream = source.liveStream(LiveChannelId("6ter"))

        assertThat(stream.type).isEqualTo(StreamType.DASH)
        assertThat(stream.manifestUrl).endsWith("/6play-6ter/cmaf_cenc00/dash-short-hd.mpd")
        assertThat(stream.licenseUrl).isEqualTo("https://lic.drmtoday.com/license-proxy-widevine/cenc/")
        assertThat(stream.licenseHeaders).containsExactly("x-dt-auth-token", "token-1")
        assertThat(stream.licenseResponseField).isEqualTo("license")
        assertThat(http.requests.single().url.queryParameter("channel")).isEqualTo("6T")
        assertThat(contentIds).containsExactly("dashcenc_6T")
    }

    @Test
    fun `each Flux has its own upfront token`() = blocking<Unit> {
        val tokens = List(2) {
            http.enqueue(200, "m6_live_logos.json")
            source.liveStream(LiveChannelId("m6")).licenseHeaders.values.single()
        }

        assertThat(tokens).containsExactly("token-1", "token-2").inOrder()
    }

    @Test
    fun `without hd the sd plays, without any DASH the Flux does not resolve`() {
        val noHd = fixture("m6_live_logos.json").replace("\"hd\"", "\"uhd\"")
        http.enqueueBody(200, noHd)
        assertThat(blocking { source.liveStream(LiveChannelId("m6")) }.manifestUrl).endsWith("/dash-short-hd720.mpd")

        http.enqueueBody(200, noHd.replace("delta_dashcenc_h264", "noyo_dashcenc_h264"))
        assertThrows(StreamResolutionException::class.java) { blocking { source.liveStream(LiveChannelId("m6")) } }
        // No token is asked for a Flux that does not exist.
        assertThat(contentIds).hasSize(1)
    }

    @Test
    fun `a Chaine of someone else is refused without a request`() {
        assertThrows(UnknownLiveChannelException::class.java) { blocking { source.liveStream(LiveChannelId("tf1")) } }
        assertThat(http.requests).isEmpty()
    }
}
