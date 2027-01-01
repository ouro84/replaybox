package com.replaybox.app.ui

import android.os.SystemClock
import com.replaybox.app.ReplayboxApplication
import com.replaybox.core.account.ProviderAccount
import com.replaybox.core.data.CatalogStore
import com.replaybox.core.data.LiveMatcher
import com.replaybox.core.model.Channel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.profile.RegionChoice
import com.replaybox.core.model.Show
import com.replaybox.provider.api.CachedProvider
import com.replaybox.provider.api.HealthTrackingLiveSource
import com.replaybox.provider.api.HealthTrackingProvider
import com.replaybox.provider.api.LiveSource
import com.replaybox.provider.api.Provider
import com.replaybox.provider.api.ServerClock
import com.replaybox.provider.arte.ArteGuide
import com.replaybox.provider.arte.ArteHttp
import com.replaybox.provider.arte.ArteParsers
import com.replaybox.provider.arte.ArteProvider
import com.replaybox.provider.francetv.FtvHttp
import com.replaybox.provider.francetv.FtvParsers
import com.replaybox.provider.francetv.FtvProvider
import com.replaybox.provider.francetv.FtvRegions
import com.replaybox.provider.m6.M6Channels
import com.replaybox.provider.m6.M6Http
import com.replaybox.provider.m6.M6Parsers
import com.replaybox.provider.m6.M6Provider
import com.replaybox.provider.m6.m6CatalogueIndex
import com.replaybox.provider.rmc.RmcHttp
import com.replaybox.provider.rmc.RmcParsers
import com.replaybox.provider.rmc.RmcProvider
import com.replaybox.provider.tf1.Tf1Channels
import com.replaybox.provider.tf1.Tf1Http
import com.replaybox.provider.tf1.Tf1Provider
import com.replaybox.provider.tf1.tf1CatalogueIndex
import com.replaybox.provider.tv5monde.Tv5Parsers
import com.replaybox.provider.tv5monde.Tv5Provider
import java.util.concurrent.ConcurrentHashMap

/**
 * One Provider per Chaîne (glossary), wrapped cache-first (ADR 0002). The
 * France TV instances share one HTTP layer; their listing differs
 * (france-2..franceinfo) while seasons, episodes and Flux are
 * Chaîne-independent (SPEC: program_path prefixes are navigation slugs).
 * The 5 TF1 group Chaînes share one HTTP layer and one TF1 Index (a single
 * crawl feeds every listing); each keeps the TF1+ account token provider.
 * Each network Provider reports its Santé under its ProviderGroups id.
 *
 * The 5 M6 group Chaînes share one HTTP layer and one M6 Index, and reach [all]
 * only while an M6+ account is stored (their Flux needs it); RMC+ does the same with its own. [all] is read
 * anew on each access, so signing in or out in Paramètres changes it without
 * a restart; Home refreshes the listings of Chaînes it has not refreshed yet
 * when it comes back (HomeScreen).
 */
object Providers {
    private val ftvHttp = FtvHttp()

    val catalog: CatalogStore get() = ReplayboxApplication.catalog

    private val tf1Http = Tf1Http()
    private val tf1Index = tf1CatalogueIndex(tf1Http)

    private val tf1Group: List<CachedProvider> = Tf1Channels.GROUP.map { channel ->
        cached(
            ProviderGroups.TF1,
            Tf1Provider(
                http = tf1Http,
                tokenProvider = { refused -> ReplayboxApplication.tf1Auth.token(refused) },
                channel = channel,
                index = tf1Index,
                localSearch = { query -> tf1LocalSearch(channel.id, query) },
            ),
        )
    }

    /** Cache-first over the Santé tracker, so only real network calls feed the on-box Santé. */
    private fun cached(groupId: String, network: Provider): CachedProvider =
        CachedProvider(
            HealthTrackingProvider(network, groupId, ReplayboxApplication.localHealth),
            ReplayboxApplication.catalog,
        )

    /**
     * TF1 search is local over each Chaîne's stored Index slice (SPEC §Recherche).
     * Before the first Index is stored, Chaîne `tf1` alone asks TF1's remote search
     * (null = fall back) so the remote call happens once, not five times.
     */
    private suspend fun tf1LocalSearch(channelId: String, query: String): List<Show>? {
        val catalog = ReplayboxApplication.catalog
        if (catalog.listingAt(channelId) == null) return if (channelId == "tf1") null else emptyList()
        return catalog.searchShows(listOf(channelId), query)
    }

    private fun chosenAntennas(): List<FtvRegions.Antenna> = FtvRegions.chosen(ReplayboxApplication.profileRegions.choice.value)

