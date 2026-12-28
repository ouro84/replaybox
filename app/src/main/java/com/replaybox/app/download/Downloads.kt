package com.replaybox.app.download

import androidx.media3.exoplayer.offline.Download
import com.replaybox.core.download.DownloadFailure
import com.replaybox.core.download.DownloadRecord
import com.replaybox.core.download.DownloadSizes
import com.replaybox.core.download.DownloadSpace
import com.replaybox.core.download.DownloadStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Where a Téléchargement is. */
sealed interface DownloadStatus {
    /** Behind another one, or without network. */
    object Waiting : DownloadStatus
    data class Running(val percent: Int) : DownloadStatus
    object Ready : DownloadStatus
    data class Failed(val reason: DownloadFailure) : DownloadStatus
}

data class DownloadItem(val record: DownloadRecord, val status: DownloadStatus)

sealed interface AddResult {
    object Added : AddResult

    /** Nothing was added: [needed] bytes to download, [free] on the device ([DownloadSpace.KEPT_FREE] of them are kept). */
    data class NoRoom(val needed: Long, val free: Long) : AddResult
}

/** The Téléchargements of this device (glossary), on phone and tablet. To be used from the main thread. */
class Downloads internal constructor(
    private val store: DownloadStore,
    private val queue: DownloadQueue,
    private val scope: CoroutineScope,
    private val free: () -> Long,
) {
    /** Every Profile's, in the order they were asked for. */
    val items: Flow<List<DownloadItem>> = combine(store.records, queue.states) { records, states ->
        records.map { DownloadItem(it, statusOf(it, states?.get(it.episodeId))) }
    }

    /**
     * Puts [wanted] at the end of the queue for [profileId]. An Épisode already here only gets one more
     * owner. All of them or none: a Saison never stops half-way for lack of room.
     */
    fun add(profileId: String, wanted: List<DownloadRecord>): AddResult {
        val (known, new) = wanted.distinctBy { it.episodeId }.partition { store.get(it.episodeId) != null }
        val needed = new.sumOf(::weight)
        if (new.isNotEmpty()) {
            // What the queue still has to download will take its room too.
            val promised = store.records.value.filter { it.completedAt == null }.sumOf(::weight)
            val left = free() - promised
            if (!DownloadSpace.fits(needed, left)) return AddResult.NoRoom(needed, left.coerceAtLeast(0))
        }
        known.forEach { record -> store.update(record.episodeId) { it.copy(owners = (it.owners + profileId).distinct()) } }
        new.forEach {
            store.put(it.copy(owners = listOf(profileId)))
            queue.add(it.episodeId)
        }
        return AddResult.Added
    }

    /** [profileId] no longer wants it; the file goes with its last owner. */
    fun remove(profileId: String, episodeId: String) {
        val owners = (store.get(episodeId) ?: return).owners - profileId
        if (owners.isNotEmpty()) {
            store.update(episodeId) { it.copy(owners = owners) }
        } else {
            store.remove(episodeId)
            queue.remove(episodeId)
        }
    }

    fun retry(episodeId: String) {
        if (store.get(episodeId) == null) return
        store.update(episodeId) { it.copy(failure = null) }
        queue.add(episodeId)
    }

    /** The app opens: goes on with what the last process left, and sets right what it did not finish writing. */
    fun resumeUnfinished() {
        // Nothing here yet, the usual case: no service for it.
        val left = store.records.value.filter { it.completedAt == null && it.failure == null }
        if (left.isNotEmpty()) queue.start()
        scope.launch {
            val states = queue.states.filterNotNull().first()
            left.filter { it.episodeId !in states && store.get(it.episodeId) != null }.forEach { queue.add(it.episodeId) }
            states.keys.filter { store.get(it) == null }.forEach(queue::remove)
        }
    }

    private fun weight(record: DownloadRecord) = DownloadSizes.estimate(record.episodeId, record.durationSeconds) ?: 0

    internal companion object {
        fun statusOf(record: DownloadRecord, queued: QueueState?): DownloadStatus = when {
            record.completedAt != null -> DownloadStatus.Ready
            queued?.state == Download.STATE_DOWNLOADING -> DownloadStatus.Running(queued.percent)
            queued?.state == Download.STATE_FAILED -> DownloadStatus.Failed(record.failure ?: DownloadFailure.NETWORK)
            else -> DownloadStatus.Waiting
        }
    }
}
