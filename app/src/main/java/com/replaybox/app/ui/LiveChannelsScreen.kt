package com.replaybox.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.foundation.lazy.grid.TvGridCells
import androidx.tv.foundation.lazy.grid.TvGridItemSpan
import androidx.tv.foundation.lazy.grid.TvLazyGridState
import androidx.tv.foundation.lazy.grid.TvLazyVerticalGrid
import androidx.tv.foundation.lazy.grid.items
import com.replaybox.R
import com.replaybox.app.ReplayboxApplication
import com.replaybox.core.data.LiveCatalog
import com.replaybox.core.model.LiveChannelId

/** « Direct » state hoisted above the back stack: Back from the player finds the same scroll. */
class LiveChannelsUiState(live: LiveCatalog? = null) {
    /** Null until built off the main thread; Home usually did already. */
    var live: LiveCatalog? by mutableStateOf(live)
    val grid = TvLazyGridState()
    val focus = LiveFocus()
    private val requesters = HashMap<LiveChannelId, FocusRequester>()

    fun requester(id: LiveChannelId): FocusRequester = requesters.getOrPut(id) { FocusRequester() }
}

/**
 * The « Direct » screen (nav rail): every Chaîne that can be played, in TNT order, with the cards
 * of Home's row. No programme grid and no video preview. OK opens the live player ([onOpen]).
 */
@Composable
fun LiveChannelsScreen(state: LiveChannelsUiState, onOpen: (LiveChannelId) -> Unit) {
    LaunchedEffect(state) { if (state.live == null) state.live = readyLiveCatalog() }
    // Usually a few frames, where a skeleton would only flash; blank for up to 2 s when the disk is
    // stuck (LastLiveChannels.awaitRestored).
    val live = state.live ?: return
    LiveChannelsGrid(
        state = state,
        live = live,
        last = lastLiveChannel(),
        plays = { ReplayboxApplication.lastLiveChannels.plays },
        onOpen = onOpen,
    )
}

/** The screen once the Direct is there. [last] and [plays] as in [LiveRail]. */
@Composable
internal fun LiveChannelsGrid(
    state: LiveChannelsUiState,
    live: LiveCatalog,
    last: LiveChannelId?,
    plays: () -> Int,
    onOpen: (LiveChannelId) -> Unit,
) {
    val channels by live.channels.collectAsState()
    val clock = liveClock(live)
    val mobile = LocalMobile.current
    KeepLiveFresh(live)

    // A first refresh that found nothing: « Direct indisponible », never an endless skeleton.
    var answered by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    LaunchedEffect(attempt) {
        live.refresh(force = attempt > 0)
        answered = true
    }

    // The focus goes to the last Chaîne watched; a refresh then never moves it, unless the focused
    // Chaîne itself leaves the list (LivePlacement).
    val placement = remember(state) { LivePlacement(state.focus) }
    val ids = channels.map { it.id }
    var focused by remember { mutableStateOf<LiveChannelId?>(null) }
    LaunchedEffect(ids, answered) {
        // First: `answered` may restart this effect at once, and what [placement] gives is given once.
        withFrameNanos { }
        val target = placement.next(ids, focused, answered, last, plays(), mobile) ?: return@LaunchedEffect
        if (state.grid.layoutInfo.visibleItemsInfo.none { it.key == target.value }) {
            // The title is the grid's first item.
            state.grid.scrollToItem(ids.indexOf(target) + 1)
            withFrameNanos { }
        }
        runCatching { state.requester(target).requestFocus() }
    }

    TvLazyVerticalGrid(
        state = state.grid,
        // Four 187 dp cards between the content start and the safe edge; more on a wide phone.
        columns = if (isPortraitLayout) TvGridCells.Fixed(2) else TvGridCells.Adaptive(CARD_MIN_WIDTH),
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown) placement.touched = true
                false
            }
            .touchScroll(state.grid, Orientation.Vertical),
        contentPadding = PaddingValues(
            start = Rb.contentStart,
            end = Rb.safeHorizontal,
            top = Rb.safeTop + 8.dp,
            bottom = Rb.safeBottom,
        ),
        horizontalArrangement = Arrangement.spacedBy(Rb.cardGap),
        verticalArrangement = Arrangement.spacedBy(GRID_ROW_GAP),
    ) {
        item(key = "header", span = { TvGridItemSpan(maxLineSpan) }) {
            ScreenTitle(stringResource(R.string.live_title), root = true)
        }
        when {
            channels.isNotEmpty() -> items(channels, key = { it.id.value }) { channel ->
                LiveCard(
                    channel = channel,
                    clock = clock,
                    requester = state.requester(channel.id),
                    onFocused = {
                        focused = channel.id
                        // Not when the screen placed it: the target may still change.
                        if (placement.touched) state.focus.onFocused(channel.id, plays())
                    },
                    onClick = {
                        state.focus.onFocused(channel.id, plays())
                        onOpen(channel.id)
                    },
                )
            }
            !answered -> items(SKELETON_CARDS) { SkeletonLiveCard() }
            else -> item(key = "unavailable", span = { TvGridItemSpan(maxLineSpan) }) {
                LiveUnavailable(
                    onRetry = {
                        // The OK on « Réessayer » chose no Chaîne.
                        placement.touched = false
                        answered = false
                        attempt++
                    },
                )
            }
        }
    }
}

private val CARD_MIN_WIDTH = 176.dp

/** The eight Chaînes read without an account: two rows on the box. */
private const val SKELETON_CARDS = 8

/** Neither a Chaîne kept on the device nor an answer: a failure is never shown as an empty list. */
@Composable
private fun LiveUnavailable(onRetry: () -> Unit) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { requester.requestFocus() }
    }
    Column {
        Text(stringResource(R.string.live_unavailable), style = RbType.body, color = Rb.textSecondary)
        Box(Modifier.padding(top = 20.dp)) {
            PanelButton(
                label = stringResource(R.string.retry),
                icon = Icons.Filled.Refresh,
                requester = requester,
                onClick = onRetry,
            )
        }
    }
}

/** A live card's plate and two of its caption lines, in slate surface (DESIGN.md « Skeleton »). */
@Composable
private fun SkeletonLiveCard() {
    Column {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Rb.surface, Rb.cardShape))
        for ((top, share) in listOf(18.dp to 0.6f, 6.dp to 0.8f)) {
            Box(
                Modifier
                    .padding(top = top)
                    .fillMaxWidth(share)
                    .height(16.dp)
                    .background(Rb.surface, Rb.pillShape),
            )
        }
    }
}
