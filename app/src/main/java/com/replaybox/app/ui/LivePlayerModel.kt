package com.replaybox.app.ui

import android.view.KeyEvent
import com.replaybox.core.account.AccountException
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import com.replaybox.core.model.Stream
import com.replaybox.provider.api.ContentUnavailableException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

// The rules of the Direct player (SPEC « Lecteur du Direct »), free of Media3 types.

/**
 * Remote keys over the Direct. As in replay ([PlayerKeys]), no row button has focus when the
 * controls appear. What differs: with nothing shown, Up and Down change Chaîne, and CH+ / CH−
 * change it whatever is shown. [Focus.ERROR] is the « Flux indisponible » panel: OK belongs to
 * « Réessayer », Up and Down still zap.
 */
object LiveKeys {
    enum class Focus { HIDDEN, CONTROLS, ROW, PANEL, ERROR }

    /** [NONE] lets the key through; [SWALLOW] consumes it and does nothing. */
    enum class Action {
        NONE, SWALLOW, SHOW, NEXT_CHANNEL, PREVIOUS_CHANNEL, SEEK_BACK, SEEK_FORWARD, PLAY_PAUSE,
        ENTER_ROW, LEAVE_ROW, TOGGLE_SUBTITLES, OPTIONS,
    }

    /** [focusInRow] is ignored once the controls are hidden: a stale value never counts. */
    fun focus(controlsVisible: Boolean, optionsOpen: Boolean, focusInRow: Boolean, unavailable: Boolean): Focus = when {
        unavailable -> Focus.ERROR
        optionsOpen -> Focus.PANEL
        !controlsVisible -> Focus.HIDDEN
        focusInRow -> Focus.ROW
        else -> Focus.CONTROLS
    }

    /** What Back does: « Flux indisponible » is left in one press, whatever it covered. */
    enum class Back { CLOSE_OPTIONS, HIDE_CONTROLS, LEAVE }

    fun back(focus: Focus): Back = when (focus) {
        Focus.PANEL -> Back.CLOSE_OPTIONS
        Focus.CONTROLS, Focus.ROW -> Back.HIDE_CONTROLS
        Focus.HIDDEN, Focus.ERROR -> Back.LEAVE
    }

    /** Whether a digit starts a number ([LiveDial]): wherever CH+ zaps, except over Options. */
    fun takesDigits(focus: Focus): Boolean = focus != Focus.PANEL

    fun isChannelKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_CHANNEL_UP || keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN

    /** [repeatCount] is the KeyDown repeat count: above 0 the key is held. */
    fun action(keyCode: Int, focus: Focus, repeatCount: Int = 0): Action {
        when (keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP -> return Action.NEXT_CHANNEL
            KeyEvent.KEYCODE_CHANNEL_DOWN -> return Action.PREVIOUS_CHANNEL
        }
        if (focus == Focus.ERROR) {
            return when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> Action.NEXT_CHANNEL
                KeyEvent.KEYCODE_DPAD_DOWN -> Action.PREVIOUS_CHANNEL
                else -> Action.NONE
            }
        }
        if (keyCode == KeyEvent.KEYCODE_CAPTIONS) return Action.TOGGLE_SUBTITLES
        if (keyCode == KeyEvent.KEYCODE_MENU) return Action.OPTIONS
        return when (focus) {
            Focus.PANEL, Focus.ERROR -> Action.NONE
            Focus.ROW -> if (keyCode == KeyEvent.KEYCODE_DPAD_UP) Action.LEAVE_ROW else Action.NONE
            Focus.HIDDEN, Focus.CONTROLS -> when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> Action.SEEK_BACK
                KeyEvent.KEYCODE_DPAD_RIGHT -> Action.SEEK_FORWARD
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER ->
                    if (repeatCount > 0) Action.SWALLOW else Action.PLAY_PAUSE
                KeyEvent.KEYCODE_DPAD_UP -> if (focus == Focus.HIDDEN) Action.NEXT_CHANNEL else Action.SHOW
                KeyEvent.KEYCODE_DPAD_DOWN -> if (focus == Focus.HIDDEN) Action.PREVIOUS_CHANNEL else Action.ENTER_ROW
                else -> Action.NONE
            }
        }
    }
}

