package com.replaybox.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.materialIcon
import androidx.compose.material.icons.materialPath
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.replaybox.R
import com.replaybox.app.download.DownloadStatus
import com.replaybox.core.data.CatalogStore
import com.replaybox.core.data.SeasonEpisodes
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.EpisodeProgress
import com.replaybox.core.model.ShowId
import com.replaybox.provider.api.Provider
import kotlinx.coroutines.CancellationException

// The players on a phone or tablet held upright (DESIGN.md « Portrait (mobile) », Lecteur): the video
// at the top, what the landscape player draws over it below, then a list that scrolls under it.

/**
 * The player's one tree, [framed] or not: the [video] keeps its place in it, so a rotation or
 * « Plein écran » never rebuilds the surface and playback goes on. Framed, the video is 16:9 under
 * the status bar and [below] takes the rest; otherwise it fills the window, its overlays inside.
 */
@Composable
internal fun PlayerFrame(framed: Boolean, video: @Composable BoxScope.() -> Unit, below: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Box(
            if (framed) {
                Modifier.padding(top = LocalInsets.current.statusBar).fillMaxWidth().aspectRatio(16f / 9f).clipToBounds()
            } else {
                Modifier.weight(1f).fillMaxWidth()
            },
            content = video,
        )
        if (framed) Box(Modifier.weight(1f).fillMaxWidth()) { below() }
    }
}

/** The way out, « Réduire la vidéo » and « Plein écran », on the framed video. */
@Composable
internal fun BoxScope.FrameButtons(onBack: () -> Unit, onFullScreen: (() -> Unit)?, onReduce: (() -> Unit)? = null) {
    CircleButton(Icons.Filled.ArrowBack, stringResource(R.string.back), onBack, Modifier.align(Alignment.TopStart).padding(8.dp))
    if (onReduce != null) {
        CircleButton(ReduceIcon, stringResource(R.string.player_reduce), onReduce, Modifier.align(Alignment.TopEnd).padding(8.dp))
    }
    if (onFullScreen != null) {
        CircleButton(FullScreenIcon, stringResource(R.string.player_full_screen), onFullScreen, Modifier.align(Alignment.BottomEnd).padding(8.dp))
    }
}

/**
 * Under the video: [top] stays in place and [list] scrolls below it. In a window too short for both
 * (split screen) they scroll together; the video never does.
 */
@Composable
internal fun PlayerBelow(
    state: LazyListState,
    top: @Composable ColumnScope.() -> Unit,
    /** What [top] holds beyond the header and the controls. */
    extra: Dp = 0.dp,
    list: LazyListScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val pinned = maxHeight >= PINNED_MIN_HEIGHT + extra
        val topBlock: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().padding(start = Rb.safeHorizontal, end = Rb.safeHorizontal, top = 14.dp), content = top)
        }
        Column(Modifier.fillMaxSize()) {
            if (pinned) topBlock()
            LazyColumn(
                state = state,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(bottom = Rb.safeBottom),
            ) {
                if (!pinned) item(key = "top") { topBlock() }
                list()
            }
        }
    }
}

/** Controls (about 230 dp) and two rows of the list. */
private val PINNED_MIN_HEIGHT = 380.dp

