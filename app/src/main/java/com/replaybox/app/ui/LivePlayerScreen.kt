package com.replaybox.app.ui

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.ui.PlayerView
import com.replaybox.R
import com.replaybox.app.ReplayboxApplication
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The Direct (SPEC « Lecteur du Direct », DESIGN.md « Direct player »): [channelId] at live, then
 * whatever Chaîne the viewer zaps to. The rules are in LivePlayerModel.kt, Media3 in
 * [LivePlayback]. It writes the choices made in Options, and in the Profile only what the viewer asks
 * for (issue #110, [LiveReplayModel]): Favoris, « vu ». No Progression, no « À suivre ».
 */
@Composable
fun LivePlayerScreen(
    channelId: LiveChannelId,
    onBack: () -> Unit,
    /** This Chaîne really plays (its first image is on screen), never one only zapped through. */
    onChannelPlaying: (LiveChannelId) -> Unit = {},
    /** « Plein écran », as in replay. */
    fullScreen: FullScreen = remember { FullScreen() },
) {
    val context = LocalContext.current
    val mobile = LocalMobile.current
    val catalog = ReplayboxApplication.liveCatalog
    val scope = rememberCoroutineScope()
    val model = remember {
        LivePlayerModel(
            channel = channelId,
            scope = scope,
            resolve = { id ->
                val stream = catalog.stream(id)
                // As in replay: never start on the defaults of settings still loading.
                withTimeoutOrNull(SETTINGS_WAIT_MS) { ReplayboxApplication.playbackPreferences.awaitLoaded() }
                stream
            },
            next = catalog::next,
            elapsed = SystemClock::elapsedRealtime,
        )
    }
    val channelPlaying by rememberUpdatedState(onChannelPlaying)
    val state by model.state.collectAsState()
    val flux = state.flux
    val unavailable = state.unavailable
    // What the error panel is about, null without it. The same through the automatic attempts of
    // « Connexion perdue »: neither the panel nor its focus moves.
    val failure: Any? = if (state.lost) CONNECTION_LOST else unavailable
    val settling = state.settling

    // The Chaînes as last listed: the one playing may leave the listing meanwhile.
    val channels by catalog.channels.collectAsState()
    val known = remember { HashMap<LiveChannelId, LiveChannel>() }
    channels.forEach { known[it.id] = it }
    val channel = known[state.channel] ?: catalog.named(state.channel) ?: LiveChannels.unlisted(state.channel)

    // As in replay: Back or the arrow leaves « Plein écran » first, an open overlay before that.
    val leave: () -> Unit = { if (fullScreen.asked) fullScreen.leave(autoRotate(context)) else onBack() }
    BackHandler(enabled = fullScreen.asked) { leave() }
    // A window held upright: the video at the top, the controls and the Chaînes under it.
    val framed = LocalUpright.current && !fullScreen.asked
    val listState = rememberLazyListState()
    // The app in its picture-in-picture window: the video alone, nothing over it.
    val pip = LocalPip.current
    val inPip = pip?.active == true

    // Overlays: at most one of the controls, Options and the banner; the error panel covers all.
    var controlsVisible by remember { mutableStateOf(false) }
    var optionsOpen by remember { mutableStateOf(false) }
    var bannerVisible by remember { mutableStateOf(true) }
    var bannerTick by remember { mutableStateOf(0) }
    var focused by remember { mutableStateOf<LiveControl?>(null) }
    var interaction by remember { mutableStateOf(0) }
    var playback by remember { mutableStateOf<LivePlayback?>(null) }
    var session by remember { mutableStateOf<LiveSession?>(null) }
    val viewRef = remember { mutableStateOf<PlayerView?>(null) }

    // Where the viewer is. It changes twice a second while something shows it: read it in callbacks,
    // derived states and the overlay, never here.
    var position by remember { mutableStateOf<LivePosition?>(null) }

    fun refreshPosition() {
        position = playback?.position()
    }

    fun showControls() {
        // Before they draw: the row and the delay of the last time would flash.
        refreshPosition()
        bannerVisible = false
        controlsVisible = true
        interaction++
    }

    fun showBanner() {
        controlsVisible = false
        optionsOpen = false
        bannerVisible = true
        bannerTick++
    }

    fun closePlayback() {
        val closing = playback ?: return
        playback = null
        // The next Flux has its own place: never this one's on its banner.
        position = null
        // Off the view first: it must not hand a surface to a released player.
        viewRef.value?.player = null
        session?.release()
        session = null
        closing.release()
    }

    // A TNT number typed on the remote (#102), over whatever is shown but Options.
    val dial = remember {
        LiveDial(scope, catalog.tntNumbers, catalog::numbered, catalog::byNumber, onTyping = { if (it) model.hold() else model.release() }) {
            val now = model.state.value
            // Its panel on screen, the Chaîne is not playing: typing its number asks for it again.
            if (it.id == now.channel && (now.lost || now.unavailable != null)) model.retry() else model.zapTo(it.id, atOnce = true)
            showBanner()
        }
    }
    val dialled by dial.state.collectAsState()

    val lifecycleOwner = LocalLifecycleOwner.current
    val front = remember { AppFront(mobile) }
    // Mobile, screen off: the sound goes on (#60).
    val sound = remember { ScreenOffSound(context.applicationContext, mobile) }
    val syncHold = remember { SyncHold(ReplayboxApplication.syncOrchestrator::setPlaying) }

    // One player alive: DisposableEffect releases the last Flux before it builds the next.
    val request = (flux as? LiveFlux.Ready)?.request
    val oneOffs = remember { LiveOneOffs() }
    fun open(flux: LiveFlux.Ready) {
        // Resolved on the way out, or on the box under a system dialog: nothing plays behind them.
        val startPaused = flux.paused || !(sound.active || front.at(lifecycleOwner.lifecycle.currentState))
        val before = playback
        val opened = LivePlayback(
            context,
            flux,
            mobile,
            ReplayboxApplication.playbackPreferences,
            oneOffs.of(flux.channel),
            startPaused,
            clock = catalog::now,
            object : LivePlayback.Events {
                override fun onPlaying(request: Int, playing: Boolean) {
                    model.onPlaying(request, playing)
                    if (!sound.active || !playing) return
                    syncHold.set(true)
                    // No image comes with the screen off: the sound is the proof that the Flux plays.
                    if (model.state.value.lost) model.onImage(request)
                }
                override fun onFirstFrame(request: Int, channel: LiveChannelId) {
                    channelPlaying(channel)
                    if (!model.state.value.lost) return
                    model.onImage(request)
                    // Back from « Connexion perdue »: where the viewer is, as after « Réessayer ».
                    if (playback?.playIntent == false) showControls() else showBanner()
                }
                override fun onError(request: Int, behindWindow: Boolean, at: LiveStart, paused: Boolean, cause: Exception?) =
                    model.onError(request, behindWindow, at, paused, cause)
                override fun onMoved(to: LiveStart) = model.onMoved(to)
                override fun onPaused() {
                    // A pause of the Chaîne being left says nothing of the one on the banner.
                    val now = model.state.value
                    if (sound.active) syncHold.set(false)
                    if (!optionsOpen && !now.settling && !now.lost) showControls()
                }
                override fun onResume(): Boolean = model.resume()
            },
        )
        // With the screen off, straight from the Flux before.
        session?.hand(opened.sessionPlayer)
            ?: run { session = LiveSession(context, mobile, opened.sessionPlayer, goLive = { playback?.goLive() }) }
        playback = opened
        before?.release()
        if (sound.active) sound.hideImage(opened.player)
        if (startPaused && !model.state.value.lost) showControls()
    }
    DisposableEffect(request) {
        // With the screen off the lifecycle observer below opens the next Flux, never this effect:
        // Compose may or may not run it then.
        if (flux is LiveFlux.Ready && !sound.active && playback?.request != request) open(flux)
        onDispose { if (!sound.active && playback?.request == request) closePlayback() }
    }

    // Home or standby stops and releases; coming back starts the same Chaîne at live. Done in the
    // observer: Compose applies no effect while the app is stopped. A pause alone (a system
    // dialog on top) keeps its position, and on mobile the video plays on ([AppFront]).
    var started by remember { mutableStateOf(false) }
    val network = remember { DefaultNetwork(context.applicationContext, onChange = model::onNetwork) }
    DisposableEffect(lifecycleOwner) {
        // What Compose no longer does with the screen off: the next Flux, and the programme shown.
        var hidden: Job? = null
        fun shown(): Boolean {
            hidden?.cancel()
            hidden = null
            return sound.onShown(playback?.player)
        }
        fun leaveApp() {
            // Before the pause below, which is not the viewer's.
            model.onFront(false, paused = playback?.let { !it.playIntent })
            playback?.pause()
            started = false
            closePlayback()
            model.stop()
            network.stop()
            syncHold.set(false)
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START && shown()) {
                // The Flux failed with the screen off and none took over.
                val now = (model.state.value.flux as? LiveFlux.Ready)?.request
                if (playback?.request != now) closePlayback()
                return@LifecycleEventObserver
            }
            if (event == Lifecycle.Event.ON_STOP) {
                dial.clear()
                val current = playback
                val playing = current != null && PlayerAudio.playing(current.playIntent, current.callSilenced) && !model.state.value.lost
                val goesOn = current != null && sound.onHidden(current.player, playing) {
                    // Unlocked on another app: as when leaving without picture-in-picture.
                    shown()
                    leaveApp()
                }
                if (goesOn) {
                    hidden = scope.launch {
                        launch { catalog.keepFresh() }
                        model.state.collect { now ->
                            val next = now.flux as? LiveFlux.Ready ?: return@collect
                            if (playback?.request != next.request) open(next)
                        }
                    }
                    return@LifecycleEventObserver
                }
            }
            val change = front.change(event)
            if (change == false) {
                // Before the pause below, which is not the viewer's.
                model.onFront(false, paused = playback?.let { !it.playIntent })
                playback?.pause()
            }
            when (event) {
                Lifecycle.Event.ON_START -> {
                    started = true
                    network.start()
                    model.start()
                    showBanner()
                }
                Lifecycle.Event.ON_STOP -> {
                    started = false
                    closePlayback()
                    model.stop()
                    network.stop()
                    // Here: a Flux on its way has no player whose pause would have released it.
                    syncHold.set(false)
                }
                else -> Unit
            }
            if (change == true) model.onFront(true)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (shown()) closePlayback()
            network.stop()
        }
    }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { catalog.keepFresh() }
    }

    // Synchro (SPEC « Synchro : déclencheurs »): held while the Direct is meant to play, as in replay. A
    // zap is no pause, or each one would ask for a Sync.
    val holdsSync = PlayerAudio.holdsSync(playWhenReady = state.meantToPlay(playback?.playIntent), ended = false, started = started)
    // Each time, not on a change: back from Home the value may be the one before leaving.
    SideEffect { syncHold.set(holdsSync) }
    DisposableEffect(Unit) { onDispose { syncHold.set(false) } }

    LaunchedEffect(playback, controlsVisible, bannerVisible, framed, inPip) {
        refreshPosition()
        while (controlsVisible || bannerVisible || framed || inPip) {
            delay(500)
            refreshPosition()
        }
    }

    // Programmes of this Chaîne since it is on: late, the viewer may still be in the one before.
    val seen = remember(state.channel) { mutableStateListOf<LiveProgramme>() }
    LaunchedEffect(state.channel, channel.now) {
        val now = channel.now ?: return@LaunchedEffect
        val updated = LiveProgrammes.add(seen, now)
        seen.clear()
        seen.addAll(updated)
    }
    // For the loops below: they outlive a zap away and back, which keeps the player but not the list.
    val seenNow by rememberUpdatedState(seen)
    fun onScreen(): LiveOnScreen {
        val at = position.takeUnless { state.settling }
        val guideAt = catalog.now()
        // Without the stream's clock (Flux on its way, no time in the manifest, or an absurd one): what the guide says.
        val watchedAt = LiveProgrammes.guideTime(at?.wallClockMs, guideAt)
        return LiveOnScreen(
            channel = channel,
            programme = if (watchedAt != null) LiveProgrammes.at(seen, watchedAt) else channel.now?.takeIf { guideAt < it.endAt },
            watchedAtMs = watchedAt ?: guideAt,
            onAirAtMs = watchedAt?.plus(at?.behindMs ?: 0) ?: guideAt,
            behindMs = at?.behindMs,
        )
    }

    // The replay of what is on screen: Favoris and « vu » (issue #110).
    val replay = remember {
        LiveReplayModel(
            Providers.liveMatcher,
            ReplayboxApplication.catalog,
            ReplayboxApplication.liveMarks,
            ReplayboxApplication.liveWatchTime,
            profile = { ReplayboxApplication.profiles.currentProfile.value.id },
            scope = scope,
            writes = ReplayboxApplication.appScope,
        )
    }
    val offer by replay.offer.collectAsState()
    LaunchedEffect(playback) {
        val playing = playback ?: return@LaunchedEffect
        var last: Long? = null
        while (true) {
            val now = model.state.value
            // Between two Chaînes the one before plays on, under the other one's banner.
            val at = playing.position()?.takeUnless { now.settling }
            // Without the stream's clock, the guide's, late by what the player says.
            val time = at?.let { LiveProgrammes.guideTime(it.wallClockMs, catalog.now()) ?: (catalog.now() - it.behindMs) }
            if (time != null) replay.onScreen(now.channel, LiveProgrammes.at(seenNow, time))
            // Screen off, only the sound goes on: nothing is seen.
            val inSight = playing.isPlaying && !sound.active
            if (time != null && inSight) last?.let { replay.watched(it, time) }
            last = time?.takeIf { inSight }
            delay(1_000)
        }
    }
    LaunchedEffect(settling) { if (settling) replay.onScreen(null, null) }

    // The media notification says what plays, screen off included: read here, not from the composition.
    LaunchedEffect(playback) {
        val playing = playback?.takeIf { mobile } ?: return@LaunchedEffect
        while (true) {
            val on = catalog.channels.value.firstOrNull { it.id == model.state.value.channel } ?: channel
            val at = playing.position()
            val programme = at?.wallClockMs?.let { LiveProgrammes.at(seenNow, it) } ?: on.now?.takeIf { catalog.now() < it.endAt }
            playing.describe(programme?.title, on.name, on.logoUrl)
            session?.offerLive(behind = at?.behind == true)
            delay(1_000)
        }
    }

    /**
     * The start « Recommencer » goes back to: that of the programme on screen, behind the viewer. None when
     * the stream's clock cannot be compared with the guide's.
     */
    fun restartAt(): Long? {
        val at = position?.takeUnless { state.settling } ?: return null
        val watchedAt = at.wallClockMs ?: return null
        return LiveProgrammes.at(seen, watchedAt)?.startAt?.takeIf { at.window.restartPosition(it, at.positionMs) != null }
    }

    val tracks = playback?.tracks
    // Derived: this screen recomposes when the row changes, not at each position.
    // Upright, the two actions have their own row under the controls: Options does not repeat them.
    val hasOptions by rememberUpdatedState(tracks?.hasOptions == true || (tracks != null && offer != null && !framed))
    val controls by remember(seen, tracks) {
        derivedStateOf(structuralEqualityPolicy()) {
            LiveRow.controls(
                behind = position?.behind == true && !state.settling,
                canRestart = restartAt() != null,
                hasSubtitles = tracks?.hasText == true,
                hasOptions = hasOptions,
            )
        }
    }
    val subtitleStyle by ReplayboxApplication.subtitleStyle.style.collectAsState()
    val rows = if (tracks != null && optionsOpen) {
        listOfNotNull(offer?.takeUnless { framed }?.let { liveOfferRow(it, replay::togglePin, replay::toggleSeen) }) +
            optionRows(tracks, speed = null, style = subtitleStyle, onStyle = { ReplayboxApplication.subtitleStyle.set(it) }, onSpeed = {})
    } else {
        emptyList()
    }

    fun openOptions() {
        if (!hasOptions) return
        dial.clear()
        controlsVisible = false
        bannerVisible = false
        optionsOpen = true
    }

    fun closeOptions() {
        optionsOpen = false
        showControls()
    }
    // The Flux went away under the panel (a silent recovery): no empty panel.
    LaunchedEffect(optionsOpen, rows.isEmpty()) { if (rows.isEmpty()) optionsOpen = false }
    // Nothing waits under the error panel.
    LaunchedEffect(failure) {
        if (failure == null) return@LaunchedEffect
        controlsVisible = false
        optionsOpen = false
    }

    fun zap(step: Int) {
        dial.clear()
        if (model.zap(step)) showBanner()
    }

    fun seekBack() {
        playback?.seekBack()
        refreshPosition()
    }

    fun seekForward(): Boolean = (playback?.seekForward() == true).also { refreshPosition() }

    // Picture-in-picture. An image came since the Direct was opened: from then on the app may be reduced.
    var seenOnce by remember { mutableStateOf(false) }
    val imageShown = playback?.firstFrameSeen == true
    LaunchedEffect(imageShown) { if (imageShown) seenOnce = true }
    // Derived: the position changes twice a second.
    val behind by remember { derivedStateOf { position?.behind == true } }
    val pipContent = if (failure != null) {
        PipRules.FAILED
    } else {
        PipRules.live(
            playing = playback?.let { PlayerAudio.playing(it.playIntent, it.callSilenced) } ?: true,
            behind = behind,
            ready = !settling && playback != null,
            seen = seenOnce,
        )
    }
    PipPlayer(pipContent) { action ->
        when (action) {
            PipAction.BACK10 -> seekBack()
            PipAction.PLAY, PipAction.PAUSE -> playback?.togglePlayPause()
            PipAction.GO_LIVE -> playback?.goLive()
            PipAction.RETRY -> model.retry()
            PipAction.FORWARD10 -> Unit
        }
        refreshPosition()
    }
    val reduce = pip?.takeIf { it.available && failure == null && seenOnce }?.let { { it.enter() } }
    // Back in the app, nothing left open.
    LaunchedEffect(inPip) {
        if (!inPip) return@LaunchedEffect
        optionsOpen = false
        controlsVisible = false
        bannerVisible = false
    }

    // The banner leaves 5 s after the last zap, never before the first image.
    val playing = !settling && playback?.isPlaying == true
    val bannerLeaves = LiveBanner.leaves(settling, imageShown = playback?.firstFrameSeen == true)
    LaunchedEffect(bannerTick, bannerVisible, bannerLeaves) {
        if (bannerVisible && bannerLeaves) {
            delay(OVERLAY_MS)
            bannerVisible = false
        }
    }
    // The controls too, after the last key while playing; paused, they stay.
    LaunchedEffect(controlsVisible, interaction, playing) {
        if (controlsVisible && playing) {
            delay(OVERLAY_MS)
            controlsVisible = false
        }
    }
    LaunchedEffect(controlsVisible, framed) { if (!controlsVisible && !framed) focused = null }

    val rootFocus = remember { FocusRequester() }
    val rowFocus = remember { FocusRequester() }
    // Down cleared the number typed: the row it goes to comes back with the next frame.
    var rowAsked by remember { mutableStateOf(false) }
    // The number typed takes the place of the control row, and its focus. Framed, it takes nothing.
    LaunchedEffect(controlsVisible, optionsOpen, failure, dialled != null && !framed) {
        withFrameNanos { }
        val toRow = rowAsked
        rowAsked = false
        // Options focuses its selected chip, the error panel its button.
        if (optionsOpen || failure != null) return@LaunchedEffect
        if (toRow && runCatching { rowFocus.requestFocus() }.isSuccess) return@LaunchedEffect
        runCatching { rootFocus.requestFocus() }
    }
    // « Revenir au direct » leaves the row once pressed: no button has focus, OK pauses again.
    // The removed button may already have reported its loss, so « no button focused » counts too.
    LaunchedEffect(controls) {
        if (!controlsVisible) return@LaunchedEffect
        withFrameNanos { }
        if (focused == null || LiveRow.focusLost(focused, controls)) {
            focused = null
            runCatching { rootFocus.requestFocus() }
        }
    }
    fun keyFocus() = LiveKeys.focus(controlsVisible || framed, optionsOpen, focused != null, unavailable = failure != null)
    // Neither is on: Back leaves the player.
    val back = LiveKeys.back(keyFocus())
    // Framed, the controls are part of the page: Back has nothing to hide.
    BackHandler(enabled = back == LiveKeys.Back.HIDE_CONTROLS && !framed) { controlsVisible = false }
    BackHandler(enabled = back == LiveKeys.Back.CLOSE_OPTIONS) { closeOptions() }
    // The key never comes this far while a number is typed, a gesture does.
    BackHandler(enabled = dialled?.typing == true) { dial.back() }

    val smallVideo = framed && isPortraitLayout
    val pipHeight = pipHeightDp()
    LaunchedEffect(subtitleStyle, smallVideo, pipHeight) {
        viewRef.value?.subtitleView?.applyStyle(subtitleStyle, smallVideo = smallVideo, pipHeightDp = pipHeight)
    }
    LaunchedEffect(controlsVisible, optionsOpen, offer != null, bannerVisible, framed, inPip, dialled != null) {
        viewRef.value?.liftCaptions(
            when {
                // Nothing over the framed video, nor in the window.
                framed || inPip -> 0f
                optionsOpen -> if (offer != null) CAPTIONS_ABOVE_LIVE_OFFER else CAPTIONS_ABOVE_OPTIONS
                dialled != null -> CAPTIONS_ABOVE_BANNER
                controlsVisible -> CAPTIONS_ABOVE_CONTROLS
                bannerVisible -> CAPTIONS_ABOVE_BANNER
                else -> 0f
            },
        )
    }

    val glyph = if (failure != null) CentreGlyph.Kind.NONE else playback?.let {
        CentreGlyph.of(it.playIntent, it.callSilenced, it.buffering, ended = false, resumePrompt = false, nextUp = false, optionsOpen = optionsOpen)
    } ?: CentreGlyph.Kind.LOADING
    var lastGlyph by remember { mutableStateOf(CentreGlyph.Kind.NONE) }
    var playFlash by remember { mutableStateOf(0) }
    LaunchedEffect(glyph) {
        if (CentreGlyph.flashesPlay(lastGlyph, glyph, playback?.playIntent == true)) playFlash++
        lastGlyph = glyph
    }

    val pace = remember { ZapPace() }
    Box(
        Modifier
            .fillMaxSize()
            .background(Rb.ground)
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                val focus = keyFocus()
                val covered = dial.state.value != null
                if (dial.onKey(native.keyCode, event.type == KeyEventType.KeyDown, native.repeatCount, LiveKeys.takesDigits(focus))) {
                    // Its button leaves with the control row: no key may fall in between. A lone 0 shows nothing.
                    if (focus == LiveKeys.Focus.ROW && !framed && dial.state.value != null) runCatching { rootFocus.requestFocus() }
                    return@onPreviewKeyEvent true
                }
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent LiveKeys.isChannelKey(native.keyCode)
                interaction++
                when (LiveKeys.action(native.keyCode, focus, native.repeatCount)) {
                    LiveKeys.Action.NONE -> false
                    LiveKeys.Action.SWALLOW -> true
                    LiveKeys.Action.SHOW -> { showControls(); true }
                    LiveKeys.Action.NEXT_CHANNEL -> { if (pace.accepts(native.repeatCount, native.eventTime)) zap(1); true }
                    LiveKeys.Action.PREVIOUS_CHANNEL -> { if (pace.accepts(native.repeatCount, native.eventTime)) zap(-1); true }
                    // Nothing to steer until the Chaîne on the banner plays.
                    LiveKeys.Action.SEEK_BACK -> { if (!settling) { seekBack(); showControls() }; true }
                    LiveKeys.Action.SEEK_FORWARD -> { if (!settling) { seekForward(); showControls() }; true }
                    LiveKeys.Action.PLAY_PAUSE -> { if (!settling) { playback?.togglePlayPause(); showControls() }; true }
                    LiveKeys.Action.ENTER_ROW -> { if (covered && !framed) rowAsked = true else runCatching { rowFocus.requestFocus() }; true }
                    LiveKeys.Action.LEAVE_ROW -> { runCatching { rootFocus.requestFocus() }; true }
                    LiveKeys.Action.TOGGLE_SUBTITLES -> (tracks?.hasText == true).also { if (it) tracks?.toggleSubtitles() }
                    LiveKeys.Action.OPTIONS -> { if (optionsOpen) closeOptions() else if (!settling) openOptions(); true }
                }
            },
    ) {
        // Idle focus holder, a sibling of the overlays and never their parent (see PlayerScreen).
        Box(Modifier.fillMaxSize().focusRequester(rootFocus).focusable())
        val onControl: (LiveControl) -> Unit = { control ->
            interaction++
            when (control) {
                LiveControl.BACK10 -> seekBack()
                LiveControl.FORWARD10 -> seekForward()
                LiveControl.RESTART -> restartAt()?.let { playback?.restart(it) }
                LiveControl.GO_LIVE -> playback?.goLive()
                LiveControl.SUBTITLES -> tracks?.toggleSubtitles()
                LiveControl.OPTIONS -> openOptions()
            }
            refreshPosition()
        }
        val errorPanel: @Composable () -> Unit = {
            val otherChannel = stringResource(if (mobile) R.string.live_error_zap_touch else R.string.live_error_zap)
            PlayerErrorPanel(
                title = channel.name,
                headline = stringResource(if (state.lost) R.string.live_lost_title else R.string.player_error_title),
                message = listOfNotNull(
                    when (state.loss) {
                        LiveLoss.OFFLINE, LiveLoss.RETRYING -> stringResource(R.string.live_lost_message)
                        LiveLoss.STOPPED -> stringResource(R.string.live_lost_stopped)
                        null -> unavailable?.let { error ->
                            LiveErrors.text(context, error.channel, error.cause) { ProviderGroups.byId(it)?.account?.hasCredentials() == true }
                        }
                    },
                    // Without a network no other Chaîne plays either.
                    otherChannel.takeIf { state.loss != LiveLoss.OFFLINE },
                ).joinToString(" "),
                focusKey = failure,
                framed = framed,
                onRetry = {
                    model.retry()
                    showBanner()
                },
            )
        }
        PlayerFrame(framed, video = {
        PlayerVideo(playback?.player, subtitleStyle, keepScreenOn = playback?.isPlaying == true) {
            // Between two Chaînes the view covers the last frame: with the ground, never black.
            it.setShutterBackgroundColor(Rb.ground.toArgb())
            viewRef.value = it
        }
        if (mobile) {
            LiveTouchLayer(
                optionsOpen = optionsOpen,
                // The framed video touches no edge of the screen: a swipe may start anywhere on it.
                edge = if (framed) 0.dp else SWIPE_EDGE,
                playIntent = playback?.takeUnless { settling || failure != null }?.let { PlayerAudio.playing(it.playIntent, it.callSilenced) },
                onTogglePlay = { playback?.togglePlayPause() },
                onCloseOptions = { closeOptions() },
                onSeek = { seek ->
                    interaction++
                    if (seek == PlayerTouch.Seek.BACK) { seekBack(); true } else seekForward()
                },
                onZap = { zap(it) },
            )
        }
        // In the window, its own buttons say « paused »: only the ring stays.
        if (!inPip || glyph == CentreGlyph.Kind.LOADING) PlayerCentre(glyph, playFlash, Modifier.align(Alignment.Center))
        when {
            inPip -> if (failure != null) PipMessage(stringResource(if (state.lost) R.string.live_lost_title else R.string.player_error_title))
            framed -> FrameButtons(leave, onFullScreen = { fullScreen.enter() }, onReduce = reduce)
            failure != null -> errorPanel()
            optionsOpen && rows.isNotEmpty() -> OptionsPanel(
                rows = rows,
                modifier = Modifier.align(Alignment.BottomStart),
                // Mobile: a tap between two chips stays in the panel; above the rows it closes it.
                rowsModifier = if (mobile) Modifier.pointerInput(Unit) { detectTapGestures { } } else Modifier,
            )
            // Drawn below, in its place.
            dialled != null -> Unit
            controlsVisible -> LiveOverlay({ onScreen() }, Modifier.align(Alignment.BottomStart)) {
                LiveControlRow(
                    controls = controls,
                    subtitlesOn = tracks?.subtitlesOn == true,
                    firstRequester = rowFocus,
                    onFocusChanged = {
                        focused = it
                        interaction++
                    },
                    onControl = onControl,
                )
            }
            bannerVisible -> LiveOverlay({ onScreen() }, Modifier.align(Alignment.BottomStart))
        }
        // Over « Flux indisponible » too, which stays.
        dialled?.takeUnless { framed || inPip || (optionsOpen && rows.isNotEmpty()) }?.let {
            LiveDialOverlay(it, catalog::now, Modifier.align(Alignment.BottomStart))
        }
        // Mobile: a way out while nothing plays and with the controls, as in replay.
        if (mobile && !framed && !inPip && !optionsOpen && (controlsVisible || playback == null || failure != null)) {
            PlayerBackArrow(leave, Modifier.align(Alignment.TopStart))
        }
        if (reduce != null && !framed && !inPip && controlsVisible) PlayerReduceButton(reduce, Modifier.align(Alignment.TopEnd))
        }, below = {
            if (optionsOpen && rows.isNotEmpty() && failure == null) {
                FrameOptions(rows, onClose = { closeOptions() })
            } else {
                val clock = liveClock(catalog)
                PlayerBelow(
                    listState,
                    top = {
                        if (failure != null) {
                            errorPanel()
                        } else {
                            LiveFrameHeader { onScreen() }
                            LiveFrameControls(controls, subtitlesOn = tracks?.subtitlesOn == true, onControl = onControl)
                            LiveFrameOffer(offer, replay::togglePin, replay::toggleSeen)
                        }
                    },
                    extra = if (failure == null) OFFER_HEIGHT else 0.dp,
                    list = {
                        item(key = "channels") { ListTitle(stringResource(R.string.live_channels)) }
                        items(channels, key = { it.id.value }) { listed ->
                            LiveChannelRow(listed, clock, selected = listed.id == state.channel) {
                                dial.clear()
                                if (model.zapTo(listed.id)) showBanner()
                            }
                        }
                    },
                )
            }
        })
    }
}

