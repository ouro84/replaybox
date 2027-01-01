package com.replaybox.app.ui

import android.content.Context
import com.replaybox.R
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.provider.arte.ArteHttpException
import com.replaybox.provider.rmc.RmcHttpException
import com.replaybox.provider.tf1.StreamResolutionException
import com.replaybox.provider.tv5monde.Tv5HttpException

/** What the player says when an Épisode gives no Flux. */
internal object ReplayErrors {
    /** Never replayed without the viewer: another request would only make it worse. */
    fun isRefusal(error: Exception): Boolean = when (error) {
        is ArteHttpException -> error.isRefusal
        is RmcHttpException -> error.isRefusal
        is Tv5HttpException -> error.isRefusal
        is StreamResolutionException -> error.geoBlocked
        else -> false
    }

    /** Empty: the generic line of the player. « HTTP 503 » says nothing there. */
    fun text(context: Context, episodeId: String, error: Exception): String = when {
        error is ArteHttpException || error is RmcHttpException || error is Tv5HttpException -> ""
        // The account steps explain themselves in French; the sentence of the Direct speaks of a Chaîne.
        error is AccountException && error.failure == AccountFailure.NOT_ALLOWED -> context.getString(R.string.player_error_account_content)
        error is AccountException -> accountErrorText(context, accountNameOf(episodeId), error)
        else -> error.message ?: "error"
    }
}
