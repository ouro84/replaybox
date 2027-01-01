package com.replaybox.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.foundation.lazy.grid.TvGridCells
import androidx.tv.foundation.lazy.grid.TvGridItemSpan
import androidx.tv.foundation.lazy.grid.TvLazyVerticalGrid
import androidx.tv.foundation.lazy.grid.itemsIndexed
import com.replaybox.R
import com.replaybox.core.data.SearchRanking
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.ProgressContext
import com.replaybox.core.model.ResumeItem
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Titles
import com.replaybox.provider.api.Provider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Cross-chaîne search (SPEC §Recherche): from 1 character, every Provider asked at once, results
 * fused by normalized title (case/accent-insensitive). A failing Chaîne contributes nothing
 * instead of failing the query.
 */
object SearchFusion {

    /** Local search is instant; the pause only spares one search per key while typing fast. */
    const val DEBOUNCE_MS = 150L

    /**
     * [chosen]: ids a Chaîne's server picked for the query, kept even when their title does not hold it.
     * [check], called for each title read, may throw to give up ([SearchRanking.rank]).
     */
    fun fuse(query: String, providerResults: List<List<Show>>, chosen: Set<ShowId> = emptySet(), check: () -> Unit = {}): List<Show> {
        val wanted = Titles.normalize(query)
        val byTitle = LinkedHashMap<String, Show>()
        // Every France TV Chaîne gives the same Programmes: each title is read once.
        val read = HashSet<Pair<ShowId, String>>()
        for (shows in providerResults) {
            for (show in shows) {
                if (!read.add(show.id to show.title)) continue
                check()
                val title = Titles.normalize(show.title)
                if (show.id !in chosen && !title.contains(wanted)) continue
                byTitle.putIfAbsent(title, show)
            }
        }
        val ranked = SearchRanking.rank(query, byTitle.values.toList(), check)
        val matching = ranked.mapTo(HashSet()) { it.id }
        return ranked + byTitle.values.filter { it.id in chosen && it.id !in matching }
    }

    /**
     * More pause before a Chaîne's server is asked: 1.2 s without a key in all, longer than the
     * D-pad takes from one letter to the next, so a title costs one request, not one per letter.
     */
    const val REMOTE_DEBOUNCE_MS = 1_200L - DEBOUNCE_MS

    /** A slow server is given up after this; the cache then answers for it. */
    const val REMOTE_TIMEOUT_MS = 5_000L

    /**
     * [search], in two steps when some of [providers] ask their server
     * ([Provider.searchesRemotely]): every local answer goes to [onHits] at once, with what the
     * cache ([cached], by Chaîne) holds for the others; then each of theirs as it arrives, or its cache
     * stands. The last one is the answer of this function.
     * [inResults]: the viewer is already among the results, whose order then no longer changes. Nor does
     * it once a first server's answer was put among them: the next ones go after.
     * The catalogue is read on [work]; [inResults] and [onHits] stay on the caller's thread.
     */
    suspend fun search(
        providers: List<Provider>,
        query: String,
        cached: suspend (channelId: String, query: String) -> List<Show>,
        inResults: () -> Boolean,
        work: CoroutineDispatcher = Dispatchers.Default,
        onHits: suspend (SearchHits) -> Unit,
    ): SearchHits {
        val (remote, local) = providers.partition { it.searchesRemotely }
        val hits = search(local, query, work)
        if (remote.isEmpty() || hits.query.isEmpty()) return hits
        val fallback = withContext(work) { remote.map { provider -> cachedOrEmpty { cached(provider.channel.id, hits.query) } } }
        val onTime = remote.mapIndexedTo(ArrayList()) { i, provider -> ChannelHits(provider.channel.id, fallback[i], pending = true) }
        val late = ArrayList<ChannelHits>()
        fun now() = hits.copy(channels = hits.channels + onTime + late)
        onHits(now())
        delay(REMOTE_DEBOUNCE_MS)
        return coroutineScope {
            val arrivals = Channel<Pair<Int, List<Show>?>>(Channel.UNLIMITED)
            remote.forEachIndexed { i, provider ->
                launch {
                    try {
                        arrivals.send(i to withTimeoutOrNull(REMOTE_TIMEOUT_MS) { search(listOf(provider), hits.query, work).channels.single().shows })
                    } catch (error: kotlinx.coroutines.CancellationException) {
                        // A cancelled child tells its parent nothing: without this the loop would wait for ever.
                        arrivals.close(error)
                        throw error
                    }
                }
            }
            var placed = false
            for (arrival in 1..remote.size) {
                val (i, found) = arrivals.receive()
                val id = remote[i].channel.id
                if (found == null) {
                    onTime[i] = ChannelHits(id, fallback[i].ifEmpty { null })
                } else if (placed || inResults()) {
                    onTime[i] = ChannelHits(id, fallback[i])
                    late += ChannelHits(id, found, late = true, chosen = true)
                } else {
                    onTime[i] = ChannelHits(id, (found + fallback[i]).distinctBy { it.id }, chosen = true)
                    placed = found.isNotEmpty()
                }
                if (arrival < remote.size) onHits(now())
            }
            now()
        }
    }

