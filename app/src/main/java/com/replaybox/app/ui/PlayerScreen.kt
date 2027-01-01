package com.replaybox.app.ui

import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaSession
import androidx.media3.ui.PlayerView
import com.replaybox.R
import com.replaybox.app.download.DownloadStatus
import com.replaybox.app.ReplayboxApplication
import com.replaybox.app.download.KeptFlux
import com.replaybox.core.data.NextUpWindow
import com.replaybox.core.data.SeasonEpisode
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.ProgressContext
import com.replaybox.core.model.Stream
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.m6.M6Parsers
import com.replaybox.provider.tf1.StreamResolutionException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private sealed interface PlayerState {
    object Resolving : PlayerState
    data class Ready(
        val stream: Stream,
        val resumeAtMs: Long?,
        /** Played from its Téléchargement. */
        val kept: KeptFlux? = null,
    ) : PlayerState
    /** [playback]: the Flux resolved but failed while playing. */
    data class Error(val message: String, val accountRequired: Boolean, val playback: Boolean = false, val offline: Boolean = false) : PlayerState
}

@Composable
/**
 * [autoResume]: the user already chose « Reprendre » (billboard, Reprendre
 * card, Programme hero), so playback resumes at once instead of asking again.
 */
fun PlayerScreen(
    episodeId: EpisodeId,
    title: String,
    progressContext: ProgressContext? = null,
    autoResume: Boolean = false,
    onPlayNext: (Episode) -> Unit = {},
    /** The Épisode ended with no Épisode suivant to play (none, or cancelled): leave the player. */
    onFinished: () -> Unit = {},
    /** Mobile back arrow in the controls: leaves the player at once. */
    onBack: () -> Unit = {},
    /** « Téléchargements », offered without a network (phone and tablet). */
    onOpenDownloads: () -> Unit = {},
    /** « Plein écran », held above the player: Épisode suivant keeps it. */
    fullScreen: FullScreen = remember { FullScreen() },
) {
    val provider = Providers.resolveEpisode(episodeId.value)
    val context = LocalContext.current
    val isM6 = episodeId.value.startsWith(M6Parsers.ID_PREFIX)
    var state by remember { mutableStateOf<PlayerState>(PlayerState.Resolving) }
    var attempt by remember { mutableStateOf(0) }
    val recovery = remember { PlaybackRecovery(SystemClock::elapsedRealtime) }
    val mobile = LocalMobile.current
    // The Téléchargement could not be read: the network then, for as long as this screen lives.
    var fileFailed by remember { mutableStateOf(false) }
    val offline = rememberOffline()
    val offlineNow by rememberUpdatedState(offline)
    val downloadItems = rememberDownloadItems()
    val profile by ReplayboxApplication.profiles.currentProfile.collectAsState()
    val downloads = remember(downloadItems, profile.id) {
        downloadItems.orEmpty().filter { profile.id in it.record.owners }.associate { it.record.episodeId to it.status }
    }
    fun failed(message: String, accountRequired: Boolean = false, playback: Boolean = false) {
        state = PlayerState.Error(message, accountRequired, playback, offline = mobile && Offline.now(context))
    }

    // Épisode suivant, looked up while the Flux resolves and plays (the next Saison's
    // Épisodes load now), so the panel never waits on the network. Needs the Programme.
    var next by remember { mutableStateOf<SeasonEpisode?>(null) }
    // The account of this broadcaster is missing here: a Téléchargement plays, what follows it may not.
    var noAccount by remember { mutableStateOf(false) }
    LaunchedEffect(episodeId) {
        val showId = progressContext?.showId ?: return@LaunchedEffect
        noAccount = withContext(Dispatchers.IO) { accountMissing(episodeId.value, Providers.all.map { it.channel.id }) }
        next = withContext(Dispatchers.IO) {
            runCatching { ReplayboxApplication.catalog.nextEpisode(provider, showId, episodeId) }.getOrNull()
        }
    }

    suspend fun resolve() {
        state = PlayerState.Resolving
        val kept = if (mobile && !fileFailed) ReplayboxApplication.keptFlux(episodeId) else null
        if (kept != null) {
            withTimeoutOrNull(SETTINGS_WAIT_MS) { ReplayboxApplication.playbackPreferences.awaitLoaded() }
            val resumeAtMs = recovery.resumeAtMs ?: ReplayboxApplication.catalog.resumeAtFor(episodeId)
            state = PlayerState.Ready(kept.stream, resumeAtMs, kept)
            return
        }
        // Said at once: a Provider's own attempts would keep the ring turning for 40 s.
        if (mobile && Offline.now(context)) return failed("")
        var failures = 0
        while (true) {
            try {
                val stream = provider.stream(episodeId)
                // The current Profile's subtitles and audio are read synchronously when the
                // player is built: never start it on the defaults of a load still running (the
                // load starts at launch and takes milliseconds; the bound only guards a stuck disk).
                withTimeoutOrNull(SETTINGS_WAIT_MS) { ReplayboxApplication.playbackPreferences.awaitLoaded() }
                val resumeAtMs = recovery.resumeAtMs ?: ReplayboxApplication.catalog.resumeAtFor(episodeId)
                state = PlayerState.Ready(stream, resumeAtMs)
                return
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: ContentUnavailableException) {
                // An answer, not a breakdown: asking again would give the same one.
                state = PlayerState.Error(context.getString(unavailableText(error.reason)), accountRequired = false)
                return
            } catch (error: Exception) {
                failures += 1
                // A refusal (403, 429) is never replayed without the viewer (SPEC « Provider Arte »).
                if (failures >= 2 || (mobile && Offline.now(context)) || ReplayErrors.isRefusal(error)) {
                    val account = error is StreamResolutionException && error.accountOrDrmRequired
                    failed(ReplayErrors.text(context, episodeId.value, error), account)
                    return
                }
            }
        }
    }

    LaunchedEffect(attempt) { resolve() }

    // Back, or the arrow, leaves « Plein écran » first. Declared before the overlays' own handlers:
    // one of them open takes Back before this.
    val leave: () -> Unit = { if (fullScreen.asked) fullScreen.leave(autoRotate(context)) else onBack() }
    BackHandler(enabled = fullScreen.asked) { leave() }
    // A window held upright: the video at the top, the controls and the Saison under it.
    val framed = LocalUpright.current && !fullScreen.asked
    // The app in its picture-in-picture window: the video alone, nothing over it.
    val pip = LocalPip.current
    val inPip = pip?.active == true
    val listState = rememberLazyListState()
    val season = rememberSeasonList(ReplayboxApplication.catalog, provider, progressContext?.showId, episodeId, wanted = framed, listState = listState)
    val frameTitle: @Composable () -> Unit = {
        val episodeTitle = progressContext?.episodeTitle ?: title
        FrameTitle(
            title = progressContext?.showTitle ?: title,
            line = shortEpisodeLabel(season?.season?.season?.number, season?.playing?.number, episodeTitle),
        )
    }

    when (val current = state) {
        is PlayerState.Resolving -> Box(Modifier.fillMaxSize().background(Rb.ground)) {
            PipPlayer(PipRules.resolving(started = recovery.resumeAtMs != null)) {}
            PlayerFrame(
                framed,
                video = {
                    LoadingRing(Modifier.align(Alignment.Center))
                    // Mobile: a way out while the Flux resolves (no controls yet, no navigation bar).
                    if (framed) FrameButtons(leave, onFullScreen = null)
                    else if (LocalMobile.current && !inPip) PlayerBackArrow(leave, Modifier.align(Alignment.TopStart))
                },
                below = {
                    PlayerBelow(
                        listState,
                        top = {
                            frameTitle()
                            // In place already, so the list does not move under a finger when the Flux comes.
                            FrameTimeline({ 0L }, { 0L }, enabled = false, onSeekTo = {}, onScrubbing = {})
                            EpisodeFrameControls(null, enabled = false, {}, {}, {}, {}, {})
                        },
                        list = { season?.let { seasonItems(it, started = false, { null }, { null }, onPlayNext, downloads) } },
                    )
                },
            )
        }
        is PlayerState.Error -> {
            val retry = {
                recovery.onUserRetry()
                attempt += 1
            }
            PipPlayer(PipRules.FAILED) { if (it == PipAction.RETRY) retry() }
            // The network is back: the message no longer holds.
            if (current.offline) LaunchedEffect(current) {
                delay(NETWORK_BACK_MS)
                snapshotFlow { offlineNow }.first { !it && !Offline.now(context) }
                retry()
            }
            val panel: @Composable () -> Unit = { PlayerErrorPanel(
                title = title,
                headline = stringResource(if (current.offline) R.string.offline_title else R.string.player_error_title),
                message = when {
                    current.offline -> stringResource(
                        remember(downloadItems) { Offline.reason(downloadItems?.find { it.record.episodeId == episodeId.value }, System.currentTimeMillis()) },
                    )
                    current.playback -> stringResource(R.string.player_error_playback)
                    !current.accountRequired -> current.message.ifBlank { stringResource(R.string.player_error_generic) }
                    isM6 -> stringResource(R.string.player_error_m6_account)
                    ReplayboxApplication.tf1Auth.hasCredentials() -> stringResource(R.string.player_error_tf1_content)
                    framed -> stringResource(R.string.player_error_tf1_account_portrait)
                    else -> stringResource(R.string.player_error_tf1_account)
                },
                focusKey = current,
                framed = framed,
                onDownloads = onOpenDownloads.takeIf { current.offline },
                onRetry = retry,
            ) }
            PlayerFrame(
                framed,
                video = {
                    if (inPip) {
                        PipMessage(stringResource(if (current.offline) R.string.offline_title else R.string.player_error_title))
                    } else if (framed) {
                        Box(Modifier.fillMaxSize().background(Rb.surface))
                        FrameButtons(leave, onFullScreen = null)
                    } else {
                        panel()
                        // Mobile: « Retour » next to « Réessayer », where the controls' arrow would be.
                        if (LocalMobile.current) PlayerBackArrow(leave, Modifier.align(Alignment.TopStart))
                    }
                },
                below = {
                    PlayerBelow(listState, top = { panel() }, list = { season?.let { seasonItems(it, started = false, { null }, { null }, onPlayNext, downloads) } })
                },
            )
        }
        is PlayerState.Ready -> PlayerSurface(
            episodeId = episodeId,
            stream = current.stream,
            kept = current.kept,
            resumeAtMs = current.resumeAtMs,
            progressContext = progressContext,
            // After a recovery, resume at once: no second prompt.
            autoResume = autoResume || recovery.resumeAtMs != null,
            // Without a network or the account, only one that is here: else the player closes at the end.
            next = next?.takeIf { Offline.goesOn(it.episode.id, downloadItems, System.currentTimeMillis(), reachable = !offline && !noAccount) },
            onPlayNext = onPlayNext,
            onFinished = onFinished,
            onBack = leave,
            framed = framed,
            onFullScreen = fullScreen::enter,
            frameTitle = frameTitle,
            season = season,
            downloads = downloads,
            listState = listState,
            recovery = recovery,
            onNewFlux = { attempt += 1 },
            onPlaybackError = { positionMs, paused, cause ->
                if (current.kept != null) fileFailed = true
                // The file of a Téléchargement is not the network's.
                val cut = current.kept == null && LiveConnection.isCut(cause, online = !Offline.now(context), lost = false)
                when (recovery.onError(positionMs, paused, cut)) {
                    PlaybackRecovery.Action.RETRY -> attempt += 1
                    PlaybackRecovery.Action.SHOW_ERROR ->
                        failed(message = "", playback = true)
                    PlaybackRecovery.Action.WAIT -> Unit
                }
            },
        )
    }
}

