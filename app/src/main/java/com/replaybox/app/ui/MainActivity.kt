package com.replaybox.app.ui

import android.view.Surface
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Column
import android.content.res.Configuration
import android.app.UiModeManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import com.replaybox.core.handoff.HandoffPackages
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.core.view.WindowCompat
import com.replaybox.BuildConfig
import com.replaybox.R
import com.replaybox.app.ReplayboxApplication
import kotlinx.coroutines.flow.MutableStateFlow
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.ProgressContext
import com.replaybox.core.model.ShowId
import com.replaybox.core.sync.SyncTrigger
import com.replaybox.core.handoff.HandoffRerun
import android.content.ComponentName
import androidx.compose.runtime.SideEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.first
import kotlin.system.exitProcess
import com.replaybox.app.update.UpdateInstaller

sealed interface Screen {
    object Home : Screen
    data class ShowDetail(val showId: ShowId, val title: String) : Screen
    data class Player(
        val episodeId: EpisodeId,
        val title: String,
        val progressContext: ProgressContext? = null,
        /** True when the user pressed « Reprendre »: no second prompt. */
        val autoResume: Boolean = false,
    ) : Screen
    /** The Direct, on this Chaîne. */
    data class Live(val channelId: LiveChannelId) : Screen
    object Settings : Screen
    data class ProviderDetail(val groupId: String) : Screen
    object About : Screen
    object SubtitleSettings : Screen
    object LiveSettings : Screen
    /** Paramètres > Direct > « Ma région ». */
    object Region : Screen

    /** Paramètres > Direct > « Mon territoire ». */
    object Territory : Screen
    /** The « Direct » screen: every Chaîne in Direct. The live player is another entry above it. */
    object LiveChannels : Screen
    object Search : Screen
    /** « Téléchargements », phone and tablet only. */
    object Downloads : Screen
    object Genres : Screen
    data class GenreGrid(val genre: Genre) : Screen
    /** Paramètres > Profils. */
    object Profiles : Screen
    /** Paramètres > Synchronisation. */
    object Sync : Screen
    /** « Nouveau Profil » ([profileId] null) or « Renommer »; [fromPicker] returns to « Qui regarde ? ». */
    data class ProfileName(val profileId: String?, val fromPicker: Boolean) : Screen
}

/** « Nouveau Profil » opened from the picker takes the screen; the picker shows again after it. */
private fun pickerHidden(top: Screen): Boolean = top is Screen.ProfileName && top.fromPicker

class MainActivity : ComponentActivity() {

    /** Phone or tablet: anything the system does not report as a TV (never the box). */
    private val mobile by lazy {
        DeviceKind.isMobile(getSystemService(UiModeManager::class.java).currentModeType)
    }

    /** Null on the box, and on the only screen of the old app. */
    private var pip: PipWindow? = null

    /** com.replaybox with the new package installed: only « Replaybox a déménagé » (SPEC « Transfert local »). */
    private var moved = false

    /** The download notification was tapped: « Téléchargements » opens once the screens are there. */
    private val downloadsAsked = MutableStateFlow(false)

    /**
     * Home is the screen on top: a start then may be a Home opening. True before the first
     * composition, a cold start and a restore included: the back stack is not saved, every new
     * instance starts on [Screen.Home].
     */
    private var homeOnTop = true