/**
 * Touch on the video, mobile only: a tap plays or pauses, a double-tap seeks 10 s, as in replay,
 * and a vertical swipe changes Chaîne. [playIntent] is null while the Chaîne on the banner does
 * not play yet: only the swipe works then.
 */
@Composable
private fun LiveTouchLayer(
    optionsOpen: Boolean,
    /** Left to the system bars at the top and bottom of the video. */
    edge: Dp,
    playIntent: Boolean?,
    onTogglePlay: () -> Unit,
    onCloseOptions: () -> Unit,
    /** False when there was nothing to seek to: no flash. */
    onSeek: (PlayerTouch.Seek) -> Boolean,
    onZap: (Int) -> Unit,
) {
    var flash by remember { mutableStateOf(PlayerTouch.Seek.NONE) }
    var flashTick by remember { mutableStateOf(0) }
    LaunchedEffect(flashTick) {
        if (flashTick == 0) return@LaunchedEffect
        delay(PLAYER_FLASH_MS.toLong())
        flash = PlayerTouch.Seek.NONE
    }
    val options by rememberUpdatedState(optionsOpen)
    val ready by rememberUpdatedState(playIntent != null)
    val togglePlay by rememberUpdatedState(onTogglePlay)
    val closeOptions by rememberUpdatedState(onCloseOptions)
    val seekTo by rememberUpdatedState(onSeek)
    val zap by rememberUpdatedState(onZap)
    val swipeEdge by rememberUpdatedState(edge)
    val press = remember { PressTrack() }

    // TalkBack: the video is the play/pause button; the swipe becomes two actions of it.
    val playPause = stringResource(if (playIntent == true) R.string.player_pause else R.string.action_play)
    val nextLabel = stringResource(R.string.live_next_channel)
    val previousLabel = stringResource(R.string.live_previous_channel)
    Box(
        Modifier
            .fillMaxSize()
            .semantics {
                if (playIntent != null && !optionsOpen) {
                    role = Role.Button
                    contentDescription = playPause
                    onClick(label = playPause) { togglePlay(); true }
                }
                customActions = listOf(
                    CustomAccessibilityAction(nextLabel) { zap(1); true },
                    CustomAccessibilityAction(previousLabel) { zap(-1); true },
                )
            }
            // Observes only (consumes nothing), on the Initial pass: the release is recorded before
            // detectTapGestures below reads it.
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    press.down(down.position, down.uptimeMillis)
                    val gesture = LiveGesture(down.position.x, down.position.y)
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val first = event.changes.firstOrNull { it.id == down.id }
                        first?.let { press.move(it.position, it.uptimeMillis) }
                        // A gesture taken by the system ends with its changes already consumed.
                        gesture.move(first?.position?.x, first?.position?.y, fingers = event.changes.size, taken = first?.isConsumed == true)
                    } while (event.changes.any { it.pressed })
                    val step = gesture.step(size.height.toFloat(), SWIPE_MIN.toPx(), swipeEdge.toPx())
                    if (step != 0) zap(step)
                }
            }
            .pointerInput(Unit) {
                val slop = viewConfiguration.touchSlop
                val longPress = viewConfiguration.longPressTimeoutMillis
                detectTapGestures(
                    onTap = {
                        when (PlayerTouch.tap(options, !ready, press.movedPx, press.heldMs, slop, longPress)) {
                            PlayerTouch.Tap.NONE -> Unit
                            PlayerTouch.Tap.TOGGLE_PLAY -> togglePlay()
                            PlayerTouch.Tap.CLOSE_OPTIONS -> closeOptions()
                        }
                    },
                    onDoubleTap = { offset ->
                        val seek = PlayerTouch.doubleTap(
                            offset.x,
                            size.width.toFloat(),
                            options,
                            !ready,
                            press.movedPx,
                            press.heldMs,
                            press.firstMovedPx,
                            press.firstHeldMs,
                            slop,
                            longPress,
                        )
                        if (seek != PlayerTouch.Seek.NONE && seekTo(seek)) {
                            flash = seek
                            flashTick++
                        }
                    },
                )
            },
    )
    SeekFlash(flash, Modifier.fillMaxSize())
}

/** « Connexion perdue », for what follows the error panel. */
private val CONNECTION_LOST = Any()

/** The banner and the controls leave after this long without a key while the video plays. */
private const val OVERLAY_MS = 5_000L

/** Longest wait for the Profile settings before a Flux starts, as in replay. */
private const val SETTINGS_WAIT_MS = 3_000L

/** Captions lift under the banner, shorter than the controls. */
private const val CAPTIONS_ABOVE_BANNER = 0.22f

/** The row of the two actions upright, its line and the air above them. */
private val OFFER_HEIGHT = 88.dp

/** Shortest vertical swipe that changes Chaîne, and the edge left to the system bars. */
private val SWIPE_MIN = 72.dp
private val SWIPE_EDGE = 40.dp
