package com.replaybox.app.profile

import com.replaybox.app.ui.SubtitleStyle
import com.replaybox.core.profile.Profile
import com.replaybox.core.profile.ProfileDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The current Profile's [ProfileSettings], held in memory so the player reads them without a
 * database call (`PlaybackPreferenceStore.load()` is synchronous; Room never runs on the main
 * thread). On every switch of [currentProfile] the new Profile's row is loaded and both flows
 * change, so the player and the Paramètres preview follow live. A change shows at once and is
 * written on [scope]; for each Profile the latest change wins, whatever order the writes run in.
 * Nothing loads before [ready] returns (startup: Profiles loaded, 1.0 settings imported).
 */
class ProfileSettingsStore(
    private val dao: ProfileDao,
    private val currentProfile: StateFlow<Profile>,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.currentTimeMillis() },
    ready: suspend () -> Unit = {},
) {
    private val _settings = MutableStateFlow(ProfileSettings())
    private val _subtitleStyle = MutableStateFlow(_settings.value.subtitleStyle)

    val settings: StateFlow<ProfileSettings> = _settings.asStateFlow()

    /** [settings]' subtitle legibility on its own, for the SubtitleStyleStore seam. */
    val subtitleStyle: StateFlow<SubtitleStyle> = _subtitleStyle.asStateFlow()

    private val lock = Any()

    /** The Profile whose settings [settings] holds; null until the first load. */
    private var loadedFor: String? = null
    private val firstLoad = CompletableDeferred<Unit>()
    private var sequence = 0L

    private val writes = Mutex()
    private val written = HashMap<String, Long>()

    /** Changes shown but not stored yet (guarded by [lock]): a Sync reload leaves them be. */
    private var pending = 0

    init {
        scope.launch {
            // A failed startup step (the 1.0 import) must not keep the settings, and so the
            // player waiting for them, from loading.
            attempt { ready() }
            currentProfile.map { it.id }.distinctUntilChanged().collectLatest { id ->
                val stored = attempt { dao.settings(id) }
                synchronized(lock) {
                    if (stored.isSuccess) {
                        loadedFor = id
                        publish(ProfileSettings.of(stored.getOrNull()))
                    } else {
                        // Unreadable: shown as the defaults, never overwritten with them
                        // (update() only writes the Profile whose settings were loaded).
                        loadedFor = null
                        publish(ProfileSettings())
                    }
                }
                firstLoad.complete(Unit)
            }
        }
    }

    /**
     * Returns once the first load is done: [settings] then holds the stored values (or the
     * defaults when they cannot be read), not the defaults it starts with.
     */
    suspend fun awaitLoaded() = firstLoad.await()

    /**
     * Applies [transform] to the current Profile's settings: shown at once, saved in the
     * background. Before the first load it waits for it, so the change applies to the stored
     * values, never to the defaults. While a switch loads the next Profile it is dropped: it
     * would be saved to the previous Profile and hidden at once.
     */
    fun update(transform: (ProfileSettings) -> ProfileSettings) {
        if (!firstLoad.isCompleted) {
            scope.launch {
                firstLoad.await()
                update(transform)
            }
            return
        }
        val profileId: String
        val next: ProfileSettings
        val order: Long
        synchronized(lock) {
            val loaded = loadedFor ?: return
            if (loaded != currentProfile.value.id) return
            val current = _settings.value
            next = transform(current)
            if (next == current) return
            publish(next)
            profileId = loaded
            order = ++sequence
            pending++
        }
        scope.launch {
            writes.withLock {
                if ((written[profileId] ?: -1L) < order) {
                    dao.putSettings(next.toEntity(profileId, clock()))
                    written[profileId] = order
                }
            }
        }.invokeOnCompletion {
            // Also when the scope was cancelled before the write ran: never left pending.
            synchronized(lock) { pending-- }
        }
    }

    /**
     * Reads the current Profile's settings again after a Sync wrote them, so the player and
     * Paramètres follow; nothing is written back (the row keeps the Sync's date). A local change
     * made since, or not stored yet, wins: it is newer, and the next Sync sends it. Before the
     * first load there is nothing to do: that load reads the Sync's row.
     */
    suspend fun reload() {
        if (!firstLoad.isCompleted) return
        val profileId: String
        val order: Long
        synchronized(lock) {
            profileId = loadedFor ?: return
            order = sequence
        }
        val stored = attempt { dao.settings(profileId) }.getOrElse { return }
        synchronized(lock) {
            // A switch under way loads the next Profile itself: never show the previous one's row.
            val same = loadedFor == profileId && currentProfile.value.id == profileId
            if (same && sequence == order && pending == 0) publish(ProfileSettings.of(stored))
        }
    }

    /** [block]'s result, or its failure; cancellation still propagates. */
    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Result.failure(error)
    }

    private fun publish(settings: ProfileSettings) {
        _settings.value = settings
        _subtitleStyle.value = settings.subtitleStyle
    }
}
