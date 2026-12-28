package com.replaybox.core.download

import com.replaybox.provider.arte.ArteParsers

/** Which Téléchargements go by themselves. Nothing else ever deletes one but the viewer. */
object DownloadCleanup {
    /** What Arte's own app grants (SPEC « Provider Arte »), counted from the end of the download. */
    const val ARTE_MS = 72 * 3_600_000L

    data class Leaving(val profileId: String, val episodeId: String)

    /** When the file goes, watched or not: the end of the replay, 72 h for Arte. Null: no limit is known. */
    fun endsAt(record: DownloadRecord): Long? {
        val arte = record.completedAt?.plus(ARTE_MS)?.takeIf { record.episodeId.startsWith(ArteParsers.ID_PREFIX) }
        return listOfNotNull(record.availableUntil, arte).minOrNull()
    }

    /**
     * [watched]: when each Profile finished each Épisode, by Épisode id. One finished before it was asked
     * for stays: the viewer wants it again. [playing] is never touched.
     */
    fun leaving(
        records: List<DownloadRecord>,
        watched: Map<String, Map<String, Long>>,
        profiles: Set<String>,
        playing: String?,
        now: Long,
    ): List<Leaving> = records.filter { it.episodeId != playing }.flatMap { record ->
        val over = endsAt(record)?.let { it <= now } ?: false
        record.owners
            .filter { owner -> over || owner !in profiles || watched[record.episodeId]?.get(owner)?.let { it >= record.askedAt(owner) } == true }
            .map { Leaving(it, record.episodeId) }
    }
}
