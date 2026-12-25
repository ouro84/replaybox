package com.replaybox.core.data

import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.EpisodeProgress

/**
 * What « Marquer la Saison comme vue » and « non vue » would change (issue #114), over the Épisodes
 * the Programme page lists: [toWatch] not watched yet, [toForget] with a Progression, watched or in
 * progress. Each action is offered only when it changes something, so a Saison watched in part, or
 * just started, offers both.
 */
data class SeasonMarks(val toWatch: Int, val toForget: Int) {

    val canMarkWatched: Boolean get() = toWatch > 0
    val canMarkUnwatched: Boolean get() = toForget > 0

    companion object {
        /** [progress] as [CatalogStore.episodeProgress] gives it: an Épisode not started is absent. */
        fun of(episodes: List<Episode>, progress: Map<EpisodeId, EpisodeProgress>) = SeasonMarks(
            toWatch = episodes.count { progress[it.id]?.watched != true },
            toForget = episodes.count { it.id in progress },
        )
    }
}
