package com.replaybox.app.ui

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
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.replaybox.BuildConfig
import com.replaybox.R
import com.replaybox.app.ReplayboxApplication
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
    /** The « Direct » screen: every Chaîne in Direct. The live player is another entry above it. */
    object LiveChannels : Screen
    object Search : Screen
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

    /** com.replaybox with the new package installed: only « Replaybox a déménagé » (SPEC « Transfert local »). */
    private var moved = false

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
            window.decorView.onKeyboardClosed(::hideSystemBars)
        }
        setContent { CompositionLocalProvider(LocalMobile provides mobile, LocalInsets provides if (mobile) MobileInsets else TvInsets) {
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
            // One state per visit of Genres: Back from a grid lands on the tile that opened it.
            var genresState by remember { mutableStateOf(GenresUiState()) }
            // One state per opened grid: kept while a Programme opened from it is on top.
            var gridState by remember { mutableStateOf<GenreGridUiState?>(null) }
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
                        RailDestination.HOME, RailDestination.SETTINGS -> Unit
                    }
                }
                backStack.clear()
                backStack.addAll(next)
            }
            // Back precedence: this handler pops any screen above Home. With the stack at [Home] it is
            // off, and Home's own handler (always on while Home is composed) scrolls to the top or
            // sets exitAsked. A dialog window takes Back before both.
            BackHandler(enabled = backStack.size > 1) { backStack.removeAt(backStack.lastIndex) }
            var exitAsked by remember { mutableStateOf(false) }
            ReplayboxThemeSurface { CompactDensity(mobile) {
                // One Box for every screen: the mobile rail draws over any of them.
                Box(Modifier.fillMaxSize()) {
                    val current = backStack.last()
                    SideEffect { homeOnTop = current is Screen.Home }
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
                                        autoResume = false,
                                    )
                                },
                                // The Épisode ended with nothing to play next: back where it was opened.
                                onFinished = leavePlayer,
                                onBack = leavePlayer,
                            )
                        }
                        // Keyed by the Chaîne it opens on; zapping stays inside the player.
                        is Screen.Live -> key(current.channelId) {
                            LivePlayerScreen(
                                channelId = current.channelId,
                                onBack = { if (backStack.size > 1 && backStack.last() == current) backStack.removeAt(backStack.lastIndex) },
                                // The focus comes back to it, on Home's row and on « Direct ».
                                onChannelPlaying = ReplayboxApplication.lastLiveChannels::played,
                            )
                        }
                        Screen.Settings -> SettingsScreen(
                            state = settingsState,
                            onOpenSubtitles = { backStack.add(Screen.SubtitleSettings) },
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
                    if (startupPending) {
                        Box(Modifier.fillMaxSize().background(Rb.ground).pointerInput(Unit) { detectTapGestures { } })
                    }
                    // Crossfades out (300 ms) on Home for the chosen Profil; instant with animations off.
                    val pickerVisible = picker != null && !pickerHidden(current)
                    // Back on it (from « Nouveau Profil », even within the fade): focus on its tile again.
                    LaunchedEffect(pickerVisible) { if (pickerVisible) pickerState.focusAgain() }
                    AnimatedVisibility(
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
                // Mobile safety net: the window is portrait anyway (split screen, override).
                if (portraitBlocked()) RotatePrompt()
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

    override fun onStart() {
        super.onStart()
        // The new package was installed or uninstalled while this activity was away.
        if (ReplayboxApplication.movedToNewPackage() != moved) recreate()
        if (!moved) {
            followHandoff()
            ReplayboxApplication.refreshLiveVisibility()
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
        CompositionLocalProvider(LocalMobile provides mobile, LocalInsets provides if (mobile) MobileInsets else TvInsets) {
            ReplayboxThemeSurface { CompactDensity(mobile) {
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
        if (mobile) hideSystemBars()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // The bars come back after a dialog: hide them again (after the keyboard: onKeyboardClosed).
        if (hasFocus && mobile) hideSystemBars()
    }

    /** Immersive on mobile: no status or navigation bar; a swipe from the edge shows them for a while. */
    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}

/**
 * Landscape phones (LayoutClass.COMPACT): the screens see a 540 dp-tall window (CompactCanvas).
 * The class is read from the real window; the box and tablets keep the system density.
 */
@Composable
private fun CompactDensity(mobile: Boolean, content: @Composable () -> Unit) {
    // The box never reads the configuration here: no root recomposition on its config changes.
    val heightDp = if (mobile) LocalConfiguration.current.screenHeightDp else 0
    // One provider for every class, no branch: switching between an `if` that calls content()
    // and an `else` that provides the scaled density rebuilt every screen when the window crossed
    // 480 dp (a foldable folded mid-playback restarted the player). Never `return content()`
    // either: Compose compiler 1.4.3 closes the groups before the returned call (blank screens).
    CompositionLocalProvider(
        LocalDensity provides CompactCanvas.density(LocalDensity.current, mobile, heightDp),
        LocalTextRatio provides CompactCanvas.textRatio(mobile, heightDp),
        LocalRail provides RailMetrics.of(mobile, heightDp),
        content = content,
    )
}
