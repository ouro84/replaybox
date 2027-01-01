package com.replaybox.app.ui

import com.replaybox.core.data.SeasonMarks
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.BoxScope
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.foundation.PivotOffsets
import androidx.tv.foundation.lazy.list.TvLazyColumn
import androidx.tv.foundation.lazy.list.TvLazyListState
import androidx.tv.foundation.lazy.list.TvLazyRow
import androidx.tv.foundation.lazy.list.rememberTvLazyListState
import androidx.tv.foundation.lazy.list.items
import com.replaybox.R
import com.replaybox.app.ReplayboxApplication
import com.replaybox.app.download.DownloadItem
import com.replaybox.app.download.DownloadStatus
import com.replaybox.core.data.HeroTarget
import com.replaybox.core.data.ProgrammeView
import com.replaybox.core.download.DownloadFailure
import com.replaybox.core.download.DownloadOffer
import com.replaybox.core.download.DownloadSizes
import com.replaybox.core.model.ChannelShow
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.EpisodeProgress
import com.replaybox.core.model.ProgressContext
import com.replaybox.core.model.ResumeItem
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.ShowId
import com.replaybox.provider.api.BackgroundWork
import com.replaybox.provider.francetv.FtvRegions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant

/**
 * Per-Programme UI state kept by MainActivity across trips to the player, so
 * Back from playback lands on the Épisode just watched (DESIGN.md: focus is
 * never lost).
 */
class ShowUiState {
    val list = TvLazyListState()
    var focusedKey by mutableStateOf<String?>(null)
    var selectedSeason by mutableStateOf<SeasonId?>(null)
    private val requesters = HashMap<String, FocusRequester>()

    fun requester(key: String): FocusRequester = requesters.getOrPut(key) { FocusRequester() }

    /** Épisode suivant moved on to [episode]: Back from the player lands on it, in its Saison. */
    fun focusEpisode(episode: Episode) {
        focusedKey = episodeKey(episode)
        episode.seasonId?.let { selectedSeason = it }
    }
}

private const val KEY_PLAY = "show:play"
private const val KEY_PIN = "show:pin"
private fun episodeKey(episode: Episode) = "ep:${episode.id.value}"
private fun seasonKey(season: SeasonId) = "season:${season.value}"

/** How a menu names [season]: the Programme itself for « Saison 0 », where TF1 files films and one-offs (EpisodeLabels). */
internal fun seasonName(season: Season, showTitle: String): String =
    if (season.number != null && EpisodeLabels.real(season.number) == null) showTitle else season.title

/** « Marquer la Saison comme vue » ([watched]) or « non vue », to confirm; [from] is what opened the menu. */
private class SeasonConfirm(val watched: Boolean, val from: String)

/** Items before the first Épisode row: hero, then Saisons pills or the "Épisodes" title. */
private const val FIRST_EPISODE_INDEX = 2

/**
 * What the hero's primary action plays (ProgrammeHeroPolicy): the Reprendre target, else the
 * next unwatched Épisode, else the first (series) or newest (magazine) Épisode.
 */
private sealed interface PlayTarget {
    data class Resume(val item: ResumeItem) : PlayTarget

    /** [seasonNumber] feeds the « S2 E4 · Titre » line; null when unnumbered or unknown. */
    data class Start(val episode: Episode, val seasonNumber: Int?) : PlayTarget
}

private fun HeroTarget.toPlayTarget(): PlayTarget = when (this) {
    is HeroTarget.Resume -> PlayTarget.Resume(item)
    is HeroTarget.Play -> PlayTarget.Start(episode, season?.number)
}

/**
 * The reads of [ProgrammeView] for one list of Saisons. The first is the viewer's; the ones that
 * follow a tick of the store are repeats nobody asked for, held to their Chaîne's budget.
 */
internal class ProgrammeViewReads {
    private var answered = false

    suspend fun read(load: suspend () -> ProgrammeView): ProgrammeView = try {
        (if (answered) withContext(BackgroundWork) { load() } else load()).also { answered = true }
    } catch (e: CancellationException) {
        // Cut by the next tick, before any answer: that one still reads for the viewer.
        throw e
    } catch (e: Exception) {
        answered = true
        throw e
    }
}

/**
 * Programme page: a hero (key art, title, Chaîne · Genre, synopsis, one-press
 * play) over the Saisons and the Épisode list, each row carrying its
 * Progression. Everything but the Saisons/Épisodes calls comes from the cache.
 */