/** A held key repeats about 20 times a second: it changes Chaîne at most every [HELD_STEP_MS]. */
class ZapPace {
    private var lastAt = 0L

    /** [atMs] is the key event's own time. A fresh press always counts. */
    fun accepts(repeatCount: Int, atMs: Long): Boolean {
        if (repeatCount > 0 && atMs - lastAt < HELD_STEP_MS) return false
        lastAt = atMs
        return true
    }

    companion object {
        const val HELD_STEP_MS = 300L
    }
}

/** The buttons of the Direct's control row, in display order. */
enum class LiveControl { BACK10, FORWARD10, RESTART, GO_LIVE, SUBTITLES, OPTIONS }

object LiveRow {
    fun controls(behind: Boolean, canRestart: Boolean, hasSubtitles: Boolean, hasOptions: Boolean): List<LiveControl> =
        LiveControl.values().filter {
            when (it) {
                LiveControl.BACK10 -> true
                LiveControl.FORWARD10, LiveControl.GO_LIVE -> behind
                LiveControl.RESTART -> canRestart
                LiveControl.SUBTITLES -> hasSubtitles
                LiveControl.OPTIONS -> hasOptions
            }
        }

    /** The focused button left the row (« Revenir au direct » once back): focus goes to no button. */
    fun focusLost(focused: LiveControl?, controls: List<LiveControl>): Boolean = focused != null && focused !in controls
}

/** Touch on the Direct, mobile only: taps as in replay ([PlayerTouch]), a vertical swipe changes Chaîne. */
object LiveTouch {
    /**
     * +1 for a swipe up, −1 for a swipe down, 0 for anything else: shorter than [minPx], more
     * sideways than vertical, or started within [edgePx] of the top or bottom edge, where a swipe
     * calls the system bars.
     */
    fun swipe(dx: Float, dy: Float, startY: Float, height: Float, minPx: Float, edgePx: Float): Int = when {
        startY < edgePx || startY > height - edgePx -> 0
        abs(dy) < minPx || abs(dy) < 2 * abs(dx) -> 0
        dy < 0 -> 1
        else -> -1
    }
}

/** One gesture on the video, from its first finger down at ([startX], [startY]). */
class LiveGesture(private val startX: Float, private val startY: Float) {
    private var x = startX
    private var y = startY

    /** For good: a second finger may land or leave at any time, the system may take the gesture. */
    private var cancelled = false

    /** The first finger is at ([x], [y]), null once it is up; [fingers] are on the screen. */
    fun move(x: Float?, y: Float?, fingers: Int, taken: Boolean) {
        if (x != null && y != null) {
            this.x = x
            this.y = y
        }
        if (fingers > 1 || taken) cancelled = true
    }

    /** All fingers are up: the zap step, 0 for none ([LiveTouch.swipe]). */
    fun step(height: Float, minPx: Float, edgePx: Float): Int =
        if (cancelled) 0 else LiveTouch.swipe(x - startX, y - startY, startY, height, minPx, edgePx)
}

/** Where a new Flux starts. */
sealed interface LiveStart {
    object Live : LiveStart

    /** The oldest point still served: a pause outlasted the window. */
    object Oldest : LiveStart

    /** The stream's own time that was on screen. */
    data class At(val wallClockMs: Long) : LiveStart
}

/**
 * The window of a live Flux at one instant; positions are ms from its start, which moves forward.
 * [startTimeMs] is the stream's own wall clock at position 0, null when the manifest gives none:
 * the device's clock is never used for it. [targetOffsetMs] is how far behind the end this format
 * plays live. [ownTime]: the manifest says what time it is, so [defaultPositionMs], which Media3
 * computes from a clock, can be right.
 */
