package com.replaybox.provider.api

import com.replaybox.core.model.Channel
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Stream

interface Provider {
    val channel: Channel

    /**
     * How long [shows] stays good enough: the refresh at every launch (CatalogStore.refreshListings)
     * skips a listing younger than this. 0, the default, refreshes at every launch.
     */
    val listingMaxAgeMs: Long get() = 0

    /**
     * True when [shows] is only the recent part of the catalogue: what the household pinned or
     * watched lately then stays listed after it leaves that part (CatalogStore).
     */
    val listsRecentOnly: Boolean get() = false

    /** True when [search] asks the Chaîne's server: Search shows the local answers without waiting for it. */
    val searchesRemotely: Boolean get() = false

    suspend fun shows(genre: Genre?): List<Show>

    suspend fun seasons(show: ShowId): List<Season>

    suspend fun episodes(season: SeasonId?): List<Episode>

    suspend fun search(query: String): List<Show>

    suspend fun stream(episode: EpisodeId): Stream
}
