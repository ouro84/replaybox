package com.replaybox.app.ui

import com.replaybox.core.account.ProviderAccount
import com.replaybox.provider.api.LiveSource
import com.replaybox.provider.api.ServerClock
import com.replaybox.provider.francetv.FtvHttp
import com.replaybox.provider.francetv.FtvLiveSource
import com.replaybox.provider.m6.M6Auth
import com.replaybox.provider.m6.M6Http
import com.replaybox.provider.m6.M6LiveSource
import com.replaybox.provider.tf1.Tf1Auth
import com.replaybox.provider.tf1.Tf1Http
import com.replaybox.provider.tf1.Tf1Live
import com.replaybox.provider.tf1.Tf1LiveSource

/**
 * The Direct of each broadcaster, TF1+'s and M6+'s with the account of [ProviderGroups] they need.
 * [accountsReady] returns once the local handoff import is over: it may bring an account (see
 * [Providers.all]).
 */
internal fun liveSourcesOf(
    ftvHttp: FtvHttp,
    tf1Http: Tf1Http,
    m6Http: M6Http,
    clock: ServerClock,
    tf1Auth: () -> Tf1Auth,
    m6Auth: () -> M6Auth,
    accountsReady: suspend () -> Unit,
): List<LiveSource> {
    suspend fun signedIn(account: () -> ProviderAccount): Boolean {
        accountsReady()
        return account().hasCredentials()
    }
    return listOf(
        FtvLiveSource(ProviderGroups.FRANCETV, ftvHttp, clock),
        Tf1LiveSource(
            ProviderGroups.TF1,
            tf1Http,
            clock,
            token = { refused -> tf1Auth().token(refused) },
            channels = { Tf1Live.channels(signedIn = signedIn(tf1Auth)) },
        ),
        M6LiveSource(
            ProviderGroups.M6,
            m6Http,
            signedIn = { signedIn(m6Auth) },
            upfrontToken = { contentId -> m6Auth().liveUpfrontToken(contentId) },
        ),
    )
}
