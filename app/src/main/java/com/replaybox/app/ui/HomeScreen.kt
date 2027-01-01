package com.replaybox.app.ui

import com.replaybox.core.handoff.HandoffNotice
import androidx.compose.material.icons.filled.Refresh
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.foundation.PivotOffsets
import androidx.tv.foundation.lazy.list.TvLazyColumn
import androidx.tv.foundation.lazy.list.TvLazyListState
import androidx.tv.foundation.lazy.list.TvLazyRow
import androidx.tv.foundation.lazy.list.items
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.replaybox.R
import com.replaybox.core.profile.Profile
import com.replaybox.provider.api.Provider
import com.replaybox.app.ReplayboxApplication
import com.replaybox.core.handoff.HandoffRerun
import com.replaybox.app.update.UpdateInstaller
import com.replaybox.app.update.UpdateState
import com.replaybox.core.data.CatalogStore
import com.replaybox.core.data.GenreRail
import com.replaybox.core.data.LiveCatalog
import com.replaybox.core.model.ChannelShow
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.ProgressContext
import com.replaybox.core.data.FreshnessPolicy
import com.replaybox.core.model.ResumeItem
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.UpNextItem
import com.replaybox.core.sync.SyncProblem
import com.replaybox.provider.arte.ArteProvider
import com.replaybox.provider.m6.M6Channels
import com.replaybox.provider.rmc.RmcProvider
import com.replaybox.provider.tf1.Tf1Channels
import com.replaybox.provider.tv5monde.Tv5Provider
import com.replaybox.provider.francetv.FtvRegions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Home state hoisted above the navigation so that coming back from a
 * Programme restores the scroll positions and the focused card (brief:
 * "focus restored on return").
 */
class HomeUiState {
    val rails = TvLazyListState()
    private val rows = HashMap<String, TvLazyListState>()
    private val requesters = HashMap<String, FocusRequester>()
    /** Observable: « En direct » waits for the focus to be where it can enter ([liveRailMayEnter]). */
    var focusedKey: String? by mutableStateOf<String?>(null)
    var data: HomeData? = null

    /** The Direct, once built off the main thread; null keeps its row away. */
    var live: LiveCatalog? by mutableStateOf<LiveCatalog?>(null)
    val liveFocus = LiveFocus()
    var refreshed = false

    /** Chaînes whose listing this process refreshed: an M6+ sign-in adds new ones to refresh. */
    var refreshedChannels: Set<String> = emptySet()

    /** Every Chaîne failed the last refresh (Round 8 Q4). */
    var unavailable = false

    /** The previous Profil's Genre rails (the catalogue is shared), shown until this Home reads its own. */
    var carriedGenres: List<GenreRail>? = null

    /** `elapsedRealtime` of the last finished foreground check of stale listings (issue #79). */
    var recheckedAt: Long? = null

    fun row(key: String): TvLazyListState = rows.getOrPut(key) { TvLazyListState() }
    fun requester(key: String): FocusRequester = requesters.getOrPut(key) { FocusRequester() }
    fun resetRows() = rows.clear()

    /**
     * Home for another Profil: no data, scroll or focus carried over (the usual initial focus on
     * its own « À suivre »), but the once-per-process listing refresh stays done.
     */
    fun forNewProfile(): HomeUiState = HomeUiState().also {
        it.carriedGenres = data?.genres?.takeIf { rails -> rails.isNotEmpty() } ?: carriedGenres
        it.refreshed = refreshed
        it.refreshedChannels = refreshedChannels
        it.unavailable = unavailable
        it.recheckedAt = recheckedAt
        it.live = live
    }
}

data class HomeData(
    /** The « À suivre » rail: Épisodes in progress and new Épisodes of pinned Programmes. */
    val upNext: List<UpNextItem>,
    val favorites: List<ChannelShow>,
    val genres: List<GenreRail>,
    val stale: StaleNotice?,
)

/** No replay rail to show, « À suivre » and Favoris included; « En direct » does not count. */
internal val HomeData.isBlank: Boolean get() = genres.isEmpty() && upNext.isEmpty() && favorites.isEmpty()

/**
 * The refresh of the [pending] Chaînes in the order Home wants, [refresh] answering how many
 * failed. The ones refreshed rarely (Arte) come last: with every other one down, an [empty] Home
 * says so at once ([onUnavailable]) instead of waiting for a slow page. [state] takes note of each
 * part as it ends: leaving Home meanwhile does not have the others refreshed again.
 */
internal suspend fun refreshHome(
    state: HomeUiState,
    pending: List<Provider>,
    full: Boolean,
    empty: Boolean,
    onUnavailable: () -> Unit,
    refresh: suspend (List<Provider>) -> Int,
): Int {
    val (prompt, rare) = pending.partition { it.listingMaxAgeMs == 0L }
    var failed = refresh(prompt)
    state.refreshedChannels = state.refreshedChannels + prompt.map { it.channel.id }
    state.refreshed = true
    if (full && empty && rare.isNotEmpty() && failed == prompt.size) {
        state.unavailable = true
        onUnavailable()
    }
    failed += refresh(rare)
    state.refreshedChannels = state.refreshedChannels + rare.map { it.channel.id }
    return failed
}

data class StaleNotice(val asOf: Long, val sources: String, val sourceCount: Int)

/** What the top detail panel shows: the billboard item, or the focused card. */
internal data class Featured(
    val title: String,
    /** One metadata line under the title: "France 2 · Émission du 25 octobre". */
    val meta: String?,
    val detail: String?,
    val backdropUrl: String?,
    /** Set for Épisodes in progress: remaining time and progress in the panel. */
    val resume: ResumeItem? = null,
)

/**
 * The top panel's item: on the box the focused card, else the billboard. On mobile a tap opens
 * the card at once, so only the billboard (« À suivre », else an épingle) shows, or nothing.
 */
internal fun panelFeatured(mobile: Boolean, focused: Featured?, billboard: Featured?): Featured? =
    if (mobile) billboard else focused ?: billboard

/** Portrait: the billboard, or the title without one, then the notices. First item of the list, it scrolls with it. */
private const val KEY_HEADER = "header"

/** Items of Home's list above its first rail: the portrait header, the line that says why there is no catalogue. */
internal fun itemsAboveRails(portrait: Boolean, noCatalogue: Boolean): Int = (if (portrait) 1 else 0) + if (noCatalogue) 1 else 0

/** What the top of Home draws. */
internal enum class HomePanel { FULL, NOTICES, NONE }

/**
 * The box always draws the full panel. Mobile draws it for a billboard only; without one, the
 * stale-data notice and the update chip (PRD story 6) still show, in a slim row; else nothing.
 */
/**
 * The box keeps its 252 dp panel. On a phone the text is bigger in canvas dp than on the TV, so
 * the panel grows with it instead of squashing the Reprendre / Épisodes buttons.
 */
internal fun panelHeightIsFixed(mobile: Boolean): Boolean = !mobile

internal fun homePanel(mobile: Boolean, hasBillboard: Boolean, hasNotice: Boolean): HomePanel = when {
    !mobile || hasBillboard -> HomePanel.FULL
    hasNotice -> HomePanel.NOTICES
    else -> HomePanel.NONE
}

private sealed interface Billboard {
    /** The first « À suivre » item: « Reprendre » in progress, « Lecture » for a new Épisode. */
    data class UpNext(val item: UpNextItem) : Billboard
    data class Favorite(val entry: ChannelShow) : Billboard
}

private const val KEY_PRIMARY = "cta:primary"
private const val KEY_SECONDARY = "cta:secondary"

/** The item above « En direct » when there is no replay catalogue: why, and « Réessayer ». */
private const val KEY_NOTICE = "notice"

private fun logStartup(event: String) {
    val sinceStart = android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()
    android.util.Log.i("ReplayboxStartup", "$event $sinceStart ms after process start")
}

