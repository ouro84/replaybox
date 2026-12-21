package com.replaybox.app.update

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.JsonObject
import java.io.File

/** Network seam of the updater (SPEC §Auto-update). Tests use a fake; zero network. */
interface UpdateSource {
    /** The latest published release, or null when there is none. */
    suspend fun latestRelease(): JsonObject?

    /** Streams [url] into [target], following redirects. */
    suspend fun download(url: String, target: File)
}

/**
 * The last release whose APK [AppUpdater.accept] refused (version and size): never downloaded
 * again. SharedPreferences in the app, memory in tests.
 */
interface RefusedApkStore {
    fun refused(version: AppVersion, size: Long): Boolean

    fun markRefused(version: AppVersion, size: Long)

    /** Remembers for the process only. */
    class InMemory : RefusedApkStore {
        @Volatile
        private var last: Pair<AppVersion, Long>? = null

        override fun refused(version: AppVersion, size: Long): Boolean = last == version to size

        override fun markRefused(version: AppVersion, size: Long) {
            last = version to size
        }
    }
}

sealed interface UpdateState {
    /** Up to date, offline, or nothing usable published: show nothing. */
    object Idle : UpdateState

    /** A newer release APK is fully downloaded and waits for the user's press. */
    data class Ready(val version: AppVersion, val apk: File) : UpdateState
}

/** How the last check ended, for « À propos » (Home only reads [UpdateState]). */
enum class CheckOutcome { UP_TO_DATE, READY, FAILED }

/**
 * Launch-time self-update from the GitHub Releases. One GET per check; the APK
 * is downloaded only when the tag is strictly newer than the running version,
 * and reused if a complete copy is already on disk. Every failure is silent
 * (logged): an update must never get in the way of an evening.
 * The install intent is never fired from here — only on a user press (Home banner).
 *
 * Every APK, downloaded or reused, passes [accept] (its package and version, [ApkCheck]) before
 * it is offered; a refused one is deleted and the check fails, and that release (version and size,
 * [RefusedApkStore]) is never downloaded again: an emergency com.replaybox release published as
 * the latest would otherwise cost the new package ~11 MB at each start. When the check fails (offline, a
 * GitHub error), a complete APK already on disk that is newer than [current] and accepted is
 * offered all the same: the unknown-sources grant kills the process, and the next start must
 * not lose the download it made.
 *
 * The new package runs a second instance for com.replaybox older than 1.1.1 ([OldAppUpdate]):
 * its source answers the v1.1.1 tag, [current] reads com.replaybox's installed version, and it
 * keeps its downloads in a sub-directory of this one's (each purges only its own files).
 */
class AppUpdater(
    /** Read at each check; null: nothing to update (no request, downloads purged). */
    private val current: () -> AppVersion?,
    private val source: UpdateSource,
    private val directory: File,
    private val log: (String) -> Unit = {},
    /**
     * Whether a complete APK may be offered (PackageManager in the app, a fake in tests); null when
     * it could not be read: the check fails and is tried again, the release is not refused.
     */
    private val accept: (File) -> Boolean? = { true },
    /** Monotonic ms for [lastCheckAt]. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val refused: RefusedApkStore = RefusedApkStore.InMemory(),
) {
    constructor(
        current: AppVersion,
        source: UpdateSource,
        directory: File,
        log: (String) -> Unit = {},
        accept: (File) -> Boolean? = { true },
        refused: RefusedApkStore = RefusedApkStore.InMemory(),
    ) : this({ current }, source, directory, log, accept, refused = refused)

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val _lastCheck = MutableStateFlow<CheckOutcome?>(null)

    /** Null until a check has finished in this process. */
    val lastCheck: StateFlow<CheckOutcome?> = _lastCheck.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    /** [clock] time of the last finished check, null before: callers space out retries with it. */
    @Volatile
    var lastCheckAt: Long? = null
        private set

    private val mutex = Mutex()

    suspend fun check() {
        if (!mutex.tryLock()) return // a check is already running
        _checking.value = true
        try {
            val resolved = runCatching { resolve() }
                .onFailure { log("update check failed: $it") }
                .getOrNull()
                ?: runCatching { onDisk() }.getOrNull()
            lastCheckAt = clock()
            _state.value = resolved ?: UpdateState.Idle
            _lastCheck.value = when (resolved) {
                null -> CheckOutcome.FAILED
                is UpdateState.Ready -> CheckOutcome.READY
                UpdateState.Idle -> CheckOutcome.UP_TO_DATE
            }
        } finally {
            _checking.value = false
            mutex.unlock()
        }
    }

    /**
     * Deletes the download and forgets the last check: the next [check] starts over. Skipped while
     * a check runs (its result is not shown then; the next caller discards it).
     */
    fun discard() {
        if (!mutex.tryLock()) return
        try {
            purge(keep = null)
            _state.value = UpdateState.Idle
            _lastCheck.value = null
        } finally {
            mutex.unlock()
        }
    }

    /** Idle when up to date, null when the download could not be completed. */
    private suspend fun resolve(): UpdateState? {
        val current = current()
        if (current == null) {
            purge(keep = null)
            return UpdateState.Idle
        }
        val release = source.latestRelease()?.let(GitHubReleaseParser::parse)
        if (release == null || release.version <= current) {
            purge(keep = null)
            return UpdateState.Idle
        }
        if (refused.refused(release.version, release.apkSize)) {
            // Refused before: nothing this updater may offer is published.
            purge(keep = null)
            return UpdateState.Idle
        }
        directory.mkdirs()
        val apk = File(directory, "replaybox-${release.version}.apk")
        purge(keep = apk)
        if (apk.length() != release.apkSize) {
            val partial = File(directory, apk.name + ".part")
            partial.delete()
            try {
                source.download(release.apkUrl, partial)
                if (partial.length() != release.apkSize) {
                    log("update ${release.version}: size ${partial.length()} != ${release.apkSize}, discarded")
                    return null
                }
                apk.delete()
                if (!partial.renameTo(apk)) return null
            } finally {
                partial.delete()
            }
        }
        val accepted = accept(apk)
        if (accepted != true) {
            log("update ${release.version}: ${if (accepted == null) "unreadable" else "not an APK this updater may offer"}, discarded")
            apk.delete()
            // Only an APK read and rejected is refused for good; an unreadable one is tried again.
            if (accepted == false) refused.markRefused(release.version, release.apkSize)
            return null
        }
        log("update ${release.version} ready")
        return UpdateState.Ready(release.version, apk)
    }

    /** After a failed check: the newest complete, accepted APK on disk newer than [current], if any. */
    private fun onDisk(): UpdateState.Ready? {
        val current = current() ?: return null
        return directory.listFiles().orEmpty()
            .filter { it.isFile }
            .mapNotNull { file -> APK_NAME.matchEntire(file.name)?.let { AppVersion.parse(it.groupValues[1]) }?.let { it to file } }
            .filter { (version, _) -> version > current }
            .sortedByDescending { (version, _) -> version }
            .firstOrNull { (_, file) -> accept(file) == true }
            ?.let { (version, file) ->
                log("update $version: offline, the complete APK on disk is offered")
                UpdateState.Ready(version, file)
            }
    }

    private companion object {
        /** A complete download (partials end in `.part`). */
        val APK_NAME = Regex("""^replaybox-(\d+\.\d+\.\d+)\.apk$""")
    }

    /** Deletes every downloaded or partial APK except [keep]; sub-directories belong to another instance. */
    private fun purge(keep: File?) {
        directory.listFiles()?.forEach { file -> if (file.isFile && file != keep) file.delete() }
    }
}
