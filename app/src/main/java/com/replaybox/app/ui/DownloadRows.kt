package com.replaybox.app.ui

import com.replaybox.app.download.DownloadItem
import com.replaybox.app.download.DownloadStatus
import com.replaybox.core.data.FreshnessBadge
import com.replaybox.core.download.DownloadCleanup
import com.replaybox.core.download.DownloadFailure
import com.replaybox.core.download.DownloadOffer
import com.replaybox.core.download.DownloadRecord
import com.replaybox.core.download.DownloadSizes
import com.replaybox.core.download.LicenceRules
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.EpisodeProgress
import com.replaybox.core.model.ShowId
import kotlin.math.roundToLong
import java.time.Instant

/** « 640 Mo », « 3,3 Go »: as precise as an estimate can be. */
internal data class ByteSize(val number: String, val giga: Boolean) {
    companion object {
        fun of(bytes: Long): ByteSize {
            val mega = (bytes / 1e6).roundToLong().coerceAtLeast(if (bytes > 0) 1 else 0)
            val rounded = if (mega >= 100) (mega / 10.0).roundToLong() * 10 else mega
            if (rounded < 1000) return ByteSize("$rounded", giga = false)
            val tenths = (bytes / 1e8).roundToLong()
            val whole = tenths >= 100 || tenths % 10 == 0L
            return ByteSize(if (whole) "${(bytes / 1e9).roundToLong()}" else "${tenths / 10},${tenths % 10}", giga = true)
        }
    }
}

/** One row of « Téléchargements ». */
internal data class DownloadRow(
    val item: DownloadItem,
    /** What the file weighs, or will; null when nobody knows. */
    val size: Long?,
    /** In progress for this Profile: what is left to watch, and the share watched. */
    val remainingSeconds: Long? = null,
    val watchedRatio: Float? = null,
    /** Only when it goes soon. */
    val badge: FreshnessBadge? = null,
    /** The file is here, and its licence over. */
    val licenceEnded: Boolean = false,
) {
    val record: DownloadRecord get() = item.record
    val refused: Boolean
        get() = (item.status as? DownloadStatus.Failed)?.reason == DownloadFailure.REFUSED || (licenceEnded && record.failure == DownloadFailure.REFUSED)
}

/** What « Téléchargements » shows to one Profile. */
internal data class DownloadsPage(
    val running: List<DownloadRow>,
    val ready: List<DownloadRow>,
    /** On the disk for this Profile, then for the others alone. */
    val bytes: Long,
    val othersBytes: Long,
) {
    val count: Int get() = running.size + ready.size
}

/** What a whole Saison would add. */
internal data class SeasonDownload(val episodes: List<Episode>, val bytes: Long)

internal object DownloadRows {
    fun page(items: List<DownloadItem>, profileId: String, progress: Map<EpisodeId, EpisodeProgress>, now: Instant): DownloadsPage {
        val (mine, others) = items.partition { profileId in it.record.owners }
        val (ready, running) = mine.map { row(it, progress[EpisodeId(it.record.episodeId)], now) }.partition { it.item.status == DownloadStatus.Ready }
        return DownloadsPage(running, ready, mine.sumOf { it.bytes }, others.sumOf { it.bytes })
    }

    private fun row(item: DownloadItem, progress: EpisodeProgress?, now: Instant): DownloadRow {
        val record = item.record
        val here = item.status == DownloadStatus.Ready
        val started = progress?.takeIf { here && !it.watched }
        return DownloadRow(
            item,
            size = item.bytes.takeIf { here && it > 0 } ?: DownloadSizes.estimate(record.episodeId, record.durationSeconds),
            remainingSeconds = started?.remainingSeconds,
            watchedRatio = started?.watchedRatio,
            badge = if (here) cardBadge(DownloadCleanup.endsAt(record)?.let(Instant::ofEpochMilli), now) else null,
            licenceEnded = here && LicenceRules.ended(record, now.toEpochMilli()),
        )
    }

    /**
     * « Télécharger la Saison »: the Épisodes left to watch that this Profile did not ask for, in play order
     * when all are numbered. One another Profile has weighs nothing more. Null when nothing is left.
     */
    fun season(
        episodes: List<Episode>,
        progress: Map<EpisodeId, EpisodeProgress>,
        items: List<DownloadItem>,
        profileId: String,
        refused: (String) -> Boolean,
    ): SeasonDownload? {
        val known = items.associateBy { it.record.episodeId }
        val left = episodes.filter {
            val id = it.id.value
            progress[it.id]?.watched != true && known[id]?.record?.owners?.contains(profileId) != true && DownloadOffer.allowed(id) && !refused(id)
        }
        if (left.isEmpty()) return null
        val ordered = if (left.all { EpisodeLabels.real(it.number) != null }) left.sortedBy { it.number } else left
        return SeasonDownload(ordered, ordered.sumOf { if (known[it.id.value]?.let { item -> item.status !is DownloadStatus.Failed } == true) 0 else DownloadSizes.estimate(it.id.value, it.durationSeconds) ?: 0 })
    }

    /** What is kept of [episode], to be listed and played without a network. Its owner and date come with the request. */
    fun record(episode: Episode, showId: ShowId, showTitle: String, seasonNumber: Int?, description: Boolean) = DownloadRecord(
        episodeId = episode.id.value,
        showId = showId.value,
        showTitle = showTitle,
        episodeTitle = episode.title,
        seasonNumber = seasonNumber,
        episodeNumber = episode.number,
        thumbnailUrl = episode.thumbnailUrl,
        durationSeconds = episode.durationSeconds,
        availableUntil = episode.availableUntil?.toEpochMilli(),
        owners = emptyList(),
        addedAt = 0,
        description = description,
    )
}
