package com.replaybox.app.ui

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.replaybox.R
import com.replaybox.core.data.LiveNumber
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveProgramme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What the banner and the controls say of the Direct; the Chaîne may have no known programme. */
internal data class LiveOnScreen(
    val channel: LiveChannel,
    val programme: LiveProgramme?,
    /** The time on screen: the viewer's, late or not. */
    val watchedAtMs: Long,
    /** The time on air. */
    val onAirAtMs: Long,
    /** Null while the Flux is not there yet. */
    val behindMs: Long?,
)

/**
 * The Direct over the video (DESIGN.md « Direct player »), on the controls' own scrim and safe
 * frame. Without [controls] it is the banner; with them, the same lines stay in place above the
 * control row. No button has focus when the row appears. [onScreen] changes twice a second: only
 * [LiveStatus] reads it.
 */
@Composable
internal fun LiveOverlay(
    onScreen: () -> LiveOnScreen,
    modifier: Modifier = Modifier,
    controls: (@Composable () -> Unit)? = null,
) {
    val mobile = LocalMobile.current
    Column(
        modifier
            .fillMaxWidth()
            .background(bannerScrim)
            .padding(top = 72.dp)
            // Mobile: stray taps stay in the controls, as in replay. The banner lets them through.
            .then(if (mobile && controls != null) Modifier.pointerInput(Unit) { detectTapGestures { } } else Modifier)
            .padding(start = Rb.safeHorizontal, end = Rb.safeHorizontal, bottom = Rb.safeBottom),
    ) {
        LiveStatus(onScreen)
        if (controls != null) Box(Modifier.padding(top = 16.dp)) { controls() }
    }
}

/**
 * The banner while a TNT number is typed ([LiveDial]), over whatever is shown: the number so far and
 * the Chaîne it would open, or why it opened nothing. [now] is the time on air.
 */
@Composable
internal fun LiveDialOverlay(
    dial: LiveDialState,
    now: () -> Long,
    modifier: Modifier = Modifier,
    /** Over cards and titles, not a video: the ground is opaque behind the text. */
    overPage: Boolean = false,
    /** The broadcaster of a ProviderGroups id. */
    accountName: (String) -> String = { ProviderGroups.byId(it)?.name ?: it },
) {
    val at = now()
    val channel = dial.channel
    val programme = channel?.now?.takeIf { at < it.endAt }
    Column(
        modifier
            .fillMaxWidth()
            .background(if (overPage) pageScrim else bannerScrim)
            .padding(top = 72.dp)
            .padding(start = Rb.safeHorizontal, end = Rb.safeHorizontal, bottom = Rb.safeBottom),
    ) {
        if (channel != null) {
            LiveHeader(LiveOnScreen(channel, programme, watchedAtMs = at, onAirAtMs = at, behindMs = null)) { DialNumber(dial.number, dial.more) }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DialNumber(dial.number, dial.more)
                dial.refusal?.let { DialRefusal(it, accountName, Modifier.padding(start = 20.dp).weight(1f)) }
            }
        }
        // Without a programme its place stays: the number does not move when a message comes.
        val below = Modifier.padding(top = 14.dp)
        if (programme != null) ProgrammeBar(programme, at, at, below) else Text("", style = RbType.meta, modifier = below)
    }
}