@Composable
fun ShowScreen(
    showId: ShowId,
    title: String,
    state: ShowUiState,
    /**
     * Third argument: true for the hero « Reprendre » (resume without asking). The player
     * finds Épisode suivant itself (CatalogStore.nextEpisode).
     */
    onOpenEpisode: (Episode, ProgressContext, Boolean) -> Unit,
    onOpenDownloads: () -> Unit = {},
) {
    val provider = Providers.resolveShow(showId.value)
    val catalog = Providers.catalog
    val channelIds = remember { FtvRegions.withEveryPage(Providers.all.map { it.channel.id }) }
    val channelNames = remember { Providers.channelNames(Providers.all) }
    val updates by catalog.updates.collectAsState()
    val scope = rememberCoroutineScope()

    // The id this page works with: an Arte family takes its collection's once Arte names it, and
    // what it saves (pin, Progression) goes there (CatalogStore.currentShow).
    var programmeId by remember { mutableStateOf(showId) }
    var listed by remember { mutableStateOf<ChannelShow?>(null) }
    var seasons by remember { mutableStateOf<List<Season>?>(null) }
    var episodes by remember { mutableStateOf<List<Episode>?>(null) }
    var progress by remember { mutableStateOf<Map<EpisodeId, EpisodeProgress>>(emptyMap()) }
    // Hero target and checked Saisons; null until first computed.
    var view by remember { mutableStateOf<ProgrammeView?>(null) }
    var pinned by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    /** The Saison [episodes] belongs to: a Saison just selected still shows the one before for a frame. */
    var episodesOf by remember { mutableStateOf<SeasonId?>(null) }
    var marking by remember { mutableStateOf<Episode?>(null) }
    // The Saison whose menu was asked: it opens once its Épisodes are read.
    var seasonMenu by remember { mutableStateOf<SeasonId?>(null) }
    var seasonConfirm by remember { mutableStateOf<SeasonConfirm?>(null) }
    // « Télécharger la Saison », to confirm; what opened its menu.
    var seasonDownload by remember { mutableStateOf<String?>(null) }
    val profile by ReplayboxApplication.profiles.currentProfile.collectAsState()
    val downloadItems = rememberDownloadItems()
    /** Those of this Profile alone: one that another downloaded can still be asked for, at no cost. */
    val downloads = remember(downloadItems, profile.id) { downloadItems.orEmpty().filter { profile.id in it.record.owners }.associateBy { it.record.episodeId } }
    val requests = rememberDownloadRequests()

    LaunchedEffect(programmeId) {
        listed = catalog.listedShow(programmeId, channelIds)
        pinned = catalog.isFavorite(programmeId)
    }
    LaunchedEffect(programmeId, attempt) {
        failed = false
        try {
            var loaded = provider.seasons(programmeId)
            val current = catalog.currentShow(provider, programmeId)
            if (current != programmeId) {
                // Already in the Provider's memory: no other request.
                loaded = provider.seasons(current)
                programmeId = current
            }
            if (state.selectedSeason != null && loaded.none { it.id == state.selectedSeason }) {
                state.selectedSeason = null
            }
            seasons = loaded
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
        }
    }
    // Hero target (Reprendre, else the next unwatched Épisode, else the first / newest) and
    // checked Saisons, re-read on every catalog tick so returning from the player shows what
    // was just watched. On first open, the target's Saison is the one selected.
    val viewReads = remember(seasons) { ProgrammeViewReads() }
    LaunchedEffect(seasons, updates) {
        val loadedSeasons = seasons ?: return@LaunchedEffect
        val computed = try {
            viewReads.read { catalog.programmeView(provider, programmeId, loadedSeasons, channelIds) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ProgrammeView(null, emptySet())
        }
        if (state.selectedSeason == null) {
            state.selectedSeason = computed.target?.season?.id ?: loadedSeasons.firstOrNull()?.id
        }
        view = computed
    }
    LaunchedEffect(seasons, state.selectedSeason, attempt) {
        val loadedSeasons = seasons ?: return@LaunchedEffect
        if (loadedSeasons.isNotEmpty() && state.selectedSeason == null) return@LaunchedEffect
        episodes = null
        failed = false
        val season = state.selectedSeason
        try {
            // Without a Saison there is nothing in replay, as for one just added from the Direct: not an error.
            val loaded = if (loadedSeasons.isEmpty()) emptyList() else provider.episodes(season)
            // Progression first, then the rows: they never paint without bars.
            progress = catalog.episodeProgress(loaded.map { it.id })
            episodes = loaded
            episodesOf = season
            if (loaded.isEmpty()) seasonMenu = null
        } catch (e: CancellationException) {
            // Superseded by another Saison: not an error.
            throw e
        } catch (e: Exception) {
            failed = true
            seasonMenu = null
        }
    }
    // Progression re-reads on every catalog tick, so returning from the player shows the
    // position just saved.
    LaunchedEffect(episodes, updates) {
        progress = catalog.episodeProgress(episodes.orEmpty().map { it.id })
    }

    val list = episodes
    val selectedNumber = seasons.orEmpty().firstOrNull { it.id == state.selectedSeason }?.number
    val playTarget: PlayTarget? = view?.let { computed ->
        computed.target?.toPlayTarget() ?: list?.firstOrNull()?.let { PlayTarget.Start(it, selectedNumber) }
    }

    fun open(episode: Episode) {
        state.focusedKey = episodeKey(episode)
        onOpenEpisode(episode, ProgressContext(programmeId, title, episode.title, episode.thumbnailUrl), false)
    }

    fun play(target: PlayTarget) {
        state.focusedKey = KEY_PLAY
        when (target) {
            is PlayTarget.Start -> target.episode.let { episode ->
                // Played from the start: the target is unwatched, or a fallback the viewer chose.
                onOpenEpisode(episode, ProgressContext(programmeId, title, episode.title, episode.thumbnailUrl), false)
            }
            is PlayTarget.Resume -> {
                val item = target.item
                val episode = list?.firstOrNull { it.id == item.episodeId }
                    ?: Episode(
                        item.episodeId, null, item.episodeTitle.ifBlank { item.showTitle },
                        null, null, item.durationSeconds, item.thumbnailUrl,
                    )
                onOpenEpisode(episode, ProgressContext(programmeId, title, episode.title, episode.thumbnailUrl ?: item.thumbnailUrl), true)
            }
        }
    }

    // Focus is placed on arrival, after Back to the hero and after Réessayer,
    // never on a Saison reload (focus stays on the pill the user chose).
    var restorePending by remember { mutableStateOf(true) }
    // The hero's play action exists once the view is computed: wait for it, so a focus
    // remembered on it is not lost to Épingler.
    val ready = (list != null && view != null) || failed
    LaunchedEffect(ready, restorePending) {
        if (!ready || !restorePending) return@LaunchedEffect
        val key = state.focusedKey
        val index = list?.indexOfFirst { episodeKey(it) == key } ?: -1
        if (index >= 0) state.list.scrollToItem(FIRST_EPISODE_INDEX + index)
        withFrameNanos { }
        showFocusCandidates(key, failed).firstOrNull { runCatching { state.requester(it).requestFocus() }.isSuccess }
        restorePending = false
    }

    // Back: from the list, return to the hero; from the hero, leave the page.
    // Mobile: Back leaves the page at once, as everywhere on Android.
    val atTop = (state.focusedKey == null || state.focusedKey == KEY_PLAY || state.focusedKey == KEY_PIN) &&
        state.list.firstVisibleItemIndex == 0
    BackHandler(enabled = !atTop && !LocalMobile.current) {
        scope.launch {
            state.list.scrollToItem(0)
            state.focusedKey = null
            restorePending = true
        }
    }

    val show = listed?.show
    val portrait = isPortraitLayout
    // Portrait: the art is part of the hero and leaves with it, so the fade waits for the title to
    // near the back arrow, on two lines at most.
    val fadeFrom = if (portrait) with(LocalDensity.current) { HERO_TEXT.roundToPx() } else 0
    val scrolled = state.list.firstVisibleItemIndex > 0 || state.list.firstVisibleItemScrollOffset > fadeFrom
    val fade by animateFloatAsState(if (scrolled) 1f else 0f, tween(Rb.BACKDROP_MS), label = "scrolled")
    Box(Modifier.fillMaxSize()) {
        if (!portrait) Backdrop(url = show?.backdropUrl ?: show?.posterUrl)
        // Rows scroll over the art: sink it under 92 % ground (Contrast Floor Rule).
        if (!portrait) Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = fade }
                .background(Rb.ground.copy(alpha = 0.92f)),
        )
        TvLazyColumn(
            state = state.list,
            modifier = Modifier.fillMaxSize().touchScroll(state.list, Orientation.Vertical),
            // The play action sits ~220-245 dp down: aligning focus at 0.45 keeps
            // the whole hero on screen while it is focused (scroll clamps at 0).
            pivotOffsets = PivotOffsets(parentFraction = if (portrait) 0.6f else 0.45f),
            contentPadding = PaddingValues(bottom = Rb.safeBottom),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "hero") {
                val hero: @Composable (HeroContent) -> Unit = { if (portrait) PortraitHero(it) else Hero(it) }
                hero(HeroContent(
                    artUrl = show?.backdropUrl ?: show?.posterUrl,
                    title = title,
                    meta = listOfNotNull(
                        listed?.channelId?.let { channelNames[it] },
                        show?.genres?.firstOrNull()?.genreLabel(),
                    ).joinToString(" · ").ifBlank { null },
                    synopsis = show?.synopsis,
                    playTarget = playTarget,
                    pinned = pinned,
                    state = state,
                    onPlay = { target -> play(target) },
                    onPin = { scope.launch { pinned = catalog.toggleFavorite(programmeId) } },
                ))
            }
            item(key = "seasons") {
                val seasonList = seasons.orEmpty()
                val chosen = seasonList.firstOrNull { it.id == state.selectedSeason }
                SeasonLine(
                    // A single Épisode has its own menu: a film needs no second one.
                    menu = chosen?.takeIf { LocalMobile.current && (seasonList.size > 1 || list.orEmpty().size > 1) },
                    name = chosen?.let { seasonName(it, title) }.orEmpty(),
                    onMenu = { seasonMenu = it.id },
                ) { modifier ->
                    if (seasonList.size > 1) {
                        SeasonPills(
                            seasons = seasonList,
                            selected = state.selectedSeason,
                            watched = view?.watchedSeasons.orEmpty(),
                            requester = { state.requester(seasonKey(it)) },
                            modifier = modifier,
                            onOptions = {
                                state.selectedSeason = it
                                seasonMenu = it
                            },
                            onSelect = {
                                // Another Saison chosen while a menu waited for its own: that menu is off.
                                seasonMenu = null
                                state.selectedSeason = it
                            },
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.episodes_title),
                            style = RbType.railTitle,
                            color = Rb.text,
                            modifier = modifier.padding(start = Rb.contentStart, top = 8.dp),
                        )
                    }
                }
            }
            when {
                failed -> item(key = "error") {
                    LoadError(state.requester(KEY_RETRY)) {
                        // Park focus on Épingler (always on screen) while the
                        // error row is replaced by skeletons, then restore.
                        runCatching { state.requester(KEY_PIN).requestFocus() }
                        state.focusedKey = null
                        restorePending = true
                        attempt++
                    }
                }
                list == null -> items(3) { EpisodeSkeleton() }
                list.isEmpty() -> item(key = "empty") {
                    Text(
                        // A Chaîne listing recent Programmes only (Arte): nothing left means gone for good.
                        text = stringResource(if (provider.listsRecentOnly) R.string.programme_gone else R.string.empty_episodes),
                        style = RbType.body,
                        color = Rb.textSecondary,
                        modifier = Modifier.padding(start = Rb.contentStart, top = 8.dp),
                    )
                }
                else -> items(list, key = { episodeKey(it) }) { episode ->
                    val row = EpisodeRowContent(
                        episode = episode,
                        progress = progress[episode.id],
                        download = downloads[episode.id.value]?.status,
                        requester = state.requester(episodeKey(episode)),
                        onFocused = { state.focusedKey = episodeKey(episode) },
                        onClick = { open(episode) },
                        onOptions = { marking = episode },
                    )
                    if (portrait) PortraitEpisodeRow(row) else EpisodeRow(row)
                }
            }
        }
        // Once the list scrolls, content fades into the ground at the top edge
        // instead of being cut mid-line (The No Pure Black Rule: ground, not #000).
        Box(
            Modifier
                .fillMaxWidth()
                .height(TOP_FADE + LocalInsets.current.statusBar)
                .graphicsLayer { alpha = fade }
                // Portrait: solid down to the foot of the back arrow.
                .background(Brush.verticalGradient(0f to Rb.ground, (if (portrait) 0.8f else 0.62f) to Rb.ground, 1f to Rb.ground.copy(alpha = 0f))),
        )
        if (portrait) ArtBackArrow(Modifier.padding(start = 12.dp, top = Rb.safeTop))
    }

    /** The element that opened a menu stays on the page: focus goes back to it once the dialog window is gone. */
    fun focusBack(key: String) {
        scope.launch {
            withFrameNanos { }
            runCatching { state.requester(key).requestFocus() }
        }
    }

    val marks = SeasonMarks.of(list.orEmpty(), progress)
    val seasonLeft = remember(list, progress, downloadItems, profile.id) {
        downloadItems?.let { DownloadRows.season(list.orEmpty(), progress, it, profile.id, ReplayboxApplication.downloadStore::isRefused) }
    }

    fun download(wanted: List<Episode>) {
        val description = ReplayboxApplication.playbackPreferences.load().audio == AudioKind.DESCRIPTION
        requests.add(
            wanted.map { episode ->
                val number = seasons.orEmpty().firstOrNull { it.id == (episode.seasonId ?: state.selectedSeason) }?.number
                DownloadRows.record(episode, programmeId, title, number, description)
            },
        )
    }
    val downloadSeason = stringResource(R.string.download_season)
    val watchSeason = stringResource(R.string.mark_season_watched)
    val unwatchSeason = stringResource(R.string.mark_season_unwatched)

    /** What the menu offers for the Saison on the page; each asks to confirm, then focus goes to [from]. */
    fun seasonActions(from: String): List<DialogAction> = listOfNotNull(
        DialogAction(downloadSeason) { seasonDownload = from }.takeIf { seasonLeft != null },
        DialogAction(watchSeason) { seasonConfirm = SeasonConfirm(watched = true, from) }.takeIf { marks.canMarkWatched },
        DialogAction(unwatchSeason) { seasonConfirm = SeasonConfirm(watched = false, from) }.takeIf { marks.canMarkUnwatched },
    )

    // Options on an Épisode row: « Marquer comme vu » / « Marquer comme non vu ».
    marking?.let { episode ->
        val watched = progress[episode.id]?.watched == true
        fun close() {
            marking = null
            focusBack(episodeKey(episode))
        }
        val removeDownload = stringResource(R.string.download_remove)
        // On the box a single Saison has no pill to hold OK on: its Épisodes' menu marks it too.
        val alone = !LocalMobile.current && seasons?.size == 1 && list.orEmpty().size > 1
        ActionDialog(
            title = episode.title,
            hint = null,
            actions = listOfNotNull(
                downloadItems?.let { downloadAction(episode, it, downloads[episode.id.value], onDownload = { download(listOf(episode)) }, ::close) },
                DialogAction(stringResource(if (watched) R.string.mark_unwatched else R.string.mark_watched)) {
                    close()
                    scope.launch {
                        if (watched) {
                            catalog.markUnwatched(episode.id)
                        } else {
                            catalog.markWatched(
                                episode.id,
                                episode.durationSeconds,
                                ProgressContext(programmeId, title, episode.title, episode.thumbnailUrl),
                            )
                        }
                    }
                },
                DialogAction(removeDownload) {
                    close()
                    ReplayboxApplication.downloads.remove(profile.id, episode.id.value)
                }.takeIf { episode.id.value in downloads },
            ) + if (alone) {
                seasonActions(episodeKey(episode)).map { action ->
                    action.copy(onClick = {
                        marking = null
                        action.onClick()
                    })
                }
            } else {
                emptyList()
            },
            onDismiss = { close() },
        )
    }

    // Options on a Saison (its pill, or the ⋮ button of a touch screen).
    val menuSeason = seasons.orEmpty().firstOrNull { it.id == seasonMenu }
    if (menuSeason != null && episodesOf == menuSeason.id && !list.isNullOrEmpty()) {
        val from = seasonKey(menuSeason.id)
        ActionDialog(
            title = seasonName(menuSeason, title),
            hint = null,
            actions = seasonActions(from).map { action ->
                action.copy(onClick = {
                    seasonMenu = null
                    action.onClick()
                })
            },
            onDismiss = {
                seasonMenu = null
                focusBack(from)
            },
        )
    }

    seasonDownload?.let { from ->
        fun close() {
            seasonDownload = null
            focusBack(from)
        }
        val name = seasons.orEmpty().firstOrNull { it.id == state.selectedSeason }?.let { seasonName(it, title) } ?: title
        if (seasonLeft != null) {
            SeasonDownloadDialog(
                name,
                seasonLeft,
                onConfirm = {
                    close()
                    download(seasonLeft.episodes)
                },
                onDismiss = { close() },
            )
        } else {
            // Watched elsewhere meanwhile: nothing left to ask for.
            LaunchedEffect(from) { close() }
        }
    }
    requests.noRoom?.let { NoRoomDialog(it, onOpenDownloads = { requests.noRoom = null; onOpenDownloads() }) { requests.noRoom = null } }

    seasonConfirm?.let { confirm ->
        val name = seasons.orEmpty().firstOrNull { it.id == state.selectedSeason }?.let { seasonName(it, title) } ?: title
        val count = if (confirm.watched) marks.toWatch else marks.toForget
        fun close() {
            seasonConfirm = null
            focusBack(confirm.from)
        }
        ActionDialog(
            title = stringResource(if (confirm.watched) R.string.season_watched_title else R.string.season_unwatched_title, name),
            hint = pluralStringResource(if (confirm.watched) R.plurals.season_watched_hint else R.plurals.season_unwatched_hint, count, count),
            actions = listOf(
                DialogAction(stringResource(if (confirm.watched) R.string.season_watched_confirm else R.string.season_unwatched_confirm)) {
                    val listedNow = list.orEmpty()
                    close()
                    scope.launch {
                        if (confirm.watched) catalog.markSeasonWatched(listedNow, programmeId, title) else catalog.markSeasonUnwatched(listedNow)
                    }
                },
            ),
            onDismiss = { close() },
        )
    }
}

