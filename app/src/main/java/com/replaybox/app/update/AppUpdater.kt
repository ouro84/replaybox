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
) {
    constructor(current: AppVersion, source: UpdateSource, directory: File, log: (String) -> Unit = {}) :
        this({ current }, source, directory, log)

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val _lastCheck = MutableStateFlow<CheckOutcome?>(null)

    /** Null until a check has finished in this process. */
    val lastCheck: StateFlow<CheckOutcome?> = _lastCheck.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    private val mutex = Mutex()

    suspend fun check() {
        if (!mutex.tryLock()) return // a check is already running
        _checking.value = true
        try {
            val resolved = runCatching { resolve() }
                .onFailure { log("update check failed: $it") }
                .getOrNull()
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
        log("update ${release.version} ready")
        return UpdateState.Ready(release.version, apk)
    }

    /** Deletes every downloaded or partial APK except [keep]; sub-directories belong to another instance. */
    private fun purge(keep: File?) {
        directory.listFiles()?.forEach { file -> if (file.isFile && file != keep) file.delete() }
    }
}
