package com.replaybox.core.data

import android.content.Context
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.profile.Profile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** The last Chaîne watched in Direct by Profile id. This device only: never part of the Synchro. */
interface LastLiveChannelStore {
    fun read(): Map<String, LiveChannelId>

    /** Replaces everything stored: a Profile left out is forgotten. */
    fun write(channels: Map<String, LiveChannelId>)
}

/** Plain SharedPreferences (`replaybox_last_live` file): one entry per Profile id. */
class SharedPrefsLastLiveChannelStore(context: Context) : LastLiveChannelStore {
    private val prefs by lazy { context.getSharedPreferences("replaybox_last_live", Context.MODE_PRIVATE) }

    override fun read(): Map<String, LiveChannelId> =
        prefs.all.mapNotNull { (profile, id) -> (id as? String)?.let { profile to LiveChannelId(it) } }.toMap()

    override fun write(channels: Map<String, LiveChannelId>) {
        prefs.edit().clear().apply { channels.forEach { (profile, id) -> putString(profile, id.value) } }.apply()
    }
}

/**
 * The last Chaîne each Profile watched in Direct, the only thing the Direct remembers (ROADMAP
 * « Arte et Direct »): where the focus goes back to, app restarts included. A Profile that leaves
 * [profiles], deleted here or by a Synchro, takes its Chaîne with it.
 */
class LastLiveChannels(
    private val store: LastLiveChannelStore,
    private val currentProfile: StateFlow<Profile>,
    /** The live Profiles; empty until they are read. */
    private val profiles: StateFlow<List<Profile>>,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val known = MutableStateFlow<Map<String, LiveChannelId>>(emptyMap())

    /** Last Chaîne by Profile id. */
    val byProfile: StateFlow<Map<String, LiveChannelId>> = known.asStateFlow()

    /** How many times [played] was called in this process: tells a screen that something played since. */
    @Volatile
    var plays: Int = 0
        private set

    private val saving = Mutex()
    private var stored: Map<String, LiveChannelId> = emptyMap()

    private val restored: Job = scope.launch(io) {
        // Unreadable: no last Chaîne, never a crash; the next one played is written over it.
        stored = runCatching { store.read() }.getOrDefault(emptyMap())
        synchronized(this@LastLiveChannels) { known.value = stored + known.value }
    }

    init {
        scope.launch(io) {
            restored.join()
            profiles.collect {
                synchronized(this@LastLiveChannels) { known.value = known.value.filterKeys(::exists) }
                save()
            }
        }
    }

    /**
     * Returns once [byProfile] holds what this device kept, so that no focus goes to the first Chaîne
     * for want of the last one. At most [RESTORE_WAIT_MS]: a stuck disk holds nobody back.
     */
    suspend fun awaitRestored() {
        withTimeoutOrNull(RESTORE_WAIT_MS) { restored.join() }
    }

    /**
     * [id] is on screen: its first image shows, after a press on its card or a zap. To call from the
     * live player, for each Chaîne that really plays, never for one only crossed or in error. Shows
     * at once, saved in the background; any thread.
     */
    fun played(id: LiveChannelId) {
        synchronized(this) {
            plays++
            val profile = currentProfile.value.id
            if (exists(profile)) known.value = known.value + (profile to id)
        }
        scope.launch(io) {
            restored.join()
            save()
        }
    }

    private fun exists(profile: String): Boolean = profiles.value.let { all -> all.isEmpty() || all.any { it.id == profile } }

    private suspend fun save() = saving.withLock {
        val current = known.value
        if (current != stored) {
            store.write(current)
            stored = current
        }
    }

    companion object {
        const val RESTORE_WAIT_MS = 2_000L
    }
}