    /**
     * Play services' account picker of the Synchro. Registered here, not in the page, so its answer
     * still arrives when the page was left or the activity recreated while the picker was open.
     */
    private val syncPicker = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        ReplayboxApplication.syncSignIn.complete(result.data)
    }

    /**
     * The system installer updating com.replaybox from Home's old-app chip, with a result: back on
     * this activity whatever the answer, the import runs at once if com.replaybox now exports
     * (the start that follows asks too; one import runs).
     */
    private val oldAppInstall = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        ReplayboxApplication.rerunHandoffIfDue()
    }

    /** Home's old-app chip: com.replaybox's update, back to this app after the installer. */
    fun installOldApp(apk: java.io.File) {
        UpdateInstaller.installReturning(this, apk) { oldAppInstall.launch(it) }
    }

    /** Opens the account picker; false when Android refused to start it. */
    fun launchSyncPicker(sender: android.content.IntentSender): Boolean =
        runCatching { syncPicker.launch(IntentSenderRequest.Builder(sender).build()) }.isSuccess

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ScreenRotation.of(mobile, FullScreen.Hold.NONE)
        moved = ReplayboxApplication.movedToNewPackage()
        if (moved) {
            setContent { MovedContent() }
            return
        }
        // An import run again in this process wrote everything: a fresh process on its data, as
        // soon as this activity is started, whoever ran the import (the broadcast, a start).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ReplayboxApplication.handoffTransfer.first { it == HandoffRerun.State.RESTART }
                restartTask()
            }
        }
        // A new activity, or the same one in a new process (the unknown-sources grant kills it):
        // the update chip must not wait for the next cold start.
        if (savedInstanceState == null || ReplayboxApplication.updater.lastCheck.value == null) {
            ReplayboxApplication.checkForUpdate()
        }
        if (mobile) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            // Android 8-10 only report the IME inset to Compose with adjustResize (Search hides
            // its chips while the keyboard is up). The box keeps its window mode.
            @Suppress("DEPRECATION")
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            window.decorView.onKeyboardClosed(::applySystemBars)
            pip = PipWindow(this)
            // A recreated activity still carries the intent it was first opened with.
            if (savedInstanceState == null) followDownloads(intent)
        }
        setContent { CompositionLocalProvider(LocalMobile provides mobile, LocalPip provides pip) {
            val debugLive = remember { debugLiveChannel(intent) }
            val backStack = remember { mutableStateListOf(*listOfNotNull(Screen.Home, debugLive).toTypedArray()) }
            // Survives trips to a Programme or the player: scroll + focus restored. A new one for
            // each Profil, so Home starts over on its « À suivre » (usual initial focus).
            var homeState by remember { mutableStateOf(HomeUiState()) }
            val profileRepository = ReplayboxApplication.profiles
            val profileList by profileRepository.profiles.collectAsState()
            val currentProfile by profileRepository.currentProfile.collectAsState()
            // « Qui regarde ? » over the screens: at a cold start with 2 Profils or more, or from the
            // rail avatar. Until the Profils are read at a cold start, a plain ground hides Home.
            var picker by rememberSaveable { mutableStateOf<PickerOrigin?>(null) }
            var startupPending by remember { mutableStateOf(!ReplayboxApplication.pickerDecided && debugLive == null) }
            val pickerState = remember { PickerUiState() }
            val profilesState = remember { ProfilesUiState() }
            val scope = rememberCoroutineScope()
            LaunchedEffect(Unit) {
                // Always read: the rail avatar and the Paramètres summary need the list.
                val count = withContext(Dispatchers.IO) {
                    profileRepository.load()
                    profileRepository.profiles.value.size
                }
                if (!startupPending) return@LaunchedEffect
                if (ProfileUi.showPickerAtColdStart(count)) picker = PickerOrigin.COLD_START
                ReplayboxApplication.pickerDecided = true
                startupPending = false
            }
            // One state per Programme: Back from the player lands on the Épisode just watched.
            val showStates = remember { HashMap<String, ShowUiState>() }
            // Any change of the current Profil (picker, deleting the current one) starts Home over.
            var homeProfileId by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(Unit) {
                profileRepository.currentProfile.collect { profile ->
                    if (homeProfileId != null && homeProfileId != profile.id) {
                        homeState = homeState.forNewProfile()
                        // A Programme's focused Épisode or Saison belongs to the Profil that left it.
                        showStates.clear()
                    }
                    homeProfileId = profile.id
                }
            }
            fun openPicker() {
                pickerState.focusKey = null
                picker = PickerOrigin.RAIL
            }
            val railProfile = currentProfile.takeIf { ProfileUi.railShowsAvatar(profileList.size) }
            // One state per visit of Search: kept while a Programme opened from it is on top.
            var searchState by remember { mutableStateOf(SearchUiState()) }
            // Back from a Provider page lands on its row.
            val settingsState = remember { SettingsUiState() }
            val liveSettingsState = remember { LiveSettingsUiState() }
            // One state per visit of « Téléchargements »: Back from the player finds its scroll.
            var downloadsState by remember { mutableStateOf(DownloadsUiState()) }
            // One state per visit of Genres: Back from a grid lands on the tile that opened it.
            var genresState by remember { mutableStateOf(GenresUiState()) }
            // One state per opened grid: kept while a Programme opened from it is on top.
            var gridState by remember { mutableStateOf<GenreGridUiState?>(null) }
            val fullScreen = remember { FullScreen() }
            // One state per visit of « Direct »: Back from the live player finds its scroll and focus.
            var liveState by remember { mutableStateOf(LiveChannelsUiState()) }
            // The one door to the live player, for Home's row and the « Direct » screen alike.
            val onOpenLive: (LiveChannelId) -> Unit = { id -> backStack.add(Screen.Live(id)) }
            fun openGrid(genre: Genre) {
                gridState = GenreGridUiState(genre)
                backStack.add(Screen.GenreGrid(genre))
            }
            // The rail (Home; on mobile every screen but the player): a fresh visit on top of
            // Home, or back to the destination's root with its state. From Home the stack is [Home],
            // so this is the former add.
            fun navigate(destination: RailDestination) {
                // The destination already on screen: nothing moves, its state stays.
                val next = RailNavigation.next(backStack.toList(), destination) ?: return
                // Reset only for a fresh visit; back to the destination's root keeps its state.
                if (!RailNavigation.keepsState(backStack.toList(), destination)) {
                    when (destination) {
                        RailDestination.LIVE -> liveState = LiveChannelsUiState(homeState.live)
                        RailDestination.GENRES -> genresState = GenresUiState(covers = genresState.covers)
                        RailDestination.SEARCH -> searchState = SearchUiState()
                        RailDestination.DOWNLOADS -> downloadsState = DownloadsUiState()
                        RailDestination.HOME, RailDestination.SETTINGS -> Unit
                    }
                }
                backStack.clear()
                backStack.addAll(next)
            }
            var exitAsked by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                downloadsAsked.collect { asked ->
                    if (!asked) return@collect
                    downloadsAsked.value = false
                    exitAsked = false
                    if (picker == PickerOrigin.RAIL) picker = null
                    navigate(RailDestination.DOWNLOADS)
                }
            }
            // Back precedence: this handler pops any screen above Home. With the stack at [Home] it is
            // off, and Home's own handler (always on while Home is composed) scrolls to the top or
            // sets exitAsked. A dialog window takes Back before both.
            BackHandler(enabled = backStack.size > 1) { backStack.removeAt(backStack.lastIndex) }
            val inPip = pip?.active == true
            LaunchedEffect(inPip) { if (inPip) fullScreen.onPip() }
            ReplayboxThemeSurface { WindowLayout(mobile, inPip) {
                val current = backStack.last()
                SideEffect { homeOnTop = current is Screen.Home }
                val inPlayer = current is Screen.Player || current is Screen.Live
                LaunchedEffect(inPlayer) { if (!inPlayer) fullScreen.reset() }
                LaunchedEffect(fullScreen.hold) { requestedOrientation = ScreenRotation.of(mobile, fullScreen.hold) }
                if (mobile) FollowPosture(fullScreen, ::naturalUpright)
                val pickerVisible = picker != null && !pickerHidden(current)
                val portrait = isPortraitLayout
                @OptIn(ExperimentalLayoutApi::class)
                val keyboardOpen = portrait && WindowInsets.isImeVisible
                // Not over the player nor « Qui regarde ? », and never between the keyboard and its field.
                val bottomBar = portrait && !inPlayer && !startupPending && !pickerVisible && !pickerHidden(current) && !keyboardOpen
                val screenInsets = LocalInsets.current
                // One tree whatever the layout: a rotation never rebuilds the screen.
                Column(if (portrait) Modifier.fillMaxSize().imePadding() else Modifier.fillMaxSize()) {
                CompositionLocalProvider(
                    // The bar stands on Android's own: the screens above it only keep their margin.
                    LocalInsets provides if (bottomBar) screenInsets.copy(bottom = screenInsets.bottom - screenInsets.navigationBar, navigationBar = 0.dp) else screenInsets,
                    LocalPortraitHeader provides if (portrait) {
                        remember(railProfile) { PortraitHeader(railProfile, { navigate(RailDestination.SETTINGS) }, ::openPicker) }
                    } else {
                        null
                    },
                ) {
                // One Box for every screen: the mobile rail draws over any of them, and so does a TNT number.
                LiveDialHost(
                    screen = current.takeIf { dialsFrom(it, covered = startupPending || pickerVisible) },
                    live = if (current is Screen.LiveChannels) liveState.live else homeState.live,
                    onOpen = onOpenLive,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) {
                    // From the rail the picker replaces the screen (each screen restores its focus
                    // when it comes back), so no focus is left underneath for a D-pad move to find.
                    // At a cold start Home stays underneath to load, focus-locked.
                    val screenShown = !(picker == PickerOrigin.RAIL && !pickerHidden(current))
                    if (screenShown) when (current) {
                        is Screen.Home -> key(homeState) { HomeScreen(
                            state = homeState,
                            onOpenShow = { id, title -> backStack.add(Screen.ShowDetail(id, title)) },
                            onPlay = { id, title, progressContext ->
                                backStack.add(Screen.Player(id, title, progressContext, autoResume = true))
                            },
                            onNavigate = ::navigate,
                            onOpenGenre = ::openGrid,
                            onOpenLive = onOpenLive,
                            onOpenDownloads = { navigate(RailDestination.DOWNLOADS) },
                            onExitRequest = { exitAsked = true },
                            railProfile = railProfile,
                            onOpenPicker = ::openPicker,
                            focusLocked = startupPending || (picker != null && !pickerHidden(backStack.last())),
                        ) }
                        is Screen.ShowDetail -> ShowScreen(
                            showId = current.showId,
                            title = current.title,
                            state = showStates.getOrPut(current.showId.value) { ShowUiState() },
                            onOpenEpisode = { episode, progressContext, autoResume ->
                                backStack.add(Screen.Player(episode.id, episode.title, progressContext, autoResume))
                            },
                            onOpenDownloads = { navigate(RailDestination.DOWNLOADS) },
                        )
                        // Keyed by Épisode: Épisode suivant swaps the entry in place, and the
                        // player state (Flux, ExoPlayer) must start over, not stay on the ended one.
                        is Screen.Player -> key(current.episodeId) {
                            val leavePlayer: () -> Unit = {
                                if (backStack.size > 1 && backStack.last() == current) backStack.removeAt(backStack.lastIndex)
                            }
                            PlayerScreen(
                                episodeId = current.episodeId,
                                title = current.title,
                                progressContext = current.progressContext,
                                autoResume = current.autoResume,
                                onPlayNext = { next ->
                                    // Back from the player lands on the Épisode now playing, in its Saison.
                                    current.progressContext?.showId?.let { showId ->
                                        showStates[showId.value]?.focusEpisode(next)
                                    }
                                    // Replaces the ended Épisode: Back returns to the Programme page.
                                    backStack[backStack.lastIndex] = current.copy(
                                        episodeId = next.id,
                                        title = next.title,
                                        progressContext = current.progressContext?.copy(
                                            episodeTitle = next.title,
                                            thumbnailUrl = next.thumbnailUrl,
                                        ),
                                        // The picture-in-picture window cannot ask « Reprendre / Débuter ».
                                        autoResume = pip?.active == true,
                                    )
                                },
                                // The Épisode ended with nothing to play next: back where it was opened.
                                // The picture-in-picture window goes with it, or stays on the last image.
                                onFinished = { if (pip?.active != true || pip?.close() == true) leavePlayer() },
                                onBack = leavePlayer,
                                onOpenDownloads = { navigate(RailDestination.DOWNLOADS) },
                                fullScreen = fullScreen,
                            )
                        }
                        // Keyed by the Chaîne it opens on; zapping stays inside the player.
                        is Screen.Live -> key(current.channelId) {
                            LivePlayerScreen(
                                channelId = current.channelId,
                                onBack = { if (backStack.size > 1 && backStack.last() == current) backStack.removeAt(backStack.lastIndex) },
                                // The focus comes back to it, on Home's row and on « Direct ».
                                onChannelPlaying = ReplayboxApplication.lastLiveChannels::played,
                                fullScreen = fullScreen,
                            )
                        }
                        Screen.Settings -> SettingsScreen(
                            state = settingsState,
                            onOpenSubtitles = { backStack.add(Screen.SubtitleSettings) },
                            onOpenLive = { backStack.add(Screen.LiveSettings) },
                            onOpenProfiles = {
                                // From Paramètres, focus starts on the first Profil row.
                                profilesState.focusKey = null
                                backStack.add(Screen.Profiles)
                            },
                            onOpenSync = { backStack.add(Screen.Sync) },
                            onOpenProvider = { groupId -> backStack.add(Screen.ProviderDetail(groupId)) },
                            onOpenAbout = { backStack.add(Screen.About) },
                        )
                        Screen.Sync -> SyncScreen()
                        Screen.About -> AboutScreen()
                        Screen.SubtitleSettings -> SubtitleSettingsScreen()
                        Screen.LiveSettings -> LiveSettingsScreen(
                            liveSettingsState,
                            onOpenRegion = { backStack.add(Screen.Region) },
                            onOpenTerritory = { backStack.add(Screen.Territory) },
                        )
                        Screen.Region -> RegionScreen(onDone = { if (backStack.last() == Screen.Region) backStack.removeAt(backStack.lastIndex) })
                        Screen.Territory -> TerritoryScreen(onDone = { if (backStack.last() == Screen.Territory) backStack.removeAt(backStack.lastIndex) })
                        is Screen.ProviderDetail -> key(current.groupId) { ProviderScreen(groupId = current.groupId) }
                        Screen.Search -> SearchScreen(
                            state = searchState,
                            onOpenShow = { id, title -> backStack.add(Screen.ShowDetail(id, title)) },
                            // « Reprendre » on the best result resumes at once, like Home.
                            onPlay = { id, title, progressContext ->
                                backStack.add(Screen.Player(id, title, progressContext, autoResume = true))
                            },
                        )
                        Screen.Profiles -> ProfilesScreen(
                            state = profilesState,
                            onAdd = { backStack.add(Screen.ProfileName(null, fromPicker = false)) },
                            onRename = { profile -> backStack.add(Screen.ProfileName(profile.id, fromPicker = false)) },
                        )
                        is Screen.ProfileName -> key(current) {
                            val leave: () -> Unit = {
                                if (backStack.last() == current) backStack.removeAt(backStack.lastIndex)
                            }
                            ProfileNameScreen(
                                profileId = current.profileId,
                                onSaved = { profile ->
                                    // Back on the picker or the Profils page, focus on that Profil.
                                    if (current.fromPicker) pickerState.focusKey = profile.id else profilesState.focusKey = profile.id
                                    leave()
                                },
                                onGone = leave,
                            )
                        }
                        Screen.Downloads -> DownloadsScreen(state = downloadsState) { record ->
                            backStack.add(
                                Screen.Player(
                                    EpisodeId(record.episodeId),
                                    record.episodeTitle,
                                    ProgressContext(ShowId(record.showId), record.showTitle, record.episodeTitle, record.thumbnailUrl),
                                ),
                            )
                        }
                        Screen.LiveChannels -> LiveChannelsScreen(state = liveState, onOpen = onOpenLive)
                        Screen.Genres -> GenresScreen(state = genresState, onOpenGenre = ::openGrid)
                        is Screen.GenreGrid -> key(current.genre) {
                            GenreGridScreen(
                                state = remember { gridState?.takeIf { it.genre == current.genre } ?: GenreGridUiState(current.genre) },
                                onOpenShow = { id, title -> backStack.add(Screen.ShowDetail(id, title)) },
                            )
                        }
                    }
                    // Home draws its own rail (expand and dim on the box); the player has none.
                    // Not on « Nouveau Profil » from the picker either: the rail would lead out of it.
                    if (screenShown && current !is Screen.Home && !pickerHidden(current)) MobileRail(backStack.toList(), ::navigate, railProfile, ::openPicker)
                    // Rows scroll under a visible status bar: the ground holds it, but over key art.
                    if (screenInsets.statusBar > 0.dp && !inPlayer && current !is Screen.Home && current !is Screen.ShowDetail) {
                        Box(Modifier.fillMaxWidth().height(screenInsets.statusBar).background(Rb.ground))
                    }
                    // Without the bottom bar, a list ends under Android's own buttons: the ground keeps them legible.
                    if (screenInsets.navigationBar > 0.dp && !bottomBar && !keyboardOpen) {
                        Box(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(screenInsets.navigationBar)
                                .background(Rb.ground.copy(alpha = 0.92f)),
                        )
                    }
                    if (startupPending) {
                        Box(Modifier.fillMaxSize().background(Rb.ground).pointerInput(Unit) { detectTapGestures { } })
                    }
                    // Crossfades out (300 ms) on Home for the chosen Profil; instant with animations off.
                    // Back on it (from « Nouveau Profil », even within the fade): focus on its tile again.
                    LaunchedEffect(pickerVisible) { if (pickerVisible) pickerState.focusAgain() }
                    // Named in full: inside this Column, the short name is ColumnScope's.
                    androidx.compose.animation.AnimatedVisibility(
                        visible = pickerVisible,
                        enter = fadeIn(tween(Rb.BACKDROP_MS)),
                        exit = fadeOut(tween(Rb.BACKDROP_MS)),
                    ) {
                        ProfilePicker(
                            state = pickerState,
                            profiles = profileList,
                            currentId = currentProfile.id,
                            onPick = { profile ->
                                // At a cold start the Profil already current keeps the Home loading underneath.
                                if (ProfileUi.pickKeepsHome(picker, profile.id, currentProfile.id)) {
                                    picker = null
                                    return@ProfilePicker
                                }
                                scope.launch {
                                    withContext(Dispatchers.IO) { profileRepository.switchTo(profile.id) }
                                    // That Profil's Home, from the top, whatever screen was open.
                                    homeState = homeState.forNewProfile()
                                    homeProfileId = profile.id
                                    showStates.clear()
                                    backStack.clear()
                                    backStack.add(Screen.Home)
                                    picker = null
                                }
                            },
                            onAdd = {
                                pickerState.focusKey = ProfileUi.ADD
                                backStack.add(Screen.ProfileName(null, fromPicker = true))
                            },
                            onManage = {
                                picker = null
                                settingsState.lastGroupId = PROFILES_ROW
                                profilesState.focusKey = currentProfile.id
                                backStack.clear()
                                backStack.addAll(listOf(Screen.Home, Screen.Settings, Screen.Profiles))
                            },
                            onBack = {
                                // A cold start has nowhere to go back to: Back asks to leave, as on Home.
                                if (picker == PickerOrigin.COLD_START) exitAsked = true else picker = null
                            },
                            backCloses = ProfileUi.backClosesPicker(picker),
                            active = pickerVisible,
                        )
                    }
                }
                }
                if (bottomBar) {
                    BottomBar(
                        current = RailNavigation.destinationFor(backStack.toList()),
                        inset = screenInsets.navigationBar,
                        onNavigate = { destination ->
                            // The destination already on screen: back to its top.
                            if (RailNavigation.next(backStack.toList(), destination) != null) {
                                navigate(destination)
                            } else {
                                scope.launch {
                                    when (destination) {
                                        RailDestination.HOME -> homeState.rails.animateScrollToItem(0)
                                        RailDestination.LIVE -> liveState.grid.animateScrollToItem(0)
                                        RailDestination.GENRES -> genresState.scroll.animateScrollTo(0)
                                        RailDestination.SEARCH -> searchState.grid.animateScrollToItem(0)
                                        RailDestination.DOWNLOADS -> downloadsState.list.animateScrollToItem(0)
                                        RailDestination.SETTINGS -> Unit
                                    }
                                }
                            }
                        },
                    )
                }
                }
                if (exitAsked) ActionDialog(
                    title = stringResource(R.string.exit_title),
                    hint = null,
                    actions = listOf(DialogAction(stringResource(R.string.exit_confirm)) { finish() }),
                    onDismiss = {
                        exitAsked = false
                        pickerState.focusAgain()
                    },
                )
            } }
        } }
    }

    /** Debug builds only: `am start -S -n <package>/com.replaybox.app.ui.MainActivity --es replaybox.live france-2`. */
    private fun debugLiveChannel(intent: Intent): Screen.Live? =
        if (BuildConfig.DEBUG) intent.getStringExtra("replaybox.live")?.let { Screen.Live(LiveChannelId(it)) } else null

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (mobile && !moved) followDownloads(intent)
    }

    private fun followDownloads(intent: Intent) {
        // Brought back by Recents, the intent is the one of an earlier visit.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (intent.getBooleanExtra(EXTRA_DOWNLOADS, false)) downloadsAsked.value = true
    }

    override fun onStart() {
        super.onStart()
        // The new package was installed or uninstalled while this activity was away.
        if (ReplayboxApplication.movedToNewPackage() != moved) recreate()
        if (!moved) {
            followHandoff()
            ReplayboxApplication.refreshLiveVisibility()
            if (mobile) ReplayboxApplication.resumeDownloads()
        }
        // The cold start and every return to the foreground read the Synchro's file (ROADMAP 1.1.1).
        ReplayboxApplication.syncOrchestrator.request(SyncTrigger.FOREGROUND)
    }

    override fun onStop() {
        super.onStop()
        ReplayboxApplication.activityStopped()
    }

    /**
     * New package (SPEC « Transfert local »): the import runs again if com.replaybox gained its
     * export (missed broadcast; the restart that follows is watched from [onCreate]), and a start
     * on Home after a real stay in the background, or a cold start, counts as a Home opening for
     * « Reconnecte la Synchro ».
     */
    private fun followHandoff() {
        if (homeOnTop && ReplayboxApplication.startIsOpening()) ReplayboxApplication.homeOpened()
        ReplayboxApplication.rerunHandoffIfDue()
    }

    /**
     * A fresh process on the imported data. Reloading in place would have to reach every store that
     * read the pristine data (Profiles, the current Profile's settings, the Providers and their
     * accounts, the M6+ device id, the catalogue caches): a restart reaches them all.
     */
    private fun restartTask() {
        startActivity(Intent.makeRestartActivityTask(ComponentName(this, MainActivity::class.java)))
        exitProcess(0)
    }

    @Composable
    private fun MovedContent() {
        CompositionLocalProvider(LocalMobile provides mobile) {
            ReplayboxThemeSurface { WindowLayout(mobile, inPip = false) {
                MovedScreen(onOpen = ::openNewPackage, onUninstall = ::uninstallThisPackage, onBack = ::finish)
            } }
        }
    }

    private fun openNewPackage() {
        val launch = packageManager.getLaunchIntentForPackage(HandoffPackages.NEW)
            ?: packageManager.getLeanbackLaunchIntentForPackage(HandoffPackages.NEW)
            ?: return
        startActivity(launch)
        finish()
    }

    /** The system's uninstall confirmation for this package; false when no system screen takes it. */
    private fun uninstallThisPackage(): Boolean = try {
        startActivity(Intent(Intent.ACTION_DELETE, Uri.fromParts("package", packageName, null)))
        true
    } catch (error: ActivityNotFoundException) {
        false
    } catch (error: SecurityException) {
        false
    }

    override fun onResume() {
        super.onResume()
        pip?.refresh()
        if (mobile) applySystemBars()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        pip?.onUserLeave()
    }

    override fun onDestroy() {
        pip?.destroy()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // In landscape the bars come back after a dialog: hide them again (after the keyboard: onKeyboardClosed).
        if (hasFocus && mobile) applySystemBars()
    }

    /**
     * A rotation, the dark theme, the text size, a Bluetooth keyboard: the activity stays, so does
     * the playback (ConfigChangesTest), and its bars follow the new window.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (mobile) applySystemBars()
    }

    /** Whether the device stands upright in its natural orientation: a phone does, most tablets lie. */
    @Suppress("DEPRECATION") // Activity.display needs Android 11.
    private fun naturalUpright(): Boolean {
        // The picture-in-picture window lies whatever the phone does: what it was before tells.
        naturalUprightSeen?.let { if (pip?.active == true) return it }
        val rotation = windowManager.defaultDisplay.rotation
        val sideways = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
        return ((resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) != sideways).also { naturalUprightSeen = it }
    }

    private var naturalUprightSeen: Boolean? = null

    private fun applySystemBars() {
        val configuration = resources.configuration
        window.applySystemBars(upright = DeviceKind.isPortraitWindow(configuration.screenWidthDp, configuration.screenHeightDp))
    }

    companion object {
        /** A tap on the download notification. */
        const val EXTRA_DOWNLOADS = "com.replaybox.DOWNLOADS"
    }
}

