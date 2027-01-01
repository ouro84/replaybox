package com.replaybox.app.ui

import android.content.Context
import com.replaybox.core.account.AccountException
import com.replaybox.provider.arte.ArteHttpException

/** What the player says when an Épisode gives no Flux. Not used yet. */
internal object ReplayErrors {
    fun isRefusal(error: Exception): Boolean = error is ArteHttpException && error.isRefusal

    fun text(context: Context, episodeId: String, error: Exception): String = when (error) {
        is AccountException -> accountErrorText(context, accountNameOf(episodeId), error)
        is ArteHttpException -> ""
        else -> error.message ?: "error"
    }
}
