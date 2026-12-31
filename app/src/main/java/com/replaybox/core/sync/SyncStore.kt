package com.replaybox.core.sync

import androidx.room.withTransaction
import com.replaybox.core.data.ReplayboxDatabase
import com.replaybox.core.data.RoomRawDao
import com.replaybox.core.profile.Profiles
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
 * [SyncStore] on the Replaybox database (schema v9). [onApplied] runs after a transaction that
 * wrote something, so the app's in-memory state follows (Profiles, the current Profile's
 * settings and region, the screens keyed on the catalog).
 */
class RoomSyncStore(
    private val db: ReplayboxDatabase,
    private val raw: RoomRawDao,
    private val onApplied: suspend (LocalChanges) -> Unit = {},
) : SyncStore {

    /**
     * Every row as stored, after one fix: a « Foyer » never edited since its creation becomes
     * pristine ([Profiles.PRISTINE_AT]) in the database itself, so the merge's `before` rows
     * match what [apply] finds. It covers the devices the 1.1.0 migration stamped with its own
     * date (`updatedAt = createdAt`): their Foyer must not beat a rename made elsewhere. A
     * renamed Foyer (`updatedAt` later) and one recreated after a Sync deleted every Profile
     * (the tombstone's `createdAt`, see ProfileRepository) keep their date. No schema change.
     */
    override suspend fun snapshot(): SyncDocument = db.withTransaction {
        raw.markUnedited(Profiles.FOYER_ID, Profiles.PRISTINE_AT)
        SyncRows.of(raw.profiles(), raw.allSettings(), raw.allRegions(), raw.allProgress(), raw.allFavorites(), raw.allDismissals())
    }.toDocument()

    override suspend fun apply(changes: LocalChanges): LocalChanges {
        if (changes.isEmpty) return changes
        val written = db.withTransaction {
            // Rows of a Profile with no row here (orphans) stay out of the snapshot: the merge saw
            // no row for them, and a merged row replaces them.
            val known = raw.profiles().mapTo(HashSet()) { it.id }
            val profiles = changes.profiles.filter { change ->
                val row = change.after ?: change.before ?: return@filter false
                if (raw.profileRow(row.id) != change.before) return@filter false
                change.after?.let { raw.insertProfile(it) } ?: raw.removeProfileRow(row.id)
                true
            }
            LocalChanges(
                profiles = profiles,
                settings = changes.settings.filter { change ->
                    writeRow(change, known, { it.profileId }, { raw.settings(it.profileId) }, { raw.insertSettings(it) }) {
                        raw.clearSettingsOf(it.profileId)
                    }
                },
                regions = changes.regions.filter { change ->
                    writeRow(change, known, { it.profileId }, { raw.region(it.profileId) }, { raw.insertRegion(it) }) {
                        raw.clearRegionOf(it.profileId)
                    }
                },
                progress = changes.progress.filter { change ->
                    writeRow(
                        change, known, { it.profileId }, { raw.progressRow(it.profileId, it.episodeId) }, { raw.insertProgress(it) },
                    ) { raw.removeProgressRow(it.profileId, it.episodeId) }
                },
                favorites = changes.favorites.filter { change ->
                    writeRow(
                        change, known, { it.profileId }, { raw.favoriteRow(it.profileId, it.showId) }, { raw.insertFavorite(it) },
                    ) { raw.removeFavoriteRow(it.profileId, it.showId) }
                },
                dismissals = changes.dismissals.filter { change ->
                    writeRow(
                        change, known, { it.profileId }, { raw.dismissalRow(it.profileId, it.showId) }, { raw.insertDismissal(it) },
                    ) { raw.removeDismissalRow(it.profileId, it.showId) }
                },
            )
        }
        // The rows are in Room: the in-memory state must follow even if the Sync was cancelled
        // meanwhile (a sign-out), or the Profiles shown would lag the database.
        if (!written.isEmpty) withContext(NonCancellable) { onApplied(written) }
        return written
    }

    /**
     * Writes a per-Profile row [change] when its row is still the one the merge saw (or an
     * orphan the merge could not see); true when written. A row is never put under a Profile
     * that is not live here: deleted on this device since the snapshot, it goes with its Profile.
     */
    private suspend fun <T : Any> writeRow(
        change: Change<T>,
        known: Set<String>,
        profileOf: (T) -> String,
        stored: suspend (T) -> T?,
        put: suspend (T) -> Unit,
        remove: suspend (T) -> Unit,
    ): Boolean {
        val row = change.after ?: change.before ?: return false
        val profileId = profileOf(row)
        val seen = stored(row) == change.before || (change.before == null && profileId !in known)
        if (!seen) return false
        val after = change.after
        if (after == null) {
            remove(row)
            return true
        }
        val owner = raw.profileRow(profileId)
        if (owner == null || owner.deletedAt != null) return false
        put(after)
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

    /**
     * This device's clock ([now]) cannot be trusted (see [Syncer.sync]): nothing applied,
     * nothing to upload. Its dates would win or lose every conflict for the wrong reason.
     */
    data class ClockSuspect(val now: Long, val reason: String) : SyncOutcome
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

    /**
     * Merges the remote file's [remote] text (null: no file yet) with this device. [serverNow] is
     * the server's time when the transport knows it (the Drive response's `Date` header).
     *
     * Refused as [SyncOutcome.ClockSuspect] when this device's clock is before
     * [EARLIEST_PLAUSIBLE_NOW], more than [MAX_CLOCK_SKEW_MS] off [serverNow], or more than
     * [MAX_CLOCK_SKEW_MS] behind the newest date of the household (a clock set back would lose
     * every conflict, and its next edits with it). One day leaves room for time zones set by hand
     * and for devices that sync rarely; a clock wrong by less is not caught.
     */
    suspend fun sync(remote: String?, serverNow: Long? = null): SyncOutcome = mutex.withLock {
        val now = clock()
        if (now < EARLIEST_PLAUSIBLE_NOW) return@withLock SyncOutcome.ClockSuspect(now, "before this version was built")
        if (serverNow != null && Math.abs(now - serverNow) > MAX_CLOCK_SKEW_MS) {
            return@withLock SyncOutcome.ClockSuspect(now, "more than a day off the server's ($serverNow)")
        }
        val remoteDocument = remote?.let {
            when (val decoded = SyncCodec.decode(it)) {
                is SyncCodec.Decoded.Ok -> decoded.document
                is SyncCodec.Decoded.TooNew -> return@withLock SyncOutcome.RemoteTooNew(decoded.format)
                is SyncCodec.Decoded.Unreadable -> return@withLock SyncOutcome.RemoteUnreadable(decoded.reason)
            }
        }
        val local = store.snapshot()
        val newest = maxOf(local.newestDate(), remoteDocument?.newestDate() ?: 0L)
        if (newest > now + MAX_CLOCK_SKEW_MS) {
            return@withLock SyncOutcome.ClockSuspect(now, "more than a day behind the household's newest change ($newest)")
        }
        val result = SyncMerge.merge(local, remoteDocument, now)
        val applied = store.apply(result.changes)
        SyncOutcome.Merged(
            upload = if (result.rewriteRemote) SyncCodec.encode(result.merged) else null,
            applied = applied,
            stale = applied != result.changes,
        )
    }

    companion object {
        /** 2026-12-01T00:00Z, before the Sync was written: a clock earlier than that is wrong. */
        const val EARLIEST_PLAUSIBLE_NOW = 1_796_083_200_000L

        /** One day: how far this device's clock may be from the server's or the household's newest date. */
        const val MAX_CLOCK_SKEW_MS = 24L * 60 * 60 * 1000
    }
}
