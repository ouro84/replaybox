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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.foundation.lazy.grid.TvGridCells
import androidx.tv.foundation.lazy.grid.TvGridItemSpan
import androidx.tv.foundation.lazy.grid.TvLazyGridState
import androidx.tv.foundation.lazy.grid.TvLazyVerticalGrid
import androidx.tv.foundation.lazy.grid.items
import com.replaybox.R
import com.replaybox.app.ReplayboxApplication
import com.replaybox.core.model.LiveChannelId

/** « Direct » state hoisted above the back stack: Back from the player finds the same scroll. */
class LiveChannelsUiState {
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
    val live = remember { ReplayboxApplication.liveCatalog }
    val channels by live.channels.collectAsState()
    val last = lastLiveChannel()
    val clock = liveClock(live)
    KeepLiveFresh(live)

    // A first refresh that found nothing: « Direct indisponible », never an endless skeleton.
    var answered by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    LaunchedEffect(attempt) {
        live.refresh(force = attempt > 0)
        answered = true
    }

    // The focus lands once, on the last Chaîne watched; a refresh then never moves it, unless the
    // focused Chaîne itself leaves the list.
    val ids = channels.map { it.id }
    var focused by remember { mutableStateOf<LiveChannelId?>(null) }
    LaunchedEffect(ids) {
        if (focused?.let { it in ids } == true) return@LaunchedEffect
        val target = state.focus.target(ids, last, ReplayboxApplication.lastLiveChannels.plays) ?: return@LaunchedEffect
        withFrameNanos { }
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
        columns = TvGridCells.Adaptive(CARD_MIN_WIDTH),
        modifier = Modifier.fillMaxSize().touchScroll(state.grid, Orientation.Vertical),
        contentPadding = PaddingValues(
            start = Rb.contentStart,
            end = Rb.safeHorizontal,
            top = Rb.safeVertical + 8.dp,
            bottom = Rb.safeVertical,
        ),
        horizontalArrangement = Arrangement.spacedBy(Rb.cardGap),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        item(key = "header", span = { TvGridItemSpan(maxLineSpan) }) {
            Text(stringResource(R.string.live_title), style = RbType.displayCompact, color = Rb.text)
        }
        when {
            channels.isNotEmpty() -> items(channels, key = { it.id.value }) { channel ->
                LiveCard(
                    channel = channel,
                    clock = clock,
                    requester = state.requester(channel.id),
                    onFocused = {
                        focused = channel.id
                        state.focus.onFocused(channel.id, ReplayboxApplication.lastLiveChannels.plays)
                    },
                    onClick = { onOpen(channel.id) },
                )
            }
            !answered -> items(SKELETON_CARDS) { SkeletonLiveCard() }
            else -> item(key = "unavailable", span = { TvGridItemSpan(maxLineSpan) }) {
                LiveUnavailable(
                    onRetry = {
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
