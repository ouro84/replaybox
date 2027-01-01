package com.replaybox.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.tv.foundation.lazy.list.TvLazyColumn
import androidx.tv.foundation.lazy.list.TvLazyListState
import androidx.tv.foundation.lazy.list.items
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.replaybox.R
import com.replaybox.app.ReplayboxApplication
import com.replaybox.app.download.DownloadStatus
import com.replaybox.core.download.DownloadFailure
import com.replaybox.core.download.DownloadRecord
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.EpisodeProgress
import com.replaybox.core.model.ProgressContext
import com.replaybox.core.model.ShowId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant

/** « Téléchargements » state hoisted above the back stack: Back from the player finds the same scroll. */
class DownloadsUiState {
    val list = TvLazyListState()
}

/**
 * The « Téléchargements » screen (phone and tablet): what the current Profile asked for, what is still
 * coming first. A tap plays what is here; on the others it opens the menu.
 */
@Composable
internal fun DownloadsScreen(state: DownloadsUiState, onPlay: (DownloadRecord) -> Unit) {
    val items = rememberDownloadItems()
    val profile by ReplayboxApplication.profiles.currentProfile.collectAsState()
    val catalog = Providers.catalog
    val updates by catalog.updates.collectAsState()
    val now by produceState(Instant.now()) {
        while (true) {
            delay(MINUTE_MS)
            value = Instant.now()
        }
    }
    var progress by remember { mutableStateOf<Map<EpisodeId, EpisodeProgress>?>(null) }
    val ids = items?.map { EpisodeId(it.record.episodeId) }
    LaunchedEffect(ids, updates, profile.id) { if (ids != null) progress = catalog.episodeProgress(ids) }
    val any = !ids.isNullOrEmpty()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val offline = rememberOffline()
    LaunchedEffect(any, offline) {
        // Again each time the app, or the network, comes back on this screen.
        if (any && !offline) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Twice: a network that just came may not answer yet. Those renewed are not asked again.
            repeat(2) { round ->
                if (round > 0) delay(RENEW_AGAIN_MS)
                ReplayboxApplication.downloads.renewLicences(ReplayboxApplication.playingEpisode.value)
            }
        }
    }

    // A few milliseconds, where a skeleton would only flash.
    val page = DownloadRows.page(items ?: return, profile.id, progress ?: return, now)
    val free = remember(items) { ReplayboxApplication.freeSpace() }
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf<String?>(null) }
    val portrait = isPortraitLayout

    TvLazyColumn(
        state = state.list,
        modifier = Modifier.fillMaxSize().touchScroll(state.list, Orientation.Vertical),
        contentPadding = PaddingValues(top = Rb.safeTop + 8.dp, bottom = Rb.safeBottom + 8.dp),
        verticalArrangement = Arrangement.spacedBy(if (portrait) 4.dp else 0.dp),
    ) {
        item(key = "header") {
            Column(Modifier.padding(start = Rb.contentStart, end = Rb.safeHorizontal, bottom = 12.dp)) {
                ScreenTitle(stringResource(R.string.downloads_title), root = true)
                if (page.count > 0) {
                    Text(
                        listOf(
                            pluralStringResource(R.plurals.downloads_count, page.count, page.count),
                            sizeText(page.bytes),
                            stringResource(R.string.downloads_free, sizeText(free)),
                        ).joinToString(" · "),
                        style = RbType.meta,
                        color = Rb.textSecondary,
                        modifier = Modifier.padding(top = if (portrait) 0.dp else 4.dp),
                    )
                }
            }
        }
        if (page.count == 0) item(key = "empty") { NoDownloads(free) }
        for ((title, rows) in listOf(R.string.downloads_running to page.running, R.string.downloads_ready to page.ready)) {
            // Landscape shows three rows at a time: what each says is enough.
            if (portrait && rows.isNotEmpty()) item(key = "title:$title") {
                Text(
                    stringResource(title),
                    style = RbType.railTitle,
                    color = Rb.text,
                    modifier = Modifier.padding(start = Rb.contentStart, top = 6.dp, bottom = 4.dp).semantics { heading() },
                )
            }
            items(rows, key = { it.record.episodeId }) { row ->
                val here = row.item.status == DownloadStatus.Ready
                DownloadRowView(row, onClick = { if (here) onPlay(row.record) else menu = row.record.episodeId }, onOptions = { menu = row.record.episodeId })
            }
        }
        if (page.othersBytes > 0) item(key = "others") {
            Text(
                stringResource(R.string.downloads_others, sizeText(page.othersBytes)),
                style = RbType.meta,
                color = Rb.textSecondary,
                modifier = Modifier.padding(start = Rb.contentStart, end = Rb.safeHorizontal, top = 8.dp),
            )
        }
    }

    // As it was when the menu opened: a Téléchargement that ends meanwhile must not move a button under the finger. One that left closes it.
    (page.running + page.ready).firstOrNull { it.record.episodeId == menu }?.let { row ->
        DownloadMenu(remember(menu) { row }, profile.id, scope) { menu = null }
    }
}

