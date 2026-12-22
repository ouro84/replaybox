package com.replaybox.healthcheck

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.google.fixture
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import com.replaybox.provider.api.LiveSource
import com.replaybox.provider.tf1.StreamResolutionException
import com.replaybox.provider.tf1.Tf1Parsers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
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
    fun `M6 lists a Chaine that has an asset, a paid one has none`() {
        val codes = mapOf("m6" to "M6", "6ter" to "6T", "paris-premiere" to "PP", "gone" to "GONE")
        val body = fixture("m6_live.json")
        assertThat(LiveProbes.m6Listed(body, codes).map { it.value }).containsExactly("m6", "6ter")
        // FairPlay and Yospace assets, or a path left empty, are no use to the app.
        assertThat(LiveProbes.m6Listed(body.replace("delta_dashcenc_h264", "delta_hlsfp_h264"), codes)).isEmpty()
        val noPath = body.replace(Regex("\"full_physical_path\": \"[^\"]*\""), "\"full_physical_path\": \"\"")
        assertThat(LiveProbes.m6Listed(noPath, codes)).isEmpty()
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
    fun `one probe per Chaine, each with its own file`() {
        val ids = LiveProbes.all.map { it.id }
        assertThat(ids).containsNoDuplicates()
        assertThat(ids).containsAtLeast("live-france-2", "live-arte", "live-lcp", "live-lci", "live-tf1", "live-m6")
    }
}
