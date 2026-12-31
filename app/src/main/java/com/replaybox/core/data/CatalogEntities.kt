package com.replaybox.core.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.SeasonId
import java.time.Instant

/**
 * Room cache of the Chaînes' catalogues (ADR 0002, SPEC §Cache). TTL 12 h,
 * refreshed at startup with the Home rows first. Progress, pins and « À suivre »
 * dismissals belong to a Profile and leave the device only through the Sync (ADR 0003).
 */
@Entity(tableName = "shows")
data class ShowEntity(
    @PrimaryKey val id: String,
    val channelId: String,
    val title: String,
    val posterUrl: String?,
    val synopsis: String?,
    val backdropUrl: String? = null,
    /**
     * When this Programme first appeared in its Chaîne listing, and its rank
     * in that listing (schema v3). Listings are re-ordered editorially on
     * every fetch; keeping the first-seen order holds the Home rails still
     * from one evening to the next, newest arrivals first.
     */
    @ColumnInfo(defaultValue = "0") val firstSeenAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val firstSeenRank: Int = 0,
    /** Show.recentEpisodeCount (schema v4), the search tie-breaker. */
    @ColumnInfo(defaultValue = "0") val recentEpisodeCount: Int = 0,
    /**
     * Show.recencyAt (schema v7, epoch ms), the « Tout voir » order: the latest value any
     * refresh gave (GenreGrid.mergeRecency), so a sign seen once is not lost when the next
     * listing omits it.
     */
    val recencyAt: Long? = null,
)

@Entity(tableName = "genre_map", primaryKeys = ["showId", "genre"])
data class GenreMapEntity(
    val showId: String,
    val genre: String,
)

/** Freshness marker of a Chaîne listing (TTL anchor for the Home rows). */
@Entity(tableName = "listings")
data class ListingEntity(
    @PrimaryKey val channelId: String,
    val fetchedAt: Long,
)

@Entity(tableName = "seasons")
data class SeasonEntity(
    @PrimaryKey val id: String,
    val showId: String,
    val number: Int?,
    val title: String,
)

@Entity(tableName = "episodes")
data class EpisodeEntity(
    @PrimaryKey val id: String,
    val seasonId: String?,
    val title: String,
    val synopsis: String?,
    val broadcastDate: String?,
    val durationSeconds: Int?,
    val thumbnailUrl: String?,
    /** Episode.broadcastAt / publishedAt / availableUntil in epoch millis (schema v5). */
    val broadcastAt: Long? = null,
    val publishedAt: Long? = null,
    val availableUntil: Long? = null,
    /** Episode.number (schema v6). */
    val number: Int? = null,
)

fun Episode.toEntity(): EpisodeEntity = EpisodeEntity(
    id = id.value,
    seasonId = seasonId?.value,
    title = title,
    synopsis = synopsis,
    broadcastDate = broadcastDate,
    durationSeconds = durationSeconds,
    thumbnailUrl = thumbnailUrl,
    broadcastAt = broadcastAt?.toEpochMilli(),
    publishedAt = publishedAt?.toEpochMilli(),
    availableUntil = availableUntil?.toEpochMilli(),
    number = number,
)

fun EpisodeEntity.toEpisode(): Episode = Episode(
    id = EpisodeId(id),
    seasonId = seasonId?.let(::SeasonId),
    title = title,
    synopsis = synopsis,
    broadcastDate = broadcastDate,
    durationSeconds = durationSeconds,
    thumbnailUrl = thumbnailUrl,
    broadcastAt = broadcastAt?.let(Instant::ofEpochMilli),
    publishedAt = publishedAt?.let(Instant::ofEpochMilli),
    availableUntil = availableUntil?.let(Instant::ofEpochMilli),
    number = number,
)

/**
 * Freshness marker per cached key — a ShowId for Seasons, a SeasonId for
 * Episodes (Seasons and Episodes resolve together per program page).
 */
@Entity(tableName = "programs")
data class ProgramMetaEntity(
    @PrimaryKey val key: String,
    val fetchedAt: Long,
)

/**
 * Progression (glossary) of one Profile (schema v8: composite key with [profileId]). Stays on
 * the device unless the Sync is on (ADR 0003). The Programme context (schema v2) feeds the Home
 * "Reprendre" rail; rows saved before v2 have none and stay out of that rail. « Marquer comme
 * non vu » keeps the row as a dated deletion trace ([deletedAt], schema v8) for the Sync; an
 * upsert clears it, and every read skips traced rows.
 */
@Entity(
    tableName = "progress",
    primaryKeys = ["profileId", "episodeId"],
    indices = [Index(value = ["profileId", "showId"]), Index(value = ["profileId", "updatedAt"])],
)
data class ProgressEntity(
    val profileId: String,
    val episodeId: String,
    val positionSeconds: Long,
    val durationSeconds: Int?,
    val updatedAt: Long,
    val showId: String? = null,
    val showTitle: String? = null,
    val episodeTitle: String? = null,
    val thumbnailUrl: String? = null,
    val deletedAt: Long? = null,
)

/**
 * « Retirer de la liste » (schema v6): the Épisode the viewer took off the Home rail for this
 * Programme. The Programme comes back once its candidate Épisode is another one (UpNextPolicy).
 * Per Profile since schema v8, dated ([updatedAt]) with a deletion trace ([deletedAt]) for the Sync.
 */
@Entity(tableName = "up_next_dismissals", primaryKeys = ["profileId", "showId"])
data class UpNextDismissalEntity(
    val profileId: String,
    val showId: String,
    val episodeId: String,
    val updatedAt: Long,
    val deletedAt: Long? = null,
)

/**
 * A pinned Programme of one Profile (schema v8). Unpinning keeps the row as a dated deletion
 * trace ([deletedAt]) for the Sync; pinning again clears it.
 */
@Entity(tableName = "favorites", primaryKeys = ["profileId", "showId"])
data class FavoriteEntity(
    val profileId: String,
    val showId: String,
    val addedAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
)

/**
 * Profil (glossary, schema v8). Deleting one keeps its row as a dated tombstone ([deletedAt]) so
 * the Sync deletes it on the other devices too; its other rows are removed from this device.
 */
@Entity(tableName = "profiles")
data class ProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val colorIndex: Int,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
)

/**
 * Subtitles and audio track of one Profile (schema v8), stored as enum names. No row means
 * today's defaults. The max quality stays device-wide (`playback` SharedPreferences).
 */
@Entity(tableName = "profile_settings")
data class ProfileSettingsEntity(
    @PrimaryKey val profileId: String,
    val subtitlesOn: Boolean,
    val subtitleKind: String,
    val subtitleSize: String,
    val subtitleBackground: String,
    val audio: String?,
    val updatedAt: Long,
)

/**
 * « Ma région » and « Mon territoire » of one Profile (schema v9): the ids of their Chaînes in
 * Direct, null for « Aucune ». Each has its date, 0 when the Profile never chose it: the Sync merges
 * them apart. No row means neither.
 */
@Entity(tableName = "profile_regions")
data class ProfileRegionEntity(
    @PrimaryKey val profileId: String,
    val region: String?,
    val territory: String?,
    val regionAt: Long,
    val territoryAt: Long,
)