    /** [channelId] when its server may find what its listing does not hold yet: the result is listed before its page opens. */
    fun toRemember(channelId: String?, providers: List<Provider>): String? =
        channelId?.takeIf { id -> providers.any { it.channel.id == id && it.searchesRemotely } }

    private suspend fun cachedOrEmpty(read: suspend () -> List<Show>): List<Show> = try {
        read()
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (_: Exception) {
        emptyList()
    }

    /**
     * Every Chaîne's answer to [query], kept apart so the Search filters apply before fusion. Asked on
     * [work], once for all the Chaînes of a [Provider.searchSource].
     */
    suspend fun search(
        providers: List<Provider>,
        query: String,
        work: CoroutineDispatcher = Dispatchers.Default,
    ): SearchHits = coroutineScope {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@coroutineScope SearchHits(trimmed, emptyList())
        val asked = providers.distinctBy { it.searchSource }
        val outcomes: List<List<Show>?> = asked.map { provider ->
            async(work) {
                try {
                    provider.search(trimmed)
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null // this Provider failed; the others still count
                }
            }
        }.awaitAll()
        val answers = asked.map { it.searchSource }.zip(outcomes).toMap()
        SearchHits(trimmed, providers.map { ChannelHits(it.channel.id, answers[it.searchSource]) })
    }
}

/** Four posters per row fill the results column (472 dp) with the 20 dp card gap. */
private const val SEARCH_GRID_COLUMNS = 4
internal val KEYBOARD_WIDTH = 300.dp
internal val KEY_HEIGHT = 44.dp
internal val KEY_GAP = 8.dp

/** Left edge of the results column: the keyboard, then 36 dp of air. */
private val RESULTS_START = 104.dp + KEYBOARD_WIDTH + 36.dp
private val BEST_ART_WIDTH = 208.dp
private val PORTRAIT_BEST_ART_WIDTH = 176.dp
/** Below the top inset (TV overscan on the box: 35 dp as before; less on mobile). */
private val TOP: Dp
    @Composable @ReadOnlyComposable get() = Rb.safeTop + 8.dp

/**
 * Search (DESIGN.md « Search »): the D-pad keyboard on the left, on the right the typed query,
 * the Chaîne-group and Genre chips, the best result and a grid of four posters per row. The
 * right column is one lazy grid whose header, best result and status line are full-width items.
 */
@Composable
fun SearchScreen(
    state: SearchUiState,
    onOpenShow: (ShowId, String) -> Unit,
    onPlay: (EpisodeId, String, ProgressContext) -> Unit,
) {
    val catalog = Providers.catalog
    // Mobile: the system keyboard in a field, results full width (grilling 2026-11-10).
    val mobile = LocalMobile.current
    // Read on mobile only: on the box the insets listener is never installed.
    @OptIn(ExperimentalLayoutApi::class)
    val imeVisible = mobile && WindowInsets.isImeVisible
    // Read once per visit, like Home: Providers.all follows the M6+ and RMC+ accounts and the region.
    val providers = remember { Providers.all }
    val channelIds = remember { providers.map { it.channel.id } }
    // Their rows without a Genre are kept for Favoris and « À suivre »: the Chaîne lists them no more.
    val recentOnly = remember { providers.filter { it.listsRecentOnly }.mapTo(HashSet()) { it.channel.id } }
    val channelNames = remember { providers.associate { it.channel.id to it.channel.name } }
    val groups = remember { GenreFilters.available(ProviderGroups.all, channelIds) }
    val scope = rememberCoroutineScope()
    var searching by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }
    var handledRetry by remember { mutableStateOf(0) }

