package com.replaybox.app

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.room.RoomDatabase
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.replaybox.app.download.DownloadCleaner
import com.replaybox.app.download.DownloadItem
import com.replaybox.app.download.Downloads
import com.replaybox.app.download.KeptFlux
import com.replaybox.app.download.MediaDownloadQueue
import com.replaybox.app.download.OfflineLicences
import com.replaybox.app.image.ImageTimingListener
import com.replaybox.core.download.DownloadStore
import kotlinx.coroutines.withContext
import com.replaybox.core.model.EpisodeId
import kotlinx.coroutines.MainScope
import com.replaybox.BuildConfig
import com.replaybox.app.update.AppUpdater
import com.replaybox.app.update.AppVersion
import com.replaybox.app.update.GitHubUpdateSource
import com.replaybox.app.update.ApkCheck
import com.replaybox.app.update.SharedPrefsRefusedApkStore
import com.replaybox.app.update.OldAppUpdate
import com.replaybox.core.handoff.HandoffRerun
import com.replaybox.core.handoff.HandoffOutcome
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.os.PatternMatcher
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.replaybox.app.update.UpdateState
import com.replaybox.core.handoff.SyncReconnect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import com.replaybox.app.handoff.AndroidHandoffPeer
import com.replaybox.app.handoff.HandoffProvider
import com.replaybox.app.handoff.M6DeviceIdStore
import com.replaybox.app.handoff.SharedPrefsHandoffDeviceStore
import com.replaybox.app.handoff.SharedPrefsHandoffFlags
import com.replaybox.core.account.CredentialStore
import com.replaybox.core.account.ProviderAccount
import com.replaybox.core.account.StoredCredentials
import com.replaybox.core.handoff.HandoffExport
import com.replaybox.core.handoff.HandoffGate
import com.replaybox.core.handoff.HandoffImport
import com.replaybox.core.handoff.HandoffNotice
import com.replaybox.core.handoff.HandoffPackages
import kotlinx.coroutines.async
import com.replaybox.core.google.DriveAppDataClient
import com.replaybox.core.google.EncryptedGoogleTokenStore
import com.replaybox.core.google.GoogleAccount
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.google.PlayServicesAccountPicker
import com.replaybox.core.data.CatalogDao
import com.replaybox.core.health.CiHealthSource
import com.replaybox.core.health.SharedPrefsCiHealthStore
import com.replaybox.core.health.LocalHealthStore
import com.replaybox.core.health.SharedPrefsLocalHealthStore
import com.replaybox.core.data.CatalogStore
import com.replaybox.core.data.LastLiveChannels
import com.replaybox.core.data.LiveAccount
import com.replaybox.core.data.LiveCatalog
import com.replaybox.core.data.LiveMarks
import com.replaybox.core.data.LiveOutages
import com.replaybox.core.data.LiveWatchTime
import com.replaybox.core.data.ProgressRecorder
import com.replaybox.core.data.ReplayboxDatabase
import com.replaybox.core.data.RoomCatalogDao
import com.replaybox.core.data.RoomProfileDao
import com.replaybox.core.data.SharedPrefsLastLiveChannelStore
import com.replaybox.core.data.SharedPrefsLiveChannelStore
import com.replaybox.core.data.SharedPrefsLiveMarkStore
import com.replaybox.core.profile.ProfileDao
import com.replaybox.core.profile.ProfileRepository
import com.replaybox.core.profile.SharedPrefsProfileSelection
import com.replaybox.core.sync.RoomSyncStore
import com.replaybox.core.sync.SyncCodec
import com.replaybox.core.sync.SyncOrchestrator
import com.replaybox.core.sync.SyncTrigger
import com.replaybox.core.sync.Syncer
import com.replaybox.app.sync.SharedPrefsSyncStatusStore
import com.replaybox.app.sync.watchSyncedTables
import com.replaybox.app.profile.LegacySettingsImport
import com.replaybox.app.profile.ProfileSettingsStore
import com.replaybox.app.ui.Offline
import com.replaybox.app.ui.Providers
import com.replaybox.app.ui.SharedPrefsQualityCapStore
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import com.replaybox.core.data.LocalLogos
import com.replaybox.core.data.RegionLiveFollower
import com.replaybox.core.profile.ProfileRegions
import com.replaybox.provider.api.KeptState
import com.replaybox.provider.api.PauseLedger
import com.replaybox.provider.api.RefreshPause
import com.replaybox.provider.api.SharedPrefsState
import com.replaybox.provider.arte.ArteLinksStore
import com.replaybox.provider.arte.ArteBudget
import com.replaybox.provider.arte.SharedPrefsArteLedgerStore
import com.replaybox.provider.arte.SharedPrefsArteLinksStore
import com.replaybox.provider.m6.M6Auth
import com.replaybox.provider.rmc.RmcAuth
import com.replaybox.provider.rmc.RmcProvider
import com.replaybox.provider.tf1.Tf1Auth
import com.replaybox.provider.tv5monde.SharedPrefsTv5SessionStore
import com.replaybox.provider.tv5monde.Tv5Day
import com.replaybox.provider.tv5monde.Tv5Provider
import com.replaybox.provider.tv5monde.Tv5SessionStore
import java.util.UUID