data class LiveWindow(
    val startTimeMs: Long?,
    val durationMs: Long,
    val defaultPositionMs: Long,
    val targetOffsetMs: Long = TARGET_OFFSET_MS,
    val ownTime: Boolean = true,
) {

    /**
     * Where « Revenir au direct » lands: the player's own live point, unless it sits on the edge or
     * far from it, or the manifest gave no time. It is then the product of a wrong clock, maybe by
     * a few seconds only, and [targetOffsetMs] before the end of the window replaces it.
     */
    val livePointMs: Long
        get() = if (ownTime && durationMs - defaultPositionMs in SANE_OFFSET_MS && defaultPositionMs >= oldestPointMs) {
            defaultPositionMs
        } else {
            maxOf(durationMs - targetOffsetMs, durationMs / 2)
        }

    /** The oldest position to play from: right on the edge, the window would overtake the player at once. */
    val oldestPointMs: Long get() = minOf(OLDEST_MARGIN_MS, durationMs / 4)

    fun wallClock(positionMs: Long): Long? = startTimeMs?.let { it + positionMs }

    fun back(positionMs: Long, stepMs: Long): Long = maxOf(oldestPointMs, positionMs - stepMs)

    /** Where [start] is in this window; null when the player's default live point is right. */
    fun startPosition(start: LiveStart): Long? = when (start) {
        LiveStart.Live -> livePointMs.takeIf { it != defaultPositionMs }
        LiveStart.Oldest -> oldestPointMs
        is LiveStart.At -> startTimeMs?.let { (start.wallClockMs - it).coerceIn(oldestPointMs, livePointMs) }
    }

    /**
     * « Recommencer »: the position of the programme's start, null when it is unknown, has left the
     * window, or is not behind [positionMs], where the viewer is: it never jumps forward. The same
     * rule for every Chaîne.
     */
    fun restartPosition(programmeStartMs: Long?, positionMs: Long): Long? {
        if (programmeStartMs == null || startTimeMs == null) return null
        return (programmeStartMs - startTimeMs).takeIf { it in oldestPointMs..positionMs }
    }

    companion object {
        /** DASH: about 15 s behind the broadcast's edge. */
        const val TARGET_OFFSET_MS = 15_000L

        /** A live point this far from the end is the manifest's; outside, the device clock is wrong. */
        private val SANE_OFFSET_MS = 4_000L..60_000L
        private const val OLDEST_MARGIN_MS = 10_000L
    }
}

/**
 * How late the viewer is on the Direct. Compares the stream's own clock with a monotonic one, so a
 * wrong device clock changes nothing, and neither do the steps by which manifests move the window.
 */
class LiveLag {
    /** The smallest delay of the live point seen so far. */
    private var livePointDelay: Long? = null

    /** The delay measured when playback started at the live point: the reference once known. */
    private var reference: Long? = null

    fun onWindow(window: LiveWindow, monotonicMs: Long) {
        val delay = monotonicMs - (window.wallClock(window.livePointMs) ?: return)
        livePointDelay = minOf(livePointDelay ?: delay, delay)
    }

    /** Playback (re)starts at the live point, at [positionMs]. */
    fun onLive(window: LiveWindow, positionMs: Long, monotonicMs: Long) {
        reference = monotonicMs - (window.wallClock(positionMs) ?: return)
    }

    fun behindMs(window: LiveWindow, positionMs: Long, monotonicMs: Long): Long {
        val wallClock = window.wallClock(positionMs) ?: return maxOf(0, window.livePointMs - positionMs)
        val zero = reference ?: livePointDelay ?: return 0
        return maxOf(0, monotonicMs - wallClock - zero)
    }

    companion object {
        /** From here « Revenir au direct » shows. Below one −10 s step, above a short rebuffering. */
        const val BEHIND_MS = 5_000L

        fun isBehind(behindMs: Long): Boolean = behindMs >= BEHIND_MS
    }
}

object LiveProgrammes {
    /** [seen] with [now] added; the same start is the same programme, updated. */
    fun add(seen: List<LiveProgramme>, now: LiveProgramme): List<LiveProgramme> =
        seen.filter { it.startAt != now.startAt } + now

