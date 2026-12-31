package com.replaybox.core.data

import com.replaybox.core.model.Episode
import com.replaybox.core.profile.Profile
import com.replaybox.provider.api.BackgroundWork
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * « Vu » from the Direct (SPEC « Du Direct au replay », issue #110). An Épisode the replay has is marked
 * at once; another one waits on this device, and is marked when it arrives, at the date the viewer
 * marked it. After [KEEP_MS] it is forgotten, silently. Also holds each Profile's automatic setting. A
 * Profile that leaves [profiles] takes both with it.
 */
class LiveMarks(
    private val store: LiveMarkStore,
    private val catalog: CatalogStore,
    private val matcher: LiveMatcher,
    /** The live Profiles; empty until they are read. */
    private val profiles: StateFlow<List<Profile>>,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val known = MutableStateFlow(LiveMarkState())
    val state: StateFlow<LiveMarkState> = known.asStateFlow()

    private val saving = Mutex()
    private val arriving = Mutex()

    private val restored: Job = scope.launch(io) {
        // Unreadable: nothing waits and nothing is automatic, never a crash.
        known.value = runCatching { store.read() }.getOrDefault(LiveMarkState())
    }

    init {
        scope.launch(io) {
            restored.join()
            profiles.collect { all ->
                if (all.isEmpty()) return@collect
                val ids = all.mapTo(HashSet()) { it.id }
                change { now -> LiveMarkState(now.waiting.filter { it.profile in ids }, now.automatic intersect ids) }
            }
        }
    }

    /** Returns once what this device kept is known. */
    suspend fun awaitRestored() = restored.join()

    suspend fun setAutomatic(profile: String, on: Boolean) =
        change { it.copy(automatic = if (on) it.automatic + profile else it.automatic - profile) }

    /** [episode] is the one of [match] in the replay; null while it is not there: the mark then waits. */
    suspend fun mark(profile: String, match: LiveMatch, episode: Episode?, endAt: Long) {
        val airing = match.airing ?: return
        val mark = WaitingMark(profile, airing, match.showTitle, endAt, clock())
        if (episode != null) {
            catalog.markWatchedInDirect(profile, episode, airing.show, match.showTitle, mark.markedAt)
        } else {
            change { now -> now.copy(waiting = now.waiting.filterNot { it.isFor(profile, airing) } + mark) }
        }
    }

    /** « Annuler le marquage ». */
    suspend fun cancel(profile: String, airing: Airing) =
        change { now -> now.copy(waiting = now.waiting.filterNot { it.isFor(profile, airing) }) }

    /**
     * Marks the Épisodes that have arrived in the replay since, when Home opens. A Programme's page is read
     * at most once in [READ_EVERY_MS], and only after the end of what was on air.
     */
    suspend fun applyArrived() {
        restored.join()
        // Home opened twice: the first look is enough.
        if (!arriving.tryLock()) return
        try {
            withContext(io + BackgroundWork) {
                for (mark in known.value.waiting) {
                    val age = clock() - mark.markedAt
                    if (age >= KEEP_MS) {
                        cancel(mark.profile, mark.airing)
                        continue
                    }
                    if (clock() < mark.endAt) continue
                    val episode = matcher.episode(mark.airing, READ_EVERY_MS) ?: continue
                    // Cancelled while the page was read.
                    if (mark !in known.value.waiting) continue
                    catalog.markWatchedInDirect(mark.profile, episode, mark.airing.show, mark.showTitle, mark.markedAt)
                    change { it.copy(waiting = it.waiting - mark) }
                }
            }
        } finally {
            arriving.unlock()
        }
    }

    private suspend fun change(transform: (LiveMarkState) -> LiveMarkState) {
        restored.join()
        // Whole or not at all, even when the screen that asked goes away: memory and disk never differ.
        withContext(NonCancellable) {
            saving.withLock {
                val before = known.value
                known.update(transform)
                if (known.value != before) withContext(io) { store.write(known.value) }
            }
        }
    }

    companion object {
        const val KEEP_MS = 7 * 24 * 3_600_000L
        const val READ_EVERY_MS = 3_600_000L
    }
}

/**
 * Is this the mark of [profile] on [airing]? The broadcaster may give the Épisode's id after the mark,
 * and move the start of a programme already on air: either one tells.
 */
fun WaitingMark.isFor(profile: String, airing: Airing): Boolean =
    this.profile == profile && this.airing.show == airing.show &&
        (this.airing.startAt == airing.startAt || (airing.episode != null && this.airing.episode == airing.episode))
