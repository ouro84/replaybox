package com.replaybox.app.ui

import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.drm.DrmSession
import androidx.media3.exoplayer.drm.MediaDrmCallbackException
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.provider.arte.ArteHttpException
import com.replaybox.provider.arte.ArteUnreachableException
import com.replaybox.provider.arte.ArteUnreadableException
import com.replaybox.provider.francetv.FtvHttpException
import com.replaybox.provider.tf1.StreamResolutionException
import com.replaybox.provider.tf1.Tf1Parsers
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

/** Which failure of the Direct is the network's, and when the next attempt starts. */
@RunWith(RobolectricTestRunner::class)
class LiveReconnectTest {

    private val spec = DataSpec(Uri.parse("https://cdn.example/live.mpd"))

    private fun http(cause: IOException, code: Int) =
        HttpDataSource.HttpDataSourceException(cause, spec, code, HttpDataSource.HttpDataSourceException.TYPE_OPEN)

    private fun status(code: Int) =
        HttpDataSource.InvalidResponseCodeException(code, null, null, emptyMap(), spec, ByteArray(0))

    private fun player(cause: Throwable?, code: Int) = PlaybackException("Source error", cause, code)

    /** As Media3 reports a licence request that failed on [cause]. */
    private fun licence(cause: IOException) = player(
        DrmSession.DrmSessionException(
            MediaDrmCallbackException(spec, spec.uri, emptyMap(), 0, cause),
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
        ),
        PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
    )

    private fun check(cut: Boolean, online: Boolean, lost: Boolean, vararg errors: Throwable?) = errors.forEach {
        assertWithMessage("$it, cause ${it?.cause}, online $online").that(LiveConnection.isCut(it, online, lost)).isEqualTo(cut)
    }

    @Test
    fun `a resolution without DNS, connection or answer in time is the network's`() = check(
        cut = true,
        online = true,
        lost = false,
        UnknownHostException("k7.ftven.fr"),
        ConnectException("refused"),
        SocketTimeoutException("connect timed out"),
        InterruptedIOException("timeout"),
        SocketException("Software caused connection abort"),
        SSLException("Read error: Connection reset by peer"),
        IOException("unexpected end of stream on https://k7.ftven.fr/..."),
        ArteUnreachableException(UnknownHostException("api.arte.tv")),
        ArteUnreachableException(),
    )

    @Test
    fun `a playback cut by the network is the network's, its licence request included`() = check(
        cut = true,
        online = true,
        lost = false,
        player(
            http(UnknownHostException("cdn"), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        ),
        player(null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT),
        licence(http(IOException("closed"), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)),
    )

    @Test
    fun `an answer, a DRM or an unexpected error is never the network's, online or not`() {
        for (online in listOf(true, false)) for (lost in listOf(true, false)) check(
            cut = false,
            online = online,
            lost = lost,
            null,
            player(status(403), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS),
            player(status(503), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS),
            licence(status(403)),
            player(
                DrmSession.DrmSessionException(IllegalStateException("keys"), PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR),
                PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
            ),
            player(IndexOutOfBoundsException("index (3743)"), PlaybackException.ERROR_CODE_UNSPECIFIED),
            ArteHttpException(404),
            ArteHttpException(503),
            FtvHttpException("HTTP 503 for https://k7.ftven.fr/videos/x"),
            StreamResolutionException(Tf1Parsers.Delivery.Failure(403, "GEOBLOCKED", "zone", true, false)),
            AccountException(AccountFailure.NOT_SIGNED_IN, "none"),
            AccountException(AccountFailure.SERVICE, "HTTP 503", "503"),
            IllegalArgumentException("not JSON"),
        )
    }

    @Test
    fun `a refused certificate is an answer, except while the connection is lost`() {
        val refused = SSLHandshakeException("certificate").apply { initCause(CertificateException("a captive portal")) }
        val playing = player(
            http(refused, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        )
        for (online in listOf(true, false)) {
            check(cut = false, online = online, lost = false, refused, playing)
            check(cut = true, online = online, lost = true, refused, playing)
        }
    }

    @Test
    fun `an I-O error without a clear cause is the network's only when the device has none`() {
        val errors = arrayOf(IOException("down"), player(IOException("load"), PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        check(cut = false, online = true, lost = false, *errors)
        check(cut = true, online = false, lost = false, *errors)
        check(cut = false, online = false, lost = false, ArteUnreadableException(IllegalArgumentException("a proxy page")))
    }

    @Test
    fun `attempts come 10, 20, 40, then 60 s after each failure`() {
        val pace = ReconnectPace()
        val waits = mutableListOf<Long>()
        var now = 1_000_000L
        while (true) {
            val at = pace.next(now, shown = true) ?: break
            waits += (at - now) / 1_000
            // Each attempt takes 1 s to fail.
            now = at + 1_000
        }
        assertThat(waits).containsExactly(10L, 20L, 40L, 60L, 60L, 60L, 60L, 60L, 60L, 60L, 60L).inOrder()
        assertThat(now - 1_000_000).isAtMost(ReconnectPace.LIMIT_MS)
        assertThat(pace.next(now + 3_600_000, shown = true)).isNull()
    }

    @Test
    fun `the 10 minutes are those of the message, not of a Flux that played in between`() {
        val pace = ReconnectPace()
        pace.next(0, shown = false)
        assertThat(pace.next(599_000, shown = true)).isNull()
        assertThat(pace.next(599_000, shown = false)).isEqualTo(609_000)
        assertThat(pace.next(1_190_000, shown = true)).isNull()
    }

    @Test
    fun `a network that comes back is tried at once, and starts a new series`() {
        val pace = ReconnectPace()
        assertThat(pace.next(0, shown = true)).isEqualTo(10_000)
        assertThat(pace.next(10_000, shown = true)).isEqualTo(30_000)
        assertThat(pace.networkBack(900_000)).isEqualTo(900_000)
        pace.onAttempt(900_000)
        assertThat(pace.next(901_000, shown = true)).isEqualTo(911_000)
    }

    @Test
    fun `a network that comes and goes is not tried twice within 10 s`() {
        val pace = ReconnectPace()
        pace.onAttempt(50_000)
        assertThat(pace.networkBack(52_000)).isEqualTo(60_000)
        pace.reset()
        assertThat(pace.running).isFalse()
        assertThat(pace.networkBack(53_000)).isEqualTo(60_000)
        assertThat(pace.running).isTrue()
    }
}