@Composable
fun HomeScreen(
    state: HomeUiState,
    onOpenShow: (ShowId, String) -> Unit,
    onPlay: (EpisodeId, String, ProgressContext) -> Unit,
    onNavigate: (RailDestination) -> Unit,
    onOpenGenre: (Genre) -> Unit,
    onOpenLive: (LiveChannelId) -> Unit,
    onOpenDownloads: () -> Unit,
    /** Back from the top of Home: MainActivity asks « Quitter Replaybox ? ». */
    onExitRequest: () -> Unit,
    /** The current Profil for the rail avatar (2 Profils or more), else null. */
    railProfile: Profile? = null,
    onOpenPicker: () -> Unit = {},
    /** True while the picker covers Home (or is about to): Home takes no focus until it closes. */
    focusLocked: Boolean = false,
) {
    val catalog = Providers.catalog
    val updates by catalog.updates.collectAsState()
    val updateState by ReplayboxApplication.updater.state.collectAsState()
    val oldUpdateState by ReplayboxApplication.oldAppUpdate.collectAsState()
    val syncReconnect by ReplayboxApplication.syncReconnect.collectAsState()
    // The import running again in this process (com.replaybox just gained its export).
    val transfer by ReplayboxApplication.handoffTransfer.collectAsState()
    var data by remember { mutableStateOf(state.data) }
    var refreshing by remember { mutableStateOf(!state.refreshed) }
    var unavailable by remember { mutableStateOf(state.unavailable) }
    var refreshRun by remember { mutableStateOf(0) }
    var refocus by remember { mutableStateOf(0) }
    val retryFocus = remember { FocusRequester() }
    var focused by remember { mutableStateOf<Featured?>(null) }
    var removing by remember { mutableStateOf<UpNextItem?>(null) }
    val scope = rememberCoroutineScope()
    // Read once per visit, and again when a Sync brings another region: Providers.all follows the M6+
    // account (Paramètres) too, and Home leaves composition while Paramètres is open. Read off the main thread: the first read
    // builds every Provider and opens the encrypted M6+ store (~350 ms on the Bbox).
    var providers by remember { mutableStateOf<List<Provider>?>(null) }
    // After the local handoff: the M6+ account remembers whether it has credentials at its first read.
    val regions by ReplayboxApplication.profileRegions.choice.collectAsState()
    LaunchedEffect(regions) {
        providers = withContext(Dispatchers.IO) { Providers.afterHandoff() }
        // After the Providers: its Chaînes come from the device, then from the network, and no rail
        // of Home ever waits for them.
        if (state.live == null) state.live = readyLiveCatalog()
    }
    val channelNames = remember(providers) { providers?.let(Providers::channelNames).orEmpty() }
    // Network work waits for the cached Home to be on screen (ADR 0002, Home first): on the
    // Bbox its writes used to hold up the first Home read by seconds.
    val homeShown = providers != null && data != null

    // ADR 0002: background refresh once per process, Home listings first.
    // The rails compose instantly from the cache; catalog.updates re-ticks them.
    LaunchedEffect(refreshRun, homeShown) {
        val providers = providers ?: return@LaunchedEffect
        if (!homeShown) return@LaunchedEffect
        // Once per process, unless the viewer asks again (« Réessayer »); after an
        // M6+ sign-in, only the Chaînes not refreshed yet.
        val pending = if (state.refreshed && refreshRun == 0) {
            providers.filter { it.channel.id !in state.refreshedChannels }
        } else {
            providers
        }
        if (pending.isEmpty()) return@LaunchedEffect
        val full = pending.size == providers.size
        if (full) refreshing = true
        val empty = data?.isBlank == true
        val failed = refreshHome(
            state, pending, full, empty,
            onUnavailable = {
                unavailable = true
                refreshing = false
            },
        ) { part -> withContext(Dispatchers.IO) { catalog.refreshListings(part) } }
        if (full) unavailable = providers.isNotEmpty() && failed == providers.size else if (failed < pending.size) unavailable = false
        state.unavailable = unavailable
        refreshing = false
    }
    // Issue #79: the startup refresh runs once per process, and the box keeps the process for
    // days. Each time Home starts again (back from the background or from a Programme), the
    // Chaînes past the TTL refresh in the background: no skeleton, catalog.updates re-ticks the
    // rails and focus stays put. At most every RECHECK_INTERVAL_MS, so a down API is not hit
    // on every return to Home.
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    var starts by remember { mutableStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_START) starts++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Local handoff (SPEC « Transfert local »): read again each time Home starts, so the notice
    // goes once the old app is uninstalled (or changes once it is updated) without a new process.
    var handoffNotice by remember { mutableStateOf<HandoffNotice?>(null) }
    // A Synchro problem the user must fix (DESIGN.md « Sync notice »); goes with the next success.
    val syncState by ReplayboxApplication.syncOrchestrator.state.collectAsState()
    val syncAlert = SyncUi.homeAlert(syncState)
    LaunchedEffect(starts) {
        val notice = withContext(Dispatchers.IO) {
            ReplayboxApplication.awaitHandoff()
            ReplayboxApplication.handoffNotice()
        }
        handoffNotice = notice
        // com.replaybox older than 1.1.1: fetch its v1.1.1 APK for the chip; drop it once not needed.
        ReplayboxApplication.followOldAppUpdate(notice)
        ReplayboxApplication.refreshSyncReconnect()
    }
    LaunchedEffect(starts, homeShown) {
        val providers = providers ?: return@LaunchedEffect
        if (!homeShown) return@LaunchedEffect
        if (!shouldRecheck(state.refreshed, state.recheckedAt, android.os.SystemClock.elapsedRealtime())) {
            return@LaunchedEffect
        }
        val recovered = withContext(Dispatchers.IO) {
            val listingAts = providers.associate { it.channel.id to catalog.listingAt(it.channel.id) }
            val stale = staleChannels(listingAts, System.currentTimeMillis()).toSet()
            stale.isNotEmpty() && catalog.refreshListings(providers.filter { it.channel.id in stale }) < stale.size
        }
        // Set once done: a check cancelled by leaving Home runs again on the next start.
        state.recheckedAt = android.os.SystemClock.elapsedRealtime()
        if (unavailable && recovered) {
            unavailable = false
            state.unavailable = false
        }
    }
    LaunchedEffect(updates) {
        // Two steps: « À suivre » and Favoris read a few rows by id and show first; the
        // Genre rails read every listing (over a second on the Bbox) and follow.
        val top = withContext(Dispatchers.IO) { loadHomeTop(catalog) }
        data = homeMeanwhile(top.home, shown = data, carried = state.carriedGenres)
        val loaded = withContext(Dispatchers.IO) { top.copy(genres = catalog.genreRails(FtvRegions.withoutLocal(top.channelIds))) }
        state.data = loaded.home
        data = loaded.home
    }
    // Cold-start metric, once Home shows data: `adb logcat -s ReplayboxStartup` (the Bbox
    // ROM does not log reportFullyDrawn, which is still called for other tools).
    val activity = LocalContext.current as? android.app.Activity
    LaunchedEffect(data != null) {
        if (data == null) return@LaunchedEffect
        activity?.reportFullyDrawn()
        logStartup("Home shown")
    }
    // The rails really laid out, « En direct » included or not: the data above comes a little earlier.
    LaunchedEffect(Unit) {
        val rails = snapshotFlow { state.rails.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String } }
            .first { keys -> keys.any { it != KEY_NOTICE } }
        logStartup("Home rails laid out ($rails)")
    }
    // « À suivre »: pinned Programmes whose Épisodes are older than 12 h refresh in the
    // background on each visit; catalog.updates re-ticks the rail, focus stays put, and a
    // failure keeps the cache without a banner.
    LaunchedEffect(homeShown) {
        val providers = providers ?: return@LaunchedEffect
        if (!homeShown) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            runCatching {
                catalog.refreshPinned(providers.map { it.channel.id }, { Providers.resolveShow(it.value) }, unlisted = Providers.unlistedPages())
            }
        }
    }
    // « Vu » set in Direct, waiting for the replay: also when the app comes back to a Home left open.
    LaunchedEffect(starts, homeShown) {
        if (homeShown) ReplayboxApplication.liveMarks.applyArrived()
    }

    // « En direct »: a visible Home keeps it fresh, once its own rails are on screen.
    val live = state.live
    if (live != null && homeShown) KeepLiveFresh(live)
    val liveListed = live != null && live.lists { it.isNotEmpty() }
    // Its last known Chaînes come from the device: usually there before the first frame of the rails.
    var liveIn by remember { mutableStateOf(liveListed) }

    var homeHasFocus by remember { mutableStateOf(false) }
    /** The navigation rail has the focus. */
    var railOpen by remember { mutableStateOf(false) }

    val current = data
    val billboard: Billboard? = current?.let {
        it.upNext.firstOrNull()?.let(Billboard::UpNext)
            ?: it.favorites.firstOrNull()?.let(Billboard::Favorite)
    }
    val billboardFeatured = billboard?.let { featuredOf(it, channelNames) }
    val mobile = LocalMobile.current
    val portrait = isPortraitLayout
    // The panel follows a focused Chaîne: its next programme shows without moving the focus.
    val focusedLive = liveChannelOf(state.focusedKey).takeIf { focused != null }
    val onAir = stringResource(R.string.live_on_air)
    val liveNow = if (live != null && focusedLive != null) live.featured(focusedLive, onAir) else null
    val shown = panelFeatured(mobile, liveNow ?: focused, billboardFeatured)

    // Initial / restored focus once data is on screen: the remembered card,
    // else the billboard's primary action, else the first card. A key whose
    // card is gone (removed, delisted) falls through to the next candidate.
    val catalogRails = current?.let(::railKeys).orEmpty()
    val railKeys = if (liveIn && current != null) withLiveRail(catalogRails) else catalogRails
    val latestRails by rememberUpdatedState(catalogRails)
    val latestRailKeys by rememberUpdatedState(railKeys)
    // No replay catalogue at all, not even a cached one: « Réessayer » above « En direct ».
    val loading = current == null || (current.genres.isEmpty() && refreshing)
    val noCatalogue = !loading && current?.isBlank == true
    val showsRetry = noCatalogue && unavailable

    /** The live card the focus goes to (LiveFocus), or would without the card [browsed] last; null without the row. */
    fun liveTargetKey(browsed: Boolean = true): String? {
        if (live == null || !liveIn) return null
        val listed = live.channels.value.map { it.id }
        val lasts = ReplayboxApplication.lastLiveChannels
        val last = lasts.byProfile.value[ReplayboxApplication.profiles.currentProfile.value.id]
        val target = if (browsed) state.liveFocus.target(listed, last, lasts.plays) else state.liveFocus.resting(listed, last)
        return target?.let(::liveKey)
    }

    // « En direct » takes its place as soon as that moves nothing the viewer is on.
    LaunchedEffect(liveListed) {
        if (liveListed && !liveIn) {
            snapshotFlow {
                val list = state.rails
                liveRailMayEnter(
                    rails = latestRails,
                    // The portrait header above the rails is no rail: the first of them is what counts.
                    firstVisibleKey = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key != KEY_HEADER }?.key,
                    atRest = list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0,
                    focusKey = state.focusedKey,
                )
            }.first { it }
        }
        liveIn = liveListed
    }
    OnFocusedLiveGone(live, focusedLive, hasFocus = { homeHasFocus }) {
        focused = null
        refocus++
    }
    OnFocusedCardGone(state.focusedKey, current, hasFocus = { homeHasFocus }) { next ->
        // The panel keeps what it shows until the next card says otherwise; the billboard needs it free.
        if (next == null) focused = null
        state.focusedKey = next
        refocus++
    }
    // The one effect that places the focus: after « Réessayer » ([homeFocusRun]), and when
    // « Catalogue indisponible » comes or goes.
    val focusRun = homeFocusRun(current, billboard != null, refocus, retries = refreshRun, focusLocked)
    val focusRunSeen = remember { arrayOfNulls<List<Any>>(1) }
    LaunchedEffect(focusRun, noCatalogue, showsRetry) {
        if (current == null || focusLocked) return@LaunchedEffect
        withFrameNanos { }
        val before = focusRunSeen[0]
        focusRunSeen[0] = focusRun
        if (!mayTakeFocus(before, focusRun, onNavRail = railOpen)) return@LaunchedEffect
        // Back from the live player: on the Chaîne it played last, not the card that opened it.
        val remembered = state.focusedKey.let { key -> if (liveChannelOf(key) != null) liveTargetKey() else key }
        if (showsRetry && (remembered == null || runCatching { state.requester(remembered).requestFocus() }.isFailure)) {
            // Never « En direct » by itself: the way out of the failure has the focus.
            runCatching { retryFocus.requestFocus() }
            return@LaunchedEffect
        }
        val candidates = homeFocusKeys(remembered, billboard != null, firstCardKey(current, liveTargetKey()))
        // One more frame for its row to bring that Chaîne into view (LiveRail).
        if (liveChannelOf(candidates.firstOrNull()) != null) withFrameNanos { }
        val restored = candidates.firstOrNull { key -> runCatching { state.requester(key).requestFocus() }.isSuccess }
        // A card restored half under the bottom edge (back from Paramètres) shows no ring: bring
        // its whole rail into view, title at the top.
        val rail = railOf(restored) ?: return@LaunchedEffect
        withFrameNanos { }
        // Let a bring-into-view the focus started end first: never cut it short.
        snapshotFlow { state.rails.isScrollInProgress }.first { !it }
        // The viewer moved on meanwhile (DOWN at once): never pull the list back.
        if (!stillRestored(restored, state.focusedKey)) return@LaunchedEffect
        val info = state.rails.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.key == rail }
        if (railClipped(item?.offset, item?.size, info.viewportStartOffset, info.viewportEndOffset)) {
            val index = latestRailKeys.indexOf(rail).takeIf { it >= 0 } ?: return@LaunchedEffect
            state.rails.scrollToItem(index + itemsAboveRails(portrait, noCatalogue))
            // Down to the list's pivot (16 %), as far as keeps the whole rail in view.
            val laid = state.rails.layoutInfo
            val size = laid.visibleItemsInfo.firstOrNull { it.key == rail }?.size ?: return@LaunchedEffect
            val viewport = laid.viewportEndOffset - laid.viewportStartOffset
            val top = restoredRailTop((viewport * RAILS_PIVOT).toInt(), viewport, size)
            if (top > 0) state.rails.scrollBy(-top.toFloat())
        }
    }

    // A rail inserted above the first one while the viewer is still at the top (first launch after
    // the handoff: « À suivre » arrives with the Épisode lists, above Favoris) would land above the
    // viewport, the list keeping its anchor on the old first rail: back to the top, so it shows and
    // the billboard follows it. Never when the viewer scrolled down or went deeper.
    val firstRail = railKeys.firstOrNull()
    val firstRailSeen = remember { arrayOfNulls<String>(1) }
    LaunchedEffect(firstRail) {
        val before = firstRailSeen[0]
        firstRailSeen[0] = firstRail
        withFrameNanos { }
        val firstVisible = state.rails.layoutInfo.visibleItemsInfo.firstOrNull()?.key
        val atRest = state.rails.firstVisibleItemScrollOffset == 0
        if (returnToTopOnInsert(before, latestRailKeys, firstVisible, state.focusedKey, atRest)) state.rails.scrollToItem(0)
    }

    // Back: from anywhere but the top of Home, return to the top; from the top, ask
    // « Quitter Replaybox ? ». Home is composed only when the stack is [Home], so the root
    // BackHandler (stack size > 1) is off here and this one, always on, owns Back.
    fun atTop() = homeAtTop(
        focusKey = state.focusedKey,
        hasBillboard = billboard != null,
        topCard = current?.takeIf { !showsRetry }?.let { firstCardKey(it, liveTargetKey(browsed = false)) },
        listAtTop = state.rails.firstVisibleItemIndex == 0,
    )
    BackHandler {
        when (ExitConfirm.onHomeBack(atTop())) {
            HomeBack.SCROLL_TO_TOP -> scope.launch {
                state.rails.scrollToItem(0)
                state.resetRows()
                state.liveFocus.reset()
                focused = null
                state.focusedKey = null
                refocus++
            }
            HomeBack.ASK -> onExitRequest()
        }
    }

    fun track(key: String, featured: Featured?) {
        state.focusedKey = key
        focused = featured
    }

    // A chip that goes while it has focus takes the focus with it: back from the installer,
    // com.replaybox's update makes its chip go. Home then focuses again what it remembers.
    val notices = homeNotices(
        stale = current?.stale,
        handoff = handoffNotice,
        transferring = transfer != HandoffRerun.State.IDLE,
        syncReconnect = syncReconnect,
        sync = syncAlert,
        oldUpdate = oldUpdateState,
        update = updateState,
        offline = rememberOffline(),
    )
    val chipCount = notices.chips
    val chipsSeen = remember { intArrayOf(chipCount) }
    LaunchedEffect(chipCount) {
        val fewer = chipCount < chipsSeen[0]
        chipsSeen[0] = chipCount
        if (!fewer || focusLocked) return@LaunchedEffect
        withFrameNanos { }
        if (!homeHasFocus) refocus++
    }

    Box(Modifier.fillMaxSize().background(Rb.ground).onFocusChanged { homeHasFocus = it.hasFocus }) {
        val portraitHeader: @Composable () -> Unit = {
            PortraitHomeHeader(
                loading = current == null,
                featured = shown,
                billboard = billboard,
                state = state,
                notices = notices,
                onOpenDownloads = onOpenDownloads,
                onFocusButton = { key -> track(key, null) },
                onPlay = { item -> onPlay(item.episodeId, item.episodeTitle, item.toContext()) },
                onOpenShow = onOpenShow,
            )
        }
        if (!portrait) Backdrop(url = shown?.backdropUrl)
        Column(
            Modifier
                .fillMaxSize()
                .padding(start = Rb.contentStart - GUTTER),
        ) {
            // Mobile without a billboard: the rails start at the top, under the notices if any.
            if (!portrait) when (homePanel(mobile, billboard != null, notices.any)) {
                HomePanel.NONE -> Unit
                HomePanel.NOTICES -> Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = GUTTER, top = Rb.safeTop, end = Rb.safeHorizontal),
                ) { PanelNotices(notices, onOpenDownloads, Modifier.align(Alignment.TopEnd)) }
                HomePanel.FULL -> DetailPanel(
                    featured = shown,
                    billboard = billboard.takeIf { mobile || focused == null },
                    state = state,
                    notices = notices,
                    onOpenDownloads = onOpenDownloads,
                    onFocusButton = { key -> track(key, null) },
                    onPlay = { item -> onPlay(item.episodeId, item.episodeTitle, item.toContext()) },
                    onOpenShow = onOpenShow,
                )
            }
            when {
                current == null || loading -> {
                    if (portrait) portraitHeader()
                    SkeletonRails()
                }
                else -> TvLazyColumn(
                    state = state.rails,
                    modifier = Modifier.fillMaxWidth().weight(1f).touchScroll(state.rails, Orientation.Vertical),
                    // Focused card sits ~45 dp below the top so its rail title stays visible.
                    // Portrait: far enough down for a focused billboard button to keep its key art in view.
                    pivotOffsets = PivotOffsets(parentFraction = if (portrait) PORTRAIT_PIVOT else RAILS_PIVOT),
                    contentPadding = PaddingValues(bottom = Rb.safeBottom),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (portrait) item(key = KEY_HEADER) { portraitHeader() }
                    if (current.isBlank) {
                        item(key = KEY_NOTICE) {
                            Column(Modifier.padding(start = GUTTER, top = 16.dp, bottom = 16.dp)) {
                                // A failed refresh is never presented as an empty catalogue.
                                Text(
                                    text = stringResource(if (unavailable) R.string.catalog_unavailable else R.string.catalog_empty),
                                    style = RbType.body,
                                    color = Rb.textSecondary,
                                )
                                if (unavailable) {
                                    Box(Modifier.padding(top = 20.dp)) {
                                        PanelButton(
                                            label = stringResource(R.string.retry),
                                            icon = Icons.Filled.Refresh,
                                            requester = retryFocus,
                                            // Up from « En direct »: its programme leaves the panel.
                                            onFocused = {
                                                focused = null
                                                state.focusedKey = null
                                            },
                                            onClick = { refreshRun += 1 },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (current.upNext.isNotEmpty()) {
                        item(key = RAIL_UP_NEXT) {
                            Rail(title = stringResource(R.string.rail_up_next), rowState = state.row("upnext")) {
                                items(current.upNext, key = { it.showId.value }) { item ->
                                    val key = upNextKey(item)
                                    val featured = upNextFeatured(item, channelNames)
                                    UpNextCard(
                                        item = item,
                                        requester = state.requester(key),
                                        onFocused = { track(key, featured) },
                                        onClick = { onPlay(item.episodeId, item.episodeTitle, item.toContext()) },
                                        onOptions = { removing = item },
                                    )
                                }
                            }
                        }
                    }
                    if (liveIn && live != null) {
                        item(key = RAIL_LIVE) {
                            LiveRail(
                                live = live,
                                rowState = state.row("live"),
                                focus = state.liveFocus,
                                last = lastLiveChannel(),
                                plays = { ReplayboxApplication.lastLiveChannels.plays },
                                requester = { id -> state.requester(liveKey(id)) },
                                onFocused = { channel ->
                                    state.liveFocus.onFocused(channel.id, ReplayboxApplication.lastLiveChannels.plays)
                                    track(liveKey(channel.id), liveFeatured(channel, onAir))
                                },
                                onOpen = onOpenLive,
                            )
                        }
                    }
                    if (current.favorites.isNotEmpty()) {
                        item(key = RAIL_FAVORITES) {
                            Rail(title = stringResource(R.string.favorites_row), rowState = state.row("favorites")) {
                                items(current.favorites, key = { it.show.id.value }) { entry ->
                                    val key = favoriteKey(entry)
                                    PosterCard(
                                        entry = entry,
                                        requester = state.requester(key),
                                        onFocused = { track(key, showFeatured(entry, channelNames)) },
                                        onClick = { onOpenShow(entry.show.id, entry.show.title) },
                                    )
                                }
                            }
                        }
                    }
                    items(current.genres, key = { "rail:${it.genre.name}" }) { rail ->
                        val genre = rail.genre
                        Rail(title = genre.genreLabel(), rowState = state.row(genre.name)) {
                            items(rail.shows, key = { it.show.id.value }) { entry ->
                                val key = genreKey(genre, entry)
                                PosterCard(
                                    entry = entry,
                                    requester = state.requester(key),
                                    onFocused = { track(key, showFeatured(entry, channelNames)) },
                                    onClick = { onOpenShow(entry.show.id, entry.show.title) },
                                )
                            }
                            // Only a rail the cap cut gets the way to the full grid.
                            if (rail.hasMore) {
                                val key = seeAllKey(genre)
                                item(key = key) {
                                    SeeAllCard(
                                        requester = state.requester(key),
                                        onFocused = { track(key, Featured(genre.genreLabel(), null, null, null)) },
                                        onClick = { onOpenGenre(genre) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        val dim by animateFloatAsState(if (railOpen) 0.72f else 0f, tween(Rb.FOCUS_MS), label = "dim")
        if (dim > 0f) Box(Modifier.fillMaxSize().background(Rb.ground.copy(alpha = dim)))
        val header = LocalPortraitHeader.current
        if (header != null) {
            // Whatever scrolls under the status bar but the key art: the ground holds it.
            val textAt = with(LocalDensity.current) { (if (billboard != null) BILLBOARD_TEXT else 0.dp).roundToPx() }
            val scrolled by remember(textAt) {
                derivedStateOf { state.rails.firstVisibleItemIndex > 0 || state.rails.firstVisibleItemScrollOffset > textAt }
            }
            if (scrolled) Box(Modifier.fillMaxWidth().height(LocalInsets.current.statusBar).background(Rb.ground))
        } else NavRail(
            current = RailDestination.HOME,
            onNavigate = onNavigate,
            modifier = Modifier.align(Alignment.CenterStart),
            onExpandedChange = { railOpen = it },
            profile = railProfile,
            onProfile = onOpenPicker,
        )
    }

    removing?.let { item ->
        // Both actions take the card off the rail: focus falls back like after a removal.
        fun leaveRail(action: suspend () -> Unit) {
            removing = null
            scope.launch { action() }
            focused = null
            state.focusedKey = null
            refocus++
        }
        val duration = when (item) {
            is UpNextItem.InProgress -> item.resume.durationSeconds
            is UpNextItem.NewEpisode -> item.episode.durationSeconds
        }
        ActionDialog(
            title = item.showTitle,
            hint = item.episodeTitle.takeIf { it != item.showTitle },
            actions = listOf(
                DialogAction(stringResource(R.string.mark_watched)) {
                    leaveRail { catalog.markWatched(item.episodeId, duration, item.toContext()) }
                },
                DialogAction(stringResource(R.string.remove_up_next)) {
                    leaveRail { catalog.removeFromUpNext(item) }
                },
            ),
            onDismiss = { removing = null },
        )
    }
}

/** The panel of the focused Chaîne [id], followed live; null once it is no longer listed. */
@Composable
private fun LiveCatalog.featured(id: LiveChannelId, onAir: String): Featured? {
    val channels = channels.collectAsState()
    return remember(this, id) {
        derivedStateOf { channels.value.firstOrNull { it.id == id }?.let { liveFeatured(it, onAir) } }
    }.value
}

/** Home without its Genre rails, plus the Chaînes it was read for. */
internal data class HomeTop(
    val channelIds: List<String>,
    val upNext: List<UpNextItem>,
    val favorites: List<ChannelShow>,
    val stale: StaleNotice?,
    val genres: List<GenreRail> = emptyList(),
) {
    val home: HomeData get() = HomeData(upNext, favorites, genres, stale)
}

/** What Home shows while it reads its Genre rails again: [top] just read, over the rails of [shown] or [carried]. */
internal fun homeMeanwhile(top: HomeData, shown: HomeData?, carried: List<GenreRail>?): HomeData? = when {
    shown != null -> top.copy(genres = shown.genres)
    // After a Profil switch the Genre rails (shared catalogue) come along at once, so the
    // new Profil's Home never waits on them behind a skeleton.
    carried != null -> top.copy(genres = carried)
    top.upNext.isNotEmpty() || top.favorites.isNotEmpty() -> top
    else -> null
}

// Home composes under the startup lock, before the local handoff import is over.
private suspend fun loadHomeTop(catalog: CatalogStore): HomeTop = homeTop(catalog, Providers.afterHandoff().map { it.channel.id })

internal suspend fun homeTop(catalog: CatalogStore, channelIds: List<String>): HomeTop {
    return HomeTop(
        channelIds = channelIds,
        upNext = homeUpNext(catalog, channelIds, ReplayboxApplication.keptEpisodes(System.currentTimeMillis())),
        favorites = catalog.favoriteChannelShows(FtvRegions.withEveryPage(channelIds)),
        stale = staleNotice(
            listingAts = channelIds.associateWith { catalog.listingAt(it) },
            unreachable = catalog.unreachableChannels(),
            now = System.currentTimeMillis(),
        ),
    )
}

/**
 * « À suivre » on a device that lists [channelIds]. An Épisode started elsewhere comes with the Synchro
 * even where its account is missing: it waits for the account, unless it is among the [kept] ones.
 */
internal suspend fun homeUpNext(catalog: CatalogStore, channelIds: List<String>, kept: Set<String>): List<UpNextItem> =
    catalog.upNext(FtvRegions.withEveryPage(channelIds)) { it.value in kept || !accountMissing(it.value, channelIds) }

/** Issue #79: minimum time between two foreground checks of stale listings. */
internal const val RECHECK_INTERVAL_MS: Long = 10 * 60 * 1000

/**
 * Whether Home, starting again, checks its listings: never before the startup refresh is done
 * (it already covers every Chaîne), then at most every [RECHECK_INTERVAL_MS] of [elapsed]
 * (`elapsedRealtime`, which keeps counting while the box sleeps).
 */
internal fun shouldRecheck(startupDone: Boolean, lastCheck: Long?, elapsed: Long): Boolean =
    startupDone && (lastCheck == null || elapsed - lastCheck >= RECHECK_INTERVAL_MS)

/** The Chaînes whose listing is past the TTL at [now], or was never stored, in input order. */
internal fun staleChannels(listingAts: Map<String, Long?>, now: Long): List<String> =
    listingAts.filter { (_, at) -> at == null || now - at > CatalogStore.TTL_MS }.keys.toList()

/**
 * ADR 0002: « Catalogue du [date] · X injoignable » names the sources whose latest refresh
 * failed and whose cache is past the TTL. An old cache whose refresh has not finished yet is
 * not unreachable (issue #77): it shows nothing until the refresh fails.
 */
internal fun staleNotice(listingAts: Map<String, Long?>, unreachable: Set<String>, now: Long): StaleNotice? {
    val staleSources = LinkedHashMap<String, Long>()
    for ((id, at) in listingAts) {
        if (at == null || id !in unreachable || now - at <= CatalogStore.TTL_MS) continue
        val source = when {
            Tf1Channels.isGroup(id) -> "TF1"
            M6Channels.isGroup(id) -> "M6+"
            id == RmcProvider.CHANNEL_ID -> "RMC+"
            id == ArteProvider.CHANNEL_ID -> "Arte"
            id == Tv5Provider.CHANNEL_ID -> "TV5MONDE+"
            else -> "France TV"
        }
        staleSources[source] = minOf(at, staleSources[source] ?: at)
    }
    return staleSources.takeIf { it.isNotEmpty() }?.let {
        StaleNotice(it.values.min(), it.keys.joinToString(" et "), it.size)
    }
}

/**
 * What makes Home place the focus again. « Réessayer » ([retries]) left with the skeletons: it counts
 * once there is something to focus, so with the first Chaîne that loads, and not again with Arte.
 */
internal fun homeFocusRun(data: HomeData?, hasBillboard: Boolean, refocus: Int, retries: Int, focusLocked: Boolean): List<Any> =
    listOf(data != null, hasBillboard, refocus, if (data?.isBlank == false) retries else 0, focusLocked)

/**
 * Where Home places the focus, the first one on screen wins: the card the viewer was on ([remembered],
 * null on « Réessayer »; one of « En direct » reached meanwhile keeps the focus), the billboard, the first card.
 */
internal fun homeFocusKeys(remembered: String?, hasBillboard: Boolean, firstCard: String?): List<String> =
    listOfNotNull(remembered, KEY_PRIMARY.takeIf { hasBillboard }, firstCard)

/**
 * Whether Home's focus effect may move the focus. When the same [run] as [before] starts again, only
 * the replay catalogue came or went: a viewer on the navigation rail then stays there.
 */
internal fun mayTakeFocus(before: List<Any>?, run: List<Any>, onNavRail: Boolean): Boolean = !onNavRail || run != before

/**
 * Whether Back asks to quit: nothing below the billboard has the focus, or, without a billboard,
 * [topCard] does (where Back to the top puts it) and the list was not scrolled.
 */
internal fun homeAtTop(focusKey: String?, hasBillboard: Boolean, topCard: String?, listAtTop: Boolean): Boolean =
    focusKey == null || focusKey == KEY_PRIMARY || focusKey == KEY_SECONDARY ||
        (!hasBillboard && focusKey == topCard && listAtTop)

/** [live] is the live card the focus would go to, when Home shows « En direct ». */
private fun firstCardKey(data: HomeData, live: String?): String? =
    data.upNext.firstOrNull()?.let(::upNextKey)
        ?: live
        ?: data.favorites.firstOrNull()?.let(::favoriteKey)
        ?: data.genres.firstOrNull()?.let { rail -> genreKey(rail.genre, rail.shows.first()) }

/** The LazyColumn item keys of Home's catalogue rails, in order ([withLiveRail] adds « En direct »). */
private fun railKeys(data: HomeData): List<String> = listOfNotNull(
    RAIL_UP_NEXT.takeIf { data.upNext.isNotEmpty() },
    RAIL_FAVORITES.takeIf { data.favorites.isNotEmpty() },
) + data.genres.map { "rail:${it.genre.name}" }

internal const val RAIL_UP_NEXT = "rail:upnext"
private const val RAIL_FAVORITES = "rail:favorites"

/** The rail (its LazyColumn item key) a Home focus key belongs to; null for the billboard buttons. */
internal fun railOf(focusKey: String?): String? = when {
    focusKey == null -> null
    focusKey.startsWith("upnext:") -> RAIL_UP_NEXT
    liveChannelOf(focusKey) != null -> RAIL_LIVE
    focusKey.startsWith("fav:") -> RAIL_FAVORITES
    focusKey.startsWith("genre:") -> "rail:" + focusKey.removePrefix("genre:").substringBefore(':')
    focusKey.startsWith("more:") -> "rail:" + focusKey.removePrefix("more:")
    else -> null
}

/**
 * Whether Home scrolls back to the top after its first rail changed from [previousFirst]: a rail
 * was inserted above it ([rails] now holds it lower), the list still starts on it
 * ([firstVisibleKey], the anchor it kept: the viewer did not scroll down), and the focus is on the
 * billboard or in that rail ([focusKey]), not deeper.
 *
 * « En direct » inserted first is stricter, since the Direct can answer at any time: only with no
 * focus in the rails and the list [atRest] (not scrolled within its first rail). A focused card would
 * otherwise move down, half out of the screen; the new rail waits one UP above it instead. For the
 * same reason « À suivre » arriving above an « En direct » out of sight never returns to the top:
 * the focused card would be two rails down, off the list.
 */
internal fun returnToTopOnInsert(
    previousFirst: String?,
    rails: List<String>,
    firstVisibleKey: Any?,
    focusKey: String?,
    atRest: Boolean = true,
): Boolean {
    if (previousFirst == null || rails.indexOf(previousFirst) <= 0) return false
    if (firstVisibleKey != previousFirst) return false
    val focusRail = railOf(focusKey)
    if (rails.first() == RAIL_LIVE) return focusRail == null && atRest
    return focusRail == null || focusRail == previousFirst
}

/** Where the focus pivot places the focused card in Home's list: ~45 dp below the top. */
private const val RAILS_PIVOT = 0.16f
private const val PORTRAIT_PIVOT = 0.6f

/**
 * The top (px from the viewport's) of a rail scrolled into view after a focus restore: the list's
 * pivot ([pivot]), raised as needed to keep the whole rail ([rail] px) in the [viewport], never above 0.
 */
internal fun restoredRailTop(pivot: Int, viewport: Int, rail: Int): Int = minOf(pivot, viewport - rail).coerceAtLeast(0)

/**
 * Whether the focus restored on [restored] is still there ([focusKey], the last focused key): the
 * restored rail may then be scrolled into view; once the viewer moved, the list stays theirs.
 */
internal fun stillRestored(restored: String?, focusKey: String?): Boolean = restored != null && restored == focusKey

/** Whether a rail laid out at [offset] with [size] is cut by the viewport, or not laid out at all (null). */
internal fun railClipped(offset: Int?, size: Int?, viewportStart: Int, viewportEnd: Int): Boolean =
    offset == null || size == null || offset < viewportStart || offset + size > viewportEnd

/** Home focus key of the « Tout voir » card of a Genre rail: Back from the grid lands on it. */
private fun seeAllKey(genre: Genre): String = "more:${genre.name}"

/** Home focus key of an « À suivre » card: one card per Programme, whichever Épisode it offers. */
private fun upNextKey(item: UpNextItem): String = "upnext:${item.showId.value}"

private fun favoriteKey(entry: ChannelShow): String = "fav:${entry.show.id.value}"

private fun genreKey(genre: Genre, entry: ChannelShow): String = "genre:${genre.name}:${entry.show.id.value}"

/** The focus keys of each catalogue rail's cards, in order, by the rail's LazyColumn item key ([railOf]). */
internal fun railCards(data: HomeData): Map<String, List<String>> = buildMap {
    put(RAIL_UP_NEXT, data.upNext.map(::upNextKey))
    put(RAIL_FAVORITES, data.favorites.map(::favoriteKey))
    for (rail in data.genres) {
        put("rail:${rail.genre.name}", rail.shows.map { genreKey(rail.genre, it) } + listOfNotNull(seeAllKey(rail.genre).takeIf { rail.hasMore }))
    }
}

/**
 * The card that took the place of [gone] in its rail, or the last one; null for the billboard: an empty
 * rail, or « À suivre », which the billboard follows (DESIGN.md).
 */
internal fun cardInPlaceOf(gone: String, before: Map<String, List<String>>, after: Map<String, List<String>>): String? {
    val rail = railOf(gone)?.takeIf { it != RAIL_UP_NEXT } ?: return null
    val at = before[rail].orEmpty().indexOf(gone)
    val cards = after[rail].orEmpty()
    return if (at < 0) null else cards.getOrNull(at) ?: cards.lastOrNull()
}

/**
 * Calls [onGone] when the card of [focusKey] leaves its catalogue rail and takes the focus with it
 * ([hasFocus] is then false), with the card to focus instead ([cardInPlaceOf]). Home comes back with the
 * [data] it had: a Favori removed on its page has the focus again, then goes when the catalogue is read.
 * « En direct » has its own rule ([OnFocusedLiveGone]).
 */
@Composable
internal fun OnFocusedCardGone(focusKey: String?, data: HomeData?, hasFocus: () -> Boolean, onGone: (String?) -> Unit) {
    val cards = remember(data) { data?.let(::railCards) }
    val rail = railOf(focusKey)?.takeIf { it != RAIL_LIVE }
    val gone = cards != null && rail != null && focusKey !in cards[rail].orEmpty()
    val before = remember { arrayOf(emptyMap<String, List<String>>()) }
    val latest by rememberUpdatedState(onGone)
    LaunchedEffect(cards, gone) {
        if (cards == null) return@LaunchedEffect
        if (!gone || focusKey == null) {
            before[0] = cards
            return@LaunchedEffect
        }
        withFrameNanos { }
        if (!hasFocus()) latest(cardInPlaceOf(focusKey, before[0], cards))
    }
}

private fun UpNextItem.toContext() = ProgressContext(showId, showTitle, episodeTitle, thumbnailUrl)

@Composable
private fun featuredOf(billboard: Billboard, names: Map<String, String>): Featured = when (billboard) {
    is Billboard.UpNext -> upNextFeatured(billboard.item, names)
    is Billboard.Favorite -> showFeatured(billboard.entry, names)
}

/**
 * Detail panel of an « À suivre » item: in progress, the remaining time and progress; a new
 * Épisode, its « S2 E4 · Titre » label in the metadata line and its synopsis.
 */
@Composable
private fun upNextFeatured(item: UpNextItem, names: Map<String, String>): Featured = when (item) {
    is UpNextItem.InProgress -> Featured(
        title = item.showTitle,
        meta = listOfNotNull(
            item.channelId?.let { names[it] },
            item.episodeTitle.takeIf { it.isNotBlank() && it != item.showTitle },
        ).joinToString(" · ").ifBlank { null },
        detail = null,
        backdropUrl = item.backdropUrl,
        resume = item.resume,
    )
    is UpNextItem.NewEpisode -> Featured(
        title = item.showTitle,
        meta = listOfNotNull(
            item.channelId?.let { names[it] },
            shortEpisodeLabel(item.seasonNumber, item.episode.number, item.episodeTitle)
                .takeIf { it.isNotBlank() && it != item.showTitle },
        ).joinToString(" · ").ifBlank { null },
        detail = item.episode.synopsis?.takeIf { it.isNotBlank() },
        backdropUrl = item.backdropUrl,
    )
}

private fun showFeatured(entry: ChannelShow, names: Map<String, String>) = Featured(
    title = entry.show.title,
    meta = listOfNotNull(names[entry.channelId], entry.show.genres.firstOrNull()?.genreLabel())
        .joinToString(" · ").ifBlank { null },
    detail = entry.show.synopsis,
    backdropUrl = entry.show.backdropUrl ?: entry.show.posterUrl,
)

// ---- Backdrop ----

private val PANEL_HEIGHT = 252.dp

// ---- Detail panel ----

@Composable
private fun DetailPanel(
    featured: Featured?,
    billboard: Billboard?,
    state: HomeUiState,
    notices: HomeNotices,
    onOpenDownloads: () -> Unit,
    onFocusButton: (String) -> Unit,
    onPlay: (UpNextItem) -> Unit,
    onOpenShow: (ShowId, String) -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .then(if (panelHeightIsFixed(LocalMobile.current)) Modifier.height(PANEL_HEIGHT) else Modifier.heightIn(min = PANEL_HEIGHT))
            .padding(start = GUTTER, top = Rb.safeTop, end = Rb.safeHorizontal),
    ) {
        Column(Modifier.textWidth(540.dp).align(Alignment.TopStart).padding(top = 8.dp)) {
            if (featured != null) {
                var compact by remember(featured.title) { mutableStateOf(false) }
                Text(
                    text = featured.title,
                    style = if (compact) RbType.displayCompact else RbType.display,
                    color = Rb.text,
                    maxLines = if (compact) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { if (!compact && it.hasVisualOverflow) compact = true },
                )
                featured.meta?.let {
                    Text(
                        it,
                        style = RbType.bodyStrong,
                        color = Rb.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                featured.detail?.let {
                    Text(
                        it,
                        style = RbType.body,
                        color = Rb.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
            val focusedResume = featured?.resume
            if (billboard == null && focusedResume != null) {
                Box(Modifier.padding(top = 16.dp)) { ResumeProgress(focusedResume, inset = false) }
            }
            if (billboard != null) {
                Row(
                    modifier = Modifier.padding(top = 16.dp).mobileHorizontalScroll(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // One call site for the primary whatever the billboard shows: when « À suivre »
                    // arrives above a favourite (first launch after the handoff), the focused
                    // primary stays the same node and keeps the focus.
                    val upNext = (billboard as? Billboard.UpNext)?.item
                    PanelButton(
                        label = stringResource(
                            when (upNext) {
                                is UpNextItem.InProgress -> R.string.action_resume
                                is UpNextItem.NewEpisode -> R.string.action_play
                                null -> R.string.action_episodes
                            },
                        ),
                        icon = if (upNext != null) Icons.Filled.PlayArrow else null,
                        requester = state.requester(KEY_PRIMARY),
                        onFocused = { onFocusButton(KEY_PRIMARY) },
                        onClick = {
                            when (billboard) {
                                is Billboard.UpNext -> onPlay(billboard.item)
                                is Billboard.Favorite -> onOpenShow(billboard.entry.show.id, billboard.entry.show.title)
                            }
                        },
                    )
                    if (upNext != null) {
                        PanelButton(
                            label = stringResource(R.string.action_episodes),
                            icon = null,
                            requester = state.requester(KEY_SECONDARY),
                            onFocused = { onFocusButton(KEY_SECONDARY) },
                            onClick = { onOpenShow(upNext.showId, upNext.showTitle) },
                        )
                        if (upNext is UpNextItem.InProgress) ResumeProgress(upNext.resume)
                    }
                }
            }
        }
        PanelNotices(notices, onOpenDownloads, Modifier.align(Alignment.TopEnd))
    }
}

/**
 * The top of Home on a phone held upright (DESIGN.md « Portrait (mobile) »): the billboard's key art
 * with Paramètres and the Profil over it, its title, metadata, Progression and buttons; without a
 * billboard, the screen's title. The notices follow, before the first rail.
 */
@Composable
private fun PortraitHomeHeader(
    /** Nothing read yet: the billboard's place stays empty rather than flash another header. */
    loading: Boolean,
    featured: Featured?,
    billboard: Billboard?,
    state: HomeUiState,
    notices: HomeNotices,
    onOpenDownloads: () -> Unit,
    onFocusButton: (String) -> Unit,
    onPlay: (UpNextItem) -> Unit,
    onOpenShow: (ShowId, String) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        if (loading) {
            Spacer(Modifier.height(BILLBOARD_ART + 62.dp))
        } else if (billboard == null || featured == null) {
            Box(Modifier.padding(start = Rb.safeHorizontal, end = Rb.safeHorizontal, top = Rb.safeTop + 8.dp)) {
                ScreenTitle(stringResource(R.string.nav_home), root = true)
            }
        } else {
            val upNext = (billboard as? Billboard.UpNext)?.item
            Box {
                KeyArtHeader(featured.backdropUrl, BILLBOARD_ART) {
                    Text(featured.title, style = RbType.display, color = Rb.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    featured.meta?.let {
                        Text(
                            it,
                            style = RbType.bodyStrong,
                            color = Rb.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    (upNext as? UpNextItem.InProgress)?.resume?.let { resume ->
                        val ratio = resume.watchedRatio ?: return@let
                        Row(
                            Modifier.padding(top = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ProgressBar(ratio, width = 120.dp)
                            remainingText(resume.remainingSeconds)?.let { Text(it, style = RbType.meta, color = Rb.text) }
                        }
                    }
                }
                LocalPortraitHeader.current?.let {
                    ScreenActions(it, overArt = true, Modifier.align(Alignment.TopEnd).padding(top = Rb.safeTop, end = 12.dp))
                }
            }
            Row(
                Modifier.padding(start = Rb.safeHorizontal, end = Rb.safeHorizontal, top = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PanelButton(
                    label = stringResource(
                        when (upNext) {
                            is UpNextItem.InProgress -> R.string.action_resume
                            is UpNextItem.NewEpisode -> R.string.action_play
                            null -> R.string.action_episodes
                        },
                    ),
                    icon = if (upNext != null) Icons.Filled.PlayArrow else null,
                    requester = state.requester(KEY_PRIMARY),
                    onFocused = { onFocusButton(KEY_PRIMARY) },
                    modifier = Modifier.weight(1f),
                    // White is for playing: « Épisodes » alone rests in slate.
                    primary = upNext != null,
                    onClick = {
                        when (billboard) {
                            is Billboard.UpNext -> onPlay(billboard.item)
                            is Billboard.Favorite -> onOpenShow(billboard.entry.show.id, billboard.entry.show.title)
                        }
                    },
                )
                if (upNext != null) {
                    PanelButton(
                        label = stringResource(R.string.action_episodes),
                        icon = null,
                        requester = state.requester(KEY_SECONDARY),
                        onFocused = { onFocusButton(KEY_SECONDARY) },
                        modifier = Modifier.weight(1f),
                        onClick = { onOpenShow(upNext.showId, upNext.showTitle) },
                    )
                }
            }
        }
        if (notices.any) {
            PanelNotices(notices, onOpenDownloads, Modifier.padding(start = Rb.safeHorizontal, end = Rb.safeHorizontal, top = 14.dp), Alignment.Start)
        }
        // With the list's own spacing, 24 dp to the first rail.
        Spacer(Modifier.height(12.dp))
    }
}

/** Height of the billboard's key art, status bar included. */
private val BILLBOARD_ART = 300.dp

/** Scrolled by this much, the billboard's title (two lines) comes to the status bar. */
private val BILLBOARD_TEXT = 130.dp

/**
 * Top right of Home, [HomeNotices] in order (DESIGN.md « Status line and chips »): the pills that
 * only inform, then the chips nearest the content. Each element sits 8 dp under the one above it.
 * Under the stale line, pills hold two lines at most, end-aligned within 340 dp: the detail
 * panel's title keeps its 540 dp.
 */
@Composable
private fun PanelNotices(notices: HomeNotices, onOpenDownloads: () -> Unit, modifier: Modifier, align: Alignment.Horizontal = Alignment.End) {
    val context = LocalContext.current
    val textAlign = if (align == Alignment.End) TextAlign.End else TextAlign.Start
    Column(modifier, horizontalAlignment = align) {
        notices.lines.forEachIndexed { index, line ->
            val gap = Modifier.padding(top = if (index > 0) 8.dp else 0.dp)
            // Grown by the compact canvas's text ratio like every text width sized for TV: on a phone
            // each copy line still fits on its own line (two lines, never an ellipsis).
            val twoLines = gap.widthIn(max = 340.dp * LocalTextRatio.current)
            when (line) {
                is HomeLine.Stale -> StatusNotice(
                    stringResource(
                        if (line.notice.sourceCount > 1) R.string.catalog_stale_many else R.string.catalog_stale_one,
                        shortDate(line.notice.asOf),
                        line.notice.sources,
                    ),
                    gap,
                    textAlign,
                )
                is HomeLine.Handoff -> StatusNotice(
                    stringResource(
                        when (line.line) {
                            HandoffLine.DONE -> R.string.handoff_done
                            HandoffLine.UPDATE_OLD -> R.string.handoff_update_old
                            // The chip right under it names the action: this line keeps the « why ».
                            HandoffLine.UPDATE_OLD_LEAD -> R.string.handoff_update_old_lead
                            HandoffLine.TRANSFERRING -> R.string.handoff_transferring
                        },
                    ),
                    twoLines,
                    textAlign,
                )
                // Mist like the handoff notice: an invitation, not a problem (Soft Coral stays for those).
                HomeLine.SyncReconnect -> StatusNotice(stringResource(R.string.sync_home_reconnect), twoLines, textAlign)
                // Soft Coral like the Paramètres row: the user must act.
                is HomeLine.Sync -> SyncUi.homeText(line.problem)?.let { StatusNotice(stringResource(it), twoLines, textAlign, color = Rb.error) }
                // The system installer updates com.replaybox in place (same signers) and comes back
                // here with a result, never to com.replaybox; the import then runs again.
                is HomeLine.OldAppChip -> ActionChip(
                    stringResource(R.string.handoff_old_update_ready),
                    stringResource(R.string.update_install),
                    gap,
                    onClick = {
                        (context as? MainActivity)?.installOldApp(line.ready.apk)
                            ?: UpdateInstaller.install(context, line.ready.apk)
                    },
                )
                is HomeLine.AppUpdateChip -> ActionChip(
                    stringResource(R.string.update_ready, line.ready.version.toString()),
                    stringResource(R.string.update_install),
                    gap,
                    onClick = { UpdateInstaller.install(context, line.ready.apk) },
                )
                HomeLine.OfflineChip -> ActionChip(
                    stringResource(R.string.offline_title),
                    stringResource(R.string.downloads_see),
                    gap,
                    onClick = onOpenDownloads,
                )
            }
        }
    }
}

/** A status line pill: Meta in Mist on the 85 % ground, never focusable (DESIGN.md « Status line and chips »). */
@Composable
private fun StatusNotice(text: String, modifier: Modifier = Modifier, textAlign: TextAlign, color: Color = Rb.textSecondary) {
    Text(
        text = text,
        style = RbType.meta,
        color = color,
        textAlign = textAlign,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .background(Rb.ground.copy(alpha = 0.85f), Rb.pillShape)
            .padding(horizontal = 12.dp, vertical = 4.dp),
    )
}

@Composable
private fun ResumeProgress(item: ResumeItem, inset: Boolean = true) {
    val ratio = item.watchedRatio ?: return
    Column(Modifier.padding(start = if (inset) 8.dp else 0.dp)) {
        remainingText(item.remainingSeconds)?.let { Text(it, style = RbType.meta, color = Rb.text) }
        ProgressBar(ratio, width = 120.dp, modifier = Modifier.padding(top = 6.dp))
    }
}

/**
 * A chip of the status line: [label], then [action] in Medium, 12 dp apart. Focusable, never
 * the initial focus; OK or a tap runs [onClick] (DESIGN.md « Status line and chips »). On mobile
 * the tap target reaches 48 real dp in height around the pill, which keeps its look.
 */
@Composable
private fun ActionChip(label: String, action: String, modifier: Modifier, onClick: () -> Unit) {
    var isFocused by remember { mutableStateOf(false) }
    // Focus is never shown by color alone (PRODUCT.md): the white fill also lifts.
    val scale by animateFloatAsState(if (isFocused) Rb.BUTTON_FOCUS_SCALE else 1f, tween(Rb.FOCUS_MS), label = "chip")
    val touch = if (LocalMobile.current) {
        Modifier.heightIn(min = touchTarget())
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .scale(scale)
            .onFocusChanged { isFocused = it.isFocused }
            .tvClickable(onClick)
            .then(touch),
        // The pill at the top of its target: the 8 dp above it stay the visible gap.
        contentAlignment = Alignment.TopEnd,
    ) {
        Row(
            modifier = Modifier
                .background(if (isFocused) Rb.focus else Rb.surfaceRaised, Rb.pillShape)
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val color = if (isFocused) Rb.onFocus else Rb.text
            Text(label, style = RbType.meta, color = color)
            Spacer(Modifier.width(12.dp))
            Text(action, style = RbType.meta.copy(fontWeight = RbType.bodyStrong.fontWeight), color = color)
        }
    }
}

// ---- Rails and cards ----

@Composable
internal fun Rail(
    title: String,
    rowState: TvLazyListState,
    rowModifier: Modifier = Modifier,
    content: androidx.tv.foundation.lazy.list.TvLazyListScope.() -> Unit,
) {
    Column {
        Text(
            text = title,
            style = RbType.railTitle,
            color = Rb.text,
            modifier = Modifier.padding(start = GUTTER, top = 4.dp),
        )
        TvLazyRow(
            state = rowState,
            modifier = rowModifier.touchScroll(rowState, Orientation.Horizontal),
            // The pivot places the *scaled* card (1.1, ~6 dp wider each side): 0.015 of
            // the ~876 dp row puts it at ~13 dp, so the card at rest sits at ~19 dp and
            // the previous card (gap 20 dp) ends under the clip edge, no sliver.
            // Measured on the Bbox: 0.021 left an 8 px sliver.
            pivotOffsets = PivotOffsets(parentFraction = 0.015f),
            contentPadding = PaddingValues(start = GUTTER, end = Rb.safeHorizontal, top = CAPTION_TOP, bottom = CAPTION_TOP),
            horizontalArrangement = Arrangement.spacedBy(Rb.cardGap),
            content = content,
        )
    }
}

/**
 * « À suivre » card (16:9). In progress: the amber bar along the art, then the expiry pill
 * or the remaining time. A new Épisode: no bar, its freshness pill (« Hier soir »,
 * « Nouveau », expiry), else its « S2 E4 · Titre » label.
 */
@Composable
private fun UpNextCard(
    item: UpNextItem,
    requester: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    onOptions: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val scale = focusScale(isFocused)
    Column(
        Modifier
            .width(LANDSCAPE_CARD_WIDTH)
            .focusRequester(requester)
            .onFocusChanged {
                isFocused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .optionsClickable(onClick = onClick, onOptions = onOptions),
    ) {
        Box(
            Modifier
                .scale(scale)
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .cardFocus(isFocused)
                .background(Rb.surfaceRaised),
        ) {
            Artwork(url = item.thumbnailUrl, fallback = item.showTitle)
            val ratio = (item as? UpNextItem.InProgress)?.resume?.watchedRatio
            if (ratio != null) {
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(Rb.track),
                ) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(ratio).background(Rb.accent))
                }
            }
        }
        Text(
            text = item.showTitle,
            style = RbType.cardTitle,
            color = Rb.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = CAPTION_TOP),
        )
        when (item) {
            is UpNextItem.InProgress -> {
                // An expiry pill replaces the remaining time; the bar above still shows Progression.
                val expiry = cardBadge(item.resume.availableUntil, Instant.now())
                if (expiry != null) {
                    FreshnessPill(expiry, modifier = Modifier.padding(top = 2.dp))
                } else {
                    remainingText(item.resume.remainingSeconds)?.let {
                        Text(it, style = RbType.meta, color = Rb.textSecondary, maxLines = 1)
                    }
                }
            }
            is UpNextItem.NewEpisode -> {
                val badge = FreshnessPolicy.badge(item.episode, Instant.now())
                if (badge != null) {
                    FreshnessPill(badge, modifier = Modifier.padding(top = 2.dp))
                } else {
                    Text(
                        shortEpisodeLabel(item.seasonNumber, item.episode.number, item.episodeTitle),
                        style = RbType.meta,
                        color = Rb.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun PosterCard(
    entry: ChannelShow,
    requester: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val scale = focusScale(isFocused)
    Box(
        Modifier
            .width(116.dp)
            .aspectRatio(3f / 4f)
            .focusRequester(requester)
            .onFocusChanged {
                isFocused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .tvClickable(onClick)
            .scale(scale)
            .cardFocus(isFocused)
            .background(Rb.surfaceRaised),
    ) {
        Artwork(url = entry.show.posterUrl, fallback = entry.show.title)
    }
}

/** « Tout voir » at the end of a truncated Genre rail: a poster-sized Raised Slate plate. */
@Composable
private fun SeeAllCard(requester: FocusRequester, onFocused: () -> Unit, onClick: () -> Unit) {
    var isFocused by remember { mutableStateOf(false) }
    val scale = focusScale(isFocused)
    Box(
        Modifier
            .width(116.dp)
            .aspectRatio(3f / 4f)
            .focusRequester(requester)
            .onFocusChanged {
                isFocused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .tvClickable(onClick)
            .scale(scale)
            .cardFocus(isFocused)
            .background(Rb.surfaceRaised)
            .padding(12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.see_all),
            style = RbType.cardTitle,
            color = Rb.text,
            maxLines = 2,
        )
    }
}

/** Placeholder rails laid out exactly like [Rail], clipped to the screen. */
@Composable
private fun ColumnScope.SkeletonRails() {
    Column(
        Modifier.fillMaxWidth().weight(1f).clipToBounds(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SkeletonRail(titleWidth = 140.dp, cards = 6, cardWidth = LANDSCAPE_CARD_WIDTH, ratio = 16f / 9f)
        SkeletonRail(titleWidth = 100.dp, cards = 8, cardWidth = 116.dp, ratio = 3f / 4f)
    }
}

@Composable
private fun SkeletonRail(titleWidth: Dp, cards: Int, cardWidth: Dp, ratio: Float) {
    Column {
        Box(
            Modifier
                .padding(start = GUTTER, top = 7.dp, bottom = 3.dp)
                .width(titleWidth)
                .height(16.dp)
                .background(Rb.surface, Rb.pillShape),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .clipToBounds()
                .wrapContentWidth(align = Alignment.Start, unbounded = true)
                .padding(start = GUTTER, top = 14.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(Rb.cardGap),
        ) {
            repeat(cards) {
                Box(Modifier.width(cardWidth).aspectRatio(ratio).background(Rb.surface, Rb.cardShape))
            }
        }
    }
}

/** ADR 0002: stale cache is served with its date — "05/11". */
private fun shortDate(asOf: Long): String =
    DateTimeFormatter.ofPattern("dd/MM")
        .withZone(ZoneId.of("Europe/Paris"))
        .format(Instant.ofEpochMilli(asOf))

internal fun Genre.genreLabel(): String = when (this) {
    Genre.SERIES -> "Séries"
    Genre.MOVIES -> "Films"
    Genre.CRIME_THRILLER -> "Policier & Thriller"
    Genre.COMEDY -> "Comédie"
    Genre.DRAMA -> "Drame"
    Genre.DOCUMENTARY -> "Documentaire"
    Genre.YOUTH -> "Jeunesse"
    Genre.ENTERTAINMENT -> "Divertissement"
    Genre.SPORT_AND_INFO -> "Sport & Info"
    Genre.CONCERTS_AND_SHOWS -> "Concerts & Spectacles"
}
