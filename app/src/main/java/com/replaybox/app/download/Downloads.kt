package com.replaybox.app.download

import androidx.media3.exoplayer.offline.Download
import com.replaybox.core.download.DownloadFailure
import com.replaybox.core.download.DownloadRecord
import com.replaybox.core.download.DownloadSizes
import com.replaybox.core.download.DownloadSpace
import com.replaybox.core.download.DownloadStore
import com.replaybox.core.download.LicenceRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Where a Téléchargement is. */
sealed interface DownloadStatus {
    /** Behind another one, or without network. */
    object Waiting : DownloadStatus
    data class Running(val percent: Int) : DownloadStatus
    object Ready : DownloadStatus
    data class Failed(val reason: DownloadFailure) : DownloadStatus
}

/** [bytes]: what is on the disk so far. */
data class DownloadItem(val record: DownloadRecord, val status: DownloadStatus, val bytes: Long = 0)

sealed interface AddResult {
    object Added : AddResult

    /** Nothing was added: [needed] bytes to download besides the [promised] ones of the queue, [free] on the device ([DownloadSpace.KEPT_FREE] of them are kept). */
    data class NoRoom(val needed: Long, val free: Long, val promised: Long = 0) : AddResult
}

/** The Téléchargements of this device (glossary), on phone and tablet. To be used from the main thread. */
class Downloads internal constructor(
    private val store: DownloadStore,
    private val queue: DownloadQueue,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val renew: suspend (DownloadRecord) -> KeptLicence,
    private val free: () -> Long,
) {
    private val renewing = Mutex()

    /** Every Profile's, in the order they were asked for. */
    val items: Flow<List<DownloadItem>> = combine(store.records, queue.states) { records, states ->
        records.map { record -> states?.get(record.episodeId).let { DownloadItem(record, statusOf(record, it), it?.bytes ?: 0) } }
    }

    /**
     * Puts [wanted] at the end of the queue for [profileId]. An Épisode already here only gets one more
     * owner, and another try if it failed. All of them or none: a Saison never stops half-way for lack of room.
     */
    fun add(profileId: String, wanted: List<DownloadRecord>): AddResult {
        val new = wanted.distinctBy { it.episodeId }.filter { store.get(it.episodeId) == null }
        val ids = wanted.map { it.episodeId }.toSet()
        val again = store.records.value.filter { it.episodeId in ids && profileId !in it.owners && it.failure != DownloadFailure.REFUSED && stopped(it) }
        val needed = new.sumOf(::weight) + again.sumOf(::rest)
        if (new.isNotEmpty() || again.isNotEmpty()) {
            // What the queue still has to download will take its room too.
            val promised = store.records.value.sumOf { if (stopped(it)) 0 else rest(it) }
            val room = free()
            if (!DownloadSpace.fits(needed, room - promised)) return AddResult.NoRoom(needed, room, promised)
        }
        store.edit { all ->
            all.map {
                if (it.episodeId !in ids || profileId in it.owners) it
                else it.copy(owners = it.owners + profileId, since = it.since + (profileId to now()))
            } +
                new.map { it.copy(owners = listOf(profileId), addedAt = now()) }
        }
        new.forEach { queue.add(it.episodeId) }
        again.forEach { retry(it.episodeId) }
        return AddResult.Added
    }

    /** [profileId] no longer wants it; the file goes with its last owner. */
    fun remove(profileId: String, episodeId: String) {
        val record = store.get(episodeId) ?: return
        val owners = record.owners - profileId
        if (owners.isNotEmpty()) {
            store.update(episodeId) { it.copy(owners = owners, since = it.since - profileId) }
        } else {
            // Its Provider will not change its mind: the action does not come back with the row gone.
            if (record.completedAt == null && record.failure == DownloadFailure.REFUSED) store.refuse(episodeId)
            store.remove(episodeId)
            queue.remove(episodeId)
        }
    }

    fun retry(episodeId: String) {
        if (store.get(episodeId) == null) return
        store.update(episodeId) { it.copy(failure = null) }
        queue.add(episodeId)
    }

    /** Whether the Provider once refused to let this Épisode be kept. */
    fun refused(episodeId: String): Boolean = store.isRefused(episodeId)

    /** « Téléchargements » opens with a network: the licences that end soon are asked again, but the one of [playing]. */
    suspend fun renewLicences(playing: String? = null) =
        store.records.value.filter { it.episodeId != playing && LicenceRules.due(it, now()) }.forEach { renewLicence(it.episodeId) }

    /**
     * The file to play instead of the network, or null. A licence that would end during the viewing is asked
     * again first, for a few seconds at most: without a network the one still valid plays.
     */
    suspend fun toPlay(episodeId: String): DownloadRecord? {
        val record = store.get(episodeId)?.takeIf { it.completedAt != null && it.source != null } ?: return null
        val end = record.source?.licenceEndsAt ?: return record
        if (end - now() > VIEWING_MS + (record.durationSeconds ?: 0) * 1000L) return record
        if (withTimeoutOrNull(LICENCE_WAIT_MS) { renewLicence(episodeId) } == true) return store.get(episodeId)
        return record.takeIf { !LicenceRules.ended(it, now()) }
    }

    /** False when no new licence came. Never while the Épisode plays: the former licence leaves the device. */
    suspend fun renewLicence(episodeId: String): Boolean = renewing.withLock {
        val record = store.get(episodeId)?.takeIf { it.source?.licence != null } ?: return false
        try {
            val kept = renew(record)
            store.update(episodeId) { it.copy(source = it.source?.copy(licence = kept.keys, licenceEndsAt = kept.endsAt), failure = null) }
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // The file stays: only what the row says changes.
            DownloadFailures.of(error)?.let { reason -> store.update(episodeId) { it.copy(failure = reason) } }
            false
        }
    }

    /** The app opens: goes on with what the last process left, and sets right what it did not finish writing. */
    fun resumeUnfinished() {
        scope.launch {
            val states = queue.states.filterNotNull().first()
            val records = store.records.value
            records.filter { it.completedAt == null && states[it.episodeId]?.state in LOST }.forEach { queue.add(it.episodeId) }
            states.filter { (id, queued) -> queued.state != Download.STATE_REMOVING && records.none { it.episodeId == id } }.keys.forEach(queue::remove)
            // Last, and only for something to do: its notification shows.
            if (states.values.any { it.state in UNFINISHED }) queue.start()
        }
    }

    /** It failed: it takes no more room until someone asks for another try. */
    private fun stopped(record: DownloadRecord) = record.completedAt == null && queue.states.value?.get(record.episodeId)?.state == Download.STATE_FAILED

    /** What [record] still has to download. */
    private fun rest(record: DownloadRecord): Long =
        if (record.completedAt != null) 0 else weight(record) * (100 - (queue.states.value?.get(record.episodeId)?.percent ?: 0)) / 100

    private fun weight(record: DownloadRecord) = DownloadSizes.estimate(record.episodeId, record.durationSeconds) ?: 0

    internal companion object {
        /** Pauses included, on top of the Épisode's own length. */
        private const val VIEWING_MS = 3_600_000L
        private const val LICENCE_WAIT_MS = 8_000L

        /** The queue does not know the Épisode, or takes it for whole when its record does not. */
        private val LOST = setOf(null, Download.STATE_COMPLETED)
        private val UNFINISHED = setOf(Download.STATE_QUEUED, Download.STATE_DOWNLOADING, Download.STATE_RESTARTING)

        fun statusOf(record: DownloadRecord, queued: QueueState?): DownloadStatus = when {
            record.completedAt != null -> DownloadStatus.Ready
            queued?.state == Download.STATE_DOWNLOADING -> DownloadStatus.Running(queued.percent)
            queued?.state == Download.STATE_FAILED -> DownloadStatus.Failed(record.failure ?: DownloadFailure.NETWORK)
            else -> DownloadStatus.Waiting
        }
    }
}
