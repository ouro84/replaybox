package com.replaybox.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.withTransaction
import com.replaybox.core.model.ChannelShow
import com.replaybox.core.model.Episode
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Season
import com.replaybox.core.model.Show
import com.replaybox.core.profile.ProfileDao

/** Generated Room layer — wrapped by [RoomCatalogDao]. */
@Dao
interface RoomRawDao {

    @Query("SELECT fetchedAt FROM listings WHERE channelId = :channelId")
    suspend fun listingAt(channelId: String): Long?

    @Query("DELETE FROM shows WHERE channelId = :channelId")
    suspend fun clearShows(channelId: String)

    @Query("DELETE FROM genre_map WHERE showId IN (SELECT id FROM shows WHERE channelId = :channelId)")
    suspend fun clearGenres(channelId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertShows(shows: List<ShowEntity>)

    /** -1 when the Programme is already listed. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertShowIfAbsent(show: ShowEntity): Long

    @Query(
        "SELECT showId FROM favorites WHERE deletedAt IS NULL " +
            "UNION SELECT showId FROM progress WHERE deletedAt IS NULL AND showId IS NOT NULL AND updatedAt >= :since",
    )
    suspend fun householdShowIds(since: Long): List<String>

    @Query(
        "SELECT showId FROM favorites WHERE deletedAt IS NULL " +
            "UNION SELECT showId FROM up_next_dismissals WHERE deletedAt IS NULL " +
            "UNION SELECT showId FROM progress WHERE deletedAt IS NULL AND showId IS NOT NULL",
    )
    suspend fun trackedShowIds(): List<String>

    @Query("SELECT * FROM favorites WHERE showId = :showId AND deletedAt IS NULL")
    suspend fun livePinsOf(showId: String): List<FavoriteEntity>

    @Query("SELECT * FROM up_next_dismissals WHERE showId = :showId AND deletedAt IS NULL")
    suspend fun liveDismissalsOf(showId: String): List<UpNextDismissalEntity>

    @Query("UPDATE progress SET showId = :to, showTitle = COALESCE(:title, showTitle) WHERE showId = :from AND deletedAt IS NULL")
    suspend fun moveProgress(from: String, to: String, title: String?): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGenres(genres: List<GenreMapEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertListing(listing: ListingEntity)

    @Query(
        "SELECT * FROM shows WHERE channelId = :channelId " +
            "ORDER BY firstSeenAt / 86400000 DESC, firstSeenAt ASC, firstSeenRank ASC",
    )
    suspend fun shows(channelId: String): List<ShowEntity>

    @Query(
        "SELECT showId, genre FROM genre_map " +
            "WHERE showId IN (SELECT id FROM shows WHERE channelId = :channelId)",
    )
    suspend fun genres(channelId: String): List<GenreMapEntity>

    @Query("SELECT * FROM shows WHERE id IN (:ids)")
    suspend fun showsByIds(ids: List<String>): List<ShowEntity>

    @Query("SELECT showId, genre FROM genre_map WHERE showId IN (:ids)")
    suspend fun genresByIds(ids: List<String>): List<GenreMapEntity>

    @Query("SELECT fetchedAt FROM programs WHERE `key` = :key")
    suspend fun programAt(key: String): Long?

    @Query("DELETE FROM seasons WHERE showId = :showId")
    suspend fun clearSeasons(showId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSeasons(seasons: List<SeasonEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProgramMeta(meta: ProgramMetaEntity)

    @Query("SELECT * FROM seasons WHERE showId = :showId ORDER BY rowid")
    suspend fun seasons(showId: String): List<SeasonEntity>

    @Query("DELETE FROM episodes WHERE seasonId = :seasonId")
    suspend fun clearEpisodes(seasonId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEpisodes(episodes: List<EpisodeEntity>)

    /** The rows of [ids] stored under another Saison. */
    @Query("SELECT * FROM episodes WHERE id IN (:ids) AND seasonId != :seasonId")
    suspend fun episodesHeldElsewhere(ids: List<String>, seasonId: String): List<EpisodeEntity>

    @Query("UPDATE episodes SET seasonId = :to, number = :number WHERE id = :id AND seasonId = :from")
    suspend fun giveEpisode(id: String, from: String, to: String, number: Int?)

    @Query("SELECT COUNT(*) FROM seasons WHERE id = :seasonId")
    suspend fun countSeasons(seasonId: String): Int

    /** The Programme or the Saison stops counting as fetched. */
    @Query("DELETE FROM programs WHERE `key` = :key")
    suspend fun forgetProgram(key: String)

    /** The [SharedEpisode] marks whose key is in a range. */
    @Query("SELECT * FROM programs WHERE `key` >= :from AND `key` < :until")
    suspend fun marks(from: String, until: String): List<ProgramMetaEntity>

    @Query("DELETE FROM programs WHERE `key` >= :from AND `key` < :until")
    suspend fun clearMarks(from: String, until: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMarks(marks: List<ProgramMetaEntity>)

    @Query("SELECT * FROM episodes WHERE seasonId = :seasonId ORDER BY rowid")
    suspend fun episodes(seasonId: String): List<EpisodeEntity>

    @Query("SELECT * FROM episodes WHERE id IN (:episodeIds)")
    suspend fun episodesById(episodeIds: List<String>): List<EpisodeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProgress(progress: ProgressEntity)

    @Query("SELECT * FROM progress WHERE profileId = :profileId AND episodeId = :episodeId AND deletedAt IS NULL")
    suspend fun progress(profileId: String, episodeId: String): ProgressEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProgress(rows: List<ProgressEntity>)

    /** ResumePolicy.resumeAt in SQL, which decides: an unknown duration resumes, a zero one does not. */
    @Query(
        "SELECT * FROM progress WHERE profileId = :profileId AND deletedAt IS NULL " +
            "AND positionSeconds >= :minPosition " +
            "AND (durationSeconds IS NULL OR (durationSeconds > 0 AND positionSeconds < durationSeconds * :finishedRatio)) " +
            "ORDER BY updatedAt DESC LIMIT :limit",
    )
    suspend fun unfinishedProgress(profileId: String, minPosition: Long, finishedRatio: Double, limit: Int): List<ProgressEntity>

    @Query(
        "UPDATE progress SET deletedAt = :at, updatedAt = :at " +
            "WHERE profileId = :profileId AND episodeId = :episodeId AND deletedAt IS NULL",
    )
    suspend fun deleteProgress(profileId: String, episodeId: String, at: Long)

    @Query(
        "UPDATE progress SET deletedAt = :at, updatedAt = :at " +
            "WHERE profileId = :profileId AND episodeId IN (:episodeIds) AND deletedAt IS NULL",
    )
    suspend fun deleteProgress(profileId: String, episodeIds: List<String>, at: Long)

    @Query(
        "SELECT * FROM progress WHERE profileId = :profileId AND showId = :showId AND deletedAt IS NULL " +
            "ORDER BY updatedAt DESC",
    )
    suspend fun progressOfShow(profileId: String, showId: String): List<ProgressEntity>

    @Query("SELECT * FROM progress WHERE profileId = :profileId AND episodeId IN (:episodeIds) AND deletedAt IS NULL")
    suspend fun progressFor(profileId: String, episodeIds: List<String>): List<ProgressEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFavorite(favorite: FavoriteEntity)

    @Query(
        "UPDATE favorites SET deletedAt = :at, updatedAt = :at " +
            "WHERE profileId = :profileId AND showId = :showId AND deletedAt IS NULL",
    )
    suspend fun deleteFavorite(profileId: String, showId: String, at: Long)

    @Query("SELECT showId FROM favorites WHERE profileId = :profileId AND deletedAt IS NULL ORDER BY addedAt DESC")
    suspend fun favoriteIds(profileId: String): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDismissal(dismissal: UpNextDismissalEntity)

    @Query("SELECT * FROM up_next_dismissals WHERE profileId = :profileId AND deletedAt IS NULL")
    suspend fun dismissals(profileId: String): List<UpNextDismissalEntity>

    // ---- Profiles ----

    @Query("SELECT * FROM profiles")
    suspend fun profiles(): List<ProfileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProfile(profile: ProfileEntity)

    @Query("UPDATE profiles SET deletedAt = :at, updatedAt = :at WHERE id = :id")
    suspend fun tombstoneProfile(id: String, at: Long)

    @Query("DELETE FROM progress WHERE profileId = :profileId")
    suspend fun clearProgressOf(profileId: String)

    @Query("DELETE FROM favorites WHERE profileId = :profileId")
    suspend fun clearFavoritesOf(profileId: String)

    @Query("DELETE FROM up_next_dismissals WHERE profileId = :profileId")
    suspend fun clearDismissalsOf(profileId: String)

    @Query("DELETE FROM profile_settings WHERE profileId = :profileId")
    suspend fun clearSettingsOf(profileId: String)

    @Query("SELECT * FROM profile_settings WHERE profileId = :profileId")
    suspend fun settings(profileId: String): ProfileSettingsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSettings(settings: ProfileSettingsEntity)

    @Query("DELETE FROM profile_regions WHERE profileId = :profileId")
    suspend fun clearRegionOf(profileId: String)

    @Query("SELECT * FROM profile_regions WHERE profileId = :profileId")
    suspend fun region(profileId: String): ProfileRegionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRegion(row: ProfileRegionEntity)

    // ---- Sync: every row, deletion traces included, written as given (RoomSyncStore) ----

    @Query("SELECT * FROM profile_settings")
    suspend fun allSettings(): List<ProfileSettingsEntity>

    @Query("SELECT * FROM profile_regions")
    suspend fun allRegions(): List<ProfileRegionEntity>

    @Query("SELECT * FROM progress")
    suspend fun allProgress(): List<ProgressEntity>

    @Query("SELECT * FROM favorites")
    suspend fun allFavorites(): List<FavoriteEntity>

    @Query("SELECT * FROM up_next_dismissals")
    suspend fun allDismissals(): List<UpNextDismissalEntity>

    @Query("SELECT * FROM profiles WHERE id = :id")
    suspend fun profileRow(id: String): ProfileEntity?

    /** Dates [id] [at] when it is live and was never edited since its creation (`updatedAt = createdAt`). */
    @Query("UPDATE profiles SET updatedAt = :at WHERE id = :id AND deletedAt IS NULL AND updatedAt = createdAt")
    suspend fun markUnedited(id: String, at: Long)

    @Query("SELECT * FROM progress WHERE profileId = :profileId AND episodeId = :episodeId")
    suspend fun progressRow(profileId: String, episodeId: String): ProgressEntity?

    @Query("SELECT * FROM favorites WHERE profileId = :profileId AND showId = :showId")
    suspend fun favoriteRow(profileId: String, showId: String): FavoriteEntity?

    @Query("SELECT * FROM up_next_dismissals WHERE profileId = :profileId AND showId = :showId")
    suspend fun dismissalRow(profileId: String, showId: String): UpNextDismissalEntity?

    @Query("DELETE FROM profiles WHERE id = :id")
    suspend fun removeProfileRow(id: String)

    @Query("DELETE FROM progress WHERE profileId = :profileId AND episodeId = :episodeId")
    suspend fun removeProgressRow(profileId: String, episodeId: String)

    @Query("DELETE FROM favorites WHERE profileId = :profileId AND showId = :showId")
    suspend fun removeFavoriteRow(profileId: String, showId: String)

    @Query("DELETE FROM up_next_dismissals WHERE profileId = :profileId AND showId = :showId")
    suspend fun removeDismissalRow(profileId: String, showId: String)
}

/** Room implementation of the [CatalogDao] seam. */
class RoomCatalogDao(
    private val db: ReplayboxDatabase,
    private val raw: RoomRawDao,
) : CatalogDao {

    override suspend fun putListing(channelId: String, shows: List<Show>, at: Long) = db.withTransaction {
        val seen = raw.shows(channelId).associateBy { it.id }
        // Genres first: clearGenres finds its rows through the shows table, so after
        // clearShows it matched nothing and a Genre a Programme lost was never removed.
        raw.clearGenres(channelId)
        raw.clearShows(channelId)
        raw.insertShows(
            shows.mapIndexed { index, show ->
                val known = seen[show.id.value]
                ShowEntity(
                    show.id.value, channelId, show.title, show.posterUrl, show.synopsis, show.backdropUrl,
                    firstSeenAt = known?.firstSeenAt ?: at,
                    firstSeenRank = known?.firstSeenRank ?: index,
                    recentEpisodeCount = show.recentEpisodeCount,
                    recencyAt = GenreGrid.mergeRecency(known?.recencyAt, show.recencyAt),
                )
            },
        )
        raw.insertGenres(
            shows.flatMap { show ->
                show.genres.map { genre -> GenreMapEntity(show.id.value, genre.name) }
            },
        )
        raw.insertListing(ListingEntity(channelId, at))
    }

    override suspend fun addShow(channelId: String, show: Show, at: Long) = db.withTransaction {
        val entity = ShowEntity(
            show.id.value, channelId, show.title, show.posterUrl, show.synopsis, show.backdropUrl,
            firstSeenAt = at,
            firstSeenRank = 0,
            recentEpisodeCount = show.recentEpisodeCount,
            recencyAt = show.recencyAt,
        )
        if (raw.insertShowIfAbsent(entity) != -1L) {
            raw.insertGenres(show.genres.map { GenreMapEntity(show.id.value, it.name) })
        }
    }

    override suspend fun householdShowIds(since: Long): Set<String> = raw.householdShowIds(since).toSet()

    override suspend fun trackedShowIds(): Set<String> = raw.trackedShowIds().toSet()

    override suspend fun moveShow(from: String, to: String, at: Long, title: String?): Boolean = db.withTransaction {
        val pins = raw.livePinsOf(from)
        for (pin in pins) {
            val there = raw.favoriteRow(pin.profileId, to)
            if (there == null || pin.updatedAt > there.updatedAt) raw.insertFavorite(pin.copy(showId = to))
            // Never before the row it replaces: the Sync keeps the newer.
            raw.deleteFavorite(pin.profileId, from, maxOf(at, pin.updatedAt))
        }
        val dismissals = raw.liveDismissalsOf(from)
        for (dismissal in dismissals) {
            val there = raw.dismissalRow(dismissal.profileId, to)
            if (there == null || dismissal.updatedAt > there.updatedAt) raw.insertDismissal(dismissal.copy(showId = to))
            val gone = maxOf(at, dismissal.updatedAt)
            raw.insertDismissal(dismissal.copy(updatedAt = gone, deletedAt = gone))
        }
        // Nobody lists the old Programme any more.
        raw.seasons(from).forEach { forgetSeason(it.id) }
        raw.clearSeasons(from)
        raw.forgetProgram(from)
        raw.moveProgress(from, to, title) + pins.size + dismissals.size > 0
    }

    override suspend fun listingAt(channelId: String): Long? = raw.listingAt(channelId)

    override suspend fun shows(channelId: String): List<Show> {
        val entities = raw.shows(channelId)
        if (entities.isEmpty()) return emptyList()
        val genres = raw.genres(channelId).groupBy({ it.showId }) { it.genre }
        return entities.map { it.toShow(genres[it.id].orEmpty()) }
    }

    /**
     * A few Programmes by id (« À suivre », Favoris): two indexed queries instead of
     * reading every listing, which took over a second on the Bbox at launch.
     */
    override suspend fun listedShows(ids: Collection<String>): List<ChannelShow> {
        if (ids.isEmpty()) return emptyList()
        val wanted = ids.toList()
        val entities = wanted.chunked(500).flatMap { raw.showsByIds(it) }
        val genres = wanted.chunked(500).flatMap { raw.genresByIds(it) }.groupBy({ it.showId }) { it.genre }
        return entities.map { ChannelShow(it.toShow(genres[it.id].orEmpty()), it.channelId) }
    }

    private fun ShowEntity.toShow(genres: List<String>) = Show(
        id = com.replaybox.core.model.ShowId(id),
        title = title,
        posterUrl = posterUrl,
        synopsis = synopsis,
        backdropUrl = backdropUrl,
        recentEpisodeCount = recentEpisodeCount,
        firstSeenAt = firstSeenAt,
        recencyAt = recencyAt,
        genres = genres.mapNotNull { g -> runCatching { Genre.valueOf(g) }.getOrNull() }.toSet(),
    )

    override suspend fun programAt(key: String): Long? = raw.programAt(key)

    /** A Saison that is gone: no Épisode is kept for it, and what is left of it reads as stale. */
    private suspend fun forgetSeason(seasonId: String) {
        raw.clearMarks(SharedEpisode.from(seasonId), SharedEpisode.until(seasonId))
        raw.forgetProgram(seasonId)
    }

    override suspend fun putSeasons(showId: String, seasons: List<Season>, at: Long) = db.withTransaction {
        val listed = seasons.mapTo(HashSet()) { it.id.value }
        raw.seasons(showId).filter { it.id !in listed }.forEach { forgetSeason(it.id) }
        raw.clearSeasons(showId)
        raw.insertSeasons(
            seasons.map {
                SeasonEntity(it.id.value, it.showId.value, it.number, it.title)
            },
        )
        raw.insertProgramMeta(ProgramMetaEntity(showId, at))
    }

    override suspend fun seasons(showId: String): List<Season> =
        raw.seasons(showId).map {
            Season(
                id = com.replaybox.core.model.SeasonId(it.id),
                showId = com.replaybox.core.model.ShowId(it.showId),
                number = it.number,
                title = it.title,
            )
        }

    override suspend fun putEpisodes(seasonId: String, episodes: List<Episode>, at: Long) = db.withTransaction {
        // An Épisode has one row, under the last Saison stored: the others listing it keep a mark.
        val ids = episodes.map { it.id.value }
        val taken = ids.chunked(500).flatMap { raw.episodesHeldElsewhere(it, seasonId) }.groupBy { it.seasonId!! }
        for ((other, rows) in taken) {
            if (raw.countSeasons(other) == 0) continue // Gone since (forgetSeason).
            val before = episodes(other)
            raw.insertMarks(
                rows.map { row ->
                    val position = before.indexOfFirst { it.id.value == row.id }
                    SharedEpisode(other, row.id, position, before[position].number).toMark()
                },
            )
        }
        // What this Saison no longer lists stays with another one that does.
        val listed = ids.toHashSet()
        raw.marks(SharedEpisode.ALL, SharedEpisode.ALL_END).map(SharedEpisode::of)
            .filter { it.seasonId != seasonId && it.episodeId !in listed }
            .forEach { raw.giveEpisode(it.episodeId, from = seasonId, to = it.seasonId, number = it.number) }
        raw.clearMarks(SharedEpisode.from(seasonId), SharedEpisode.until(seasonId))
        raw.clearEpisodes(seasonId)
        raw.insertEpisodes(episodes.map { it.toEntity() })
        raw.insertProgramMeta(ProgramMetaEntity(seasonId, at))
    }

    override suspend fun episodes(seasonId: String): List<Episode> {
        val own = raw.episodes(seasonId)
        val shared = raw.marks(SharedEpisode.from(seasonId), SharedEpisode.until(seasonId)).map(SharedEpisode::of)
        if (shared.isEmpty()) return own.map { it.toEpisode() }
        val rows = shared.map { it.episodeId }.chunked(500).flatMap { raw.episodesById(it) }.associateBy { it.id }
        val listed = own.filterTo(ArrayList()) { it.id !in rows }
        for (mark in shared.sortedBy { it.position }) {
            val row = rows[mark.episodeId] ?: continue
            listed.add(mark.position.coerceIn(0, listed.size), row.copy(seasonId = seasonId, number = mark.number))
        }
        return listed.map { it.toEpisode() }
    }

    override suspend fun episodesById(episodeIds: List<String>): List<Episode> =
        // SQLite caps bound parameters (999 on old versions): query in chunks.
        episodeIds.chunked(500).flatMap { ids -> raw.episodesById(ids).map { it.toEpisode() } }

    override suspend fun putProgress(progress: ProgressEntity) = raw.insertProgress(progress.copy(deletedAt = null))

    override suspend fun putProgress(rows: List<ProgressEntity>) = raw.insertProgress(rows.map { it.copy(deletedAt = null) })

    override suspend fun progress(profileId: String, episodeId: String): ProgressEntity? =
        raw.progress(profileId, episodeId)

    override suspend fun progressChangedAt(profileId: String, episodeId: String): Long? =
        raw.progressRow(profileId, episodeId)?.updatedAt

    override suspend fun unfinishedProgress(profileId: String, limit: Int): List<ProgressEntity> =
        raw.unfinishedProgress(profileId, ResumePolicy.MIN_POSITION_SECONDS, ResumePolicy.FINISHED_RATIO, limit)

    override suspend fun deleteProgress(profileId: String, episodeId: String, at: Long) =
        raw.deleteProgress(profileId, episodeId, at)

    override suspend fun deleteProgress(profileId: String, episodeIds: List<String>, at: Long) = db.withTransaction {
        // SQLite caps bound parameters (999 on old versions): in chunks.
        episodeIds.chunked(500).forEach { raw.deleteProgress(profileId, it, at) }
    }

    override suspend fun progressOfShow(profileId: String, showId: String): List<ProgressEntity> =
        raw.progressOfShow(profileId, showId)

    override suspend fun progressFor(profileId: String, episodeIds: List<String>): List<ProgressEntity> =
        // SQLite caps bound parameters (999 on old versions): query in chunks.
        episodeIds.chunked(500).flatMap { raw.progressFor(profileId, it) }

    override suspend fun putFavorite(profileId: String, showId: String, at: Long) {
        raw.insertFavorite(FavoriteEntity(profileId, showId, addedAt = at, updatedAt = at))
    }

    override suspend fun removeFavorite(profileId: String, showId: String, at: Long) =
        raw.deleteFavorite(profileId, showId, at)

    override suspend fun favoriteIds(profileId: String): List<String> = raw.favoriteIds(profileId)

    override suspend fun putDismissal(profileId: String, showId: String, episodeId: String, at: Long) =
        raw.insertDismissal(UpNextDismissalEntity(profileId, showId, episodeId, updatedAt = at))

    override suspend fun dismissals(profileId: String): Map<String, String> =
        raw.dismissals(profileId).associate { it.showId to it.episodeId }
}

/** Room implementation of the [ProfileDao] seam. */
class RoomProfileDao(
    private val db: ReplayboxDatabase,
    private val raw: RoomRawDao,
) : ProfileDao {

    override suspend fun profiles(): List<ProfileEntity> = raw.profiles()

    override suspend fun putProfile(profile: ProfileEntity) = raw.insertProfile(profile)

    override suspend fun deleteProfile(id: String, at: Long) = db.withTransaction {
        raw.tombstoneProfile(id, at)
        raw.clearProgressOf(id)
        raw.clearFavoritesOf(id)
        raw.clearDismissalsOf(id)
        raw.clearSettingsOf(id)
        raw.clearRegionOf(id)
    }

    override suspend fun settings(profileId: String): ProfileSettingsEntity? = raw.settings(profileId)

    override suspend fun putSettings(settings: ProfileSettingsEntity) = raw.insertSettings(settings)

    override suspend fun region(profileId: String): ProfileRegionEntity? = raw.region(profileId)

    override suspend fun putRegion(row: ProfileRegionEntity) = raw.insertRegion(row)
}

/**
 * An Épisode that [seasonId] lists at [position], as its [number], while its only row is, or was, stored under another
 * Saison. Kept as a row of `programs`, which holds dates by key: no change of schema. The key is
 * `shared:<Saison>\n<Épisode>`, and no id holds a line break; the value holds the position in its
 * low 31 bits, then whether there is a number, then the number.
 */
private data class SharedEpisode(val seasonId: String, val episodeId: String, val position: Int, val number: Int?) {
    fun toMark(): ProgramMetaEntity {
        val numbered = number?.let { (it.toLong() shl 32) or HAS_NUMBER } ?: 0L
        return ProgramMetaEntity(from(seasonId) + episodeId, numbered or position.toLong())
    }

    companion object {
        const val ALL = "shared:"
        const val ALL_END = "shared;"
        private const val HAS_NUMBER = 1L shl 31

        fun from(seasonId: String) = "$ALL$seasonId\n"
        fun until(seasonId: String) = "$ALL$seasonId\u000B"
        fun of(mark: ProgramMetaEntity): SharedEpisode {
            val (seasonId, episodeId) = mark.key.removePrefix(ALL).split('\n', limit = 2)
            val value = mark.fetchedAt
            val number = if (value and HAS_NUMBER != 0L) (value shr 32).toInt() else null
            return SharedEpisode(seasonId, episodeId, (value and (HAS_NUMBER - 1)).toInt(), number)
        }
    }
}
