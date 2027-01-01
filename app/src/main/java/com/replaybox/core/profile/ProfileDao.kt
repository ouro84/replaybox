package com.replaybox.core.profile

import com.replaybox.core.data.ProfileEntity
import com.replaybox.core.data.ProfileRegionEntity
import com.replaybox.core.data.ProfileSettingsEntity

/**
 * Storage seam of the Profiles and their settings. Room implements it in the app
 * (RoomProfileDao); unit tests use an in-memory fake — no Android, no network (AGENTS.md).
 */
interface ProfileDao {

    /** Every Profile, tombstones (deletedAt set) included. */
    suspend fun profiles(): List<ProfileEntity>

    /** Inserts or replaces the row (a live row clears an older tombstone). */
    suspend fun putProfile(profile: ProfileEntity)

    /**
     * Deletes Profile [id] at [at]: its row stays as a dated tombstone for the Sync, and its
     * Progress, pins, « À suivre » dismissals, settings and region are removed from this device, in
     * one transaction.
     */
    suspend fun deleteProfile(id: String, at: Long)

    suspend fun settings(profileId: String): ProfileSettingsEntity?

    suspend fun putSettings(settings: ProfileSettingsEntity)

    suspend fun region(profileId: String): ProfileRegionEntity?

    suspend fun putRegion(row: ProfileRegionEntity)
}