    // The selected group, or « Tout » once it is no longer listed (M6+ or RMC+ account removed).
    fun currentGroup(): ChannelFilter = GenreFilters.selected(groups, state.filter.groupId)
    fun currentFilter(): SearchFilter = state.filter.copy(groupId = currentGroup().groupId)
    fun groupIds(): Set<String>? = currentGroup().let { if (it.groupId == null) null else it.channelIds.toSet() }
    fun computeView(): SearchView =
        SearchViews.of(state.query, currentFilter(), groupIds(), state.hits, state.browse, searching)
    /** Shows [found], ranked for the current filter before the main thread reads it. */
    suspend fun show(found: SearchHits) {
        state.hits = found.prepared(groupIds(), state.filter.genre)
    }
    fun resumeShown(view: SearchView): Boolean =
        view.best != null && state.bestResume?.showId == view.best.show.id

    val filter = currentFilter()
    // Fusion runs over thousands of titles for a short query: only when its inputs change, and
    // ahead of time for new hits (SearchHits.prepared).
    val view = remember(state.query, filter, state.hits, state.browse, searching) { computeView() }
    val best = view.best
    val resume = state.bestResume?.takeIf { best != null && it.showId == best.show.id }

    /** Focuses [key]; when its element is gone, [fallback] (null: focus stays where it is). */
    fun focusOn(key: String, fallback: String? = SearchFocus.KEY_A) {
        val moved = runCatching { state.requester(key).requestFocus() }.isSuccess
        if (!moved && fallback != null) runCatching { state.requester(fallback).requestFocus() }
    }

    var opening by remember { mutableStateOf(false) }