@Composable
private fun NoDownloads(free: Long) {
    Column(Modifier.padding(start = Rb.contentStart, end = Rb.safeHorizontal, top = 8.dp).textWidth(540.dp)) {
        Text(stringResource(R.string.downloads_empty), style = RbType.bodyStrong, color = Rb.text)
        // « ⋮ » as the button draws it: the character is too thin to be recognised.
        val (before, after) = stringResource(R.string.downloads_empty_hint).split(MORE, limit = 2)
        Text(
            buildAnnotatedString {
                append(before)
                appendInlineContent(MORE, MORE)
                append(after)
            },
            style = RbType.body,
            color = Rb.textSecondary,
            inlineContent = mapOf(
                MORE to InlineTextContent(Placeholder(1.25.em, 1.25.em, PlaceholderVerticalAlign.TextCenter)) {
                    Icon(Icons.Filled.MoreVert, contentDescription = null, tint = Rb.textSecondary, modifier = Modifier.fillMaxSize())
                },
            ),
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            stringResource(R.string.downloads_free, sizeText(free)),
            style = RbType.meta,
            color = Rb.textSecondary,
            modifier = Modifier.padding(top = 16.dp),
        )
    }
}

/** The Épisode rows of the Programme page, with the Programme's name over the Épisode's. */
@Composable
private fun DownloadRowView(row: DownloadRow, onClick: () -> Unit, onOptions: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val portrait = isPortraitLayout
    val width = if (portrait) PORTRAIT_THUMB_WIDTH else THUMB_WIDTH
    val record = row.record
    val scale = if (portrait) 1f else focusScale(focused)
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (portrait) Modifier else Modifier.padding(start = Rb.contentStart - ROW_INSET, end = Rb.safeHorizontal))
            .onFocusChanged { focused = it.isFocused }
            .optionsClickable(onClick = onClick, onOptions = onOptions)
            .then(
                when {
                    !focused -> Modifier
                    portrait -> Modifier.background(Rb.surfaceRaised)
                    else -> Modifier.background(Rb.surfaceRaised, ROW_SHAPE)
                },
            )
            .padding(horizontal = if (portrait) Rb.safeHorizontal else ROW_INSET, vertical = if (portrait) 6.dp else 12.dp),
        horizontalArrangement = Arrangement.spacedBy(if (portrait) 12.dp else ROW_INSET),
        verticalAlignment = if (portrait) Alignment.Top else Alignment.CenterVertically,
    ) {
        Box(Modifier.width(width).scale(scale).aspectRatio(16f / 9f).cardFocus(focused).background(Rb.surface)) {
            Artwork(url = record.thumbnailUrl, fallback = record.showTitle)
            val running = row.item.status as? DownloadStatus.Running
            // Amber is Progression only: what comes in is Paper White.
            (running?.let { it.percent / 100f } ?: row.watchedRatio)?.let {
                ProgressBar(it, width, Modifier.align(Alignment.BottomStart), fill = if (running != null) Rb.text else Rb.accent)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(record.showTitle, style = RbType.bodyStrong, color = Rb.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (record.episodeTitle != record.showTitle) {
                Text(
                    shortEpisodeLabel(record.seasonNumber, record.episodeNumber, record.episodeTitle),
                    style = RbType.meta,
                    color = Rb.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            DownloadLine(row, focused)
        }
        CircleButton(
            Icons.Filled.MoreVert,
            stringResource(R.string.episode_options, record.episodeTitle),
            onOptions,
            Modifier.offset(x = 12.dp, y = if (portrait) (-12).dp else 0.dp),
            plate = Color.Transparent,
            tint = Rb.textSecondary,
        )
    }
}

/** « 45 % · 600 Mo », « 640 Mo · 34 min restantes », « Échec »; then the freshness pill. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DownloadLine(row: DownloadRow, rowFocused: Boolean) {
    val size = row.size?.let { sizeText(it) }
    val status = row.item.status
    val failed = status is DownloadStatus.Failed
    val words = when {
        row.refused -> listOf(stringResource(R.string.download_refused, providerName(row.record)))
        failed -> listOf(stringResource(R.string.download_failed))
        status is DownloadStatus.Running -> listOf(stringResource(R.string.download_percent, status.percent), size)
        status == DownloadStatus.Waiting -> listOf(stringResource(R.string.download_queued), size)
        row.licenceEnded -> listOf(size, stringResource(R.string.download_needs_network))
        else -> listOf(size, remainingText(row.remainingSeconds))
    }
    FlowRow(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(words.filterNotNull().joinToString(" · "), style = RbType.meta, color = if (failed) Rb.error else Rb.textSecondary)
        row.badge?.let { FreshnessPill(it, onRaised = rowFocused) }
    }
}

private fun providerName(record: DownloadRecord): String = ProviderGroups.byId(groupOfId(record.episodeId))?.name.orEmpty()

/** [scope]: the screen's. What the menu starts goes on once it is closed. */
@Composable
private fun DownloadMenu(row: DownloadRow, profileId: String, scope: CoroutineScope, onDismiss: () -> Unit) {
    val record = row.record
    val downloads = ReplayboxApplication.downloads
    val failure = (row.item.status as? DownloadStatus.Failed)?.reason
    fun action(label: String, run: () -> Unit) = DialogAction(label) {
        onDismiss()
        run()
    }
    val hint = when (failure) {
        null -> listOfNotNull(record.showTitle, row.size?.let { sizeText(it) }).joinToString(" · ")
        DownloadFailure.NETWORK -> stringResource(R.string.download_failed_network)
        DownloadFailure.SPACE -> stringResource(R.string.download_failed_space, stringResource(R.string.this_device))
        DownloadFailure.UNAVAILABLE -> stringResource(R.string.download_failed_unavailable)
        DownloadFailure.BLOCKED -> stringResource(R.string.player_error_geoblocked)
        DownloadFailure.REFUSED -> stringResource(R.string.download_failed_refused, providerName(record))
        DownloadFailure.ACCOUNT -> stringResource(R.string.download_failed_account, providerName(record))
    }
    val retry = action(stringResource(R.string.retry)) { downloads.retry(record.episodeId) }
    val watched = action(stringResource(R.string.mark_watched)) {
        // It then leaves by itself (DownloadCleaner).
        scope.launch {
            Providers.catalog.markWatched(
                EpisodeId(record.episodeId),
                record.durationSeconds,
                ProgressContext(ShowId(record.showId), record.showTitle, record.episodeTitle, record.thumbnailUrl),
            )
        }
    }
    val remove = action(stringResource(if (failure == null) R.string.download_remove else R.string.download_remove_failed)) {
        downloads.remove(profileId, record.episodeId)
    }
    ActionDialog(
        title = record.episodeTitle,
        hint = hint,
        actions = listOfNotNull(
            retry.takeIf { failure != null && failure != DownloadFailure.REFUSED },
            watched.takeIf { row.item.status == DownloadStatus.Ready },
            remove,
        ),
        onDismiss = onDismiss,
        hintLines = 3,
    )
}

private const val MINUTE_MS = 60_000L
private const val RENEW_AGAIN_MS = 10_000L
private const val MORE = "⋮"