/** Why this Épisode cannot be watched now, on the error panel (DESIGN.md « Player »). */
internal fun unavailableText(reason: ContentUnavailableException.Reason): Int = when (reason) {
    ContentUnavailableException.Reason.NOT_YET_AVAILABLE -> R.string.player_error_not_yet
    ContentUnavailableException.Reason.EXPIRED -> R.string.player_error_expired
    ContentUnavailableException.Reason.GEOBLOCKED -> R.string.player_error_geoblocked
    ContentUnavailableException.Reason.AGE_SLOT -> R.string.player_error_age_slot
}

@Composable
private fun PlayerSurface(
    episodeId: EpisodeId,
    stream: Stream,
    kept: KeptFlux?,
    resumeAtMs: Long?,
    progressContext: ProgressContext?,
    autoResume: Boolean,
    next: SeasonEpisode?,
    onPlayNext: (Episode) -> Unit,
    onFinished: () -> Unit,
    onBack: () -> Unit,
    /** The window is held upright: controls and panels under the video, always there. */
    framed: Boolean,
    onFullScreen: () -> Unit,
    frameTitle: @Composable () -> Unit,
    season: SeasonList?,
    downloads: Map<String, DownloadStatus>,
    listState: LazyListState,
    /** Held above the player: a retry builds a new one. */
    recovery: PlaybackRecovery,
    /** The viewer resumes a Flux that failed during the pause. */
    onNewFlux: () -> Unit,
    /** Position to resume at, or null while the resume prompt is still pending. */
    onPlaybackError: (positionMs: Long?, paused: Boolean, cause: Throwable?) -> Unit,
) {
    val context = LocalContext.current
    val catalog = ReplayboxApplication.catalog
    // The Profile watching: the last playhead write, after leaving, never lands in a Profile
    // switched to meanwhile (the settings awaited in resolve() mean the Profiles are loaded).
    val profileId = remember { recovery.watcher(ReplayboxApplication.profiles.currentProfile.value.id) }
    val scope = remember { CoroutineScope(Dispatchers.Main.immediate) }
    var playerReleased by remember { mutableStateOf(false) }
    // Set when Épisode suivant takes over: the last save records this Épisode as finished.
    var movedOn by remember { mutableStateOf(false) }

    val mobile = LocalMobile.current
    // Its Téléchargement stays while it plays, watched or not (DownloadCleaner).
    if (mobile) {
        DisposableEffect(episodeId) {
            ReplayboxApplication.playingEpisode.value = episodeId.value
            onDispose { ReplayboxApplication.playingEpisode.compareAndSet(episodeId.value, null) }
        }
    }
    val pip = LocalPip.current
    val inPip = pip?.active == true
    val manifestUrl = stream.manifestUrl
    val player = remember(manifestUrl) {
        PlayerSetup.build(context, stream, mobile, ReplayboxApplication.playbackPreferences.load(), kept = kept) {
            // What the media notification shows (PlaybackService).
            setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(progressContext?.showTitle)
                    .setArtist(progressContext?.episodeTitle)
                    .setArtworkUri(progressContext?.thumbnailUrl?.let(Uri::parse))
                    .build(),
            )
        }
            .apply {
                if (autoResume && resumeAtMs != null) seekTo(resumeAtMs)
                setPlaybackSpeed(recovery.speed)
                prepare()
                // With a saved Progression the Reprendre / Débuter choice gates
                // playback, unless Reprendre was already chosen; otherwise the
                // Flux starts immediately.
                playWhenReady = resumeAtMs == null || autoResume
            }
    }

    // Tracks and Options (decisions Q3-Q10): every choice comes from the
    // tracks the player has. Audio, quality and subtitles (on/off and kind,
    // PRD story 2) follow the remembered preferences; subtitles start on,
    // French first (Q7), until the viewer chooses otherwise.
    val tracks = remember(player) {
        PlayerTracks(
            ExoTrackSelector(player),
            ReplayboxApplication.playbackPreferences,
            roles = rolesCount(episodeId.value),
        )
    }
    val subtitleStyle by ReplayboxApplication.subtitleStyle.style.collectAsState()
    var speed by remember(manifestUrl) { mutableStateOf(recovery.speed) }

    fun chooseSpeed(value: Float) {
        speed = value
        recovery.speed = value
        player.setPlaybackSpeed(value)
    }

    DisposableEffect(player) {
        val listener = tracks.listener()
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    fun saveProgress() {
        if (playerReleased) return
        // Snapshot now (the player may be released right after), write on the
        // application scope so leaving the screen never cancels the write.
        val durationSeconds = player.duration.takeIf { it > 0 }?.let { (it / 1000).toInt() }
        // Moving on to Épisode suivant ends this one, even 10 s early: it reads watched.
        val positionSeconds = if (movedOn && durationSeconds != null) durationSeconds.toLong() else player.currentPosition / 1000
        if (positionSeconds <= 0) return
        ReplayboxApplication.progress.record(profileId, episodeId, positionSeconds, durationSeconds, progressContext)
    }

    // Progression (glossary): the Profile's playhead, saved every 5 s while
    // playing, at pause, when backgrounded and when leaving the Épisode.
    // A held key moves many times a second: a move during a pause waits for the next turn.
    var movedPaused by remember(manifestUrl) { mutableStateOf(false) }
    LaunchedEffect(player) {
        while (true) {
            delay(5_000)
            if (player.isPlaying || movedPaused) saveProgress()
            movedPaused = false
        }
    }
    // Routes the TV remote media keys (play/pause/ffwd/rewind) to the player.
    // Disposal saves the Progression BEFORE the player is released (Home on
    // the remote backgrounds the activity without leaving the composition).
    // On mobile the session is lent to [PlaybackService], for the notification and the sound with
    // the screen off; the player stays here.
    val sound = remember(player) { ScreenOffSound(context.applicationContext, mobile) }
    var session by remember { mutableStateOf<MediaSession?>(null) }
    DisposableEffect(player) {
        val own = MediaSession.Builder(context, if (mobile) EpisodeSessionPlayer(player) else player).apply {
            if (!mobile) return@apply
            setSessionActivity(PlaybackService.openPlayer(context))
            setMediaButtonPreferences(PlaybackService.episodeButtons(context))
        }.build()
        session = own
        onDispose {
            saveProgress()
            playerReleased = true
            scope.cancel()
            sound.onShown(player = null)
            PlaybackService.takeBack(own)
            own.release()
            player.release()
        }
    }
    val playerViewRef = remember { mutableStateOf<PlayerView?>(null) }

    var showResumeChoice by remember(manifestUrl) { mutableStateOf(resumeAtMs != null && !autoResume) }

    /** « Reprendre » at the saved position, « Débuter » at 0. */
    fun choose(startMs: Long) {
        player.seekTo(startMs)
        // Answered before the player resumes: a Flux that failed under the prompt starts again there.
        showResumeChoice = false
        player.playWhenReady = true
    }

    // Épisode suivant (NextUpWindow): over the last 10 s while the video plays on. The
    // countdown is the time left in the video; « Annuler » / Back hide the panel until the
    // playhead leaves the window. At the end, the next Épisode plays, unless cancelled (or
    // none): then the player leaves, back to the Programme page.
    var nextUpCancelled by remember(manifestUrl) { mutableStateOf(false) }
    var nextUpSeconds by remember(manifestUrl) { mutableStateOf<Int?>(null) }
    var optionsOpen by remember(manifestUrl) { mutableStateOf(false) }
    val nextUp = nextUpSeconds != null && next != null
    LaunchedEffect(player, next) {
        while (true) {
            val position = player.currentPosition
            val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
            nextUpCancelled = NextUpWindow.stillCancelled(position, duration, nextUpCancelled)
            val visible = !showResumeChoice && NextUpWindow.visible(position, duration, nextUpCancelled, next != null)
            nextUpSeconds = if (visible) NextUpWindow.secondsLeft(position, duration) else null
            delay(NEXT_UP_TICK_MS)
        }
    }
    fun playNext(episode: Episode) {
        movedOn = true
        onPlayNext(episode)
    }
    // Ended with the screen off: what follows waits for the viewer.
    var endedHidden by remember(manifestUrl) { mutableStateOf(false) }
    val onEnded by rememberUpdatedState {
        val upcoming = next
        if (upcoming != null && !nextUpCancelled) playNext(upcoming.episode) else onFinished()
    }
    DisposableEffect(player) {
        val endListener = object : androidx.media3.common.Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState != androidx.media3.common.Player.STATE_ENDED) {
                    // −10 s from the notification after the end: the Épisode is not over.
                    endedHidden = false
                    return
                }
                if (sound.active) {
                    endedHidden = true
                    ReplayboxApplication.syncOrchestrator.setPlaying(false)
                } else {
                    onEnded()
                }
            }
        }
        player.addListener(endListener)
        onDispose { player.removeListener(endListener) }
    }
    fun cancelNextUp() {
        nextUpCancelled = true
        nextUpSeconds = null
    }
    BackHandler(enabled = nextUp) { cancelNextUp() }

    // Controls (decisions Q26–Q30): a Compose overlay replaces the Media3 touch
    // controller. Hidden, the root holds focus and reads the remote keys.
    val rootFocus = remember { FocusRequester() }
    val rowFocus = remember { FocusRequester() }
    var controlsVisible by remember(manifestUrl) { mutableStateOf(false) }
    // A control row button holds focus (PlayerKeys.Focus.ROW); never true once hidden.
    var focusInRow by remember(manifestUrl) { mutableStateOf(false) }
    LaunchedEffect(controlsVisible, framed) { if (!controlsVisible && !framed) focusInRow = false }
    var interaction by remember { mutableStateOf(0) }
    var isPlaying by remember(manifestUrl) { mutableStateOf(false) }
    var positionMs by remember(manifestUrl) { mutableStateOf(0L) }
    var durationMs by remember(manifestUrl) { mutableStateOf(0L) }
    var buffering by remember(manifestUrl) { mutableStateOf(false) }
    // The centre glyph's inputs (CentreGlyph): the play intent (player.playWhenReady, named
    // apart from the listener parameter it mirrors), not isPlaying, and the end.
    var playIntent by remember(manifestUrl) { mutableStateOf(player.playWhenReady) }
    var ended by remember(manifestUrl) { mutableStateOf(false) }
    // Held silent by a call (transient audio focus loss); Media3 resumes when it ends.
    var callSilenced by remember(manifestUrl) { mutableStateOf(false) }
    var videoSize by remember(manifestUrl) { mutableStateOf(androidx.media3.common.VideoSize.UNKNOWN) }
    // Decides on the intent to play, not isPlaying: while the Flux buffers to play (initial
    // load, a stall, a seek while playing), OK or a tap pauses instead of a no-op play().
    fun togglePlayPause() {
        if (PlayerAudio.playing(player.playWhenReady, callSilenced)) player.pause() else player.play()
    }
    // Failed with the screen off, at this position: nothing is resolved again before the return.
    var failedHidden by remember(manifestUrl) { mutableStateOf<Long?>(null) }
    DisposableEffect(player) {
        val playingListener = object : androidx.media3.common.Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                recovery.onPlaying(playing)
                if (!playing) return
                failedHidden = null
                // Compose may apply no effect while the app is hidden (holdsSync below).
                if (sound.active) ReplayboxApplication.syncOrchestrator.setPlaying(true)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                buffering = playbackState == androidx.media3.common.Player.STATE_BUFFERING
                ended = playbackState == androidx.media3.common.Player.STATE_ENDED
            }

            override fun onVideoSizeChanged(size: androidx.media3.common.VideoSize) {
                videoSize = size
            }

            // Network cut, expired signed URL, decoder failure: hand over to
            // PlaybackRecovery with the position to resume at.
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val at = player.currentPosition.coerceAtLeast(0)
                if (!sound.active) {
                    onPlaybackError(if (showResumeChoice) null else at, !player.playWhenReady, error)
                    return
                }
                failedHidden = at
                // Paused from the notification: resuming there asks for the Flux again, nothing before.
                if (!player.playWhenReady) return
                // From the Wi-Fi to the mobile network: the same Flux again. A refusal is not asked twice.
                if (recovery.retriesHidden(error.errorCode)) {
                    scope.launch {
                        delay(HIDDEN_RETRY_MS)
                        if (sound.active && player.playWhenReady && player.playerError != null) player.prepare()
                    }
                } else {
                    ReplayboxApplication.syncOrchestrator.setPlaying(false)
                }
            }
        }
        player.addListener(playingListener)
        onDispose { player.removeListener(playingListener) }
    }

    fun showControls() {
        positionMs = player.currentPosition
        durationMs = player.duration.coerceAtLeast(0)
        controlsVisible = true
        interaction++
    }
    // Any pause reveals the controls (PauseReveal). Listened on the player, not the key
    // handler: Compose lets the media keys and HDMI-CEC through to the MediaSession, which
    // pauses the player itself, and backgrounding pauses without a key at all. Declared
    // after the MediaSession effect, so it is removed before the player is released.
    val currentNextUp by rememberUpdatedState(nextUp)
    DisposableEffect(player) {
        val pauseListener = object : androidx.media3.common.Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                playIntent = playWhenReady
                // Whoever resumes: the remote, the window, the media session. Stopped, since the session
                // prepares a failed player before it plays, and this one's Flux is not asked twice.
                if (playWhenReady && !sound.active && recovery.onResume(if (showResumeChoice) null else player.currentPosition.coerceAtLeast(0))) {
                    player.stop()
                    onNewFlux()
                }
                if (PauseSave.saves(playWhenReady, callSilenced, showResumeChoice)) saveProgress()
                // Compose applies no effect while the app is hidden (holdsSync below).
                if (sound.active) ReplayboxApplication.syncOrchestrator.setPlaying(playWhenReady)
                val reveal = PauseReveal.shows(
                    playWhenReady = playWhenReady,
                    endOfMedia = reason == androidx.media3.common.Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM,
                    resumePrompt = showResumeChoice,
                    nextUp = currentNextUp,
                    optionsOpen = optionsOpen,
                )
                if (reveal) showControls()
            }

            // A ringing call holds playback silent without a pause: show the controls too.
            override fun onPlaybackSuppressionReasonChanged(reason: Int) {
                callSilenced = reason == androidx.media3.common.Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
                if (PauseSave.saves(player.playWhenReady, callSilenced, showResumeChoice)) saveProgress()
                val reveal = PlayerAudio.callReveals(
                    transientFocusLoss = callSilenced,
                    resumePrompt = showResumeChoice,
                    nextUp = currentNextUp,
                    optionsOpen = optionsOpen,
                )
                if (reveal) showControls()
            }

            override fun onPositionDiscontinuity(
                oldPosition: androidx.media3.common.Player.PositionInfo,
                newPosition: androidx.media3.common.Player.PositionInfo,
                reason: Int,
            ) {
                if (reason != androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK) return
                if (PauseSave.saves(player.playWhenReady, callSilenced, showResumeChoice)) movedPaused = true
            }
        }
        player.addListener(pauseListener)
        onDispose { player.removeListener(pauseListener) }
    }
    PipPlayer(
        PipRules.episode(
            playing = PlayerAudio.playing(playIntent, callSilenced),
            ended = ended,
            resumePrompt = showResumeChoice,
            width = (videoSize.width * videoSize.pixelWidthHeightRatio).toInt(),
            height = videoSize.height,
        ),
    ) { action ->
        when (action) {
            PipAction.BACK10 -> player.seekBack()
            PipAction.FORWARD10 -> player.seekForward()
            PipAction.PLAY, PipAction.PAUSE -> togglePlayPause()
            PipAction.GO_LIVE, PipAction.RETRY -> Unit
        }
    }
    // Back in the app, the player is as after a tap: no panel left open.
    LaunchedEffect(inPip) {
        if (!inPip) return@LaunchedEffect
        optionsOpen = false
        controlsVisible = false
    }
    // Synchro (SPEC « Synchro : déclencheurs »): held while the video is meant to play, so its
    // Progression writes every 5 s don't each make a Sync. A pause, the end, Home or standby
    // (the player screen stays composed) lets it run; so does leaving the player.
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    var started by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))
    }
    val front = remember { AppFront(mobile) }
    val shownScope = rememberCoroutineScope()
    DisposableEffect(player, lifecycleOwner) {
        fun pauseHidden() {
            player.pause()
            session?.let(PlaybackService::takeBack)
            if (mobile) ReplayboxApplication.syncOrchestrator.setPlaying(false)
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            val change = front.change(event)
            if (event == androidx.lifecycle.Lifecycle.Event.ON_START) started = true
            if (change == true) {
                sound.onShown(player)
                if (mobile) session?.let { PlaybackService.lend(context, it) }
                val failedAt = failedHidden
                failedHidden = null
                val failure = player.playerError
                if (failedAt != null && failure != null) {
                    onPlaybackError(failedAt, !player.playWhenReady, failure)
                } else if (endedHidden) {
                    // The screen was off: whether the next Épisode plays depends on the network of now, known once drawn again.
                    shownScope.launch {
                        delay(SHOWN_MS)
                        if (endedHidden) {
                            endedHidden = false
                            onEnded()
                        }
                    }
                }
            }
            if (change == false) {
                val playing = PlayerAudio.playing(player.playWhenReady, callSilenced) && !ended
                val goesOn = sound.onHidden(player, playing) {
                    // Unlocked on another app: as when leaving without picture-in-picture.
                    sound.onShown(player)
                    pauseHidden()
                    saveProgress()
                }
                if (!goesOn) pauseHidden()
            }
            // Also at ON_PAUSE where the video plays on (mobile): the process may not live to ON_STOP.
            if (change == false || event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) saveProgress()
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) started = sound.active
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val holdsSync = PlayerAudio.holdsSync(playWhenReady = playIntent, ended = ended, started = started)
    DisposableEffect(holdsSync) {
        if (holdsSync) ReplayboxApplication.syncOrchestrator.setPlaying(true)
        onDispose { if (holdsSync) ReplayboxApplication.syncOrchestrator.setPlaying(false) }
    }
    LaunchedEffect(controlsVisible, framed) {
        while (controlsVisible || framed) {
            positionMs = player.currentPosition
            durationMs = player.duration.coerceAtLeast(0)
            delay(500)
        }
    }
    // A drag on the mobile timeline holds the controls (B4); its release restarts the 5 s.
    var scrubbing by remember(manifestUrl) { mutableStateOf(false) }
    // Auto-hide 5 s after the last key while playing; paused, they stay.
    LaunchedEffect(controlsVisible, interaction, isPlaying, scrubbing) {
        if (controlsVisible && isPlaying && !scrubbing) {
            delay(5_000)
            controlsVisible = false
        }
    }
    // The panel takes over: the controls and Options make way, as at the end before.
    LaunchedEffect(nextUp) {
        if (nextUp) {
            optionsOpen = false
            controlsVisible = false
        }
    }
    // Centre glyph (CentreGlyph, B2): a play glyph fades once when a pause ends in a resume.
    val glyph = CentreGlyph.of(playIntent, callSilenced, buffering, ended, showResumeChoice, nextUp, optionsOpen)
    var lastGlyph by remember(manifestUrl) { mutableStateOf(CentreGlyph.Kind.NONE) }
    // Keyed like lastGlyph: a new Épisode resets the tick to 0, which clears a flash in flight.
    var playFlash by remember(manifestUrl) { mutableStateOf(0) }
    LaunchedEffect(glyph) {
        if (CentreGlyph.flashesPlay(lastGlyph, glyph, playIntent)) playFlash++
        lastGlyph = glyph
    }
    LaunchedEffect(controlsVisible, nextUp, showResumeChoice, optionsOpen) {
        withFrameNanos { }
        // The Options panel focuses its own selected chip.
        if (nextUp || showResumeChoice || optionsOpen) return@LaunchedEffect
        // No row button has focus when the controls appear (B3): the root reads OK.
        runCatching { rootFocus.requestFocus() }
    }
    // Framed, the controls are part of the page: Back has nothing to hide.
    BackHandler(enabled = controlsVisible && !nextUp && !framed) { controlsVisible = false }

    fun openOptions() {
        controlsVisible = false
        optionsOpen = true
    }

    // The side a double-tap just sought, shown 600 ms; a new double-tap restarts it.
    var flash by remember { mutableStateOf(PlayerTouch.Seek.NONE) }
    var flashTick by remember { mutableStateOf(0) }
    LaunchedEffect(flashTick) {
        if (flashTick == 0) return@LaunchedEffect
        delay(PLAYER_FLASH_MS.toLong())
        flash = PlayerTouch.Seek.NONE
    }

    fun closeOptions() {
        optionsOpen = false
        showControls()
    }
    // Declared after the controls handler: with the panel open, Back closes it
    // first. Never while Épisode suivant shows: there Back cancels the countdown.
    BackHandler(enabled = optionsOpen && !nextUp) { closeOptions() }
    // Legibility setting (Paramètres > Sous-titres or Options), applied live.
    val captionInset = remember(episodeId) { captionInset(Providers.resolveEpisode(episodeId.value).channel.id) }
    // A tablet's framed video is tall enough for the usual size.
    val smallVideo = framed && isPortraitLayout
    val pipHeight = pipHeightDp()
    LaunchedEffect(subtitleStyle, smallVideo, pipHeight) {
        playerViewRef.value?.subtitleView?.applyStyle(subtitleStyle, captionInset, smallVideo, pipHeight)
    }
    // Captions climb above the controls panel while it is shown, never under it.
    // France TV WebVTT cues carry explicit line positions, which ignore the
    // SubtitleView bottom padding: the whole caption layer is lifted instead.
    LaunchedEffect(controlsVisible, optionsOpen, framed, inPip) {
        playerViewRef.value?.liftCaptions(
            when {
                // Nothing over the framed video, nor in the window.
                framed || inPip -> 0f
                optionsOpen -> CAPTIONS_ABOVE_OPTIONS
                controlsVisible -> CAPTIONS_ABOVE_CONTROLS
                else -> 0f
            },
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || showResumeChoice || nextUp) return@onPreviewKeyEvent false
                interaction++
                val focus = PlayerKeys.focus(controlsVisible || framed, optionsOpen, focusInRow)
                when (PlayerKeys.action(event.nativeKeyEvent.keyCode, focus, event.nativeKeyEvent.repeatCount)) {
                    PlayerKeys.Action.NONE -> false
                    PlayerKeys.Action.SWALLOW -> true
                    PlayerKeys.Action.SHOW -> { showControls(); true }
                    PlayerKeys.Action.SEEK_BACK -> { player.seekBack(); showControls(); true }
                    PlayerKeys.Action.SEEK_FORWARD -> { player.seekForward(); showControls(); true }
                    PlayerKeys.Action.PLAY_PAUSE -> {
                        togglePlayPause()
                        showControls()
                        true
                    }
                    PlayerKeys.Action.ENTER_ROW -> { runCatching { rowFocus.requestFocus() }; true }
                    PlayerKeys.Action.LEAVE_ROW -> { runCatching { rootFocus.requestFocus() }; true }
                    PlayerKeys.Action.TOGGLE_SUBTITLES -> tracks.hasText.also { if (it) tracks.toggleSubtitles() }
                    PlayerKeys.Action.OPTIONS -> { if (optionsOpen) closeOptions() else openOptions(); true }
                }
            }
    ) {
        // Idle focus holder, a sibling of the overlays and never their parent:
        // Compose maps Back to FocusDirection.Exit, which moves focus to the
        // nearest focusable ancestor and swallows the key. With a focusable
        // root, the first Back only moved focus to it and BackHandler needed a
        // second press. The root above still reads every key (preview pass).
        Box(
            Modifier
                .fillMaxSize()
                .focusRequester(rootFocus)
                .focusable(),
        )
        val upcoming = next
        val secondsLeft = nextUpSeconds
        PlayerFrame(framed, video = {
        PlayerVideo(player, subtitleStyle, keepScreenOn = isPlaying) { view ->
            view.subtitleView?.applyStyle(subtitleStyle, captionInset, smallVideo, pipHeight)
            view.subtitleView?.keepAbove(captionInset)
            playerViewRef.value = view
        }
        // Mobile: taps on the video (PlayerTouch). Under the overlays, so their buttons
        // take their own taps. The box has no such layer: the remote keys above drive it.
        if (LocalMobile.current) {
            val touchState by rememberUpdatedState(
                TouchState(optionsOpen, showResumeChoice || nextUp),
            )
            // The last press on the video: how far it moved from where it went down and how
            // long it was held. detectTapGestures alone turns a swipe or a hold into a tap.
            val press = remember { PressTrack() }
            // TalkBack: the tap layer is the play/pause control (the centre glyph is decorative).
            // Only while a tap plays or pauses: not under Options, the prompt or Épisode suivant.
            val playPauseLabel = stringResource(
                if (PlayerAudio.playing(playIntent, callSilenced)) R.string.player_pause else R.string.action_play,
            )
            val tapPlays = !optionsOpen && !showResumeChoice && !nextUp
            Box(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (tapPlays) {
                            Modifier.semantics {
                                role = Role.Button
                                contentDescription = playPauseLabel
                                onClick(label = playPauseLabel) { togglePlayPause(); true }
                            }
                        } else {
                            Modifier
                        },
                    )
                    // Observes only (consumes nothing), on the Initial pass: the release is recorded
                    // before detectTapGestures below reads it in onDoubleTap.
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            press.down(down.position, down.uptimeMillis)
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                event.changes.firstOrNull { it.id == down.id }?.let { press.move(it.position, it.uptimeMillis) }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                    .pointerInput(Unit) {
                        val slop = viewConfiguration.touchSlop
                        val longPress = viewConfiguration.longPressTimeoutMillis
                        detectTapGestures(
                            onTap = {
                                val now = touchState
                                when (PlayerTouch.tap(now.optionsOpen, now.prompt, press.movedPx, press.heldMs, slop, longPress)) {
                                    PlayerTouch.Tap.NONE -> Unit
                                    PlayerTouch.Tap.TOGGLE_PLAY -> togglePlayPause()
                                    PlayerTouch.Tap.CLOSE_OPTIONS -> closeOptions()
                                }
                            },
                            onDoubleTap = { offset ->
                                val now = touchState
                                val seek = PlayerTouch.doubleTap(
                                    offset.x,
                                    size.width.toFloat(),
                                    now.optionsOpen,
                                    now.prompt,
                                    press.movedPx,
                                    press.heldMs,
                                    press.firstMovedPx,
                                    press.firstHeldMs,
                                    slop,
                                    longPress,
                                )
                                if (seek != PlayerTouch.Seek.NONE) {
                                    if (seek == PlayerTouch.Seek.BACK) player.seekBack() else player.seekForward()
                                    positionMs = player.currentPosition
                                    interaction++
                                    flash = seek
                                    flashTick++
                                }
                            },
                        )
                    },
            )
            SeekFlash(flash, Modifier.fillMaxSize())
        }
        // One centre slot (CentreGlyph): the pause glyph while paused, else the Flux resolution's
        // ring while buffering (Round 8 Q3). Under the overlays and the back arrow, over the tap
        // layer; it takes no pointer input, so taps reach the video.
        // In the window, its own buttons say « paused »: only the ring stays.
        if (!inPip || glyph == CentreGlyph.Kind.LOADING) PlayerCentre(glyph, playFlash, Modifier.align(Alignment.Center))
        // Not before « Reprendre / Débuter » is answered: the window could not ask it.
        val reduce = pip?.takeIf { it.available && !showResumeChoice }?.let { { it.enter() } }
        if (inPip) {
            // The video alone.
        } else if (framed) {
            FrameButtons(onBack, onFullScreen, onReduce = reduce)
        } else if (upcoming != null && secondsLeft != null) {
            NextUp(
                next = upcoming,
                secondsLeft = secondsLeft,
                onPlay = { playNext(upcoming.episode) },
                onCancel = { cancelNextUp() },
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        } else if (showResumeChoice && resumeAtMs != null) {
            ResumeChoice(
                resumeAtMs = resumeAtMs,
                onResume = { choose(resumeAtMs) },
                onStartOver = { choose(0) },
            )
        } else if (optionsOpen) {
            OptionsPanel(
                rows = optionRows(
                    tracks = tracks,
                    speed = speed,
                    style = subtitleStyle,
                    onStyle = { ReplayboxApplication.subtitleStyle.set(it) },
                    onSpeed = { chooseSpeed(it) },
                ),
                modifier = Modifier.align(Alignment.BottomStart),
                // Mobile: a tap between two chips stays in the panel; above the rows it closes it.
                rowsModifier = if (mobile) Modifier.pointerInput(Unit) { detectTapGestures { } } else Modifier,
            )
        } else if (controlsVisible) {
            PlayerControls(
                showTitle = progressContext?.showTitle,
                episodeTitle = progressContext?.episodeTitle ?: "",
                positionMs = positionMs,
                durationMs = durationMs,
                subtitlesOn = if (tracks.hasText) tracks.subtitlesOn else null,
                rowRequester = rowFocus,
                onRowFocusChanged = { focusInRow = it },
                onInteract = { interaction++ },
                onSeekBack = { player.seekBack(); positionMs = player.currentPosition },
                onSeekForward = { player.seekForward(); positionMs = player.currentPosition },
                onRestart = { player.seekTo(0); player.play(); positionMs = 0 },
                onToggleSubtitles = { tracks.toggleSubtitles() },
                onOptions = { openOptions() },
                onSeekTo = { player.seekTo(it); positionMs = it; interaction++ },
                onScrubbing = { scrubbing = it; interaction++ },
                modifier = Modifier.align(Alignment.BottomStart),
            )
            // Mobile only, with the controls: not over Options, the resume prompt or Épisode suivant.
            if (mobile) PlayerBackArrow(onBack, Modifier.align(Alignment.TopStart))
            if (reduce != null) PlayerReduceButton(reduce, Modifier.align(Alignment.TopEnd))
        }
        }, below = {
            if (optionsOpen && !nextUp) {
                FrameOptions(
                    rows = optionRows(
                        tracks = tracks,
                        speed = speed,
                        style = subtitleStyle,
                        onStyle = { ReplayboxApplication.subtitleStyle.set(it) },
                        onSpeed = { chooseSpeed(it) },
                    ),
                    onClose = { closeOptions() },
                )
            } else {
                PlayerBelow(
                    listState,
                    top = {
                        when {
                            upcoming != null && secondsLeft != null -> FrameNextUp(upcoming, secondsLeft, { playNext(upcoming.episode) }, { cancelNextUp() })
                            showResumeChoice && resumeAtMs != null -> {
                                frameTitle()
                                Text(
                                    stringResource(R.string.resume_position, Playhead.format(resumeAtMs)),
                                    style = RbType.body,
                                    color = Rb.text,
                                    modifier = Modifier.padding(top = 14.dp),
                                )
                                FrameChoice(
                                    play = stringResource(R.string.resume_button),
                                    onPlay = { choose(resumeAtMs) },
                                    other = stringResource(R.string.start_over),
                                    onOther = { choose(0) },
                                )
                            }
                            else -> {
                                frameTitle()
                                FrameTimeline(
                                    { positionMs },
                                    { durationMs },
                                    enabled = true,
                                    onSeekTo = { player.seekTo(it); positionMs = it; interaction++ },
                                    onScrubbing = { scrubbing = it; interaction++ },
                                )
                                EpisodeFrameControls(
                                    subtitlesOn = if (tracks.hasText) tracks.subtitlesOn else null,
                                    enabled = true,
                                    onSeekBack = { player.seekBack(); positionMs = player.currentPosition },
                                    onSeekForward = { player.seekForward(); positionMs = player.currentPosition },
                                    onRestart = { player.seekTo(0); player.play(); positionMs = 0 },
                                    onToggleSubtitles = { tracks.toggleSubtitles() },
                                    onOptions = { openOptions() },
                                )
                            }
                        }
                    },
                    list = {
                        season?.let { list ->
                            seasonItems(
                                list,
                                started = !showResumeChoice,
                                remaining = { if (durationMs > 0) (durationMs - positionMs).coerceAtLeast(0) / 1000 else null },
                                ratio = { if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else null },
                                // Another choice, not the end of this one: its Progression stays as it is.
                                onPlay = onPlayNext,
                                downloads = downloads,
                            )
                        }
                    },
                )
            }
        })
    }
}