/** « Télécharger » on an Épisode's menu, or another try once it failed ([mine]); null when there is nothing to ask for. */
@Composable
private fun downloadAction(episode: Episode, items: List<DownloadItem>, mine: DownloadItem?, onDownload: () -> Unit, close: () -> Unit): DialogAction? {
    val id = episode.id.value
    if (mine != null) {
        val failure = (mine.status as? DownloadStatus.Failed)?.reason
        if (failure == null || failure == DownloadFailure.REFUSED) return null
        return DialogAction(stringResource(R.string.download_retry)) {
            close()
            ReplayboxApplication.downloads.retry(id)
        }
    }
    if (!DownloadOffer.allowed(id) || ReplayboxApplication.downloadStore.isRefused(id)) return null
    // Already here for another Profile: nothing more to download, no size to tell.
    val size = if (items.any { it.record.episodeId == id && it.status !is DownloadStatus.Failed }) null else DownloadSizes.estimate(id, episode.durationSeconds)
    return DialogAction(size?.let { stringResource(R.string.download_sized, sizeText(it)) } ?: stringResource(R.string.download_confirm)) {
        close()
        onDownload()
    }
}

/** Top fade: solid over the 27 dp safe inset plus one cut line (~40 dp), then
 * dissolving before the first heading (~70 dp) so nothing legible is dimmed. */