    /**
     * What was on air at [wallClockMs], the time on screen, among the programmes [seen] on this
     * Chaîne; null when it is before them. The newest one also covers the moment just before its
     * start: the stream runs a little behind the guide.
     */
    fun at(seen: List<LiveProgramme>, wallClockMs: Long): LiveProgramme? =
        seen.lastOrNull { wallClockMs >= it.startAt && wallClockMs < it.endAt }
            ?: seen.maxByOrNull { it.startAt }?.takeIf { it.startAt - wallClockMs in 0..GUIDE_LEAD_MS }

    /**
     * The stream's own time, when it can be compared with a programme's: null without one, or when it
     * is days away from [nowMs] (BFM TV's was 17 days ahead, SPEC « Direct RMC/BFM »).
     */
    fun guideTime(wallClockMs: Long?, nowMs: Long): Long? = wallClockMs?.takeIf { abs(it - nowMs) <= SANE_CLOCK_MS }

    /** Share of [programme] elapsed at [atMs], 0 to 1. */
    fun ratio(programme: LiveProgramme, atMs: Long): Float {
        val length = programme.endAt - programme.startAt
        if (length <= 0) return 0f
        return ((atMs - programme.startAt).toDouble() / length).coerceIn(0.0, 1.0).toFloat()
    }

    private const val GUIDE_LEAD_MS = 120_000L

    /** Longer than any window: a viewer may be hours late. */
    private const val SANE_CLOCK_MS = 24 * 3_600_000L
}

/** The Flux of the Direct player. */
sealed interface LiveFlux {
    /** Nothing: the app is away, or a new Chaîne is not settled yet. */
    object Idle : LiveFlux
    data class Resolving(val channel: LiveChannelId) : LiveFlux

    /** [request] is new for each resolution: one player each. */
    data class Ready(
        val channel: LiveChannelId,
        val request: Int,
        val stream: Stream,
        val start: LiveStart,
        /** The viewer paused the Flux it takes over from. */
        val paused: Boolean = false,
    ) : LiveFlux

    /** [cause] is why it did not resolve; null when it resolved but failed while playing. */
    data class Unavailable(val channel: LiveChannelId, val cause: Exception?) : LiveFlux
}

/** What « Connexion perdue » says comes next. */
enum class LiveLoss {
    /** The device has no network: one that comes back starts the Direct again. */
    OFFLINE,

    /** It has one that leads nowhere, or this broadcaster alone is out of reach: asked at [ReconnectPace]. */
    RETRYING,

    /** The same, and the time is up: only the viewer, or another network, starts it again. */
    STOPPED,
}

/**
 * [channel] is what the banner names; [flux] follows once the viewer stops zapping. [loss]:
 * « Connexion perdue », null without it. It stays through the automatic attempts, whatever [flux]
 * is meanwhile, until the first image.
 */
data class LiveState(val channel: LiveChannelId, val flux: LiveFlux, val loss: LiveLoss? = null) {
    val lost: Boolean get() = loss != null

    /** « Flux indisponible » is about the Chaîne on the banner. */
    val unavailable: LiveFlux.Unavailable? get() = (flux as? LiveFlux.Unavailable)?.takeIf { it.channel == channel }

    /** The Chaîne on the banner has no player yet: one that still plays is the Chaîne being left. */
    val settling: Boolean get() = (flux as? LiveFlux.Ready)?.channel != channel

    /** [playIntent] is the player's, null without one. A Flux on its way is meant to play. */
    fun meantToPlay(playIntent: Boolean?): Boolean = !lost && unavailable == null && (playIntent ?: true)
}

/** When the few seconds of the banner may start to run: never before its Chaîne is there. */
object LiveBanner {
    /**
     * [imageShown]: a first image takes up to 7 s on the box. Once it is there a pause does not
     * matter: a Chaîne left paused and found again within the zap delay has nothing to wait for.
     */
    fun leaves(settling: Boolean, imageShown: Boolean): Boolean = !settling && imageShown
}