    private val ftvSearch: (suspend (String) -> List<Show>) = { query ->
        ReplayboxApplication.catalog.searchShows(FtvRegions.searched(ReplayboxApplication.profileRegions.choice.value), query)
    }

    private val ftv: List<CachedProvider> = listOf(
        Channel("france-2", "France 2"),
        Channel("france-3", "France 3"),
        Channel("france-4", "France 4"),
        Channel("france-5", "France 5"),
        Channel("franceinfo", "franceinfo"),
    ).map { cached(ProviderGroups.FRANCETV, FtvProvider(it.id, it, ftvHttp, ftvSearch)) }

    /** One per antenna chosen since the start: two regions may share a page, never a name. */
    private val local = ConcurrentHashMap<LiveChannelId, CachedProvider>()

    /** The replay of a region or a territory, without the Programmes a national Chaîne lists. */
    private fun localProvider(antenna: FtvRegions.Antenna): Provider = local.getOrPut(antenna.id) {
        cached(
            ProviderGroups.FRANCETV,
            FtvProvider(
                antenna.page,
                Channel(antenna.page, antenna.name),
                ftvHttp,
                ftvSearch,
                heldElsewhere = { shows -> ReplayboxApplication.catalog.channelsOf(shows, CatalogStore.FTV_CHANNEL_IDS).keys },
                onLogo = { url -> ReplayboxApplication.keepLocalLogo(antenna.page, url) },
            ),
        )
    }

    private val m6Http = M6Http()
    private val rmcHttp = RmcHttp()
    private val m6Index = m6CatalogueIndex(m6Http)

    /** M6 search is local only (decision Q17): no remote fallback before the first Index. */
    private val m6Group: List<CachedProvider> = M6Channels.GROUP.map { channel ->
        cached(
            ProviderGroups.M6,
            M6Provider(
                channel = channel,
                http = m6Http,
                index = m6Index,
                drmTokenProvider = { serviceCode, clipId ->
                    ReplayboxApplication.m6Auth.upfrontToken(serviceCode, clipId)
                },
                localSearch = { query -> ReplayboxApplication.catalog.searchShows(listOf(channel.id), query) },
            ),
        )
    }

    /** Local search too: RMC+'s own was not measured. */
    private val rmc: CachedProvider = cached(
        ProviderGroups.RMC,
        RmcProvider(
            rmcHttp,
            token = { refused -> ReplayboxApplication.rmcAuth.token(refused) },
            localSearch = { query -> ReplayboxApplication.catalog.searchShows(listOf(RmcProvider.CHANNEL_ID), query) },
            pause = ReplayboxApplication.rmcPause,
        ),
    )

    private val arteHttp by lazy { ArteHttp(budget = ReplayboxApplication.arteBudget) }

    private val arte: CachedProvider by lazy {
        cached(ProviderGroups.ARTE, ArteProvider(arteHttp, ReplayboxApplication.arteLinks))
    }

    /** Lazy, as Arte: its session file is opened by the first Flux alone. */
    private val tv5monde: CachedProvider by lazy {
        cached(
            ProviderGroups.TV5MONDE,
            Tv5Provider(sessionStore = ReplayboxApplication.tv5Session, pause = ReplayboxApplication.tv5Pause, day = ReplayboxApplication.tv5Day),
        )
    }

    /** Read by the live sources, through ReplayboxApplication.liveCatalog for everyone else. */
    val liveClock = ServerClock(elapsed = SystemClock::elapsedRealtime)

    /** The Direct, one source per broadcaster; ReplayboxApplication.liveCatalog merges them. */
    val liveSources: List<LiveSource> = liveSourcesOf(
        ftvHttp,
        tf1Http,
        m6Http,
        rmcHttp,
        liveClock,
        tf1Auth = { ReplayboxApplication.tf1Auth },
        m6Auth = { ReplayboxApplication.m6Auth },
        rmcAuth = { ReplayboxApplication.rmcAuth },
        accountsReady = { ReplayboxApplication.awaitHandoff() },
        regions = { ReplayboxApplication.profileRegions.choice.value },
        regionsReady = { ReplayboxApplication.profileRegions.awaitLoaded() },
        localLogo = { page -> ReplayboxApplication.localLogos.of(page) },
    ).map { HealthTrackingLiveSource(it, ReplayboxApplication.localHealth, liveClock::now) }

    private val alwaysOn: List<Provider> = tf1Group + ftv