private val TOP_FADE = 64.dp

private const val KEY_RETRY = "show:retry"

/**
 * Where focus lands once the page is ready: Réessayer first on an error,
 * else the remembered key (an Épisode or a hero action), the play action,
 * then Épingler (always present). Unavailable keys are skipped by the caller.
 */
internal fun showFocusCandidates(focusedKey: String?, failed: Boolean): List<String> =
    if (failed) {
        listOf(KEY_RETRY, KEY_PIN)
    } else {
        listOfNotNull(focusedKey, KEY_PLAY, KEY_PIN).distinct()
    }

/** What the hero shows, whatever its layout. */
private class HeroContent(
    /** Portrait draws it in the hero; elsewhere it is the page's backdrop. */
    val artUrl: String?,
    val title: String,
    val meta: String?,
    val synopsis: String?,
    val playTarget: PlayTarget?,
    val pinned: Boolean,
    val state: ShowUiState,
    val onPlay: (PlayTarget) -> Unit,
    val onPin: () -> Unit,
)

/** Height of the portrait hero's key art, status bar included. */
private val HERO_ART = 270.dp

/** Scrolled by this much, the hero's title comes to the back arrow. */
private val HERO_TEXT = 90.dp

/** The hero on a phone held upright (DESIGN.md « Portrait (mobile) »): title on the key art, the rest below. */
@Composable
private fun PortraitHero(content: HeroContent) {
    with(content) {
        Column(Modifier.fillMaxWidth()) {
            KeyArtHeader(artUrl, HERO_ART) {
                Text(title, style = RbType.display, color = Rb.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                meta?.let {
                    Text(
                        it,
                        style = RbType.bodyStrong,
                        color = Rb.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            Column(Modifier.padding(horizontal = Rb.safeHorizontal)) {
                synopsis?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it,
                        style = RbType.body,
                        color = Rb.textSecondary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (playTarget != null) {
                        val play = stringResource(if (playTarget is PlayTarget.Resume) R.string.action_resume else R.string.action_play)
                        PanelButton(
                            label = play,
                            icon = Icons.Filled.PlayArrow,
                            requester = state.requester(KEY_PLAY),
                            onFocused = { state.focusedKey = KEY_PLAY },
                            modifier = Modifier.weight(labelWeight(play, icon = true)),
                            primary = true,
                            onClick = { onPlay(playTarget) },
                        )
                    }
                    val pin = stringResource(if (pinned) R.string.pin_remove else R.string.pin_add)
                    PanelButton(
                        label = pin,
                        icon = null,
                        requester = state.requester(KEY_PIN),
                        onFocused = { state.focusedKey = KEY_PIN },
                        modifier = Modifier.weight(labelWeight(pin)),
                        onClick = onPin,
                    )
                }
                PlayTargetLine(playTarget)
            }
        }
    }
}

@Composable
private fun Hero(content: HeroContent) {
    with(content) {
        Column(
            Modifier
                .padding(start = Rb.contentStart, top = Rb.safeTop + 8.dp, end = Rb.safeHorizontal)
                .textWidth(540.dp),
        ) {
            var compact by remember(title) { mutableStateOf(false) }
            Text(
                text = title,
                style = if (compact) RbType.displayCompact else RbType.display,
                color = Rb.text,
                maxLines = if (compact) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!compact && it.hasVisualOverflow) compact = true },
            )
            meta?.let {
                Text(
                    it,
                    style = RbType.bodyStrong,
                    color = Rb.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            synopsis?.takeIf { it.isNotBlank() }?.let {
                Text(
                    it,
                    style = RbType.body,
                    color = Rb.textSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            Row(
                modifier = Modifier.padding(top = 16.dp).mobileHorizontalScroll(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (playTarget != null) {
                    PanelButton(
                        label = stringResource(if (playTarget is PlayTarget.Resume) R.string.action_resume else R.string.action_play),
                        icon = Icons.Filled.PlayArrow,
                        requester = state.requester(KEY_PLAY),
                        onFocused = { state.focusedKey = KEY_PLAY },
                        onClick = { onPlay(playTarget) },
                    )
                }
                PanelButton(
                    label = stringResource(if (pinned) R.string.pin_remove else R.string.pin_add),
                    icon = null,
                    requester = state.requester(KEY_PIN),
                    onFocused = { state.focusedKey = KEY_PIN },
                    onClick = onPin,
                )
            }
            PlayTargetLine(playTarget)
        }
    }
}

/** Names what the play action plays, so the button never hides its target. */
@Composable
private fun PlayTargetLine(target: PlayTarget?) {
    when (target) {
        null -> Unit
        is PlayTarget.Resume -> {
            val item = target.item
            Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                item.watchedRatio?.let { ProgressBar(it, width = if (isPortraitLayout) 96.dp else 120.dp, modifier = Modifier.padding(end = 12.dp)) }
                Text(
                    text = listOfNotNull(item.episodeTitle.ifBlank { null }, remainingText(item.remainingSeconds))
                        .joinToString(" · "),
                    style = RbType.meta,
                    color = Rb.text,
                    // The time left is at the end of the line: a phone's width would cut it.
                    maxLines = if (isPortraitLayout) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        is PlayTarget.Start -> Text(
            text = shortEpisodeLabel(target.seasonNumber, target.episode.number, target.episode.title),
            style = RbType.meta,
            color = Rb.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 14.dp),
        )
    }
}

/**
 * The Saisons' line: [content], and at its fixed right end, on a touch screen, the ⋮ button of the
 * Saison shown ([menu]; null without one, and on the box, where holding OK on a pill does it).
 */
@Composable
private fun SeasonLine(menu: Season?, name: String, onMenu: (Season) -> Unit, content: @Composable (Modifier) -> Unit) {
    if (menu == null) {
        content(Modifier)
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            content(Modifier.weight(1f))
            CircleButton(
                Icons.Filled.MoreVert,
                EpisodeLabels.real(menu.number)?.let { stringResource(R.string.season_options, it) } ?: stringResource(R.string.episode_options, name),
                { onMenu(menu) },
                // Above the ⋮ of the rows, whose landscape plate has its own inset.
                Modifier.padding(start = 4.dp, end = Rb.safeHorizontal - 12.dp + if (isPortraitLayout) 0.dp else ROW_INSET),
                plate = Color.Transparent,
                tint = Rb.textSecondary,
            )
        }
    }
}

@Composable
private fun SeasonPills(
    seasons: List<Season>,
    selected: SeasonId?,
    watched: Set<SeasonId>,
    requester: (SeasonId) -> FocusRequester,
    modifier: Modifier,
    onOptions: (SeasonId) -> Unit,
    onSelect: (SeasonId) -> Unit,
) {
    val pills = rememberTvLazyListState()
    TvLazyRow(
        state = pills,
        modifier = modifier.touchScroll(pills, Orientation.Horizontal),
        contentPadding = PaddingValues(start = Rb.contentStart, end = Rb.safeHorizontal, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(if (isPortraitLayout) 0.dp else 12.dp),
    ) {
        items(seasons, key = { it.id.value }) { season ->
            SeasonPill(
                season.title,
                season.id == selected,
                season.id in watched,
                requester(season.id),
                onOptions = { onOptions(season.id) },
            ) { onSelect(season.id) }
        }
    }
}

/** A Saison pill; [watched] (every Épisode watched) adds a check before the label: shape, not colour. */
@Composable
private fun SeasonPill(
    label: String,
    selected: Boolean,
    watched: Boolean,
    requester: FocusRequester,
    onOptions: () -> Unit,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) Rb.BUTTON_FOCUS_SCALE else 1f, tween(Rb.FOCUS_MS), label = "season")
    val background = when {
        focused -> Rb.focus
        selected -> Rb.surfaceRaised
        else -> null
    }
    val color = when {
        focused -> Rb.onFocus
        selected -> Rb.text
        else -> Rb.textSecondary
    }
    Row(
        modifier = Modifier
            .scale(scale)
            .focusRequester(requester)
            .onFocusChanged { focused = it.isFocused }
            .optionsClickable(onClick = onClick, onOptions = onOptions)
            // Portrait: 48 dp to the finger around the 40 dp pill.
            .then(if (isPortraitLayout) Modifier.height(48.dp).padding(vertical = 4.dp) else Modifier)
            .then(if (background != null) Modifier.background(background, Rb.pillShape) else Modifier)
            .padding(horizontal = if (isPortraitLayout) 14.dp else 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (watched) {
            Icon(
                Icons.Filled.Check,
                contentDescription = stringResource(R.string.season_watched),
                tint = color,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(text = label, style = RbType.bodyStrong, color = color, maxLines = 1)
    }
}

/** Row thumbnail width: the Home Reprendre card grown for a list of one per line. */
internal val THUMB_WIDTH = 208.dp

/**
 * Inner inset of the focused row plate: the thumbnail stays at 104 dp while
 * its ring (1.1 lift + 3 dp gap + stroke) keeps >= 10 dp from the plate edge.
 */
internal val ROW_INSET = 32.dp

/** Ring radius (14.5 dp) plus its distance to the plate, so corners stay concentric. */
internal val ROW_SHAPE = RoundedCornerShape(26.dp)

/** What an Épisode row shows and does, whatever its layout. */
private class EpisodeRowContent(
    val episode: Episode,
    val progress: EpisodeProgress?,
    /** Its Téléchargement for this Profile. */
    val download: DownloadStatus?,
    val requester: FocusRequester,
    val onFocused: () -> Unit,
    val onClick: () -> Unit,
    val onOptions: () -> Unit,
)

/** Row thumbnail in portrait, beside the title and the date. */
internal val PORTRAIT_THUMB_WIDTH = 144.dp

/**
 * An Épisode on a phone held upright (DESIGN.md « Portrait (mobile) »): the thumbnail beside its
 * title and date, the ⋮ button that opens what MENU or a long press opens, the synopsis below.
 */
@Composable
private fun PortraitEpisodeRow(row: EpisodeRowContent) {
    with(row) {
        var focused by remember { mutableStateOf(false) }
        Column(
            Modifier
                .fillMaxWidth()
                .focusRequester(requester)
                .onFocusChanged {
                    focused = it.isFocused
                    if (it.isFocused) onFocused()
                }
                .optionsClickable(onClick = onClick, onOptions = onOptions)
                .then(if (focused) Modifier.background(Rb.surfaceRaised) else Modifier)
                .padding(horizontal = Rb.safeHorizontal, vertical = 6.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.width(PORTRAIT_THUMB_WIDTH).aspectRatio(16f / 9f).cardFocus(focused).background(Rb.surface)) {
                    EpisodeThumbnail(episode, progress, PORTRAIT_THUMB_WIDTH)
                }
                Column(Modifier.weight(1f)) {
                    Text(episode.title, style = RbType.bodyStrong, color = Rb.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    PortraitEpisodeMeta(episode, progress, rowFocused = focused, download)
                }
                CircleButton(
                    Icons.Filled.MoreVert,
                    stringResource(R.string.episode_options, episode.title),
                    onOptions,
                    // Its glyph near the margin, on the title's first line.
                    Modifier.offset(x = 12.dp, y = (-12).dp),
                    plate = Color.Transparent,
                    tint = Rb.textSecondary,
                )
            }
            episode.synopsis?.takeIf { it.isNotBlank() }?.let {
                Text(
                    it,
                    style = RbType.meta,
                    color = Rb.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

/** [EpisodeMeta] on as many lines as the narrow column needs. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PortraitEpisodeMeta(episode: Episode, progress: EpisodeProgress?, rowFocused: Boolean, download: DownloadStatus? = null) {
    val line = episodeMetaLine(episode, progress, withRemaining = download == null)
    val watched = progress?.watched == true
    val badge = rowBadge(episode, progress, Instant.now())
    FlowRow(Modifier.padding(top = 2.dp)) {
        if (line.isNotEmpty()) Text(if (watched) "$line · " else line, style = RbType.meta, color = Rb.textSecondary)
        if (watched) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = Rb.textSecondary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.episode_watched), style = RbType.meta, color = Rb.textSecondary)
            }
        }
    }
    download?.let { DownloadMark(it, remainingOf(progress), Modifier.padding(top = 2.dp)) }
    badge?.let { FreshnessPill(it, modifier = Modifier.padding(top = 4.dp), onRaised = rowFocused) }
}

/** The art of an Épisode row and its Progression: amber, or a full Mist bar once watched. */
@Composable
internal fun BoxScope.EpisodeThumbnail(episode: Episode, progress: EpisodeProgress?, width: Dp) {
    Artwork(url = episode.thumbnailUrl, fallback = episode.title)
    val ratio = when {
        progress == null -> null
        progress.watched -> 1f
        else -> progress.watchedRatio
    }
    ratio?.let {
        ProgressBar(
            ratio = it,
            width = width,
            modifier = Modifier.align(Alignment.BottomStart),
            fill = if (progress?.watched == true) Rb.textSecondary else Rb.accent,
        )
    }
}

@Composable
private fun EpisodeRow(row: EpisodeRowContent) {
    with(row) {
        var focused by remember { mutableStateOf(false) }
        val scale = focusScale(focused)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = Rb.contentStart - ROW_INSET, end = Rb.safeHorizontal)
                .focusRequester(requester)
                .onFocusChanged {
                    focused = it.isFocused
                    if (it.isFocused) onFocused()
                }
                .optionsClickable(onClick = onClick, onOptions = onOptions)
                .then(if (focused) Modifier.background(Rb.surfaceRaised, ROW_SHAPE) else Modifier)
                .padding(horizontal = ROW_INSET, vertical = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(ROW_INSET),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .width(THUMB_WIDTH)
                    .scale(scale)
                    .aspectRatio(16f / 9f)
                    .cardFocus(focused)
                    .background(Rb.surface),
            ) {
                EpisodeThumbnail(episode, progress, THUMB_WIDTH)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    episode.title,
                    style = RbType.bodyStrong,
                    color = Rb.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                EpisodeMeta(episode, progress, rowFocused = focused, download)
                episode.synopsis?.takeIf { it.isNotBlank() }?.let {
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
            if (LocalMobile.current) {
                CircleButton(
                    Icons.Filled.MoreVert,
                    stringResource(R.string.episode_options, episode.title),
                    onOptions,
                    // Its glyph near the plate's edge, as the thumbnail is on the other side.
                    Modifier.offset(x = 12.dp),
                    plate = Color.Transparent,
                    tint = Rb.textSecondary,
                )
            }
        }
    }
}

/**
 * "02/11/2026 · 3 min", then the Progression in words (remaining time, or ✓ Vu),
 * then the freshness pill when the Épisode has one (never on a watched row).
 */
@Composable
private fun EpisodeMeta(episode: Episode, progress: EpisodeProgress?, rowFocused: Boolean, download: DownloadStatus?) {
    val line = episodeMetaLine(episode, progress, withRemaining = download == null)
    val badge = rowBadge(episode, progress, Instant.now())
    if (line.isEmpty() && progress?.watched != true && badge == null && download == null) return
    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(line, style = RbType.meta, color = Rb.textSecondary, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
        if (progress?.watched == true) {
            if (line.isNotEmpty()) Text(" · ", style = RbType.meta, color = Rb.textSecondary)
            Icon(Icons.Filled.Check, contentDescription = null, tint = Rb.textSecondary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text(stringResource(R.string.episode_watched), style = RbType.meta, color = Rb.textSecondary)
        }
        download?.let { DownloadMark(it, remainingOf(progress), Modifier.padding(start = if (line.isEmpty()) 0.dp else 12.dp)) }
        badge?.let {
            // The focused row plate is Raised Slate: the pill steps down to Slate Surface there.
            FreshnessPill(it, modifier = Modifier.padding(start = if (line.isEmpty()) 0.dp else 12.dp), onRaised = rowFocused)
        }
    }
}

/** « 02/11/2026 · 3 min · 34 min restantes »: what is known of the date, duration and time left (the Téléchargement's line has it otherwise). */
@Composable
private fun episodeMetaLine(episode: Episode, progress: EpisodeProgress?, withRemaining: Boolean = true): String = listOfNotNull(
    episode.broadcastDate,
    episode.durationSeconds?.let { stringResource(R.string.duration_minutes, (it + 59) / 60) },
    if (withRemaining) remainingOf(progress) else null,
).joinToString(" · ")

@Composable
private fun remainingOf(progress: EpisodeProgress?): String? = if (progress != null && !progress.watched) remainingText(progress.remainingSeconds) else null

@Composable
private fun EpisodeSkeleton() {
    Row(
        Modifier.padding(start = Rb.contentStart, top = 14.dp, bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(GUTTER),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(if (isPortraitLayout) PORTRAIT_THUMB_WIDTH else THUMB_WIDTH).aspectRatio(16f / 9f).background(Rb.surface, Rb.cardShape))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.width(320.dp).height(18.dp).background(Rb.surface, Rb.pillShape))
            Box(Modifier.width(180.dp).height(16.dp).background(Rb.surface, Rb.pillShape))
        }
    }
}

@Composable
private fun LoadError(requester: FocusRequester, onRetry: () -> Unit) {
    Column(Modifier.padding(start = Rb.contentStart, top = 8.dp)) {
        Text(stringResource(R.string.show_load_error), style = RbType.body, color = Rb.text)
        Box(Modifier.padding(top = 16.dp)) {
            PanelButton(
                label = stringResource(R.string.retry),
                icon = Icons.Filled.Refresh,
                requester = requester,
                onClick = onRetry,
            )
        }
    }
}
