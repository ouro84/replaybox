package com.replaybox.app

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.room.RoomDatabase
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.replaybox.app.image.ImageTimingListener
import com.replaybox.BuildConfig
import com.replaybox.app.update.AppUpdater
import com.replaybox.app.update.AppVersion
import com.replaybox.app.update.GitHubUpdateSource
import com.replaybox.app.update.OldAppUpdate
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
import com.replaybox.core.google.PlayServicesAccountPicker
import com.replaybox.core.data.CatalogDao
import com.replaybox.core.health.CiHealthSource
import com.replaybox.core.health.LocalHealthStore
import com.replaybox.core.health.SharedPrefsLocalHealthStore
import com.replaybox.core.data.CatalogStore
import com.replaybox.core.data.ProgressRecorder
import com.replaybox.core.data.ReplayboxDatabase
import com.replaybox.core.data.RoomCatalogDao
import com.replaybox.core.data.RoomProfileDao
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
import com.replaybox.app.ui.SharedPrefsQualityCapStore
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import com.replaybox.provider.m6.M6Auth
import com.replaybox.provider.tf1.Tf1Auth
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

        /** TF1 sign-in session: token cache + encrypted credential store. */
        val tf1Auth: Tf1Auth by lazy { Tf1Auth(tf1Credentials) }

        /**
         * M6+ sign-in session (Paramètres > M6+); the M6 Chaînes exist only while it has credentials.
         * It remembers that at its first read: in the new package, read it after [awaitHandoff].
         */
        val m6Auth: M6Auth by lazy { M6Auth(m6Credentials, deviceId = ::m6DeviceId) }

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

        /** The Providers' credential stores by Provider id: every account the local handoff carries. */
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
            val import = HandoffImport(
                selfPackage = instance.packageName,
                peer = AndroidHandoffPeer(instance),
                flags = handoffFlags,
                // No reload hook: nothing has read the Profiles yet, they wait for the gate.
                store = RoomSyncStore(database, database.rawDao()),
                device = SharedPrefsHandoffDeviceStore(instance, m6DeviceStore),
                accounts = credentialStores(),
                log = { Log.i("Handoff", it) },
            )
            handoffGate = HandoffGate(appScope.async { import.run() }, import::abandon, HANDOFF_TIMEOUT_MS)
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

        /**
         * com.replaybox's v1.1.1 APK for an older com.replaybox ([OldAppUpdate]): the v1.1.1 tag,
         * com.replaybox's installed version read at each check, its own sub-directory of the
         * updates cache (inside the FileProvider's `updates/` path).
         */
        private val oldAppUpdater: AppUpdater by lazy {
            AppUpdater(
                current = { OldAppUpdate.current(oldVersionName()) },
                source = GitHubUpdateSource(
                    userAgent = "Replaybox/${BuildConfig.VERSION_NAME}",
                    releaseUrl = GitHubUpdateSource.releaseByTag(OldAppUpdate.TAG),
                    client = updateClient,
                ),
                directory = File(instance.cacheDir, "updates/old"),
                log = { Log.i("OldAppUpdater", it) },
            )
        }

        /** Home's « Mettre à jour l'ancienne Replaybox » chip reads it through [OldAppUpdate.chip]. */
        val oldAppUpdate: StateFlow<UpdateState> get() = oldAppUpdater.state

        /**
         * After each read of [handoffNotice] by Home: checks and downloads com.replaybox's update
         * while the handoff waits for it, deletes the download once it no longer does. New package only.
         */
        fun followOldAppUpdate(notice: HandoffNotice?) {
            if (instance.packageName == HandoffPackages.OLD) return
            val updater = oldAppUpdater
            when (OldAppUpdate.step(notice, updater.lastCheck.value, updater.state.value)) {
                OldAppUpdate.Step.FETCH -> appScope.launch { updater.check() }
                OldAppUpdate.Step.DISCARD -> appScope.launch { updater.discard() }
                OldAppUpdate.Step.KEEP -> Unit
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

        /**
         * Follows the Synchro's account after the handoff gate: the notice shows while signed out
         * after an import, and its mark is written once signed in. New package only.
         */
        private fun startSyncReconnect() {
            if (instance.packageName == HandoffPackages.OLD) return
            val reconnect = SyncReconnect(importedAt = handoffFlags::importedAt, store = handoffFlags)
            appScope.launch {
                awaitHandoff()
                syncOrchestrator.state.map { it.account }.distinctUntilChanged().collect { account ->
                    syncReconnectState.value = reconnect.update(account)
                }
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

        /** Last night's CI check, from the public `status` branch (SPEC §Health-check). */
        val ciHealth: CiHealthSource by lazy { CiHealthSource() }

        /** Room-backed catalog cache (ADR 0002): catalogue cache-first, Flux live; Progress, pins and dismissals of the current Profile. */
        val catalog: CatalogStore by lazy {
            CatalogStore(
                catalogDao(),
                currentProfileId = { profiles.currentId() },
                isLiveProfile = { profiles.isLive(it) },
            )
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

        /**
         * Starts the Profile settings load at launch, long before the player reads them
         * synchronously, and reloads every screen keyed on the catalog when the Profile changes.
         */
        private fun startProfiles() {
            profileSettings
            appScope.launch {
                profiles.currentProfile.map { it.id }.distinctUntilChanged().drop(1).collect { catalog.profileSwitched() }
            }
        }

        private fun catalogDao(): CatalogDao = RoomCatalogDao(database, database.rawDao())

        /**
         * The Sync (ADR 0003) without its transport: the Drive client hands it the remote file and
         * uploads what it returns. After a merge wrote rows, the Profiles, the current Profile's
         * settings and every screen keyed on the catalog reload.
         */
        val sync: Syncer by lazy {
            Syncer(
                RoomSyncStore(database, database.rawDao()) {
                    profiles.reload()
                    profileSettings.reload()
                    catalog.syncApplied()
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

        private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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
            )
        }

        /** Launch-time check; outlives the Activity so a download is not cut by navigation. */
        fun checkForUpdate() {
            appScope.launch { updater.check() }
        }
    }
}
