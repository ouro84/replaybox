package com.replaybox.app.download

import com.replaybox.core.download.DownloadCleanup
import com.replaybox.core.download.DownloadStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow

/**
 * Takes away what [DownloadCleanup] says, whatever watched it: the player, a mark, a whole Saison, the
 * Synchro. They all go through the Progression, which [changes] follows.
 */
internal class DownloadCleaner(
    private val store: DownloadStore,
    private val downloads: Downloads,
    private val changes: Flow<*>,
    /** When each Profile finished each of these Épisodes. */
    private val watched: suspend (List<String>) -> Map<String, Map<String, Long>>,
    /** The live Profiles: the first value is read from the disk, never a placeholder. */
    private val profiles: Flow<Set<String>>,
    private val playing: Flow<String?>,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun run() {
        combine(store.records, changes, profiles, playing, hours()) { records, _, live, played, _ -> Triple(records, live, played) }
            .conflate()
            .collect { (records, live, played) ->
                if (records.isEmpty()) return@collect
                val seen = watched(records.map { it.episodeId })
                DownloadCleanup.leaving(records, seen, live, played, now()).forEach { downloads.remove(it.profileId, it.episodeId) }
            }
    }

    /** A replay may end while the app stays open. */
    private fun hours() = flow { while (true) { emit(Unit); delay(3_600_000) } }
}