object LiveChannels {
    /** A Chaîne the listing does not have (yet, or any more): named after its id, number 0 for none. */
    fun unlisted(id: LiveChannelId): LiveChannel {
        val name = id.value.split('-').filter { it.isNotEmpty() }.joinToString(" ") { word ->
            if (word.length <= 3 && word.any { it.isLetter() }) word.uppercase() else word.replaceFirstChar { it.uppercase() }
        }
        return LiveChannel(id, name, number = 0, logoUrl = null, now = null)
    }
}

/**
 * Which Chaîne plays and from which Flux. A zap changes [LiveState.channel] at once; the Flux is
 * resolved [ZAP_SETTLE_MS] after the last one. Each resolution is its own request: whatever answers
 * late (an OkHttp call may outlive its cancellation) is dropped, and nothing waits for it.
 *
 * A Flux lost to the network ([LiveConnection]) is [LiveState.lost]: asked again by itself, one
 * attempt at a time, when a network comes back or at the pace of [ReconnectPace]. The viewer's next
 * move, or leaving, ends that.
 *
 * Nothing here is written anywhere: the Direct has neither Progression nor « vu ».
 */
class LivePlayerModel(
    channel: LiveChannelId,
    private val scope: CoroutineScope,
    private val resolve: suspend (LiveChannelId) -> Stream,
    private val next: (LiveChannelId, Int) -> LiveChannel,
    /** Milliseconds that never jump, for [ReconnectPace]. */
    private val elapsed: () -> Long,
) {
    private val published = MutableStateFlow(LiveState(channel, LiveFlux.Idle))
    val state: StateFlow<LiveState> = published.asStateFlow()

    private var started = false
    private var request = 0
    private var resolving: Job? = null
    private var settling: Job? = null

    /** A zap waits for [release] instead of [settling]. */
    private var held = false

    /** Playback errors since [STEADY_MS] of playback. */
    private var failures = 0

    /** Playback since the last error, stalls and pauses left out. */
    private var playedMs = 0L
    private var playedCount: Job? = null

    /** Where « Réessayer », or a resume after an error during a pause, starts again. */
    private var restart: LiveStart = LiveStart.Live

    /** The Flux failed while paused: nothing moves until the viewer resumes. */
    private var broken = false

    private val pace = ReconnectPace()

    /** When the next automatic attempt starts, null for none; [waiting] waits for it. */
    private var due: Long? = null
    private var waiting: Job? = null

    /** The Flux lost to the network was paused: the next one starts paused. */
    private var lostPaused = false

    /** The device's default network, null without one. */
    private var network: Any? = null

    /** Nothing of the system is over the app. */
    private var front = false

    /** The app is on screen: the Chaîne starts, or starts again, at live. */
    fun start() {
        if (started) return
        started = true
        failures = 0
        clearLoss()
        open(LiveStart.Live)
    }

    /** The app left the screen: no Flux, and none on its way. */
    fun stop() {
        started = false
        unsettle()
        clearLoss()
        abandon()
    }

    /** False when no other Chaîne is known. */
    fun zap(step: Int): Boolean {
        if (!started) return false
        val from = state.value
        val to = try {
            next(from.channel, step).id
        } catch (_: NoSuchElementException) {
            return false
        }
        return zapTo(to)
    }

    /**
     * To the Chaîne [to], chosen in the list: the same pause before its Flux as a [zap]. [atOnce]: chosen
     * by its number, there is nothing more to wait for. False when it is on already.
     */
    fun zapTo(to: LiveChannelId, atOnce: Boolean = false): Boolean {
        val from = state.value
        if (!started) return false
        if (to == from.channel) {
            // Just zapped to, then chosen by its number: the rest of the delay is of no use.
            if (atOnce && settling?.isActive == true) {
                unsettle()
                settle()
            }
            return false
        }
        unsettle()
        clearLoss()
        // A Flux still on its way is of no use any more, even when the viewer comes back to it.
        if (from.flux is LiveFlux.Resolving || from.lost) abandon()
        published.value = state.value.copy(channel = to)
        if (atOnce) settle() else settleLater()
        return true
    }

    private fun settleLater() {
        settling = scope.launch {
            delay(ZAP_SETTLE_MS)
            settle()
        }
    }

    private fun unsettle() {
        settling?.cancel()
        held = false
    }

    /** A number is being typed: the Chaîne of a [zap] still on the banner does not start under it. */
    fun hold() {
        if (settling?.isActive != true) return
        settling?.cancel()
        held = true
    }

    /** Nothing is typed any more: the zap goes on, unless the number opens another Chaîne ([zapTo]). */
    fun release() {
        if (!held) return
        held = false
        settleLater()
    }

    fun retry() {
        failures = 0
        clearLoss()
        pace.onAttempt(elapsed())
        open(restart)
    }

    /** The viewer moved: a Flux that failed during the pause starts again there, not where it failed. */
    fun onMoved(to: LiveStart) {
        if (broken) restart = to
    }

    /** True when a Flux that failed during the pause is resolved again, instead of played. */
    fun resume(): Boolean {
        if (!broken) return false
        clearLoss()
        // Just after a zap: the time of the Chaîne being left means nothing on the new one.
        if ((state.value.flux as? LiveFlux.Ready)?.channel != state.value.channel) settle() else open(restart)
        return true
    }

    /**
     * Playback of [request] began, or stopped (a pause, a stall): [STEADY_MS] of it since the last
     * error prove the Flux, and the connection, in one go or not. Counted by the second.
     */
    fun onPlaying(request: Int, playing: Boolean) {
        if (request != this.request) return
        playedCount?.cancel()
        if (!playing || (failures == 0 && !pace.running)) return
        playedCount = scope.launch {
            while (playedMs < STEADY_MS) {
                delay(PLAYED_STEP_MS)
                playedMs += PLAYED_STEP_MS
            }
            failures = 0
            pace.reset()
        }
    }

    /** The first image of [request] is on screen: « Connexion perdue » goes. */
    fun onImage(request: Int) {
        val now = state.value
        if (!now.lost || request != (now.flux as? LiveFlux.Ready)?.request) return
        lostPaused = false
        due = null
        published.value = now.copy(loss = null)
    }

    /** The default network of the device: null without one, another value when it changes. */
    fun onNetwork(network: Any?) {
        if (network == this.network) return
        this.network = network
        if (!state.value.lost) return
        // During an attempt, for the next one: this one may have begun on the network before.
        due = network?.let { pace.networkBack(elapsed()) }
        if (network == null) published.value = state.value.copy(loss = LiveLoss.OFFLINE)
        waitForDue()
    }

    /**
     * [front] ([AppFront]) is false on the box under a system dialog, which pauses the player: no attempt goes on there, and
     * the one under way starts again afterwards. [paused] is what the viewer had asked of its player
     * before that, null without one.
     */
    fun onFront(front: Boolean, paused: Boolean? = null) {
        this.front = front
        if (!front && state.value.lost && state.value.flux != LiveFlux.Idle) {
            paused?.let { lostPaused = it }
            abandon()
            due = if (network == null) null else pace.soonest(elapsed())
        }
        waitForDue()
    }

    /**
     * The player of [request] failed or ended. [behindWindow]: it fell out of the live window.
     * [at]: where the next Flux starts. Whatever the error, the first one resolves a new Flux
     * silently, for a new player: a signed URL or a licence token never serves twice, and Media3
     * does not say what an unexpected error leaves behind. Another before [STEADY_MS] of playback
     * shows the panel, with one more chance out of the window: the oldest point is close to its
     * edge, a slow first image may lose it, so live comes next, silently, and then the panel.
     *
     * [cause] tells a network failure: without a network, or when the connection was not proved since
     * the last one, « Connexion perdue » at once instead of the silent new Flux.
     */
    fun onError(request: Int, behindWindow: Boolean, at: LiveStart, paused: Boolean, cause: Exception?) {
        val ready = state.value.flux as? LiveFlux.Ready ?: return
        if (request != ready.request || broken) return
        playedCount?.cancel()
        playedMs = 0
        failures++
        // A long pause leaves the window by itself: that is no failure of its oldest point.
        restart = if (behindWindow && !paused && failures > 1) LiveStart.Live else at
        val lost = state.value.lost
        lostPaused = lost && paused
        when {
            paused && !lost -> broken = true
            // Another Chaîne is about to play: no Flux for the one left behind.
            ready.channel != state.value.channel -> abandon()
            !behindWindow && isCut(cause) && (failures > 1 || network == null || pace.running) -> lose()
            failures > (if (behindWindow) 2 else 1) -> {
                abandon()
                clearLoss()
                published.value = state.value.copy(flux = LiveFlux.Unavailable(ready.channel, cause = null))
            }
            else -> open(restart)
        }
    }

    private fun settle() {
        val now = state.value
        // Back on the Chaîne that never stopped playing.
        if ((now.flux as? LiveFlux.Ready)?.channel == now.channel) return
        failures = 0
        open(LiveStart.Live)
    }

    private fun isCut(error: Exception?) = LiveConnection.isCut(error, online = network != null, state.value.lost)

    /** « Connexion perdue »: the next attempt comes with a network, or at its pace. */
    private fun lose() {
        val shown = state.value.lost
        abandon()
        // A network that came back during the attempt has set its own time.
        due = if (network == null) null else due ?: pace.next(elapsed(), shown)
        val loss = if (network == null) LiveLoss.OFFLINE else if (due == null) LiveLoss.STOPPED else LiveLoss.RETRYING
        published.value = state.value.copy(loss = loss)
        waitForDue()
    }

    /** One attempt at a time: the next one is not even planned before this one has failed. */
    private fun waitForDue() {
        waiting?.cancel()
        val at = due ?: return
        if (!front || !state.value.lost || state.value.flux != LiveFlux.Idle) return
        waiting = scope.launch {
            delay(at - elapsed())
            due = null
            pace.onAttempt(elapsed())
            failures = 0
            open(restart)
        }
    }

    /** No more « Connexion perdue », nor attempts of its own. */
    private fun clearLoss() {
        waiting?.cancel()
        due = null
        pace.reset()
        lostPaused = false
        published.value = state.value.copy(loss = null)
    }

    private fun abandon() {
        request++
        resolving?.cancel()
        playedCount?.cancel()
        playedMs = 0
        broken = false
        published.value = state.value.copy(flux = LiveFlux.Idle)
    }

    private fun open(start: LiveStart) {
        unsettle()
        abandon()
        restart = start
        val mine = request
        val channel = state.value.channel
        published.value = state.value.copy(flux = LiveFlux.Resolving(channel))
        resolving = scope.launch {
            val flux = resolveTwice(channel, mine, start)
            if (mine != request) return@launch
            if (flux is LiveFlux.Unavailable) {
                if (isCut(flux.cause)) return@launch lose()
                clearLoss()
            }
            published.value = state.value.copy(flux = flux)
        }
    }

    private suspend fun resolveTwice(channel: LiveChannelId, mine: Int, start: LiveStart): LiveFlux {
        var cause: Exception? = null
        repeat(2) {
            try {
                return LiveFlux.Ready(channel, mine, resolve(channel), start, lostPaused)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                cause = error
                if (mine != request) return LiveFlux.Idle
                // One silent retry, as in replay; none for a refused account, which only the viewer can fix,
                // nor for a Flux refused to this country.
                if ((error as? AccountException)?.accountRefused == true || error is ContentUnavailableException) return LiveFlux.Unavailable(channel, error)
                // Nor without a network, or in an automatic attempt that finds it still down.
                if (isCut(error) && (network == null || state.value.lost)) return LiveFlux.Unavailable(channel, error)
            }
        }
        return LiveFlux.Unavailable(channel, cause)
    }

    companion object {
        /** Without a key for this long, the Chaîne on the banner starts. */
        const val ZAP_SETTLE_MS = 700L

        /** After this much playback the next error is a new one. */
        const val STEADY_MS = 30_000L
        private const val PLAYED_STEP_MS = 1_000L
    }
}