/**
 * Hands the screens the layout of the window: its class, margins, type scale, and on landscape
 * phones (LayoutClass.COMPACT) a 540 dp-tall canvas (CompactCanvas). All read from the real window;
 * the box, tablets and phones held upright keep the system density.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WindowLayout(mobile: Boolean, inPip: Boolean, content: @Composable () -> Unit) {
    // The box never reads the configuration here: no root recomposition on its config changes.
    val configuration = if (mobile) LocalConfiguration.current else null
    val heightDp = configuration?.screenHeightDp ?: 0
    // The picture-in-picture window: real dp, no canvas shrunk to it, no Android bar.
    val layout = if (inPip) LayoutClass.TABLET else LayoutClass.of(mobile, configuration?.screenWidthDp ?: 0, heightDp)
    // Android's bars show over an upright window only (applySystemBars). Their height, animated or not:
    // the margins never move while a bar slides.
    val upright = configuration != null && !inPip && DeviceKind.isPortraitWindow(configuration.screenWidthDp, heightDp)
    val statusBar = if (upright) WindowInsets.statusBarsIgnoringVisibility.asPaddingValues().calculateTopPadding() else 0.dp
    val navigationBar = if (upright) WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding() else 0.dp
    val density = CompactCanvas.density(LocalDensity.current, layout, heightDp)
    // A text already measured keeps its old size when the density changes under it (Compose
    // 1.5.0-beta01): a new resolver makes every text measure again, and rebuilds no screen.
    val context = LocalContext.current
    val fonts = remember(density.density, density.fontScale) { createFontFamilyResolver(context) }
    // One provider for every class, no branch: switching between an `if` that calls content()
    // and an `else` that provides the scaled density rebuilt every screen when the window crossed
    // 480 dp (a foldable folded mid-playback restarted the player). Never `return content()`
    // either: Compose compiler 1.4.3 closes the groups before the returned call (blank screens).
    CompositionLocalProvider(
        LocalLayoutClass provides layout,
        LocalUpright provides upright,
        LocalInsets provides Insets.of(layout, statusBar, navigationBar),
        LocalTypeScale provides TypeScale.of(layout),
        LocalDensity provides density,
        LocalFontFamilyResolver provides fonts,
        LocalTextRatio provides CompactCanvas.textRatio(layout, heightDp),
        LocalRail provides RailMetrics.of(layout, heightDp),
        content = content,
    )
}
