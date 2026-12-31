package com.replaybox.core.data

import com.replaybox.core.model.ChannelShow
import com.replaybox.core.model.Episode
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Season
import com.replaybox.core.model.Show

/**
 * Storage seam of the catalog cache. Room implements it in the app
 * (RoomCatalogDao); unit tests use an in-memory fake — no Android, no
 * network, per AGENTS.md.
 */
interface CatalogDao {

    // ---- Listings (Home rows) ----

    suspend fun listingAt(channelId: String): Long?

    suspend fun putListing(channelId: String, shows: List<Show>, at: Long)

    suspend fun shows(channelId: String): List<Show>

    /** Adds [show] to a listing when it is not there yet; the listing keeps its date. */
    suspend fun addShow(channelId: String, show: Show, at: Long)

    /** Programmes any Profile has pinned, or watched since [since]. */
    suspend fun householdShowIds(since: Long): Set<String>

    /** Every Programme id a live pin, Progression or dismissal of any Profile names. */
    suspend fun trackedShowIds(): Set<String>

    /**
     * Programme [from] is now known as [to]: the live pins, Progressions and « À suivre » dismissals
     * of every Profile move to it with their dates, so two devices doing it end up with the same
     * rows. A pin or a dismissal leaves a deletion trace dated [at] behind; where [to] already has
     * a row, the newer of the two is kept. The Progress takes [title], when given. True when
     * something moved.
     */
    suspend fun moveShow(from: String, to: String, at: Long, title: String? = null): Boolean

    /** The listed rows of these Programmes, one per Chaîne that lists them (Home rails by id). */
    suspend fun listedShows(ids: Collection<String>): List<ChannelShow>

    // ---- Program pages (Seasons + Episodes) ----

    suspend fun programAt(key: String): Long?

    suspend fun putSeasons(showId: String, seasons: List<Season>, at: Long)

    suspend fun seasons(showId: String): List<Season>

    suspend fun putEpisodes(seasonId: String, episodes: List<Episode>, at: Long)

    suspend fun episodes(seasonId: String): List<Episode>

    /** Cached Épisodes with these ids, whatever their Saison; unknown ids are simply absent. */
    suspend fun episodesById(episodeIds: List<String>): List<Episode>

    // ---- Per-Profile rows: Progress, pins, « À suivre » dismissals ----
    // Every read skips the rows that carry a deletion trace (deletedAt); see CatalogEntities.

    /** Inserts or replaces the whole row of its Profile, Programme context included; clears a deletion trace. */
    suspend fun putProgress(progress: ProgressEntity)

    /** [putProgress] for a whole Saison, in one transaction: the Sync and the screens hear of it once. */
    suspend fun putProgress(rows: List<ProgressEntity>)

    suspend fun progress(profileId: String, episodeId: String): ProgressEntity?

    /** When the Progression of this Épisode was last written or deleted; null when it never was. */
    suspend fun progressChangedAt(profileId: String, episodeId: String): Long?

    /**
     * The rows that can resume (ResumePolicy), most recently updated first. Finished ones are left out
     * here, not by the caller: a long Saison marked watched at once would fill the [limit] alone.
     */
    suspend fun unfinishedProgress(profileId: String, limit: Int): List<ProgressEntity>

    /** Keeps the row as a deletion trace dated [at] (Sync), hidden from every read. */
    suspend fun deleteProgress(profileId: String, episodeId: String, at: Long)

    /** [deleteProgress] for a whole Saison, in one transaction. */
    suspend fun deleteProgress(profileId: String, episodeIds: List<String>, at: Long)

    /** This Programme's saved rows, most recently updated first. */
    suspend fun progressOfShow(profileId: String, showId: String): List<ProgressEntity>

    /** Saved rows for these Épisodes; unknown ids are simply absent. */
    suspend fun progressFor(profileId: String, episodeIds: List<String>): List<ProgressEntity>

    /** Pins [showId] at [at]; clears an older deletion trace. */
    suspend fun putFavorite(profileId: String, showId: String, at: Long)

    /** Unpins [showId], keeping a deletion trace dated [at]. */
    suspend fun removeFavorite(profileId: String, showId: String, at: Long)

    /** Most recently pinned first. */
    suspend fun favoriteIds(profileId: String): List<String>

    /** Records that [episodeId] was taken off « À suivre » for [showId] at [at] (replaces an older one). */
    suspend fun putDismissal(profileId: String, showId: String, episodeId: String, at: Long)

    /** Programme id → dismissed Épisode id. */
    suspend fun dismissals(profileId: String): Map<String, String>
}