/** Épisode suivant under the framed video, in place of the controls ([NextUp] in landscape). */
@Composable
private fun FrameNextUp(next: SeasonEpisode, secondsLeft: Int, onPlay: () -> Unit, onCancel: () -> Unit) {
    val episode = next.episode
    Text(stringResource(R.string.next_up_title), style = RbType.railTitle, color = Rb.text)
    Text(
        shortEpisodeLabel(next.season?.number, episode.number, episode.title),
        style = RbType.body,
        color = Rb.text,
        maxLines = 2,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 6.dp),
    )
    Text(
        pluralStringResource(R.plurals.next_up_countdown, secondsLeft, secondsLeft),
        style = RbType.meta,
        color = Rb.textSecondary,
        modifier = Modifier.padding(top = 4.dp),
    )
    FrameChoice(stringResource(R.string.next_up_play), onPlay, stringResource(R.string.cancel), onCancel)
}

/** What a tap on the video needs to decide (read through rememberUpdatedState). */
private data class TouchState(val optionsOpen: Boolean, val prompt: Boolean)

@Composable
private fun ResumeChoice(resumeAtMs: Long, onResume: () -> Unit, onStartOver: () -> Unit) {
    val resumeButton = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { resumeButton.requestFocus() } }
    val formatted = Playhead.format(resumeAtMs)
    // Same panel as Épisode suivant: bottom left, slate surface, safe frame.
    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = Rb.safeHorizontal, bottom = Rb.safeBottom + 24.dp)
                .background(Rb.surface, Rb.cardShape)
                .padding(24.dp),
        ) {
            Text(stringResource(R.string.resume_position, formatted), style = RbType.railTitle, color = Rb.text)
            Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PanelButton(
                    label = stringResource(R.string.resume_button),
                    icon = Icons.Filled.PlayArrow,
                    requester = resumeButton,
                    onClick = onResume,
                )
                PanelButton(
                    label = stringResource(R.string.start_over),
                    icon = null,
                    requester = remember { FocusRequester() },
                    onClick = onStartOver,
                )
            }
        }
    }
}

