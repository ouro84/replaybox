package com.replaybox.healthcheck

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.google.FakeHttp
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.api.LiveSource
import com.replaybox.provider.francetv.FtvLive
import com.replaybox.provider.francetv.FtvRegions
import com.replaybox.provider.m6.M6Live
import com.replaybox.provider.rmc.RmcLive
import com.replaybox.provider.tf1.StreamResolutionException
import com.replaybox.provider.tf1.Tf1Live
import com.replaybox.provider.tf1.Tf1Parsers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

/** The rules of the live probes, without network. Compiled with -PhealthCheck like the probes. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveProbesTest {

    private val lci = LiveChannelId("lci")

    private class FakeSource(private vararg val listed: String) : LiveSource {
        override val groupId = "tf1"
        val listingErrors = ArrayDeque<Exception>()
        val streamErrors = ArrayDeque<Exception>()
        var listings = 0

        override suspend fun liveChannels(): List<LiveChannel> {
            listings++
            listingErrors.removeFirstOrNull()?.let { throw it }
            return listed.map { LiveChannel(LiveChannelId(it), it, 1, null, null) }
        }

        override suspend fun liveStream(channel: LiveChannelId): Stream {
            streamErrors.removeFirstOrNull()?.let { throw it }
            return Stream("https://cdn.example/secret-path/lci.mpd?token=secret", StreamType.DASH)
        }
    }

    private suspend fun flux(source: FakeSource, check: suspend (Stream) -> Unit = {}): String =
        LiveProbes.flux(Steps("live-lci", false), lci, source, LiveProbes.listedBy(source), check)

    private suspend fun failure(block: suspend () -> Unit): StepFailed? = try {
        block()
        null
    } catch (failed: StepFailed) {
        failed
    }

    private suspend fun notChecked(block: suspend () -> Unit): Boolean = try {
        block()
        false
    } catch (_: NotChecked) {
        true
    }

    private fun refused(geo: Boolean) = StreamResolutionException(
        Tf1Parsers.Delivery.Failure(403, if (geo) "GEOBLOCKED" else "PERMISSION_DENIED", "refused", geo, !geo),
    )

    @Test
    fun `the detail names the host only`() = runTest {
        assertThat(flux(FakeSource("lci"))).isEqualTo("→ cdn.example")
    }

    @Test
    fun `a Chaine no longer listed is KO at liveChannels`() = runTest {
        assertThat(failure { flux(FakeSource("tf1")) }?.step).isEqualTo("liveChannels")
    }

    @Test
    fun `one network error is not a KO, two are`() = runTest {
        val once = FakeSource("lci").apply {
            listingErrors += IOException("reset")
            streamErrors += IOException("reset")
        }
        assertThat(failure { flux(once) }).isNull()

        val twice = FakeSource("lci").apply { repeat(2) { streamErrors += IOException("reset") } }
        assertThat(failure { flux(twice) }?.step).isEqualTo("liveStream")
    }

    @Test
    fun `a refusal by country is not checked, a refused right is KO`() = runTest {
        val geo = FakeSource("lci").apply { repeat(2) { streamErrors += refused(geo = true) } }
        assertThat(notChecked { flux(geo) }).isTrue()
        val territory = FakeSource("lci").apply { repeat(2) { streamErrors += ContentUnavailableException(ContentUnavailableException.Reason.GEOBLOCKED) } }
        assertThat(notChecked { flux(territory) }).isTrue()
        val rights = FakeSource("lci").apply { repeat(2) { streamErrors += refused(geo = false) } }
        assertThat(failure { flux(rights) }?.step).isEqualTo("liveStream")
    }

    @Test
    fun `a manifest refused by the CDN is not checked, a missing one is KO`() = runTest {
        suspend fun answering(code: Int) = flux(FakeSource("lci")) {
            Steps("live-lci", false).step("manifest") { throw ManifestHttpException(code, "manifest HTTP $code") }
        }
        assertThat(notChecked { answering(403) }).isTrue()
        assertThat(failure { answering(404) }?.step).isEqualTo("manifest")
    }

    @Test
    fun `a broken listing is asked twice in all, whatever the number of Chaines`() = runTest {
        val source = FakeSource("lci").apply { repeat(9) { listingErrors += IOException("HTTP 503") } }
        val listed = LiveProbes.listedBy(source)
        repeat(3) {
            assertThat(failure { LiveProbes.listing(Steps("x", false), lci, listed) }?.step).isEqualTo("liveChannels")
        }
        assertThat(source.listings).isEqualTo(2)
    }

    @Test
    fun `an HLS manifest is a playlist, not a page`() {
        val http = FakeHttp()
        http.enqueueBody(200, "#EXTM3U\n#EXT-X-VERSION:6\n")
        Manifests.checkHls("https://cdn.example/master.m3u8", http.client)

        http.enqueueBody(200, "<html>")
        assertThrows(IllegalStateException::class.java) { Manifests.checkHls("https://cdn.example/master.m3u8", http.client) }
        http.enqueueBody(403, "")
        assertThrows(ManifestHttpException::class.java) { Manifests.checkHls("https://cdn.example/master.m3u8", http.client) }
    }

    @Test
    fun `no signature in a public error`() {
        assertThat(publicError("IOException: HTTP 500 for https://cdn.example/a/b.mpd?token=secret\nJSON input: x"))
            .isEqualTo("IOException: HTTP 500 for https://cdn.example/…")
        val token = "exp=1766400000~acl=/*~hmac=" + "0a1b2c3d".repeat(8)
        assertThat(publicError("JsonDecodingException: Unexpected token at offset 9 in $token")).doesNotContain("0a1b2c3d")
        assertThat(publicError("IllegalStateException: no longer listed")).isEqualTo("IllegalStateException: no longer listed")
        // Short, cut by separators, behind a password, in a path without a host, after an empty line.
        assertThat(publicError("bad token=abc123, hmac: 'def'")).isEqualTo("bad token=…, hmac: '…'")
        assertThat(publicError("sent Bearer aBc.dEf.gHi")).isEqualTo("sent Bearer …")
        assertThat(publicError("in aGVsbG8/d29ybGQ+Zm9v/YmFyYmF6cXV4.eHl6")).isEqualTo("in …")
        assertThat(publicError("HTTPS://user:pass@cdn.example?x=secret")).isEqualTo("HTTPS://cdn.example/…")
        assertThat(publicError("M6HttpException: HTTP 403 for /a/live?k=secret")).isEqualTo("M6HttpException: HTTP 403 for /a/live?…")
        assertThat(publicError("\n  IOException: reset")).isEqualTo("IOException: reset")
        val host = "Failed to connect to alive-lci-das.cdn-0.diff.tf1.fr/10.0.0.1:443"
        assertThat(publicError(host)).isEqualTo(host)
    }

    @Test
    fun `a failed step of any probe carries a public text only`() = runTest {
        val failed = failure { Steps("tf1", false).step("stream") { throw IOException("https://cdn.example/a?token=secret") } }

        assertThat(failed?.message).isEqualTo("IOException: https://cdn.example/…")
    }

    @Test
    fun `every region and every territory has its probe`() {
        val probes = LiveProbes.all.filter { it.group == "francetv" }

        assertThat(probes.map { it.id }).containsAtLeast("live-france-3-bretagne", "live-noa", "live-la1ere-mayotte", "live-la1ere-guadeloupe")
        assertThat(probes.first { it.id == "live-france-3-bretagne" }.label).isEqualTo("Direct — France 3 Bretagne")
    }

    @Test
    fun `one probe per Chaine, each with its own file`() {
        val ids = LiveProbes.all.map { it.id }
        assertThat(ids).containsNoDuplicates()
        assertThat(ids).containsAtLeast("live-france-2", "live-arte", "live-lcp", "live-lci", "live-tf1", "live-m6")
        // The app's own lists: a Chaîne added there is probed too.
        val known = FtvLive.CHANNELS.map { it.id } + Tf1Live.channels(signedIn = true).map { it.id } + M6Live.CHANNELS.map { it.id } +
            RmcLive.CHANNELS.map { it.id } + FtvRegions.FRANCE_3.map { it.id } +
            FtvRegions.LA_1ERE.map { it.id }
        assertThat(LiveProbes.all.map { it.channel }).containsExactlyElementsIn(known)
    }
}
