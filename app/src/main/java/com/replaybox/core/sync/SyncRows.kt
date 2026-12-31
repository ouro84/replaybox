package com.replaybox.core.sync

import com.replaybox.core.data.FavoriteEntity
import com.replaybox.core.data.ProfileEntity
import com.replaybox.core.data.ProfileRegionEntity
import com.replaybox.core.data.ProfileSettingsEntity
import com.replaybox.core.data.ProgressEntity
import com.replaybox.core.data.UpNextDismissalEntity

/** Key of a per-Profile row: the Épisode of a Progress row, the Programme of a pin or a dismissal. */
data class RowKey(val profileId: String, val id: String)

/**
 * The Sync's rows as Room stores them (schema v9), tombstones included, keyed per table. The
 * mapping is lossless both ways: a row read from Room, put in a [SyncDocument] and read back is
 * the same entity, so a change can say which stored row it replaces.
 */
data class SyncRows(
    val profiles: Map<String, ProfileEntity> = emptyMap(),
    val settings: Map<String, ProfileSettingsEntity> = emptyMap(),
    val regions: Map<String, ProfileRegionEntity> = emptyMap(),
    val progress: Map<RowKey, ProgressEntity> = emptyMap(),
    val favorites: Map<RowKey, FavoriteEntity> = emptyMap(),
    val dismissals: Map<RowKey, UpNextDismissalEntity> = emptyMap(),
) {
    /** The document of these rows. Rows of a Profile with no row of its own are left out. */
    fun toDocument(): SyncDocument {
        val settingsOf = settings.values.associateBy { it.profileId }
        val regionOf = regions.values.associateBy { it.profileId }
        val progressOf = progress.values.groupBy { it.profileId }
        val favoritesOf = favorites.values.groupBy { it.profileId }
        val dismissalsOf = dismissals.values.groupBy { it.profileId }
        return SyncDocument(
            profiles = profiles.values.map { p ->
                SyncProfile(
                    id = p.id,
                    name = p.name,
                    colorIndex = p.colorIndex,
                    createdAt = p.createdAt,
                    updatedAt = p.updatedAt,
                    deletedAt = p.deletedAt,
                    settings = settingsOf[p.id]?.let {
                        SyncSettings(it.subtitlesOn, it.subtitleKind, it.subtitleSize, it.subtitleBackground, it.audio, it.updatedAt)
                    },
                    region = regionOf[p.id]?.let { SyncRegion(it.region, it.territory, it.regionAt, it.territoryAt) },
                    progress = progressOf[p.id].orEmpty().map {
                        SyncProgress(
                            it.episodeId, it.positionSeconds, it.durationSeconds, it.updatedAt,
                            it.showId, it.showTitle, it.episodeTitle, it.thumbnailUrl, it.deletedAt,
                        )
                    },
                    favorites = favoritesOf[p.id].orEmpty().map { SyncFavorite(it.showId, it.addedAt, it.updatedAt, it.deletedAt) },
                    dismissals = dismissalsOf[p.id].orEmpty().map {
                        SyncDismissal(it.showId, it.episodeId, it.updatedAt, it.deletedAt)
                    },
                )
            },
        ).canonical()
    }

    companion object {
        fun of(
            profiles: List<ProfileEntity>,
            settings: List<ProfileSettingsEntity>,
            regions: List<ProfileRegionEntity>,
            progress: List<ProgressEntity>,
            favorites: List<FavoriteEntity>,
            dismissals: List<UpNextDismissalEntity>,
        ) = SyncRows(
            profiles.associateBy { it.id },
            settings.associateBy { it.profileId },
            regions.associateBy { it.profileId },
            progress.associateBy { RowKey(it.profileId, it.episodeId) },
            favorites.associateBy { RowKey(it.profileId, it.showId) },
            dismissals.associateBy { RowKey(it.profileId, it.showId) },
        )
    }
}

/** [this] document's rows, one entity per key (a document holds each key once after a merge). */
fun SyncDocument.toRows(): SyncRows {
    val profileRows = ArrayList<ProfileEntity>()
    val settingsRows = ArrayList<ProfileSettingsEntity>()
    val regionRows = ArrayList<ProfileRegionEntity>()
    val progressRows = ArrayList<ProgressEntity>()
    val favoriteRows = ArrayList<FavoriteEntity>()
    val dismissalRows = ArrayList<UpNextDismissalEntity>()
    for (p in profiles) {
        profileRows += ProfileEntity(p.id, p.name, p.colorIndex, p.createdAt, p.updatedAt, p.deletedAt)
        p.settings?.let {
            settingsRows += ProfileSettingsEntity(
                p.id, it.subtitlesOn, it.subtitleKind, it.subtitleSize, it.subtitleBackground, it.audio, it.updatedAt,
            )
        }
        p.region?.let { regionRows += ProfileRegionEntity(p.id, it.region, it.territory, it.regionAt, it.territoryAt) }
        p.progress.mapTo(progressRows) {
            ProgressEntity(
                p.id, it.episodeId, it.positionSeconds, it.durationSeconds, it.updatedAt,
                it.showId, it.showTitle, it.episodeTitle, it.thumbnailUrl, it.deletedAt,
            )
        }
        p.favorites.mapTo(favoriteRows) { FavoriteEntity(p.id, it.showId, it.addedAt, it.updatedAt, it.deletedAt) }
        p.dismissals.mapTo(dismissalRows) { UpNextDismissalEntity(p.id, it.showId, it.episodeId, it.updatedAt, it.deletedAt) }
    }
    return SyncRows.of(profileRows, settingsRows, regionRows, progressRows, favoriteRows, dismissalRows)
}
