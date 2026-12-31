package com.replaybox.app.download

import android.media.DeniedByServerException
import android.media.MediaDrm
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.drm.MediaDrmCallbackException
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.download.DownloadFailure
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.arte.ArteHttpException
import com.replaybox.provider.tf1.StreamResolutionException

/** Not an IOException: Media3 tries those again, and another try would change nothing here. */
internal class FinalDownloadException(val failure: DownloadFailure) : Exception(failure.name)

/** Which failures another try cannot change. */
@OptIn(UnstableApi::class)
internal object DownloadFailures {
    /** Null: worth another try. */
    fun of(error: Throwable): DownloadFailure? {
        val causes = generateSequence(error) { it.cause }.take(MAX_CAUSES).toList()
        return causes.firstNotNullOfOrNull(::answer) ?: DownloadFailure.REFUSED.takeIf { licenceRefused(causes) }
    }

    private fun answer(error: Throwable): DownloadFailure? = when (error) {
        is FinalDownloadException -> error.failure
        is ContentUnavailableException ->
            if (error.reason == ContentUnavailableException.Reason.GEOBLOCKED) DownloadFailure.BLOCKED else DownloadFailure.UNAVAILABLE
        is ArteHttpException -> DownloadFailure.REFUSED.takeIf { error.isRefusal }
        is AccountException -> when {
            error.failure == AccountFailure.NOT_ALLOWED -> DownloadFailure.REFUSED
            error.accountRefused -> DownloadFailure.ACCOUNT
            else -> null
        }
        is StreamResolutionException -> when {
            error.failure.accountOrDrm -> DownloadFailure.ACCOUNT
            error.failure.geoBlocked -> DownloadFailure.BLOCKED
            else -> null
        }
        else -> null
    }

    /** The licence server says no, or lends a licence that may not be kept. Its breakdowns (5xx) are not a no. */
    private fun licenceRefused(causes: List<Throwable>): Boolean {
        if (causes.any { it is DeniedByServerException || it is MediaDrm.MediaDrmStateException }) return true
        val code = causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
        return causes.any { it is MediaDrmCallbackException } && code in 400..499
    }

    private const val MAX_CAUSES = 10
}