    /** A result only its Chaîne's server knows is listed first: its page and a pin read the listing. */
    fun openShow(entry: SearchEntry) {
        val channelId = SearchFusion.toRemember(entry.channelId, providers)
        if (channelId == null) {
            onOpenShow(entry.show.id, entry.show.title)
            return
        }
        // A second OK while the row is written must not open the page twice.
        if (opening) return
        opening = true
        scope.launch {
            try {
                runCatching { catalog.remember(channelId, entry.show) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                onOpenShow(entry.show.id, entry.show.title)
            } finally {
                opening = false
            }
        }
    }

    /** Item index of [key] in the results grid: the header is 0, posters follow the best result or status. */
    fun itemIndex(key: String, shown: SearchView): Int? = when {
        SearchFocus.isResult(key) -> shown.grid.indexOfFirst { SearchFocus.result(it.show.id.value) == key }
            .takeIf { it >= 0 }
            ?.let { it + 1 + if (shown.best != null || shown.status != null) 1 else 0 }
        SearchFocus.isKey(key) -> null
        else -> 0
    }

    /** RIGHT from the keyboard's last column (SearchUiState.rightEntry), scrolling there first. */
    fun enterRight() {
        scope.launch {
            val shown = computeView()
            val key = state.rightEntry(shown, resumeShown(shown))
            val index = itemIndex(key, shown)
            if (index != null && state.grid.layoutInfo.visibleItemsInfo.none { it.index == index }) {
                state.grid.scrollToItem(index)
                withFrameNanos { }
            }
            focusOn(key, fallback = null)
        }
    }

    val toKeyboard: () -> Boolean = {
        focusOn(state.lastKey)
        true
    }
    val bestFirstKey = if (resume != null) SearchFocus.BEST_RESUME else SearchFocus.BEST_EPISODES
    val firstPosterKey = view.grid.firstOrNull()?.let { SearchFocus.result(it.show.id.value) }
    // DOWN from the Genre chips: best result, then the grid, then « Réessayer »; never the keyboard.
    val belowChips: () -> Boolean = {
        val target = when {
            best != null -> bestFirstKey
            firstPosterKey != null -> firstPosterKey
            view.status == SearchStatus.UNAVAILABLE -> SearchFocus.RETRY
            else -> null
        }
        if (target != null) focusOn(target, fallback = null)
        true
    }
    val stay: () -> Boolean = { true }

    // Search from 1 character; the previous results stay on screen while the next query runs.
    LaunchedEffect(state.query, retry) {
        val fromRetry = retry != handledRetry
        handledRetry = retry
        if (!state.needsSearch(fromRetry)) {
            searching = false
            return@LaunchedEffect
        }
        searching = true
        if (!fromRetry) delay(SearchFusion.DEBOUNCE_MS)
        val found = SearchFusion.search(
            providers = providers,
            query = state.query,
            cached = { channelId, query -> catalog.searchShows(listOf(channelId), query, listedOnly = recentOnly) },
            inResults = { state.inRightColumn },
            onHits = { show(it) },
        )
        show(found)
        searching = false
        if (fromRetry) {
            // « Réessayer » left composition while loading: focus goes back into the results.
            withFrameNanos { }
            val shown = computeView()
            focusOn(state.rightEntry(shown, resumeShown(shown)), fallback = state.lastKey)
        }
    }
    // Empty query with a filter: the cached grid of that filter, like « Tout voir ».
    LaunchedEffect(state.query.isBlank(), filter) {
        if (state.query.isNotBlank() || !filter.isActive || state.browse?.filter == filter) return@LaunchedEffect
        val ids = currentGroup().channelIds
        val shows = withContext(Dispatchers.IO) { catalog.browse(ids, filter.genre, listedOnly = recentOnly) }
        state.browse = BrowseResult(filter, shows.map { SearchEntry(it.show, it.channelId) })
    }
    // Captions name the Chaîne listing each result; otherwise the Provider that returned it
    // (remote TF1+ results). Never a guess.
    LaunchedEffect(state.hits) {
        val channels = state.hits?.channels.orEmpty()
        val listed = withContext(Dispatchers.Default) {
            val ids = channels.flatMap { it.shows.orEmpty() }.map { it.id }.distinct()
            if (ids.isEmpty()) null else catalog.channelsOf(ids, channelIds)
        }
        if (listed != null) state.listedChannels = listed
    }
    // « Reprendre » on the best result: read again on each arrival (back from the player).
    LaunchedEffect(best?.show?.id) {
        val id = best?.show?.id ?: return@LaunchedEffect
        state.bestResume = catalog.resumeFor(id, channelIds)
    }
    // First visit: « A ». Back from a Programme page or the player: the element focused last.
    LaunchedEffect(Unit) {
        val shownBest = best
        if (state.focusKey == SearchFocus.BEST_RESUME && shownBest != null) {
            state.bestResume = catalog.resumeFor(shownBest.show.id, channelIds)
        }
        if (mobile) return@LaunchedEffect // no D-pad focus to place on mobile
        withFrameNanos { }
        val shown = computeView()
        focusOn(state.initialFocus(shown, resumeShown(shown)))
    }
    // Back from the results column returns to the keyboard; from the keyboard it leaves Search.
    // Mobile: Back closes the IME (system), then leaves Search.
    BackHandler(enabled = !mobile && state.inRightColumn) { focusOn(state.lastKey) }

    Box(Modifier.fillMaxSize()) {
        if (!mobile) SearchKeys(
            state = state,
            modifier = Modifier.padding(start = Rb.contentStart, top = TOP).width(KEYBOARD_WIDTH),
            onType = { key ->
                val grid = state.grid
                if (state.type(key) && (grid.firstVisibleItemIndex > 0 || grid.firstVisibleItemScrollOffset > 0)) {
                    scope.launch { grid.scrollToItem(0) }
                }
            },
            onRight = { enterRight() },
        )
        Column(Modifier.fillMaxSize()) {
        val portrait = isPortraitLayout
        if (portrait) {
            Box(Modifier.padding(start = Rb.safeHorizontal, top = TOP, end = Rb.safeHorizontal)) {
                ScreenTitle(stringResource(R.string.nav_search), root = true)
            }
        }
        if (mobile) {
            SearchField(
                query = state.query,
                openKeyboard = state.opensKeyboardOnEntry,
                onQuery = { text ->
                    val grid = state.grid
                    if (state.setQuery(text) && (grid.firstVisibleItemIndex > 0 || grid.firstVisibleItemScrollOffset > 0)) {
                        scope.launch { grid.scrollToItem(0) }
                    }
                },
                modifier = Modifier.padding(start = Rb.contentStart, top = if (portrait) 8.dp else TOP, end = Rb.safeHorizontal),
            )
        }
        TvLazyVerticalGrid(
            state = state.grid,
            columns = TvGridCells.Fixed(if (mobile) POSTER_GRID_COLUMNS else SEARCH_GRID_COLUMNS),
            // The grid starts one gutter early so a focused poster's lift and ring are not clipped.
            modifier = Modifier
                .fillMaxSize()
                .touchScroll(state.grid, Orientation.Vertical)
                .padding(start = (if (mobile) Rb.contentStart else RESULTS_START) - GUTTER),
            contentPadding = PaddingValues(
                start = GUTTER,
                end = Rb.safeHorizontal,
                top = if (mobile) 4.dp else TOP,
                bottom = Rb.safeBottom,
            ),
            horizontalArrangement = Arrangement.spacedBy(Rb.cardGap),
            verticalArrangement = Arrangement.spacedBy(GRID_ROW_GAP),
        ) {
            item(key = "header", span = { TvGridItemSpan(maxLineSpan) }) {
                // Landscape mobile: while the keyboard is open the chips step aside, so results show above it.
                if (!mobile || portrait || !imeVisible) Column {
                    if (!mobile) QueryLine(state.query)
                    // Portrait: both rows run to the edges of the screen, from its margin.
                    val portraitChips = Modifier.bleed(Rb.safeHorizontal).horizontalScroll(rememberScrollState()).padding(horizontal = Rb.safeHorizontal)
                    val portraitGenreChips = Modifier.bleed(Rb.safeHorizontal).horizontalScroll(rememberScrollState()).padding(horizontal = Rb.safeHorizontal)
                    Row(
                        // Room above and below for the 1.06 lift of a focused chip. Five groups are
                        // wider than the column: the row scrolls, clipped like the Genre row below.
                        modifier = if (portrait) portraitChips else Modifier
                            .offset(x = (-4).dp)
                            .horizontalScroll(rememberScrollState())
                            .padding(start = 4.dp, end = 4.dp, top = 16.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(if (portrait) 4.dp else 12.dp),
                    ) {
                        groups.forEachIndexed { index, chip ->
                            val key = SearchFocus.groupChip(chip.groupId)
                            FilterChip(
                                label = stringResource(filterLabel(chip.groupId)),
                                selected = chip.groupId == filter.groupId,
                                requester = state.requester(key),
                                onFocused = { state.focus(key) },
                                modifier = Modifier.dpad(left = if (index == 0) toKeyboard else null, up = stay),
                                onClick = { state.filter = state.filter.copy(groupId = chip.groupId) },
                            )
                        }
                    }
                    Row(
                        // Pulled 4 dp left with 4 dp of inner padding: the scroll clip never cuts a lifted chip.
                        modifier = if (portrait) portraitGenreChips else Modifier
                            .offset(x = (-4).dp)
                            .horizontalScroll(rememberScrollState())
                            .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(if (portrait) 4.dp else 12.dp),
                    ) {
                        (listOf<Genre?>(null) + Genre.values()).forEachIndexed { index, genre ->
                            val key = SearchFocus.genreChip(genre)
                            FilterChip(
                                label = genre?.genreLabel() ?: stringResource(R.string.filter_all),
                                selected = filter.genre == genre,
                                requester = state.requester(key),
                                onFocused = { state.focus(key) },
                                modifier = Modifier.dpad(left = if (index == 0) toKeyboard else null, down = belowChips),
                                onClick = { state.filter = state.filter.copy(genre = genre) },
                            )
                        }
                    }
                }
            }
            if (best != null) {
                item(key = "best", span = { TvGridItemSpan(maxLineSpan) }) {
                    BestResultCard(
                        entry = best,
                        channel = (state.listedChannels[best.show.id] ?: best.channelId)?.let { channelNames[it] },
                        resume = resume,
                        state = state,
                        toKeyboard = toKeyboard,
                        down = {
                            if (firstPosterKey != null) focusOn(firstPosterKey, fallback = null)
                            true
                        },
                        onResume = { item ->
                            onPlay(item.episodeId, item.episodeTitle, ProgressContext(item.showId, item.showTitle, item.episodeTitle, item.thumbnailUrl))
                        },
                        onEpisodes = { openShow(best) },
                    )
                }
            }
            view.status?.let { status ->
                item(key = "status", span = { TvGridItemSpan(maxLineSpan) }) {
                    StatusLine(
                        status = status,
                        retryRequester = state.requester(SearchFocus.RETRY),
                        retryModifier = Modifier.dpad(left = toKeyboard, down = stay),
                        onRetryFocused = { state.focus(SearchFocus.RETRY) },
                        onRetry = { retry += 1 },
                    )
                }
            }
            itemsIndexed(view.grid, key = { _, entry -> entry.show.id.value }) { index, entry ->
                val key = SearchFocus.result(entry.show.id.value)
                PosterCaptionCard(
                    show = entry.show,
                    channel = (state.listedChannels[entry.show.id] ?: entry.channelId)?.let { channelNames[it] },
                    focusRequesters = listOf(state.requester(key)),
                    onFocused = { state.focus(key) },
                    modifier = Modifier.dpad(
                        left = if (index % SEARCH_GRID_COLUMNS == 0) toKeyboard else null,
                        // The first row goes up to the best result, not past it to a chip.
                        up = if (index < SEARCH_GRID_COLUMNS && best != null) {
                            {
                                focusOn(bestFirstKey, fallback = null)
                                true
                            }
                        } else {
                            null
                        },
                    ),
                    onClick = {
                        state.focus(key)
                        openShow(entry)
                    },
                )
            }
        }
        }
    }
}

/**
 * Explicit D-pad moves on top of the geometric focus search: a handler returning true consumes
 * the key. Placed before the focus target in the modifier chain, so it sees the key first.
 */
internal fun Modifier.dpad(
    left: (() -> Boolean)? = null,
    right: (() -> Boolean)? = null,
    up: (() -> Boolean)? = null,
    down: (() -> Boolean)? = null,
): Modifier = onPreviewKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    val handler = when (event.key) {
        Key.DirectionLeft -> left
        Key.DirectionRight -> right
        Key.DirectionUp -> up
        Key.DirectionDown -> down
        else -> null
    }
    handler?.invoke() ?: false
}

/**
 * The D-pad keyboard: six columns of keys (A–Z, 0–9), then « Espace » and « Effacer » three
 * columns wide. Moves stay inside it except RIGHT from the last column ([onRight]).
 */
@Composable
private fun SearchKeys(
    state: SearchUiState,
    modifier: Modifier,
    onType: (KeyboardKey) -> Unit,
    onRight: () -> Unit,
) {
    val stay: () -> Boolean = { true }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(KEY_GAP)) {
        SearchKeyboard.rows.forEachIndexed { rowIndex, row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(KEY_GAP)) {
                row.forEachIndexed { column, key ->
                    KeyButton(
                        label = when (key) {
                            is KeyboardKey.Letter -> key.char.toString()
                            KeyboardKey.Space -> stringResource(R.string.key_space)
                            KeyboardKey.Delete -> stringResource(R.string.key_delete)
                        },
                        requester = state.requester(key.focusKey),
                        onFocused = { state.focus(key.focusKey) },
                        modifier = Modifier
                            .weight(1f)
                            .dpad(
                                left = if (column == 0) stay else null,
                                right = if (SearchKeyboard.isLastColumn(key)) {
                                    {
                                        onRight()
                                        true
                                    }
                                } else {
                                    null
                                },
                                // Never out of the top or bottom edge into the results column.
                                up = if (rowIndex == 0) stay else null,
                                down = if (rowIndex == SearchKeyboard.rows.lastIndex) stay else null,
                            ),
                        onClick = { onType(key) },
                    )
                }
            }
        }
    }
}

