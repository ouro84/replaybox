package com.replaybox.core.sync

import androidx.room.withTransaction
import com.replaybox.core.data.ReplayboxDatabase
import com.replaybox.core.data.RoomRawDao
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * This device's side of the Sync: Room in the app ([RoomSyncStore]), an in-memory fake in unit
 * tests.
 */
interface SyncStore {

    /** Every Profile and row of this device, deletion traces and deleted Profiles included. */
    suspend fun snapshot(): SyncDocument

    /**
     * Writes [changes] exactly as given (their own `updatedAt` / `deletedAt`, never this
     * device's clock: a bumped date would bounce between the devices forever). A change whose
     * stored row is no longer its [Change.before] is skipped: a local write landed since the
     * snapshot, it is newer and the next Sync sends it. Returns the changes written.
     */
    suspend fun apply(changes: LocalChanges): LocalChanges
}

/**
 * [SyncStore] on the Replaybox database (schema v8). [onApplied] runs after a transaction that
 * wrote something, so the app's in-memory state follows (Profiles, the current Profile's
 * settings, the screens keyed on the catalog).
 */
class RoomSyncStore(
    private val db: ReplayboxDatabase,
    private val raw: RoomRawDao,
    private val onApplied: suspend (LocalChanges) -> Unit = {},
) : SyncStore {

    override suspend fun snapshot(): SyncDocument = db.withTransaction {
        SyncRows.of(raw.profiles(), raw.allSettings(), raw.allProgress(), raw.allFavorites(), raw.allDismissals())
    }.toDocument()

    override suspend fun apply(changes: LocalChanges): LocalChanges {
        if (changes.isEmpty) return changes
        val written = db.withTransaction {
            LocalChanges(
                profiles = changes.profiles.filter { change ->
                    write(change, { raw.profileRow(it.id) }, raw::insertProfile) { raw.removeProfileRow(it.id) }
                },
                settings = changes.settings.filter { change ->
                    write(change, { raw.settings(it.profileId) }, raw::insertSettings) { raw.clearSettingsOf(it.profileId) }
                },
                progress = changes.progress.filter { change ->
                    write(change, { raw.progressRow(it.profileId, it.episodeId) }, raw::insertProgress) {
                        raw.removeProgressRow(it.profileId, it.episodeId)
                    }
                },
                favorites = changes.favorites.filter { change ->
                    write(change, { raw.favoriteRow(it.profileId, it.showId) }, raw::insertFavorite) {
                        raw.removeFavoriteRow(it.profileId, it.showId)
                    }
                },
                dismissals = changes.dismissals.filter { change ->
                    write(change, { raw.dismissalRow(it.profileId, it.showId) }, raw::insertDismissal) {
                        raw.removeDismissalRow(it.profileId, it.showId)
                    }
                },
            )
        }
        if (!written.isEmpty) onApplied(written)
        return written
    }

    /** Writes [change] when its row is still the one the merge saw; true when written. */
    private suspend fun <T : Any> write(
        change: Change<T>,
        stored: suspend (T) -> T?,
        put: suspend (T) -> Unit,
        remove: suspend (T) -> Unit,
    ): Boolean {
        val row = change.after ?: change.before ?: return false
        if (stored(row) != change.before) return false
        change.after?.let { put(it) } ?: remove(row)
        return true
    }
}

/** Outcome of one [Syncer.sync]. */
sealed interface SyncOutcome {

    /**
     * Merged: [applied] was written on this device, [upload] is the document to write to the
     * remote file (null: it already holds it). [stale] when a change was skipped for a newer
     * local write: another Sync soon sends it.
     */
    data class Merged(val upload: String?, val applied: LocalChanges, val stale: Boolean) : SyncOutcome

    /** The remote file was written by a newer Replaybox: nothing applied, the file must not be overwritten. */
    data class RemoteTooNew(val format: Int) : SyncOutcome

    /** The remote file is not a Sync document: nothing applied, the file must not be overwritten. */
    data class RemoteUnreadable(val reason: String) : SyncOutcome
}

/**
 * One Sync, transport aside: the Drive client reads the remote file, hands its text to [sync],
 * then uploads [SyncOutcome.Merged.upload] when there is one. One Sync runs at a time.
 */
class Syncer(
    private val store: SyncStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val mutex = Mutex()

    /** Merges the remote file's [remote] text (null: no file yet) with this device. */
    suspend fun sync(remote: String?): SyncOutcome = mutex.withLock {
        val remoteDocument = remote?.let {
            when (val decoded = SyncCodec.decode(it)) {
                is SyncCodec.Decoded.Ok -> decoded.document
                is SyncCodec.Decoded.TooNew -> return@withLock SyncOutcome.RemoteTooNew(decoded.format)
                is SyncCodec.Decoded.Unreadable -> return@withLock SyncOutcome.RemoteUnreadable(decoded.reason)
            }
        }
        val result = SyncMerge.merge(store.snapshot(), remoteDocument, clock())
        val applied = store.apply(result.changes)
        SyncOutcome.Merged(
            upload = if (result.rewriteRemote) SyncCodec.encode(result.merged) else null,
            applied = applied,
            stale = applied != result.changes,
        )
    }
}
