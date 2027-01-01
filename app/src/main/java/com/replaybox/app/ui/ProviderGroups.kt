package com.replaybox.app.ui

import com.replaybox.app.ReplayboxApplication
import com.replaybox.core.account.ProviderAccount
import com.replaybox.core.data.CatalogStore
import com.replaybox.provider.arte.ArteProvider
import com.replaybox.core.model.LiveChannelId
import com.replaybox.provider.francetv.FtvRegions
import com.replaybox.provider.m6.M6Channels
import com.replaybox.provider.m6.M6Live
import com.replaybox.provider.rmc.RmcLive
import com.replaybox.provider.tf1.Tf1Channels
import com.replaybox.provider.tf1.Tf1Live
import com.replaybox.provider.tv5monde.Tv5Provider

/**
 * One broadcaster as Paramètres shows it. [id] is the health-check probe name
 * (SPEC §Health-check: `tf1`, `francetv`, `m6`, `arte`, `tv5monde`); [account] is null when
 * the Provider needs none. RMC+ is there for its Direct alone: no replay yet, so no [channelIds] and
 * no probe of its own. M6+ is always listed, so its account can be added;
 * its Chaînes reach Providers.all only while that account has credentials. An account that also opens
 * Chaînes in Direct comes as a LiveAccount: signing in or out changes the Direct without a restart.
 */
data class ProviderGroup(
    val id: String,
    val name: String,
    val channelIds: List<String>,
    val account: ProviderAccount?,
)

object ProviderGroups {
    const val TF1 = "tf1"
    const val FRANCETV = "francetv"
    const val M6 = "m6"
    const val RMC = "rmc"
    const val ARTE = "arte"
    const val TV5MONDE = "tv5monde"

    /** The replay of France TV: its national Chaînes, then its local pages. */
    internal val FTV_CHANNEL_IDS: List<String> = CatalogStore.FTV_CHANNEL_IDS + FtvRegions.PAGES

    val all: List<ProviderGroup> by lazy {
        of(ReplayboxApplication.tf1Auth, ReplayboxApplication.m6Auth, ReplayboxApplication.rmcAuth) { account, channels ->
            ReplayboxApplication.liveAccount(account, channels)
        }
    }

    /** [live] ties an account to the Chaînes in Direct that come and go with it. */
    internal fun of(
        tf1: ProviderAccount,
        m6: ProviderAccount,
        rmc: ProviderAccount,
        live: (ProviderAccount, Set<LiveChannelId>) -> ProviderAccount,
    ): List<ProviderGroup> = listOf(
        ProviderGroup(TF1, "TF1+", Tf1Channels.GROUP.map { it.id }, live(tf1, Tf1Live.ACCOUNT_IDS)),
        ProviderGroup(FRANCETV, "France TV", FTV_CHANNEL_IDS, account = null),
        ProviderGroup(M6, "M6+", M6Channels.GROUP.map { it.id }, live(m6, M6Live.ACCOUNT_IDS)),
        ProviderGroup(RMC, "RMC+", channelIds = emptyList(), live(rmc, RmcLive.ACCOUNT_IDS)),
        ProviderGroup(ARTE, "Arte", listOf(ArteProvider.CHANNEL_ID), account = null),
        ProviderGroup(TV5MONDE, "TV5MONDE+", listOf(Tv5Provider.CHANNEL_ID), account = null),
    )

    fun byId(id: String): ProviderGroup? = all.firstOrNull { it.id == id }
}