/** A keyboard key: a panel button with a centred label (raised slate, white fill and 1.06 lift on focus). */
@Composable
internal fun KeyButton(
    label: String,
    requester: FocusRequester,
    onFocused: () -> Unit,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) Rb.BUTTON_FOCUS_SCALE else 1f, tween(Rb.FOCUS_MS), label = "key")
    Box(
        modifier = modifier
            .scale(scale)
            .focusRequester(requester)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .tvClickable(onClick)
            .background(if (focused) Rb.focus else Rb.surfaceRaised, Rb.buttonShape)
            .height(KEY_HEIGHT),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = RbType.bodyStrong, color = if (focused) Rb.onFocus else Rb.text, maxLines = 1)
    }
}

/** The typed query in Display Compact (two lines before the ellipsis), or the Mist placeholder. */
@Composable
private fun QueryLine(query: String) {
    val empty = query.isEmpty()
    Text(
        text = if (empty) stringResource(R.string.search_hint) else query,
        style = RbType.displayCompact,
        color = if (empty) Rb.textSecondary else Rb.text,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * The best result: 16:9 key art, the title, « Chaîne · Genre », then « Reprendre » (when an
 * Épisode is in progress) and « Épisodes ». Only the buttons take focus.
 */
@Composable
private fun BestResultCard(
    entry: SearchEntry,
    channel: String?,
    resume: ResumeItem?,
    state: SearchUiState,
    toKeyboard: () -> Boolean,
    down: () -> Boolean,
    onResume: (ResumeItem) -> Unit,
    onEpisodes: () -> Unit,
) {
    val show = entry.show
    val portrait = isPortraitLayout
    val buttons: @Composable (Modifier) -> Unit = { cell ->
        if (resume != null) {
            PanelButton(
                label = stringResource(R.string.action_resume),
                icon = Icons.Filled.PlayArrow,
                requester = state.requester(SearchFocus.BEST_RESUME),
                onFocused = { state.focus(SearchFocus.BEST_RESUME) },
                modifier = cell.dpad(left = toKeyboard, down = down),
                onClick = { onResume(resume) },
            )
        }
        PanelButton(
            label = stringResource(R.string.action_episodes),
            icon = null,
            requester = state.requester(SearchFocus.BEST_EPISODES),
            onFocused = { state.focus(SearchFocus.BEST_EPISODES) },
            modifier = cell.dpad(left = if (resume == null) toKeyboard else null, down = down),
            onClick = onEpisodes,
        )
    }
    Column {
        // Mobile: the art and title open the Programme, like « Épisodes ». Not on the box,
        // where it would add a focus stop before the buttons.
        Row(
            if (LocalMobile.current) {
                Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onEpisodes,
                )
            } else {
                Modifier
            },
        ) {
            Box(
                Modifier
                    .width(if (portrait) PORTRAIT_BEST_ART_WIDTH else BEST_ART_WIDTH)
                    .aspectRatio(16f / 9f)
                    .clip(Rb.cardShape)
                    .background(Rb.surface),
            ) {
                Artwork(url = show.backdropUrl ?: show.posterUrl, fallback = show.title)
            }
            Column(Modifier.padding(start = if (portrait) 14.dp else 20.dp)) {
                Text(show.title, style = RbType.railTitle, color = Rb.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val meta = listOfNotNull(channel, show.genres.firstOrNull()?.genreLabel()).joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Text(
                        meta,
                        style = RbType.meta,
                        color = Rb.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (resume != null) {
                    // What « Reprendre » plays, with the time left in words.
                    val line = listOfNotNull(resume.episodeTitle.takeIf { it.isNotBlank() }, remainingText(resume.remainingSeconds))
                        .joinToString(" · ")
                    if (line.isNotEmpty()) {
                        Text(
                            line,
                            style = RbType.meta,
                            color = Rb.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                if (portrait && resume == null) Box(Modifier.padding(top = 8.dp)) { buttons(Modifier.fillMaxWidth()) }
            }
        }
        // Portrait, « Épisodes » alone: beside the art, under the title. Two buttons share the line below.
        if (!portrait || resume != null) {
            Row(Modifier.padding(top = if (portrait) 12.dp else 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                buttons(if (portrait) Modifier.weight(1f) else Modifier)
            }
        }
    }
}

/** Hint, loading (only past 500 ms, so quick searches never flash it), empty or failure line. */
@Composable
private fun StatusLine(
    status: SearchStatus,
    retryRequester: FocusRequester,
    retryModifier: Modifier,
    onRetryFocused: () -> Unit,
    onRetry: () -> Unit,
) {
    var loadingShown by remember(status) { mutableStateOf(false) }
    if (status == SearchStatus.LOADING) {
        LaunchedEffect(Unit) {
            delay(LOADING_DELAY_MS)
            loadingShown = true
        }
    }
    Column {
        val text = when (status) {
            SearchStatus.HINT -> R.string.search_type_hint
            SearchStatus.LOADING -> R.string.loading.takeIf { loadingShown }
            SearchStatus.UNAVAILABLE -> R.string.search_unavailable
            SearchStatus.EMPTY -> R.string.search_no_results
        }
        if (text != null) Text(stringResource(text), style = RbType.body, color = Rb.textSecondary)
        if (status == SearchStatus.UNAVAILABLE) {
            Box(Modifier.padding(top = 20.dp)) {
                PanelButton(
                    label = stringResource(R.string.retry),
                    icon = Icons.Filled.Refresh,
                    requester = retryRequester,
                    onFocused = onRetryFocused,
                    modifier = retryModifier,
                    onClick = onRetry,
                )
            }
        }
    }
}
