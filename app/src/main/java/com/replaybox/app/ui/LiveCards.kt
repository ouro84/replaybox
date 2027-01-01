package com.replaybox.app.ui

import com.replaybox.core.model.LiveProgramme
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.foundation.lazy.list.TvLazyListState
import androidx.tv.foundation.lazy.list.items
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.replaybox.R
import com.replaybox.app.ReplayboxApplication
import com.replaybox.core.data.LiveCatalog
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// The Direct on Home and on its own screen (DESIGN.md « Live card »). The player is elsewhere.

/** The box a Chaîne's logo fits in, whatever its shape: wide wordmarks, LCI's plate, LCP's stack. */
private val LOGO_WIDTH = 112.dp
private val LOGO_HEIGHT = 48.dp

/** Two bar steps a minute: under a pixel each for a programme of an hour. */
private const val CLOCK_MS = 30_000L

/**
 * Keeps the Direct fresh for as long as this screen is composed and the app is in the foreground:
 * leaving the screen or the app stops the requests, coming back asks at once.
 */
@Composable
internal fun KeepLiveFresh(live: LiveCatalog) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(live, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { live.keepFresh() }
    }
}

/**
 * The Direct's time, moving on twice a minute while the app is in the foreground. Read it while
 * drawing only: the bars then move without composing any card again.
 */
@Composable
internal fun liveClock(live: LiveCatalog): State<Long> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState(live.now(), live, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = live.now()
                delay(CLOCK_MS)
            }
        }
    }
}

/**
 * The Direct, once the focus can go to the right Chaîne: the Profils and the last Chaîne of each are
 * read. Off the main thread: the first use builds every Provider and opens the encrypted accounts.
 */
internal suspend fun readyLiveCatalog(): LiveCatalog = withContext(Dispatchers.IO) {
    Providers.afterHandoff()
    ReplayboxApplication.profiles.load()
    ReplayboxApplication.lastLiveChannels.awaitRestored()
    ReplayboxApplication.liveCatalog
}

/** Whether the listed Chaînes satisfy [test]; composes its caller again only when the answer changes. */
@Composable
internal fun LiveCatalog.lists(test: (List<LiveChannel>) -> Boolean): Boolean {
    val channels = channels.collectAsState()
    val latest by rememberUpdatedState(test)
    return remember(this) { derivedStateOf { latest(channels.value) } }.value
}

/**
 * Calls [onGone] when the [focused] Chaîne leaves the list (no longer offered, or down), alone or
 * with the whole row, and takes the focus with it ([hasFocus] is then false).
 */
@Composable
internal fun OnFocusedLiveGone(live: LiveCatalog?, focused: LiveChannelId?, hasFocus: () -> Boolean, onGone: () -> Unit) {
    val gone = live != null && focused != null && live.lists { all -> all.none { it.id == focused } }
    val latest by rememberUpdatedState(onGone)
    LaunchedEffect(gone) {
        if (!gone) return@LaunchedEffect
        withFrameNanos { }
        if (!hasFocus()) latest()
    }
}

/** The last Chaîne the current Profil watched in Direct on this device. */
@Composable
internal fun lastLiveChannel(): LiveChannelId? {
    val profile by ReplayboxApplication.profiles.currentProfile.collectAsState()
    val last by ReplayboxApplication.lastLiveChannels.byProfile.collectAsState()
    return last[profile.id]
}

/**
 * A Chaîne in Direct (DESIGN.md « Live card »): its logo on a Raised Slate plate with the broadcast
 * bar along the bottom, then « 2 · France 2 », the programme and its hours. Without a known
 * programme: « En direct », no bar, and the same height. OK plays, held or not, as on a poster card;
 * MENU does nothing: a Chaîne has no Progression to mark and nothing to take off a rail.
 */