class ReplayboxApplication : Application(), ImageLoaderFactory {

    /**
     * Set before the content providers start: com.replaybox's [HandoffProvider] may be called before
     * [onCreate] runs.
     */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        instance = this
    }

    override fun onCreate() {
        super.onCreate()
        startHandoff()
        startProfiles()
        startSync()
        startSyncReconnect()
    }

    /** Coil defaults (memory + disk cache honouring HTTP headers); debug builds log image timings. */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .apply { if (BuildConfig.DEBUG) eventListenerFactory(ImageTimingListener.Factory) }
        .build()

    companion object {
        private lateinit var instance: ReplayboxApplication

        /**
         * Whether this process already decided on « Qui regarde ? » at its start. A new process (a
         * cold start, or the system ending a background one) asks again; a recreated activity does not.
         */
        @Volatile
        var pickerDecided = false

        /** The Téléchargements of this device (#62). Phone and tablet only: nothing reads it on the box. */
        internal val downloadStore: DownloadStore by lazy { DownloadStore(File(instance.filesDir, "downloads.json"), onLicenceGone = { appScope.launch { offlineLicences.drop(it) } }) }

        private val offlineLicences: OfflineLicences by lazy { OfflineLicences() }

        /** Built on the main thread: Media3's manager answers on the thread that made it. */
        internal val downloadQueue: MediaDownloadQueue by lazy {
            MediaDownloadQueue(instance, downloadStore, MainScope(), offlineLicences) { id -> Providers.resolveEpisode(id.value).stream(id) }
        }

        internal val downloads: Downloads by lazy {
            val scope = MainScope()
            Downloads(downloadStore, downloadQueue, scope, renew = downloadQueue::renewLicence) { instance.filesDir.usableSpace }.also { made ->
                scope.launch {
                    // Read first: a placeholder list of Profiles would take every Téléchargement away.
                    withContext(Dispatchers.IO) { profiles.load() }
                    DownloadCleaner(
                        downloadStore,
                        made,
                        changes = catalog.updates,
                        watched = { ids -> withContext(Dispatchers.IO) { catalog.finishedAt(ids, profiles.profiles.value.map { it.id }.toSet()) } },
                        profiles = profiles.profiles.map { all -> all.map { it.id }.toSet() },
                        playing = playingEpisode,
                    ).run()
                }
            }
        }

        /** The Épisode on the player screen, phone and tablet. */
        internal val playingEpisode = MutableStateFlow<String?>(null)

        /** A device that never downloaded has no folder: nothing is built for it. */
        private fun hasDownloads() = File(instance.filesDir, MediaDownloadQueue.FOLDER).exists()

        /** Every Téléchargement of the device; the queue is not built while there is none. */
        @OptIn(ExperimentalCoroutinesApi::class)
        internal val downloadItems: Flow<List<DownloadItem>> by lazy {
            downloadStore.records.map { it.isEmpty() }.distinctUntilChanged().flatMapLatest { none -> if (none) flowOf(emptyList()) else downloads.items }
        }

        fun freeSpace(): Long = instance.filesDir.usableSpace

        /** The app shows: goes on with the queue. */
        fun resumeDownloads() {
            if (hasDownloads()) downloads.resumeUnfinished()
        }

        /** The Épisodes that play from their file at [now], whoever asked for them. Any thread. */
        internal fun keptEpisodes(now: Long): Set<String> =
            if (hasDownloads()) Offline.kept(downloadStore.records.value, now) else emptySet()

        /** What to play instead of the network, when this Épisode is here. */
        internal suspend fun keptFlux(id: EpisodeId): KeptFlux? {
            if (!hasDownloads()) return null
            return downloads.toPlay(id.value)?.source?.let { KeptFlux(it, downloadQueue.files(id.value)) }
        }

        /** TF1 sign-in session: token cache + encrypted credential store. */
        val tf1Auth: Tf1Auth by lazy { Tf1Auth(tf1Credentials, appScope) }

        /**
         * M6+ sign-in session (Paramètres > M6+); the M6 Chaînes exist only while it has credentials.
         * It remembers that at its first read: in the new package, read it after [awaitHandoff].
         */
        val m6Auth: M6Auth by lazy { M6Auth(m6Credentials, appScope, deviceId = ::m6DeviceId) }

        /**
         * RMC+ sign-in session (Paramètres > RMC+): three Chaînes in Direct, and BFM TV in HD. Its store
         * is not part of the local handoff: com.replaybox never had this account.
         */
        val rmcAuth: RmcAuth by lazy { RmcAuth(CredentialStore(instance, "rmc"), appScope, onSignedIn = { rmcPause.clear() }) }

        /** What RMC+ lately refused, across processes (SPEC « Provider RMC+ »). */
        val rmcPause: RefreshPause by lazy { RmcProvider.newPause(pauseStore("replaybox_rmc_pause")) }

        private fun pauseStore(file: String) = SharedPrefsState(instance, file, PauseLedger.serializer(), PauseLedger())

        /** One store per account, shared by its sign-in session and the local handoff. */
        private val tf1Credentials: CredentialStore by lazy { CredentialStore(instance, "tf1") }
        private val m6Credentials: CredentialStore by lazy { CredentialStore(instance, "m6") }

        /**
         * The household's Google account of the Synchro (ADR 0003, SPEC « Google (Synchro) »): the Play
         * services account picker on the box and the phone. Its first use reads the encrypted token store.
         */
        val googleAccount: GoogleAccount by lazy {
            GoogleAccount(EncryptedGoogleTokenStore(instance), PlayServicesAccountPicker(instance))
        }

        /** « Se connecter avec Google »: outlives the Synchronisation page, answered by MainActivity's launcher. */
        internal val syncSignIn by lazy {
            com.replaybox.app.ui.SyncSignInFlow(
                appScope,
                { googleAccount.signIn() },
                { googleAccount.completeSignIn(it) },
                onSignedIn = { syncOrchestrator.request(com.replaybox.core.sync.SyncTrigger.SIGNED_IN) },
            )
        }

        /** The Synchro's file in the user's Drive `appDataFolder`, with [googleAccount]'s tokens. */
        val googleDrive: DriveAppDataClient by lazy {
            // Server time extrapolated on a clock that runs on in deep sleep.
            DriveAppDataClient(googleAccount, monotonic = { android.os.SystemClock.elapsedRealtime() })
        }

        /**
         * `x-auth-device-id` of the M6+ chain: a random UUID made once per install and kept in
         * plain prefs (an install identifier, not a secret; reinstalling makes a new one, the
         * local handoff carries it to the new package).
         */
        private fun m6DeviceId(): String = m6DeviceStore.getOrCreate { UUID.randomUUID().toString() }

        /** One instance: its [M6DeviceIdStore.getOrCreate] is synchronized on it. */
        private val m6DeviceStore: M6DeviceIdStore by lazy { M6DeviceIdStore(instance) }

        /** The credential stores of the accounts the local handoff carries, by Provider id. */
        private fun credentialStores(): Map<String, StoredCredentials> = mapOf("tf1" to tf1Credentials, "m6" to m6Credentials)

        private lateinit var handoffGate: HandoffGate

        /** The import's marks (the new package only). */
        private val handoffFlags: SharedPrefsHandoffFlags by lazy { SharedPrefsHandoffFlags(instance) }

        /**
         * The local handoff (SPEC « Transfert local »). In the new package, the one-time import of
         * com.replaybox's data starts here, before anything reads the Profiles or the accounts; in
         * com.replaybox there is nothing to import.
         */
        private fun startHandoff() {
            if (instance.packageName == HandoffPackages.OLD) {
                handoffGate = HandoffGate.opened()
                return
            }
            val import = newHandoffImport()
            handoffGate = HandoffGate(
                appScope.async { import.run().also(handoffRerun::record) },
                import::abandon,
                HANDOFF_TIMEOUT_MS,
            )
            if (handoffFlags.importedAt() == null) watchOldPackage()
        }

        /**
         * A fresh import (an instance runs once). No reload hook: at the start nothing has read the
         * Profiles yet (they wait for the gate); a re-run that writes restarts the task instead.
         */
        private fun newHandoffImport() = HandoffImport(
            selfPackage = instance.packageName,
            peer = AndroidHandoffPeer(instance),
            flags = handoffFlags,
            store = RoomSyncStore(database, database.rawDao()),
            device = SharedPrefsHandoffDeviceStore(instance, m6DeviceStore),
            accounts = credentialStores(),
            log = { Log.i("Handoff", it) },
        )

        /** The import again in this process once com.replaybox exports ([HandoffRerun]); new package only. */
        private val handoffRerun: HandoffRerun by lazy {
            HandoffRerun(
                flags = handoffFlags,
                marks = handoffFlags,
                oldExports = { AndroidHandoffPeer(instance).providerPackage() == HandoffPackages.OLD },
                runImport = { newHandoffImport().run() },
            )
        }

        private val noRerun = MutableStateFlow(HandoffRerun.State.IDLE)

        /**
         * Whether the import runs again in this process, or wrote and wants a restart: Home says
         * « Transfert depuis l'ancienne Replaybox… », MainActivity restarts the task. IDLE in com.replaybox.
         */
        val handoffTransfer: StateFlow<HandoffRerun.State>
            get() = if (instance.packageName == HandoffPackages.OLD) noRerun else handoffRerun.state

        /**
         * Runs the import again if com.replaybox gained its export since the start met it without
         * one: on its package broadcast, and on each return to the foreground (in case the broadcast
         * was missed). New package only.
         */
        fun rerunHandoffIfDue() {
            if (instance.packageName == HandoffPackages.OLD) return
            appScope.launch {
                awaitHandoff()
                if (handoffRerun.runIfDue() == HandoffOutcome.IMPORTED) stopWatchingOldPackage()
            }
        }

        /** The receiver of [watchOldPackage], until the import is done. */
        private var oldPackageReceiver: BroadcastReceiver? = null

        /**
         * While the import is not done: com.replaybox installed or updated in place (Home's chip, or
         * by hand) asks for [rerunHandoffIfDue] at once. Registered for the process' life; the
         * `<queries>` of the manifest make com.replaybox visible.
         */
        private fun watchOldPackage() {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
                addDataSchemeSpecificPart(HandoffPackages.OLD, PatternMatcher.PATTERN_LITERAL)
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = rerunHandoffIfDue()
            }
            // Package broadcasts come from the system: a non-exported receiver gets them.
            ContextCompat.registerReceiver(instance, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            synchronized(this) { oldPackageReceiver = receiver }
        }

        /** The import is done: com.replaybox's broadcasts no longer matter to this process. */
        private fun stopWatchingOldPackage() {
            val receiver = synchronized(this) { oldPackageReceiver.also { oldPackageReceiver = null } } ?: return
            runCatching { instance.unregisterReceiver(receiver) }
        }

        /** Past this, the first screen stops waiting for the import, which tries again at the next launch. */
        private const val HANDOFF_TIMEOUT_MS = 15_000L

        /** Returns once the handoff import is over (or abandoned): the Profiles and the accounts then hold its data. */
        suspend fun awaitHandoff() = handoffGate.await()

        /**
         * What Home tells about the local handoff ([HandoffNotice]): the data came over and the old
         * app can go, or the old app must be updated first. Reads the PackageManager: call it off
         * the main thread.
         */
        fun handoffNotice(): HandoffNotice? {
            if (instance.packageName == HandoffPackages.OLD) return null
            val peer = AndroidHandoffPeer(instance)
            return HandoffNotice.of(
                importedAt = handoffFlags.importedAt(),
                pending = handoffFlags.pending(),
                oldInstalled = peer.installed(),
                oldExports = { peer.providerPackage() == HandoffPackages.OLD },
            )
        }

        /**
         * In com.replaybox: the new package is installed and signed with the release key, so this
         * app only points to it (« Replaybox a déménagé »). Reads the PackageManager.
         */
        fun movedToNewPackage(): Boolean =
            instance.packageName == HandoffPackages.OLD &&
                runCatching { instance.packageManager.getPackageInfo(HandoffPackages.NEW, 0) }.isSuccess &&
                AndroidHandoffPeer.signedLikeReplaybox(instance, HandoffPackages.NEW)

        /** com.replaybox's update downloads: a sub-directory of the updates cache (the FileProvider's `updates/` path). */
        private val oldUpdatesDir: File get() = File(instance.cacheDir, "updates/old")

        /** Built on first need, off the main thread ([followOldAppUpdate]); never in com.replaybox. */
        @Volatile
        private var oldAppUpdater: AppUpdater? = null

        /**
         * com.replaybox's v1.1.1 APK for an older com.replaybox ([OldAppUpdate]): the v1.1.1 tag,
         * com.replaybox's installed version read at each check, only com.replaybox 1.1.1+ APKs
         * accepted. Its state is relayed to [oldAppUpdate].
         */
        @Synchronized
        private fun buildOldAppUpdater(): AppUpdater = oldAppUpdater ?: AppUpdater(
            current = { OldAppUpdate.current(oldVersionName()) },
            source = GitHubUpdateSource(
                userAgent = "Replaybox/${BuildConfig.VERSION_NAME}",
                releaseUrl = GitHubUpdateSource.releaseByTag(OldAppUpdate.TAG),
                client = updateClient,
            ),
            directory = oldUpdatesDir,
            log = { Log.i("OldAppUpdater", it) },
            // Unreadable (null): the check only fails, retried later; read and rejected: refused.
            accept = { ApkCheck.read(instance.packageManager, it)?.let(ApkCheck::oldAppUpdate) },
            clock = SystemClock::elapsedRealtime,
            refused = SharedPrefsRefusedApkStore(instance, "old"),
        ).also { updater ->
            oldAppUpdater = updater
            appScope.launch { updater.state.collect { oldAppUpdateState.value = it } }
        }

        private val oldAppUpdateState = MutableStateFlow<UpdateState>(UpdateState.Idle)

        /** Home's « Mettre à jour l'ancienne Replaybox » chip reads it through [OldAppUpdate.chip]: cheap, Idle until needed. */
        val oldAppUpdate: StateFlow<UpdateState> = oldAppUpdateState.asStateFlow()

        /**
         * After each read of [handoffNotice] by Home: checks and downloads com.replaybox's update
         * while the handoff waits for it, deletes the download once it no longer does. Off the main
         * thread; new package only; nothing is built when nothing is owed.
         */
        fun followOldAppUpdate(notice: HandoffNotice?) {
            if (instance.packageName == HandoffPackages.OLD) return
            appScope.launch {
                val built = oldAppUpdater
                if (built == null && notice != HandoffNotice.UPDATE_OLD) {
                    // A download left by an earlier process (com.replaybox updated since). Under the
                    // build's lock: once an updater exists, only its discard() touches its files.
                    synchronized(this@Companion) {
                        if (oldAppUpdater == null) oldUpdatesDir.listFiles()?.forEach { if (it.isFile) it.delete() }
                    }
                    return@launch
                }
                val updater = built ?: buildOldAppUpdater()
                val step = OldAppUpdate.step(
                    notice,
                    updater.lastCheck.value,
                    updater.lastCheckAt,
                    SystemClock.elapsedRealtime(),
                    updater.state.value,
                )
                when (step) {
                    OldAppUpdate.Step.FETCH -> updater.check()
                    OldAppUpdate.Step.DISCARD -> updater.discard()
                    OldAppUpdate.Step.KEEP -> Unit
                }
            }
        }

        /** com.replaybox's versionName, null when it is not installed. Reads the PackageManager. */
        private fun oldVersionName(): String? = try {
            instance.packageManager.getPackageInfo(HandoffPackages.OLD, 0).versionName
        } catch (error: android.content.pm.PackageManager.NameNotFoundException) {
            null
        }

        private val syncReconnectState = MutableStateFlow(false)

        /** Home's « Reconnecte la Synchro » ([SyncReconnect]): true while it shows. Always false in com.replaybox. */
        val syncReconnect: StateFlow<Boolean> = syncReconnectState.asStateFlow()

        private val syncReconnectRule: SyncReconnect by lazy {
            SyncReconnect(importedAt = handoffFlags::importedAt, store = handoffFlags)
        }

        /**
         * Follows the Synchro's account after the handoff gate: the notice shows while signed out
         * after an import, and its mark is written once signed in. New package only.
         */
        private fun startSyncReconnect() {
            if (instance.packageName == HandoffPackages.OLD) return
            appScope.launch {
                awaitHandoff()
                syncOrchestrator.state.map { it.account }.distinctUntilChanged().collect { account ->
                    syncReconnectState.value = syncReconnectRule.account(account)
                }
            }
        }

        /** `elapsedRealtime` of MainActivity's last stop in this process; null before (a cold start). */
        @Volatile
        private var stoppedAt: Long? = null

        /** MainActivity stopped: the background stay that makes the next start an opening begins. */
        fun activityStopped() {
            stoppedAt = SystemClock.elapsedRealtime()
        }

        /**
         * Whether this start of MainActivity is an opening ([SyncReconnect.isOpening]): a cold start,
         * or back after more than 30 s in the background. Back from the installer, the unknown-sources
         * screen or a recreation is not.
         */
        fun startIsOpening(): Boolean = SyncReconnect.isOpening(stoppedAt, SystemClock.elapsedRealtime())

        /**
         * A Home opening (MainActivity started from the background or cold, on Home): one of the
         * three that may show « Reconnecte la Synchro ». New package only.
         */
        fun homeOpened() {
            if (instance.packageName == HandoffPackages.OLD) return
            appScope.launch {
                awaitHandoff()
                syncReconnectState.value = syncReconnectRule.opening()
            }
        }

        /** Each Home start: the seven-day limit also ends an opening that lasts. New package only. */
        fun refreshSyncReconnect() {
            if (instance.packageName == HandoffPackages.OLD) return
            appScope.launch {
                awaitHandoff()
                syncReconnectState.value = syncReconnectRule.refresh()
            }
        }

        /** The payload builder of com.replaybox's [HandoffProvider]. */
        fun handoffExport(): HandoffExport = HandoffExport(
            store = RoomSyncStore(database, database.rawDao()),
            device = SharedPrefsHandoffDeviceStore(instance, m6DeviceStore),
            accounts = credentialStores(),
        )

        private val database: ReplayboxDatabase by lazy {
            Room.databaseBuilder(instance, ReplayboxDatabase::class.java, "replaybox.db")
                .addMigrations(*ReplayboxDatabase.MIGRATIONS)
                .fallbackToDestructiveMigration()
                // The Bbox reports ro.config.low_ram, so Room's AUTOMATIC mode picks a rollback
                // journal there and every listing write blocked Home's reads for seconds at
                // launch. WAL lets the cached Home read while a refresh writes.
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .build()
        }

        /** Santé observed on this box (catalogue refreshes and Flux resolutions per Provider group). */
        val localHealth: LocalHealthStore by lazy { SharedPrefsLocalHealthStore(instance) }

        /** Which collection each Arte production belongs to, asked once (SPEC « Provider Arte »). */
        val arteLinks: ArteLinksStore by lazy { SharedPrefsArteLinksStore(instance) }

        /** What Arte was asked in the background, across processes (SPEC « Provider Arte »). */
        val arteBudget: ArteBudget by lazy { ArteBudget(SharedPrefsArteLedgerStore(instance)) }

        /** The anonymous session of TV5MONDE+ (SPEC « Provider TV5MONDE+ »), apart from the accounts and the handoff. */
        val tv5Session: Tv5SessionStore by lazy { SharedPrefsTv5SessionStore(instance) }

        /** What TV5MONDE+ lately refused, and how far its listing of the day went, across processes. */
        val tv5Pause: RefreshPause by lazy { Tv5Provider.newPause(pauseStore("replaybox_tv5monde_pause")) }
        val tv5Day: KeptState<Tv5Day> by lazy { SharedPrefsState(instance, "replaybox_tv5monde_day", Tv5Day.serializer(), Tv5Day()) }

        /** Last night's CI check, from the public `status` branch (SPEC §Health-check). */
        val ciHealth: CiHealthSource by lazy { CiHealthSource(store = SharedPrefsCiHealthStore(instance)) }

        /** Room-backed catalog cache (ADR 0002): catalogue cache-first, Flux live; Progress, pins and dismissals of the current Profile. */
        val catalog: CatalogStore by lazy {
            CatalogStore(
                catalogDao(),
                currentProfileId = { profiles.currentId() },
                isLiveProfile = { profiles.isLive(it) },
                passScope = appScope,
            )
        }

        /** Every Chaîne in Direct (SPEC « Direct »); its first use shows the list kept on this device. */
        val liveCatalog: LiveCatalog by lazy {
            LiveCatalog(
                Providers.liveSources,
                SharedPrefsLiveChannelStore(instance),
                appScope,
                clock = Providers.liveClock::now,
                elapsed = SystemClock::elapsedRealtime,
                hiddenAtStart = liveOutages::stored,
            )
        }

        /** [account] for Paramètres: [liveCatalog] gains and loses [channels] with it. */
        fun liveAccount(account: ProviderAccount, channels: Set<LiveChannelId>): ProviderAccount =
            LiveAccount(account, channels, { liveCatalog }, appScope)

        /** The last Chaîne each Profile watched in Direct: the live player calls `played(id)`, the screens read it. */
        val lastLiveChannels: LastLiveChannels by lazy {
            LastLiveChannels(
                SharedPrefsLastLiveChannelStore(instance),
                profiles.currentProfile,
                profiles.profiles,
                appScope,
            )
        }

        /** « Vu » from the Direct: the marks that wait for the replay, and each Profile's automatic setting. */
        val liveMarks: LiveMarks by lazy {
            LiveMarks(SharedPrefsLiveMarkStore(instance), catalog, Providers.liveMatcher, profiles.profiles, appScope)
        }

        /** While the app lives, whatever the player opened. */
        val liveWatchTime = LiveWatchTime()

        /** On the clock that also dates the live successes in [Providers.liveSources]. */
        private val liveOutages: LiveOutages by lazy { LiveOutages(ciHealth, localHealth, Providers.liveClock::now) }

        /**
         * Leaves the Chaînes that are down out of [liveCatalog] (SPEC « Direct »): in the background,
         * at each start of the app, and nothing waits for it.
         */
        fun refreshLiveVisibility() {
            appScope.launch { liveOutages.refresh(liveCatalog) }
        }

        private val profileDao: ProfileDao by lazy { RoomProfileDao(database, database.rawDao()) }

        /** The household's Profiles and this device's current one (ROADMAP « Profils »). */
        val profiles: ProfileRepository by lazy {
            ProfileRepository(profileDao, SharedPrefsProfileSelection(instance), beforeFirstLoad = { awaitHandoff() })
        }

        /**
         * The current Profile's subtitles and audio. Nothing loads before the Profiles are read
         * and the 1.0 settings imported into « Foyer » (once).
         */
        private val profileSettings: ProfileSettingsStore by lazy {
            ProfileSettingsStore(profileDao, profiles.currentProfile, appScope) {
                profiles.load()
                LegacySettingsImport(instance, profileDao).run()
            }
        }

        /** « Ma région » and « Mon territoire » of the current Profile (SPEC, same names): their Chaînes in Direct and their replay. */
        val profileRegions: ProfileRegions by lazy {
            ProfileRegions(profileDao, profiles.currentProfile, appScope) { profiles.load() }
        }

        /** The logos of the local pages, for their cards in Direct. */
        internal val localLogos: LocalLogos by lazy { LocalLogos(instance) }

        /** The replay of a local antenna told its logo: a new one goes to its card. */
        internal fun keepLocalLogo(page: String, url: String) {
            if (localLogos.keep(page, url)) appScope.launch { liveCatalog.refresh(force = true) }
        }

        /**
         * Starts the Profile settings load at launch, long before the player reads them
         * synchronously, makes the Direct and the replay follow the Profile's local antennas, and reloads
         * every screen keyed on the catalog when the Profile changes.
         */
        private fun startProfiles() {
            profileSettings
            RegionLiveFollower(profileRegions.choice, { liveCatalog }, appScope, profileRegions::awaitLoaded) { Providers.refreshReplay(it) }.start()
            appScope.launch {
                profiles.currentProfile.map { it.id }.distinctUntilChanged().drop(1).collect { catalog.profileSwitched() }
            }
        }

        private fun catalogDao(): CatalogDao = RoomCatalogDao(database, database.rawDao())

        /**
         * The Sync (ADR 0003) without its transport: the Drive client hands it the remote file and
         * uploads what it returns. After a merge wrote rows, the Profiles, the current Profile's
         * settings and region, and every screen keyed on the catalog reload.
         */
        val sync: Syncer by lazy {
            Syncer(
                RoomSyncStore(database, database.rawDao()) {
                    profiles.reload()
                    profileSettings.reload()
                    profileRegions.reload()
                    catalog.syncApplied()
                    // Pins of the other devices may name Programmes this one never listed.
                    appScope.launch(Dispatchers.IO) {
                        runCatching {
                            val listed = Providers.afterHandoff().map { it.channel.id }
                            catalog.adoptHousehold(listed, Providers.unlistedPages()) { Providers.resolveShow(it.value) }
                        }
                    }
                },
            )
        }

        /**
         * Runs the Synchro (SPEC « Synchro : déclencheurs et écran »): read, merge and write the Drive
         * file when the app comes to the foreground, after local writes (debounced), after the player,
         * and on « Synchroniser maintenant ». Paramètres > Synchronisation shows its state.
         */
        val syncOrchestrator: SyncOrchestrator by lazy {
            SyncOrchestrator(
                scope = appScope,
                account = { googleAccount.state },
                drive = { googleDrive },
                merge = { remote, serverNow -> sync.sync(remote, serverNow) },
                localDocument = { SyncCodec.encode(snapshotStore.snapshot()) },
                status = SharedPrefsSyncStatusStore(instance),
                // After the local handoff gate (SPEC « Transfert local »), then the Profiles.
                ready = {
                    awaitHandoff()
                    profiles.load()
                },
                // Moved to the new package: the old app shows the Moved screen and stays out of the Synchro.
                retired = { movedToNewPackage() },
                lookUpMissingEmail = { googleAccount.lookUpMissingEmail() },
                signInCount = { googleAccount.signInCount },
                // Back from the account picker, the sign-in flow asks for its own Sync.
                signingIn = { syncSignIn.signingIn },
                log = { Log.i("Sync", it) },
            )
        }

        /** This device's rows for the orchestrator's « changed since the last Sync? » check (no listener). */
        private val snapshotStore: RoomSyncStore by lazy { RoomSyncStore(database, database.rawDao()) }

        /** Starts the Synchro off the main thread: the account's first read goes to the Keystore. */
        private fun startSync() {
            syncOrchestrator.start()
            appScope.launch {
                watchSyncedTables(database) { syncOrchestrator.request(SyncTrigger.LOCAL_CHANGE) }
            }
        }

        internal val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** Subtitle legibility of the current Profile (Paramètres > Sous-titres), observed live by the player. */
        val subtitleStyle: com.replaybox.app.ui.SubtitleStyleStore by lazy {
            com.replaybox.app.ui.ProfileSubtitleStyleStore(profileSettings)
        }

        /** Remembered audio kind and subtitles (current Profile) and quality cap (device-wide), decision Q3. */
        val playbackPreferences: com.replaybox.app.ui.PlaybackPreferenceStore by lazy {
            com.replaybox.app.ui.ProfilePlaybackPreferenceStore(profileSettings, SharedPrefsQualityCapStore(instance))
        }

        /** Playhead writes that outlive the player screen (see ProgressRecorder). */
        val progress: ProgressRecorder by lazy { ProgressRecorder(catalog, appScope) }

        /** One HTTP client for both updaters (this app's and com.replaybox's). */
        private val updateClient by lazy { GitHubUpdateSource.defaultClient() }

        /** Self-update from the GitHub Releases (SPEC §Auto-update). */
        val updater: AppUpdater by lazy {
            AppUpdater(
                current = AppVersion.parse(BuildConfig.VERSION_NAME)
                    ?: error("versionName ${BuildConfig.VERSION_NAME} is not X.Y.Z"),
                source = GitHubUpdateSource(userAgent = "Replaybox/${BuildConfig.VERSION_NAME}", client = updateClient),
                directory = File(instance.cacheDir, "updates"),
                log = { Log.i("AppUpdater", it) },
                // Only this package (com.replaybox also takes the new one): never an emergency
                // com.replaybox release published as the latest, offered forever to the new package.
                accept = { ApkCheck.read(instance.packageManager, it)?.let { info -> ApkCheck.selfUpdate(info, instance.packageName) } },
                // Refused once, never downloaded again at the next starts.
                refused = SharedPrefsRefusedApkStore(instance, "self"),
            )
        }

        /** Launch-time check; outlives the Activity so a download is not cut by navigation. */
        fun checkForUpdate() {
            appScope.launch { updater.check() }
        }
    }
}