@Composable
private fun DialRefusal(refusal: LiveNumber, accountName: (String) -> String, modifier: Modifier) {
    val needed = refusal as? LiveNumber.AccountNeeded
    val title = if (needed == null) {
        stringResource(R.string.live_dial_unknown)
    } else {
        stringResource(R.string.live_dial_account, needed.channel.name, accountName(needed.groupId))
    }
    Column(modifier) {
        Text(title, style = RbType.railTitle, color = Rb.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (needed != null) {
            Text(stringResource(R.string.live_dial_account_hint), style = RbType.meta, color = Rb.textSecondary, maxLines = 1)
        }
    }
}

/** [more]: a dash holds the place of a second digit, so that nothing moves when it comes. */
@Composable
private fun DialNumber(number: Int, more: Boolean) {
    val style = RbType.display.copy(fontFeatureSettings = "tnum")
    Box(contentAlignment = Alignment.BottomEnd) {
        if (more) {
            Text(
                buildAnnotatedString {
                    append(number.toString())
                    withStyle(SpanStyle(color = Color.Transparent)) { append("0") }
                },
                style = style,
                color = Rb.text,
                maxLines = 1,
                modifier = Modifier.clearAndSetSemantics { text = AnnotatedString(number.toString()) },
            )
            Box(Modifier.padding(end = 1.dp, bottom = 9.dp).size(width = 20.dp, height = 4.dp).background(Rb.textSecondary, Rb.pillShape))
        } else {
            Text(number.toString(), style = style, color = Rb.text, maxLines = 1)
        }
    }
}

private val bannerScrim =
    Brush.verticalGradient(0f to Color.Transparent, 0.35f to Rb.ground.copy(alpha = 0.7f), 1f to Rb.ground.copy(alpha = 0.92f))

private val pageScrim = Brush.verticalGradient(0f to Color.Transparent, 0.32f to Rb.ground)

@Composable
private fun LiveStatus(onScreen: () -> LiveOnScreen) {
    val now = onScreen()
    // One node: a composable called in a Column places each of its children itself.
    Column {
        LiveHeader(now)
        now.programme?.let { ProgrammeBar(it, now.watchedAtMs, now.onAirAtMs, Modifier.padding(top = 14.dp)) }
    }
}

/**
 * TNT number, logo, then the programme over the Chaîne's name; the delay at the end of the line.
 * [dialled] takes the number's place while one is typed.
 */
@Composable
private fun LiveHeader(onScreen: LiveOnScreen, dialled: (@Composable () -> Unit)? = null) {
    val channel = onScreen.channel
    val programme = onScreen.programme
    Row(verticalAlignment = Alignment.CenterVertically) {
        val numbered = channel.number > 0
        when {
            dialled != null -> dialled()
            numbered -> Text(channel.number.toString(), style = RbType.display.copy(fontFeatureSettings = "tnum"), color = Rb.text, maxLines = 1)
        }
        if (channel.logoUrl != null) {
            // Decorative: the name is written beside it.
            key(channel.id) {
                AsyncImage(
                    model = channel.logoUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.padding(start = if (numbered) 20.dp else 0.dp).size(width = 72.dp, height = 40.dp),
                )
            }
        }
        Column(Modifier.padding(start = if (numbered || channel.logoUrl != null) 20.dp else 0.dp).weight(1f)) {
            Text(
                programme?.title ?: channel.name,
                style = RbType.railTitle,
                color = Rb.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (programme != null) {
                Text(
                    listOfNotNull(channel.name, programme.subtitle).joinToString(" · "),
                    style = RbType.meta,
                    color = Rb.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        onScreen.behindMs?.let {
            Text(
                delayText(it),
                style = RbType.meta.copy(fontFeatureSettings = "tnum"),
                color = Rb.text,
                maxLines = 1,
                modifier = Modifier.padding(start = 20.dp),
            )
        }
    }
}

/** « En direct », « En retard de 40 s », « En retard de 12 min », « En retard de 1 h 05 ». */
@Composable
private fun delayText(behindMs: Long): String {
    if (!LiveLag.isBehind(behindMs)) return stringResource(R.string.live_on_air)
    val seconds = (behindMs / 1000).toInt()
    return when {
        seconds < 60 -> stringResource(R.string.live_behind_seconds, seconds)
        seconds < 3600 -> stringResource(R.string.live_behind_minutes, seconds / 60)
        else -> stringResource(R.string.live_behind_hours, seconds / 3600, seconds % 3600 / 60)
    }
}

/**
 * Start · bar · end of the programme. The bar is the broadcast's, not a Progression, so it is never
 * amber: Paper White up to the time on screen, Mist at half strength from there to the time on air.
 */
@Composable
private fun ProgrammeBar(programme: LiveProgramme, watchedAtMs: Long, onAirAtMs: Long, modifier: Modifier) {
    val clock = RbType.meta.copy(fontFeatureSettings = "tnum")
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(clockTime(programme.startAt), style = clock, color = Rb.textSecondary)
        Box(
            Modifier
                .padding(horizontal = 16.dp)
                .weight(1f)
                .height(6.dp)
                .background(Rb.track, Rb.pillShape),
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(LiveProgrammes.ratio(programme, onAirAtMs))
                    .background(Rb.textSecondary.copy(alpha = 0.5f), Rb.pillShape),
            )
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(LiveProgrammes.ratio(programme, watchedAtMs))
                    .background(Rb.text, Rb.pillShape),
            )
        }
        Text(clockTime(programme.endAt), style = clock, color = Rb.textSecondary)
    }
}

/**
 * The Direct under the framed video (DESIGN.md « Portrait (mobile) »): number, logo and delay on one
 * line, then the programme over « Chaîne · Épisode », then its bar. The banner's words, always there.
 */
@Composable
internal fun LiveFrameHeader(onScreen: () -> LiveOnScreen) {
    val now = onScreen()
    val channel = now.channel
    val programme = now.programme
    Column {
        Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            if (channel.number > 0) {
                Text(channel.number.toString(), style = RbType.displayCompact.copy(fontFeatureSettings = "tnum"), color = Rb.text, maxLines = 1)
            }
            channel.logoUrl?.let { logo ->
                // Decorative: the name is written below.
                key(channel.id) {
                    AsyncImage(
                        model = logo,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.padding(start = 12.dp).size(width = 72.dp, height = 32.dp),
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            now.behindMs?.let {
                Text(delayText(it), style = RbType.meta.copy(fontFeatureSettings = "tnum"), color = Rb.text, maxLines = 1)
            }
        }
        Text(
            programme?.title ?: channel.name,
            style = RbType.railTitle,
            color = Rb.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp).semantics { heading() },
        )
        // An empty line keeps its height: the list below stays put when the programme is not known yet.
        Text(
            programme?.let { listOfNotNull(channel.name, it.subtitle).joinToString(" · ") }.orEmpty(),
            style = RbType.meta,
            color = Rb.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (programme != null) {
            ProgrammeBar(programme, now.watchedAtMs, now.onAirAtMs, Modifier.padding(top = 10.dp))
        } else {
            Text("", style = RbType.meta, modifier = Modifier.padding(top = 10.dp))
        }
    }
}

/** The [controls] of the moment under the framed video, two per row on a phone. */
@Composable
internal fun LiveFrameControls(controls: List<LiveControl>, subtitlesOn: Boolean, onControl: (LiveControl) -> Unit) {
    // Room for the usual four from the start (two rows on a phone, one on a tablet): they come with
    // the Flux, and the list must not jump.
    Box(Modifier.padding(top = 10.dp).heightIn(min = if (isPortraitLayout) 108.dp else 52.dp)) {
        FrameControlRows(
            controls.map { FrameControl(stringResource(it.label), it.icon(subtitlesOn)) { onControl(it) } }.chunked(2),
        )
    }
}

/** The replay's word for each state of « vu ». */
internal val LiveSeen.action: Int
    get() = when (this) {
        LiveSeen.WAITING -> R.string.mark_cancel
        LiveSeen.WATCHED -> R.string.mark_unwatched
        else -> R.string.mark_watched
    }

/** « Ce programme », first row of Options on the box and in landscape. */
@Composable
internal fun liveOfferRow(offer: LiveOffer, onPin: () -> Unit, onSeen: () -> Unit): OptionRow = OptionRow(
    title = stringResource(R.string.live_this_programme),
    chips = listOfNotNull(
        OptionChip(stringResource(if (offer.pinned) R.string.pin_remove else R.string.pin_add), selected = false, id = "pin", onSelect = onPin),
        if (offer.seen == LiveSeen.NONE) null else OptionChip(stringResource(offer.seen.action), selected = false, id = "seen", onSelect = onSeen),
    ),
    note = if (offer.seen == LiveSeen.WAITING) stringResource(R.string.live_mark_waiting) else offer.target,
)

/**
 * The same two actions under the framed controls: they act on the programme, not on playback. The
 * row and its line keep their height when empty, so the list below never jumps.
 */
@Composable
internal fun LiveFrameOffer(offer: LiveOffer?, onPin: () -> Unit, onSeen: () -> Unit) {
    val pin = stringResource(if (offer?.pinned == true) R.string.pin_remove else R.string.pin_add)
    val seen = stringResource((offer?.seen ?: LiveSeen.NONE).action)
    // Judged on the longest pair, so that a press never turns the row into two.
    val widest = maxOf(labelWeight(stringResource(R.string.pin_add), OFFER_INSET), labelWeight(stringResource(R.string.pin_remove), OFFER_INSET)) +
        labelWeight(stringResource(R.string.mark_unwatched), OFFER_INSET)
    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (widest.dp + 8.dp > maxWidth) {
                // Large system text: one under the other rather than cut.
                Column(Modifier.fillMaxWidth().heightIn(min = 104.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (offer != null) {
                        OfferButton(pin, Modifier.fillMaxWidth(), onPin)
                        if (offer.seen != LiveSeen.NONE) OfferButton(seen, Modifier.fillMaxWidth(), onSeen)
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (offer != null) {
                        OfferButton(pin, Modifier.weight(labelWeight(pin, OFFER_INSET)), onPin)
                        if (offer.seen != LiveSeen.NONE) OfferButton(seen, Modifier.weight(labelWeight(seen, OFFER_INSET)), onSeen)
                    }
                }
            }
        }
        Text(
            if (offer?.seen == LiveSeen.WAITING) stringResource(R.string.live_mark_waiting_short) else "",
            style = RbType.meta,
            color = Rb.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun OfferButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    PanelButton(
        label = label,
        icon = null,
        requester = remember { FocusRequester() },
        modifier = modifier,
        cell = true,
        inset = OFFER_INSET,
        onClick = onClick,
    )
}

private val OFFER_INSET = 4.dp

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

/** « 20:55 », on the device's clock: the banner and the live cards alike. */
internal fun clockTime(epochMs: Long): String = CLOCK.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))

/**
 * The control row: [controls] in order, panel buttons as in replay. [firstRequester] is on the
 * first one (« −10 s », where Down lands); [onFocusChanged] names the focused one, null when none.
 */
@Composable
internal fun LiveControlRow(
    controls: List<LiveControl>,
    subtitlesOn: Boolean,
    firstRequester: FocusRequester,
    onFocusChanged: (LiveControl?) -> Unit,
    onControl: (LiveControl) -> Unit,
) {
    Row(
        Modifier
            .onFocusChanged { if (!it.hasFocus) onFocusChanged(null) }
            .mobileHorizontalScroll(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        controls.forEachIndexed { index, control ->
            // Keyed: a button that comes or goes never takes its neighbour's focus.
            key(control) {
                PanelButton(
                    label = stringResource(control.label),
                    icon = control.icon(subtitlesOn),
                    requester = if (index == 0) firstRequester else remember { FocusRequester() },
                    onFocused = { onFocusChanged(control) },
                    onClick = { onControl(control) },
                )
            }
        }
    }
}

private val LiveControl.label: Int
    get() = when (this) {
        LiveControl.BACK10 -> R.string.control_back10
        LiveControl.FORWARD10 -> R.string.control_fwd10
        LiveControl.RESTART -> R.string.control_restart
        LiveControl.GO_LIVE -> R.string.control_go_live
        LiveControl.SUBTITLES -> R.string.subtitle_toggle
        LiveControl.OPTIONS -> R.string.options_title
    }

/**
 * Six buttons hold in the box's 864 dp only without icons (920 dp with replay's): the one left says
 * a state by its shape, check when on, cross when off.
 */
private fun LiveControl.icon(subtitlesOn: Boolean): ImageVector? = when (this) {
    LiveControl.SUBTITLES -> if (subtitlesOn) Icons.Filled.Check else Icons.Filled.Close
    else -> null
}