/** The Programme's title over « S4 E16 · Compagnon ». */
@Composable
internal fun FrameTitle(title: String, line: String?) {
    Text(
        title,
        style = RbType.railTitle,
        color = Rb.text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.semantics { heading() },
    )
    if (!line.isNullOrBlank() && line != title) {
        Text(line, style = RbType.meta, color = Rb.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** One button of a framed control row; [icon] only where it tells a state. */
internal class FrameControl(val label: String, val icon: ImageVector? = null, val onClick: () -> Unit)

/**
 * The framed controls, buttons of equal width: these [rows] on a phone; on a tablet a single one, or
 * two when it would hold more than five. [enabled] false (the Flux on its way) keeps their place.
 */
@Composable
internal fun FrameControlRows(rows: List<List<FrameControl>>, enabled: Boolean = true) {
    val shown = if (isPortraitLayout) rows.filter { it.isNotEmpty() } else rows.flatten().let { all -> all.chunked(if (all.size > 5) 3 else 5) }
    Column(
        Modifier.padding(top = 4.dp).alpha(if (enabled) 1f else 0.4f),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (row in shown) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (control in row) {
                    PanelButton(
                        label = control.label,
                        icon = control.icon,
                        requester = remember { FocusRequester() },
                        modifier = Modifier.weight(1f),
                        cell = true,
                        // « Recommencer » in a third of a 360 dp phone.
                        inset = 4.dp,
                        onClick = { if (enabled) control.onClick() },
                    )
                }
            }
        }
    }
}

/** The landscape player's touch timeline between its clocks; the playhead is read here alone, twice a second. */
@Composable
internal fun FrameTimeline(
    positionMs: () -> Long,
    durationMs: () -> Long,
    enabled: Boolean,
    onSeekTo: (Long) -> Unit,
    onScrubbing: (Boolean) -> Unit,
) {
    ScrubTimeline(
        positionMs = positionMs(),
        durationMs = durationMs(),
        touch = 48.dp,
        onSeekTo = onSeekTo,
        onScrubbing = onScrubbing,
        modifier = Modifier.padding(top = 4.dp).alpha(if (enabled) 1f else 0.4f),
    )
}

/** −10 s, +10 s, Recommencer, then Sous-titres (when the Flux has some) and Options. */
@Composable
internal fun EpisodeFrameControls(
    subtitlesOn: Boolean?,
    enabled: Boolean,
    onSeekBack: () -> Unit,
    onSeekForward: () -> Unit,
    onRestart: () -> Unit,
    onToggleSubtitles: () -> Unit,
    onOptions: () -> Unit,
) {
    FrameControlRows(
        rows = listOf(
            listOf(
                FrameControl(stringResource(R.string.control_back10), onClick = onSeekBack),
                FrameControl(stringResource(R.string.control_fwd10), onClick = onSeekForward),
                FrameControl(stringResource(R.string.control_restart), onClick = onRestart),
            ),
            listOfNotNull(
                subtitlesOn?.let {
                    // State by shape, not color: check when on, cross when off.
                    FrameControl(stringResource(R.string.subtitle_toggle), if (it) Icons.Filled.Check else Icons.Filled.Close, onToggleSubtitles)
                },
                FrameControl(stringResource(R.string.options_title), onClick = onOptions),
            ),
        ),
        enabled = enabled,
    )
}

/** Two choices under a question, in place of the controls: the first plays, in white. */
@Composable
internal fun FrameChoice(play: String, onPlay: () -> Unit, other: String, onOther: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PanelButton(
            label = play,
            icon = Icons.Filled.PlayArrow,
            requester = remember { FocusRequester() },
            modifier = Modifier.weight(1f),
            primary = true,
            cell = true,
            onClick = onPlay,
        )
        PanelButton(other, icon = null, requester = remember { FocusRequester() }, modifier = Modifier.weight(1f), cell = true, onClick = onOther)
    }
}

/**
 * Options under the framed video, in place of the controls and the list: each setting's title over
 * its choices, which scroll sideways. The video stays in sight while a choice applies.
 */
@Composable
internal fun FrameOptions(rows: List<OptionRow>, onClose: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 6.dp, bottom = Rb.safeBottom),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(Modifier.padding(start = Rb.safeHorizontal, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.options_title),
                style = RbType.railTitle,
                color = Rb.text,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            CircleButton(Icons.Filled.Close, stringResource(R.string.close), onClose, plate = Color.Transparent)
        }
        for (row in rows) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(row.title, style = RbType.bodyStrong, color = Rb.textSecondary, modifier = Modifier.padding(horizontal = Rb.safeHorizontal))
                Row(
                    Modifier.mobileHorizontalScroll().padding(horizontal = Rb.safeHorizontal),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (chip in row.chips) {
                        PanelButton(
                            label = chip.label,
                            icon = if (chip.selected) Icons.Filled.Check else null,
                            requester = remember(row.title, chip.label) { FocusRequester() },
                            cell = true,
                            onClick = chip.onSelect,
                        )
                    }
                }
            }
        }
    }
}

/** The Saison being played, for the list under the video; [progress] follows the store. */
internal class SeasonList(val season: SeasonEpisodes, val progress: Map<EpisodeId, EpisodeProgress>, val playingId: EpisodeId) {
    val playing: Episode? get() = season.episodes.firstOrNull { it.id == playingId }

    companion object {
        /**
         * The list item to start on: the Saison's title, or, when the Épisode playing is further
         * down, the one before it. Item 0 is the title.
         */
        fun startItem(playingIndex: Int): Int = if (playingIndex <= 1) 0 else playingIndex
    }
}

