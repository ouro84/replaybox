package com.replaybox.app.ui

import android.content.Context
import com.replaybox.R
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.model.LiveChannelId
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.m6.M6Live
import com.replaybox.provider.rmc.RmcLive
import com.replaybox.provider.tf1.StreamResolutionException
import com.replaybox.provider.tf1.Tf1Live

/** Why « Flux indisponible » in Direct, in French. An account explains itself, as in replay. */
internal object LiveErrors {

    /** [signedIn]: whether the broadcaster of [channel] has an account on this device. */
    fun text(context: Context, channel: LiveChannelId, cause: Exception?, signedIn: (groupId: String) -> Boolean): String {
        val (groupId, provider) = account(channel) ?: (null to "")
        return when {
            // It resolved, then failed while playing.
            cause == null -> context.getString(R.string.player_error_playback)
            cause is AccountException && groupId != null -> when (cause.failure) {
                AccountFailure.NOT_SIGNED_IN -> context.getString(R.string.live_error_account_needed, provider)
                AccountFailure.INVALID_CREDENTIALS -> context.getString(R.string.live_error_account_invalid, provider)
                else -> accountErrorText(context, provider, cause)
            }
            cause is ContentUnavailableException -> context.getString(unavailableText(cause.reason))
            cause is StreamResolutionException && cause.geoBlocked -> context.getString(R.string.player_error_geoblocked)
            cause is StreamResolutionException && cause.accountOrDrmRequired && groupId != null -> context.getString(
                if (signedIn(groupId)) R.string.live_error_account_content else R.string.live_error_account_needed,
                provider,
            )
            else -> context.getString(R.string.live_error_resolve)
        }
    }

    /** The Provider group and name of the account behind a Chaîne; null for one that plays without. */
    private fun account(channel: LiveChannelId): Pair<String, String>? = when (channel) {
        in M6Live.ACCOUNT_IDS -> ProviderGroups.M6 to "M6+"
        in RmcLive.ACCOUNT_IDS -> ProviderGroups.RMC to "RMC+"
        in TF1_IDS -> ProviderGroups.TF1 to "TF1+"
        else -> null
    }

    /** LCI needs no account today, and TF1+ would say so if that changed. */
    private val TF1_IDS = Tf1Live.channels(signedIn = true).map { it.id }.toSet()
}
