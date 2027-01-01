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

/** [complete] is false when some pages failed: what was listed before and is not here may still be online. */
data class Listing(val shows: List<Show>, val complete: Boolean = true)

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

    /** True when a Programme may have its page ([show]) and be in no listing: a pin on it then shows all the same. */
    val keepsUnlistedPins: Boolean get() = listsRecentOnly

    /** The Chaîne whose listing takes [show] when none has it. */
    fun homeOf(show: ShowId): String = channel.id

    /** True when [search] asks the Chaîne's server: Search shows the local answers without waiting for it. */
    val searchesRemotely: Boolean get() = false

    /** Equal for the Chaînes whose [search] gives the same answer: Search asks one of them for all. */
    val searchSource: Any get() = this

    suspend fun shows(genre: Genre?): List<Show>

    /** Every Programme for the stored listing: [shows], unless the Chaîne can tell that some are missing. */
    suspend fun listing(): Listing = Listing(shows(null))

    /** The last [listing] again, better arranged at the cost of more requests; null when there is nothing to improve. */
    suspend fun refineListing(): Listing? = null

    /**
     * The id [show] goes by now, without any request. It differs only when the Chaîne has since
     * told that the Programme is part of another one: pins and Progress then follow (CatalogStore).
     */
    suspend fun currentId(show: ShowId): ShowId = show

    /** The title [show] goes by, when the Chaîne already told it; no request. */
    suspend fun knownTitle(show: ShowId): String? = null

    /** One Programme read from its own page, for a pin that no listing holds; null when it is gone or the Chaîne cannot. */
    suspend fun show(id: ShowId): Show? = null

    /** Whether both ids name one Programme, however the Direct and the catalogue file it. */
    fun isSameShow(a: ShowId, b: ShowId): Boolean = a == b

    /**
     * The id under which the page of [show] opens, for a Programme on air that no listing holds; null
     * when it has no page, or when only a listing could tell. One request at most.
     */
    suspend fun unlistedId(show: ShowId): ShowId? = null

    suspend fun seasons(show: ShowId): List<Season>

    suspend fun episodes(season: SeasonId?): List<Episode>

    suspend fun search(query: String): List<Show>

    suspend fun stream(episode: EpisodeId): Stream
}