/** Null until known, and for a Programme without Saisons. Asked only once [wanted]. */
@Composable
internal fun rememberSeasonList(
    catalog: CatalogStore,
    provider: Provider,
    showId: ShowId?,
    episodeId: EpisodeId,
    wanted: Boolean,
    listState: LazyListState,
): SeasonList? {
    var season by remember(episodeId) { mutableStateOf<SeasonEpisodes?>(null) }
    var progress by remember(episodeId) { mutableStateOf<Map<EpisodeId, EpisodeProgress>>(emptyMap()) }
    val updates by catalog.updates.collectAsState()
    LaunchedEffect(episodeId, wanted) {
        if (!wanted || showId == null || season != null) return@LaunchedEffect
        val found = try {
            catalog.seasonOf(provider, showId, episodeId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null // The list is a convenience: the video plays without it.
        } ?: return@LaunchedEffect
        progress = catalog.episodeProgress(found.episodes.map { it.id })
        season = found
        listState.scrollToItem(SeasonList.startItem(found.episodes.indexOfFirst { it.id == episodeId }))
    }
    LaunchedEffect(season, updates) {
        season?.let { shown -> progress = catalog.episodeProgress(shown.episodes.map { it.id }) }
    }
    return season?.let { shown -> SeasonList(shown, progress, episodeId) }
}

/**
 * The Épisodes of the Saison. [remaining] and [ratio] follow the playhead once [started]; before (the
 * Flux on its way or failed, « Reprendre / Débuter » asked) the row chosen says its saved Progression.
 */
internal fun LazyListScope.seasonItems(
    list: SeasonList,
    started: Boolean,
    remaining: () -> Long?,
    ratio: () -> Float?,
    onPlay: (Episode) -> Unit,
    /** Those of the current Profile, by Épisode. */
    downloads: Map<String, DownloadStatus> = emptyMap(),
) {
    item(key = "season") { ListTitle(list.season.season.title) }
    items(list.season.episodes, key = { it.id.value }) { episode ->
        val chosen = episode.id == list.playingId
        val playing = chosen && started
        val progress = list.progress[episode.id]
        PlayerListRow(
            selected = chosen,
            onClick = { if (!chosen) onPlay(episode) },
            art = {
                if (playing) {
                    Artwork(episode.thumbnailUrl, episode.title)
                    ratio()?.let { ProgressBar(it, LIST_ART_WIDTH, Modifier.align(Alignment.BottomStart)) }
                } else {
                    EpisodeThumbnail(episode, progress, LIST_ART_WIDTH)
                }
            },
        ) {
            Text(episode.title, style = RbType.bodyStrong, color = Rb.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (playing) {
                val line = listOfNotNull(stringResource(R.string.player_now_playing), remainingText(remaining())).joinToString(" · ")
                Text(line, style = RbType.meta, color = Rb.textSecondary)
            } else {
                PortraitEpisodeMeta(episode, progress, rowFocused = false, download = downloads[episode.id.value])
            }
        }
    }
}

@Composable
internal fun ListTitle(text: String) {
    Text(
        text,
        style = RbType.railTitle,
        color = Rb.text,
        modifier = Modifier
            .padding(start = Rb.safeHorizontal, end = Rb.safeHorizontal, top = 22.dp, bottom = 6.dp)
            .semantics { heading() },
    )
}

/** A row of the list under the video: [art], then its lines; [selected] sits on a raised-slate plate. */
@Composable
internal fun PlayerListRow(
    selected: Boolean,
    onClick: () -> Unit,
    art: @Composable BoxScope.() -> Unit,
    lines: @Composable ColumnScope.() -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Rb.safeHorizontal - ROW_PADDING)
            .onFocusChanged { focused = it.isFocused }
            .focusRing(focused, ROW_RADIUS)
            .clip(RoundedCornerShape(ROW_RADIUS))
            .background(if (selected) Rb.surfaceRaised else Color.Transparent)
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(ROW_PADDING),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.width(LIST_ART_WIDTH).height(LIST_ART_HEIGHT).clip(Rb.cardShape).background(if (selected) Rb.surface else Rb.surfaceRaised),
            content = art,
        )
        Column(Modifier.weight(1f), content = lines)
    }
}

internal val LIST_ART_WIDTH = 120.dp
internal val LIST_ART_HEIGHT = 68.dp
private val ROW_PADDING = 8.dp

/** Concentric with the 10 dp art, 8 dp inside, eased in as on the mockup. */
private val ROW_RADIUS = 14.dp

/** Material « Fullscreen » (filled): the extended icon set is not a dependency. */
private val FullScreenIcon: ImageVector = materialIcon(name = "Filled.Fullscreen") {
    materialPath {
        moveTo(7f, 14f)
        horizontalLineTo(5f)
        verticalLineToRelative(5f)
        horizontalLineToRelative(5f)
        verticalLineToRelative(-2f)
        horizontalLineTo(7f)
        close()
        moveTo(5f, 10f)
        horizontalLineToRelative(2f)
        verticalLineTo(7f)
        horizontalLineToRelative(3f)
        verticalLineTo(5f)
        horizontalLineTo(5f)
        close()
        moveTo(17f, 17f)
        horizontalLineToRelative(-3f)
        verticalLineToRelative(2f)
        horizontalLineToRelative(5f)
        verticalLineToRelative(-5f)
        horizontalLineToRelative(-2f)
        close()
        moveTo(14f, 5f)
        verticalLineToRelative(2f)
        horizontalLineToRelative(3f)
        verticalLineToRelative(3f)
        horizontalLineToRelative(2f)
        verticalLineTo(5f)
        close()
    }
}