/** Playback position as the player's own clock shows it: "0:45", "12:34", "1:02:05". */
object Playhead {
    fun format(positionMs: Long): String {
        val total = (positionMs / 1000).coerceAtLeast(0)
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val seconds = total % 60
        return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
    }
}

/** With the screen off, between two attempts after a network cut. */
private const val HIDDEN_RETRY_MS = 10_000L

/** How often the playhead is checked against the Épisode suivant window. */
private const val NEXT_UP_TICK_MS = 250L

/** A network that just came answers after a moment. */
private const val NETWORK_BACK_MS = 2_000L
private const val SHOWN_MS = 500L

/** Longest wait for the Profile settings before a Flux starts (they normally load at launch). */
private const val SETTINGS_WAIT_MS = 3_000L

/**
 * Épisode suivant panel (DESIGN.md world), over the last 10 s of the video: the next
 * Épisode's numbering (« Saison 3 · Épisode 1 ») and title, [secondsLeft] before it starts;
 * « Lire maintenant » is focused, « Annuler » or Back lets this Épisode finish.
 */
@Composable
private fun NextUp(next: SeasonEpisode, secondsLeft: Int, onPlay: () -> Unit, onCancel: () -> Unit, modifier: Modifier) {
    val play = remember { FocusRequester() }
    val episode = next.episode
    LaunchedEffect(episode.id) {
        withFrameNanos { }
        runCatching { play.requestFocus() }
    }
    Column(
        modifier = modifier
            .padding(end = Rb.safeHorizontal, bottom = Rb.safeBottom + 24.dp)
            .textWidth(420.dp)
            .background(Rb.surface, Rb.cardShape)
            .padding(24.dp),
    ) {
        Text(stringResource(R.string.next_up_title), style = RbType.railTitle, color = Rb.text)
        longNumbering(next.season?.number, episode.number)?.let {
            Text(it, style = RbType.meta, color = Rb.textSecondary, maxLines = 1, modifier = Modifier.padding(top = 6.dp))
        }
        Text(
            episode.title,
            style = RbType.body,
            color = Rb.text,
            maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        Text(
            pluralStringResource(R.plurals.next_up_countdown, secondsLeft, secondsLeft),
            style = RbType.meta,
            color = Rb.textSecondary,
            modifier = Modifier.padding(top = 4.dp),
        )
        Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PanelButton(
                label = stringResource(R.string.next_up_play),
                icon = Icons.Filled.PlayArrow,
                requester = play,
                onClick = onPlay,
            )
            PanelButton(
                label = stringResource(R.string.cancel),
                icon = null,
                requester = remember { FocusRequester() },
                onClick = onCancel,
            )
        }
    }
}
