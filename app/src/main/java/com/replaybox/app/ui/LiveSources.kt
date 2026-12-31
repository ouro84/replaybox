package com.replaybox.app.ui

import com.replaybox.core.account.ProviderAccount
import com.replaybox.core.profile.RegionChoice
import com.replaybox.provider.api.LiveSource
import com.replaybox.provider.api.ServerClock
import com.replaybox.provider.francetv.FtvHttp
import com.replaybox.provider.francetv.FtvLiveSource
import com.replaybox.provider.m6.M6Auth
import com.replaybox.provider.m6.M6Http
import com.replaybox.provider.m6.M6LiveSource
import com.replaybox.provider.rmc.RmcAuth
import com.replaybox.provider.rmc.RmcHttp
import com.replaybox.provider.rmc.RmcLiveSource
import com.replaybox.provider.tf1.Tf1Auth
import com.replaybox.provider.tf1.Tf1Http
import com.replaybox.provider.tf1.Tf1Live
import com.replaybox.provider.tf1.Tf1LiveSource

/**
 * The Direct of each broadcaster, TF1+'s, M6+'s and RMC+'s with the account of [ProviderGroups] they need.
 * [accountsReady] returns once the local handoff import is over: it may bring an account (see
 * [Providers.all]). [regions] is the current Profile's choice once [regionsReady] has returned.
 */
internal fun liveSourcesOf(
    ftvHttp: FtvHttp,
    tf1Http: Tf1Http,
    m6Http: M6Http,
    rmcHttp: RmcHttp,
    clock: ServerClock,
    tf1Auth: () -> Tf1Auth,
    m6Auth: () -> M6Auth,
    rmcAuth: () -> RmcAuth,
    accountsReady: suspend () -> Unit,
    regions: () -> RegionChoice,
    regionsReady: suspend () -> Unit,
    localLogo: (page: String) -> String?,
): List<LiveSource> {
    suspend fun signedIn(account: () -> ProviderAccount): Boolean {
        accountsReady()
        return account().hasCredentials()
    }
    return listOf(
        FtvLiveSource(ProviderGroups.FRANCETV, ftvHttp, clock, regions, regionsReady, localLogo),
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
        RmcLiveSource(
            ProviderGroups.RMC,
            rmcHttp,
            signedIn = { signedIn(rmcAuth) },
            token = { refused -> rmcAuth().token(refused) },
            now = clock::now,
        ),
    )
}
