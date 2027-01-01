package com.replaybox.app.download

import android.media.DeniedByServerException
import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.drm.DrmSession
import androidx.media3.exoplayer.drm.MediaDrmCallbackException
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.download.DownloadFailure
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.api.ContentUnavailableException.Reason
import com.replaybox.provider.arte.ArteHttpException
import com.replaybox.provider.tf1.StreamResolutionException
import com.replaybox.provider.tf1.Tf1Parsers
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
class DownloadFailuresTest {
    private val spec = DataSpec(Uri.parse("https://licence.example/wv"))

    private fun licence(cause: Throwable) =
        DrmSession.DrmSessionException(MediaDrmCallbackException(spec, spec.uri, emptyMap(), 0, cause), 6004)
    private fun http(code: Int) = HttpDataSource.InvalidResponseCodeException(code, null, null, emptyMap(), spec, ByteArray(0))
    private fun account(failure: AccountFailure) = AccountException(failure, "test")
    private fun tf1(geo: Boolean, account: Boolean) = StreamResolutionException(Tf1Parsers.Delivery.Failure(403, null, null, geo, account))

    @Test fun `a licence refused is final, a licence server down is not`() {
        assertThat(DownloadFailures.of(licence(http(403)))).isEqualTo(DownloadFailure.REFUSED)
        assertThat(DownloadFailures.of(licence(http(503)))).isNull()
        assertThat(DownloadFailures.of(licence(UnknownHostException()))).isNull()
    }

    @Test fun `a licence that may not be kept is a refusal`() {
        assertThat(DownloadFailures.of(DrmSession.DrmSessionException(DeniedByServerException("no"), 6007))).isEqualTo(DownloadFailure.REFUSED)
    }

    @Test fun `403 on a segment is an old address, not a refusal`() {
        assertThat(DownloadFailures.of(http(403))).isNull()
    }

    @Test fun `the account`() {
        assertThat(DownloadFailures.of(account(AccountFailure.NOT_SIGNED_IN))).isEqualTo(DownloadFailure.ACCOUNT)
        assertThat(DownloadFailures.of(account(AccountFailure.NOT_ALLOWED))).isEqualTo(DownloadFailure.REFUSED)
        assertThat(DownloadFailures.of(account(AccountFailure.SERVICE))).isNull()
    }

    @Test fun `TF1+ explains its refusals`() {
        assertThat(DownloadFailures.of(tf1(geo = false, account = true))).isEqualTo(DownloadFailure.ACCOUNT)
        assertThat(DownloadFailures.of(tf1(geo = true, account = false))).isEqualTo(DownloadFailure.BLOCKED)
        assertThat(DownloadFailures.of(tf1(geo = false, account = false))).isNull()
    }

    @Test fun `a refusal by country is not the end of the replay`() {
        assertThat(DownloadFailures.of(ContentUnavailableException(Reason.GEOBLOCKED))).isEqualTo(DownloadFailure.BLOCKED)
        assertThat(DownloadFailures.of(ContentUnavailableException(Reason.EXPIRED))).isEqualTo(DownloadFailure.UNAVAILABLE)
    }

    @Test fun `found under other errors`() {
        assertThat(DownloadFailures.of(IOException(IllegalStateException(ArteHttpException(403))))).isEqualTo(DownloadFailure.REFUSED)
    }
}