    /**
     * Every listed Chaîne; the local ones after the national ones of France TV, for the Profile that chose
     * them, and the ones of M6 and RMC+ only while their account is stored. Arte then TV5MONDE+ come last:
     * the listings refresh in this order, so a slow one delays no other Chaîne. The M6+ account
     * remembers its answer at its first read: a read during the local handoff import would keep
     * a « no account » the import is about to change. Code that can run before the startup gate
     * opens reads [afterHandoff]; the other screens open only once the Profiles are read, which
     * waits for the gate (MainActivity's startup lock).
     */
    val all: List<Provider>
        get() = alwaysOn + chosenAntennas().map(::localProvider) +
            withAccount(ReplayboxApplication.m6Auth to m6Group, ReplayboxApplication.rmcAuth to listOf(rmc)) + arte + tv5monde

    /** [all], once the local handoff import is over (SPEC « Transfert local ») and the current Profile's local antennas read. */
    suspend fun afterHandoff(): List<Provider> {
        ReplayboxApplication.awaitHandoff()
        ReplayboxApplication.profileRegions.awaitLoaded()
        return all
    }

    /** Reads the replay of a region or a territory just chosen: Genres and Recherche open from anywhere, not from Home alone. */
    suspend fun refreshReplay(choice: RegionChoice) {
        catalog.refreshListings(FtvRegions.chosen(choice).map(::localProvider))
    }

    /** The local pages that no Chaîne of [all] lists now: their pins still show, their last failure does not. */
    fun unlistedPages(): Set<String> = FtvRegions.PAGES - chosenAntennas().map { it.page }.toSet()

    /** Captions by Chaîne: [listed], and « France 3 » or « La 1ère » for what is kept of a place not chosen. */
    fun channelNames(listed: List<Provider>): Map<String, String> =
        FtvRegions.PAGE_NAMES + listed.associate { it.channel.id to it.channel.name }

    /**
     * Routes a namespaced id back to its provider: France TV `ftv::`, M6 `m6:` (Saisons,
     * Épisodes and Flux carry the M6 service in the id, so the first M6 provider serves them),
     * RMC+ `rmc:`, Arte `arte:`, TV5MONDE+ `tv5:`; TF1 keeps bare ids, and its Seasons, Épisodes and Flux do not depend on the
     * Chaîne: the first TF1 provider serves them.
     */
    fun resolveShow(id: String): Provider = when (groupOfId(id)) {
        ProviderGroups.FRANCETV -> ftv.first()
        ProviderGroups.M6 -> m6Group.first()
        ProviderGroups.RMC -> rmc
        ProviderGroups.ARTE -> arte
        ProviderGroups.TV5MONDE -> tv5monde
        else -> tf1Group.first()
    }

    fun resolveEpisode(id: String): Provider = resolveShow(id)

    /** From what is on air to its Programme and Épisode in the replay (issue #110). */
    val liveMatcher: LiveMatcher by lazy {
        val arteGuide = ArteGuide(arteHttp)
        LiveMatcher(
            ReplayboxApplication.catalog,
            channelIds = { FtvRegions.withEveryPage(all.map { it.channel.id }) },
            providerFor = { resolveShow(it.value) },
            guide = { channel, programme -> if (channel.value == ArteProvider.CHANNEL_ID) arteGuide.replayAt(programme.startAt) else null },
        )
    }
}

/** The Chaînes of the accounts stored now: without one, or with one that cannot be read, they show nowhere. */
internal fun <T> withAccount(vararg groups: Pair<ProviderAccount, List<T>>): List<T> =
    groups.filter { (account, _) -> runCatching { account.hasCredentials() }.getOrDefault(false) }.flatMap { (_, channels) -> channels }

/** Whether the Chaînes of this id are away from [listed] for want of their account ([withAccount]). */
internal fun accountMissing(id: String, listed: Collection<String>): Boolean = when (groupOfId(id)) {
    ProviderGroups.M6 -> M6Channels.GROUP.none { it.id in listed }
    ProviderGroups.RMC -> RmcProvider.CHANNEL_ID !in listed
    else -> false
}

/** The account behind a namespaced id, as the player names it. */
internal fun accountNameOf(id: String): String = when (groupOfId(id)) {
    ProviderGroups.M6 -> "M6+"
    ProviderGroups.RMC -> "RMC+"
    else -> "TF1+"
}

/** The ProviderGroups id behind a namespaced Programme, Saison or Épisode id ([Providers.resolveShow]). */
internal fun groupOfId(id: String): String = when {
    id.startsWith(FtvParsers.ID_PREFIX) -> ProviderGroups.FRANCETV
    id.startsWith(M6Parsers.ID_PREFIX) -> ProviderGroups.M6
    id.startsWith(RmcParsers.ID_PREFIX) -> ProviderGroups.RMC
    id.startsWith(ArteParsers.ID_PREFIX) -> ProviderGroups.ARTE
    id.startsWith(Tv5Parsers.ID_PREFIX) -> ProviderGroups.TV5MONDE
    else -> ProviderGroups.TF1
}