@Composable
internal fun LiveCard(
    channel: LiveChannel,
    clock: State<Long>,
    requester: FocusRequester,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val scale = focusScale(isFocused)
    val programme = channel.now
    Column(
        modifier
            .focusRequester(requester)
            .onFocusChanged {
                isFocused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .tvClickable(onClick),
    ) {
        Box(
            Modifier
                .scale(scale)
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .cardFocus(isFocused)
                .background(Rb.surfaceRaised),
        ) {
            LiveLogo(channel.logoUrl, channel.name)
            if (programme != null) LiveBar(programme, clock)
        }
        Text(
            text = liveCardTitle(channel),
            style = RbType.cardTitle,
            color = Rb.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = CAPTION_TOP),
        )
        Text(
            text = liveCardLine(channel, stringResource(R.string.live_on_air)),
            style = RbType.meta,
            color = Rb.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // An empty line keeps its height: nothing below moves when the programme comes or goes.
        Text(
            text = programme?.let(::hours).orEmpty(),
            style = RbType.meta,
            color = Rb.textSecondary,
            maxLines = 1,
        )
    }
}

/** A Chaîne in the list under the framed player (DESIGN.md « Portrait (mobile) »): the live card, lying down. */
@Composable
internal fun LiveChannelRow(channel: LiveChannel, clock: State<Long>, selected: Boolean, onClick: () -> Unit) {
    val programme = channel.now
    PlayerListRow(
        selected = selected,
        onClick = onClick,
        art = {
            LiveLogo(channel.logoUrl, channel.name, Modifier.size(80.dp, 36.dp))
            if (programme != null) LiveBar(programme, clock)
        },
    ) {
        Text(liveCardTitle(channel), style = RbType.cardTitle, color = Rb.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            liveCardLine(channel, stringResource(R.string.live_on_air)),
            style = RbType.meta,
            color = Rb.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        programme?.let { Text(hours(it), style = RbType.meta, color = Rb.textSecondary, maxLines = 1) }
    }
}

/**
 * Never amber: how far the broadcast is, not the viewer's Progression. Paper White, as the
 * programme bar of the live player.
 */
@Composable
private fun BoxScope.LiveBar(programme: LiveProgramme, clock: State<Long>) {
    Box(
        Modifier
            .align(Alignment.BottomStart)
            .fillMaxWidth()
            .height(4.dp)
            .background(Rb.track)
            .drawBehind {
                val elapsed = size.width * LiveProgrammes.ratio(programme, clock.value)
                drawRect(Rb.text, size = Size(elapsed, size.height))
            },
    )
}

/** The logo centred on the plate; without one, or when it fails, the Chaîne's name as on missing art. */
@Composable
private fun BoxScope.LiveLogo(url: String?, name: String, box: Modifier = Modifier.size(LOGO_WIDTH, LOGO_HEIGHT)) {
    var failed by remember(url) { mutableStateOf(url == null) }
    if (url != null && !failed) {
        val context = LocalContext.current
        // Remembered: a refresh that composes the card again never restarts the image.
        val request = remember(url) { ImageRequest.Builder(context).data(url).crossfade(Rb.FOCUS_MS).build() }
        AsyncImage(
            model = request,
            // The caption right below names the Chaîne.
            contentDescription = null,
            contentScale = ContentScale.Fit,
            onError = { failed = true },
            modifier = Modifier.align(Alignment.Center).then(box),
        )
    }
    if (failed) {
        Text(
            text = name,
            style = RbType.cardTitle,
            color = Rb.text,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            // The caption right below names the Chaîne: TalkBack reads it once.
            modifier = Modifier.align(Alignment.BottomStart).padding(12.dp).clearAndSetSemantics { },
        )
    }
}

/**
 * Home's « En direct » row, in LiveCatalog's order. The focus enters it, from any side, on [focus]'s target:
 * the last Chaîne watched ([last]), or the card focused last since ([plays]). The row reads the
 * Chaînes itself, so a refresh composes only the cards that changed, never Home.
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun LiveRail(
    live: LiveCatalog,
    rowState: TvLazyListState,
    focus: LiveFocus,
    last: LiveChannelId?,
    plays: () -> Int,
    requester: (LiveChannelId) -> FocusRequester,
    onFocused: (LiveChannel) -> Unit,
    onOpen: (LiveChannelId) -> Unit,
) {
    val channels by live.channels.collectAsState()
    val clock = liveClock(live)
    val mobile = LocalMobile.current
    var hasFocus by remember { mutableStateOf(false) }

    fun target(): LiveChannelId? = focus.target(channels.map { it.id }, last, plays())

    // The target is brought into view before the focus comes (the focus only enters a card laid
    // out), and only if an edge hides it: at rest the row starts on the first Chaîne. On a phone, not
    // each time the row comes back on screen (LiveFocus.bringsIntoView).
    LaunchedEffect(rowState, last, channels.size) {
        withFrameNanos { }
        if (mobile && !focus.bringsIntoView(channels.map { it.id }, last, plays())) return@LaunchedEffect
        if (!hasFocus) target()?.let { rowState.showLive(channels, it) }
    }
    Rail(
        title = stringResource(R.string.rail_live),
        rowState = rowState,
        rowModifier = Modifier
            .onFocusChanged { hasFocus = it.hasFocus }
            .focusProperties {
                enter = {
                    val id = target()
                    val laidOut = rowState.layoutInfo.visibleItemsInfo.any { it.key == id?.value }
                    if (id != null && laidOut) requester(id) else FocusRequester.Default
                }
            }
            .focusGroup(),
    ) {
        items(channels, key = { it.id.value }) { channel ->
            LiveCard(
                channel = channel,
                clock = clock,
                requester = requester(channel.id),
                onFocused = { onFocused(channel) },
                modifier = Modifier.width(LANDSCAPE_CARD_WIDTH),
                onClick = { onOpen(channel.id) },
            )
        }
    }
}

/** Scrolls the row to [id] when its card is cut or not laid out. */
internal suspend fun TvLazyListState.showLive(channels: List<LiveChannel>, id: LiveChannelId) {
    val index = channels.indexOfFirst { it.id == id }
    if (index < 0) return
    val info = layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.key == id.value }
    if (railClipped(item?.offset, item?.size, info.viewportStartOffset, info.viewportEndOffset)) scrollToItem(index)
}
