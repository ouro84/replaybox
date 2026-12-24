package com.replaybox.app.ui

import androidx.compose.ui.unit.coerceAtLeast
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
import com.replaybox.core.data.HeroTarget
import com.replaybox.core.data.ProgrammeView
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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
) {
    val provider = Providers.resolveShow(showId.value)
    val catalog = Providers.catalog
    val channelIds = remember { Providers.all.map { it.channel.id } }
    val channelNames = remember { Providers.all.associate { it.channel.id to it.channel.name } }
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
    var marking by remember { mutableStateOf<Episode?>(null) }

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
        // A Programme without Saisons lists its Épisodes under a null Saison.
        val loadedSeasons = seasons ?: return@LaunchedEffect
        if (loadedSeasons.isNotEmpty() && state.selectedSeason == null) return@LaunchedEffect
        episodes = null
        failed = false
        try {
            val loaded = provider.episodes(state.selectedSeason)
            // Progression first, then the rows: they never paint without bars.
            progress = catalog.episodeProgress(loaded.map { it.id })
            episodes = loaded
        } catch (e: CancellationException) {
            // Superseded by another Saison: not an error.
            throw e
        } catch (e: Exception) {
            failed = true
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
    val scrolled = state.list.firstVisibleItemIndex > 0 || state.list.firstVisibleItemScrollOffset > 0
    val fade by animateFloatAsState(if (scrolled) 1f else 0f, tween(Rb.BACKDROP_MS), label = "scrolled")
    Box(Modifier.fillMaxSize()) {
        Backdrop(url = show?.backdropUrl ?: show?.posterUrl)
        // Rows scroll over the art: sink it under 92 % ground (Contrast Floor Rule).
        Box(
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
            pivotOffsets = PivotOffsets(parentFraction = 0.45f),
            contentPadding = PaddingValues(bottom = Rb.safeBottom),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "hero") {
                Hero(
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
                )
            }
            item(key = "seasons") {
                val seasonList = seasons.orEmpty()
                if (seasonList.size > 1) {
                    SeasonPills(seasonList, state.selectedSeason, view?.watchedSeasons.orEmpty()) { state.selectedSeason = it }
                } else {
                    Text(
                        text = stringResource(R.string.episodes_title),
                        style = RbType.railTitle,
                        color = Rb.text,
                        modifier = Modifier.padding(start = Rb.contentStart, top = 8.dp),
                    )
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
                    EpisodeRow(
                        episode = episode,
                        progress = progress[episode.id],
                        requester = state.requester(episodeKey(episode)),
                        onFocused = { state.focusedKey = episodeKey(episode) },
                        onClick = { open(episode) },
                        onOptions = { marking = episode },
                    )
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
                .background(Brush.verticalGradient(0f to Rb.ground, 0.62f to Rb.ground, 1f to Rb.ground.copy(alpha = 0f))),
        )
        if (isPortraitLayout) ArtBackArrow(Modifier.padding(start = 12.dp, top = Rb.safeTop))
    }

    // Options key on an Épisode row: « Marquer comme vu » / « Marquer comme non vu ».
    marking?.let { episode ->
        val watched = progress[episode.id]?.watched == true
        fun close() {
            marking = null
            // The row stays listed: give focus back to it once the dialog window is gone.
            scope.launch {
                withFrameNanos { }
                runCatching { state.requester(episodeKey(episode)).requestFocus() }
            }
        }
        ActionDialog(
            title = episode.title,
            hint = null,
            actions = listOf(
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
            ),
            onDismiss = { close() },
        )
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

@Composable
private fun Hero(
    title: String,
    meta: String?,
    synopsis: String?,
    playTarget: PlayTarget?,
    pinned: Boolean,
    state: ShowUiState,
    onPlay: (PlayTarget) -> Unit,
    onPin: () -> Unit,
) {
    Column(
        Modifier
            // Portrait: under the back arrow, on the key art.
            .padding(start = Rb.contentStart, top = Rb.safeTop + if (isPortraitLayout) 56.dp else 8.dp, end = Rb.safeHorizontal)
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

/** Names what the play action plays, so the button never hides its target. */
@Composable
private fun PlayTargetLine(target: PlayTarget?) {
    when (target) {
        null -> Unit
        is PlayTarget.Resume -> {
            val item = target.item
            Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                item.watchedRatio?.let { ProgressBar(it, width = 120.dp, modifier = Modifier.padding(end = 12.dp)) }
                Text(
                    text = listOfNotNull(item.episodeTitle.ifBlank { null }, remainingText(item.remainingSeconds))
                        .joinToString(" · "),
                    style = RbType.meta,
                    color = Rb.text,
                    maxLines = 1,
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

@Composable
private fun SeasonPills(
    seasons: List<Season>,
    selected: SeasonId?,
    watched: Set<SeasonId>,
    onSelect: (SeasonId) -> Unit,
) {
    val pills = rememberTvLazyListState()
    TvLazyRow(
        state = pills,
        modifier = Modifier.touchScroll(pills, Orientation.Horizontal),
        contentPadding = PaddingValues(start = Rb.contentStart, end = Rb.safeHorizontal, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(seasons, key = { it.id.value }) { season ->
            SeasonPill(season.title, season.id == selected, season.id in watched) { onSelect(season.id) }
        }
    }
}

/** A Saison pill; [watched] (every Épisode watched) adds a check before the label: shape, not colour. */
@Composable
private fun SeasonPill(label: String, selected: Boolean, watched: Boolean, onClick: () -> Unit) {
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
            .onFocusChanged { focused = it.isFocused }
            .tvClickable(onClick)
            .then(if (background != null) Modifier.background(background, Rb.pillShape) else Modifier)
            .padding(horizontal = 20.dp, vertical = 8.dp),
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
private val THUMB_WIDTH = 208.dp

/**
 * Inner inset of the focused row plate: the thumbnail stays at 104 dp while
 * its ring (1.1 lift + 3 dp gap + stroke) keeps >= 10 dp from the plate edge.
 */
private val ROW_INSET = 32.dp

/** Ring radius (14.5 dp) plus its distance to the plate, so corners stay concentric. */
private val ROW_SHAPE = RoundedCornerShape(26.dp)

@Composable
private fun EpisodeRow(
    episode: Episode,
    progress: EpisodeProgress?,
    requester: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    onOptions: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale = focusScale(focused)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (Rb.contentStart - ROW_INSET).coerceAtLeast(0.dp), end = Rb.safeHorizontal)
            .focusRequester(requester)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            // The remote's Options key, as on a Reprendre card (HomeScreen).
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.keyCode == NativeKeyEvent.KEYCODE_MENU) {
                    onOptions()
                    true
                } else {
                    false
                }
            }
            .tvClickable(onLongClick = onOptions.takeIf { LocalMobile.current }, onClick = onClick)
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
            Artwork(url = episode.thumbnailUrl, fallback = episode.title)
            val ratio = when {
                progress == null -> null
                progress.watched -> 1f
                else -> progress.watchedRatio
            }
            ratio?.let {
                ProgressBar(
                    ratio = it,
                    width = THUMB_WIDTH,
                    modifier = Modifier.align(Alignment.BottomStart),
                    fill = if (progress?.watched == true) Rb.textSecondary else Rb.accent,
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                episode.title,
                style = RbType.bodyStrong,
                color = Rb.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            EpisodeMeta(episode, progress, rowFocused = focused)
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
    }
}

/**
 * "02/11/2026 · 3 min", then the Progression in words (remaining time, or ✓ Vu),
 * then the freshness pill when the Épisode has one (never on a watched row).
 */
@Composable
private fun EpisodeMeta(episode: Episode, progress: EpisodeProgress?, rowFocused: Boolean) {
    val base = listOfNotNull(
        episode.broadcastDate,
        episode.durationSeconds?.let { stringResource(R.string.duration_minutes, (it + 59) / 60) },
    )
    val remaining = if (progress != null && !progress.watched) remainingText(progress.remainingSeconds) else null
    val line = (base + listOfNotNull(remaining)).joinToString(" · ")
    val badge = rowBadge(episode, progress, Instant.now())
    if (line.isEmpty() && progress?.watched != true && badge == null) return
    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(line, style = RbType.meta, color = Rb.textSecondary, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
        if (progress?.watched == true) {
            if (line.isNotEmpty()) Text(" · ", style = RbType.meta, color = Rb.textSecondary)
            Icon(Icons.Filled.Check, contentDescription = null, tint = Rb.textSecondary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text(stringResource(R.string.episode_watched), style = RbType.meta, color = Rb.textSecondary)
        }
        badge?.let {
            // The focused row plate is Raised Slate: the pill steps down to Slate Surface there.
            FreshnessPill(it, modifier = Modifier.padding(start = if (line.isEmpty()) 0.dp else 12.dp), onRaised = rowFocused)
        }
    }
}

@Composable
private fun EpisodeSkeleton() {
    Row(
        Modifier.padding(start = Rb.contentStart, top = 14.dp, bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(GUTTER),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(THUMB_WIDTH).aspectRatio(16f / 9f).background(Rb.surface, Rb.cardShape))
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
