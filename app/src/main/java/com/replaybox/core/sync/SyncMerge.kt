package com.replaybox.core.sync

import com.replaybox.core.data.FavoriteEntity
import com.replaybox.core.data.ProfileEntity
import com.replaybox.core.data.ProfileRegionEntity
import com.replaybox.core.data.ProfileSettingsEntity
import com.replaybox.core.data.ProgressEntity
import com.replaybox.core.data.UpNextDismissalEntity
import kotlinx.serialization.KSerializer

/**
 * One row to write on this device: [after] replaces [before] (null: no such row). A null [after]
 * removes the row: a tombstone past its garbage collection, or a row of a deleted Profile.
 * [before] is the row the merge saw, so a write that landed since is never overwritten.
 */
data class Change<T>(val before: T?, val after: T?)

/** What this device writes to agree with the merged document, per table. */
data class LocalChanges(
    val profiles: List<Change<ProfileEntity>> = emptyList(),
    val settings: List<Change<ProfileSettingsEntity>> = emptyList(),
    val regions: List<Change<ProfileRegionEntity>> = emptyList(),
    val progress: List<Change<ProgressEntity>> = emptyList(),
    val favorites: List<Change<FavoriteEntity>> = emptyList(),
    val dismissals: List<Change<UpNextDismissalEntity>> = emptyList(),
) {
    val isEmpty: Boolean
        get() = profiles.isEmpty() && settings.isEmpty() && regions.isEmpty() && progress.isEmpty() && favorites.isEmpty() &&
            dismissals.isEmpty()
}

/**
 * Outcome of [SyncMerge.merge]: the [merged] document (canonical order), the [changes] this
 * device applies, and whether the remote file must be written again ([rewriteRemote]: it is
 * missing or its content differs from [merged]).
 */
data class MergeResult(
    val merged: SyncDocument,
    val changes: LocalChanges,
    val rewriteRemote: Boolean,
)

/**
 * The Sync merge (ADR 0003): last write wins per row, deletions included as dated tombstones.
 *
 * - Row keys: a Profile by its id, its settings as one unit, its regions as another (a device before
 *   1.6.0 writes none, which erases nothing), a Progress row by (Profile, Épisode), a pin and a
 *   dismissal by (Profile, Programme).
 * - The greater `updatedAt` wins. On equal dates the tombstone wins, then the greater encoded
 *   row (plain string order): every device picks the same row whatever the order it merges in.
 * - Rule for a deleted Profile: its tombstone wins unless the Profile's own row changed later
 *   (a rename or a new colour, the only edits that date it). Activity under a deleted Profile —
 *   Progress, pins, dismissals, settings, regions, even dated after the deletion — never brings it back
 *   and is dropped with it. A rename later than the deletion brings the Profile back, with the
 *   rows the devices still hold.
 * - A « Foyer » nobody edited is dated [com.replaybox.core.profile.Profiles.PRISTINE_AT] (0), so
 *   it loses to every real edit of the household's Foyer.
 * - More than [com.replaybox.core.profile.Profiles.MAX_LIVE] live Profiles may come out: all
 *   are kept, the limit only refuses a creation.
 *
 * Pure: no clock (the caller passes [merge]'s `now`), no I/O.
 */
object SyncMerge {

    /**
     * How long a tombstone (row or Profile) lives: older ones are dropped at merge time, on both
     * sides, so the file and the database do not grow forever. Trade-off: a device that stayed
     * offline for longer still holds the live row, and its next Sync brings it back (a pin, a
     * position or a Profile deleted elsewhere more than 180 days ago).
     *
     * The 180 days count back from the household's newest date ([SyncDocument.newestAt] and every
     * date of both sides), capped by `now`: a device whose clock runs years ahead collects
     * nothing early, and two devices whose clocks differ by hours agree on the cutoff instead of
     * dropping and restoring a tombstone in turn.
     */
    const val TOMBSTONE_TTL_MS = 180L * 24 * 60 * 60 * 1000

    /**
     * Merges this device's [local] document (every row, tombstones included) with the [remote]
     * one (null: no file yet). A remote of a newer format must be refused before
     * ([SyncCodec.Decoded.TooNew]), never merged.
     */
    fun merge(local: SyncDocument, remote: SyncDocument?, now: Long): MergeResult {
        require(local.format <= SyncCodec.FORMAT && (remote?.format ?: 0) <= SyncCodec.FORMAT) {
            "Sync format above ${SyncCodec.FORMAT}"
        }
        val newest = maxOf(local.newestDate(), remote?.newestDate() ?: 0L)
        val cutoff = minOf(now, newest) - TOMBSTONE_TTL_MS
        fun alive(deletedAt: Long?) = deletedAt == null || deletedAt >= cutoff

        val versions = (local.profiles + remote?.profiles.orEmpty()).filter { alive(it.deletedAt) }
        val profiles = versions.groupBy { it.id }.values.map { same ->
            val header = same.map { it.header() }.reduce(pickProfile)
            if (header.deletedAt != null) {
                header
            } else {
                header.copy(
                    settings = same.mapNotNull { it.settings }.reduceOrNull(pickSettings),
                    region = same.mapNotNull { it.region }.reduceOrNull(pickRegion),
                    progress = same.flatMap { it.progress }.filter { alive(it.deletedAt) }
                        .groupBy { it.episodeId }.values.map { it.reduce(pickProgress) },
                    favorites = same.flatMap { it.favorites }.filter { alive(it.deletedAt) }
                        .groupBy { it.showId }.values.map { it.reduce(pickFavorite) },
                    dismissals = same.flatMap { it.dismissals }.filter { alive(it.deletedAt) }
                        .groupBy { it.showId }.values.map { it.reduce(pickDismissal) },
                )
            }
        }
        val merged = SyncDocument(SyncCodec.FORMAT, newest, profiles).canonical()
        return MergeResult(merged, changesTo(local, merged), rewriteRemote = remote == null || remote.canonical() != merged)
    }

    /**
     * The changes that make a device holding [local] hold exactly [target]'s rows: every row of
     * [local] that [target] lacks goes. The merge's own diff; the local handoff also uses it to
     * copy the household onto a pristine device as it is.
     */
    fun changesTo(local: SyncDocument, target: SyncDocument): LocalChanges {
        val before = local.toRows()
        val after = target.toRows()
        return LocalChanges(
            profiles = diff(before.profiles, after.profiles),
            settings = diff(before.settings, after.settings),
            regions = diff(before.regions, after.regions),
            progress = diff(before.progress, after.progress),
            favorites = diff(before.favorites, after.favorites),
            dismissals = diff(before.dismissals, after.dismissals),
        )
    }

    /** The Profile's own fields: its rows are merged on their own. */
    private fun SyncProfile.header() =
        copy(settings = null, region = null, progress = emptyList(), favorites = emptyList(), dismissals = emptyList())

    private val pickProfile = pick(SyncProfile.serializer(), { it.updatedAt }, { it.deletedAt != null })
    private val pickSettings = pick(SyncSettings.serializer(), { it.updatedAt }, { false })

    /** The region and the territory apart: each has its own date. */
    private val pickRegion: (SyncRegion, SyncRegion) -> SyncRegion = { a, b ->
        val later = compareBy<Pair<Long, String?>>({ it.first }, { it.second })
        val region = maxOf(a.regionAt to a.region, b.regionAt to b.region, later)
        val territory = maxOf(a.territoryAt to a.territory, b.territoryAt to b.territory, later)
        SyncRegion(region.second, territory.second, region.first, territory.first)
    }
    private val pickProgress = pick(SyncProgress.serializer(), { it.updatedAt }, { it.deletedAt != null })
    private val pickFavorite = pick(SyncFavorite.serializer(), { it.updatedAt }, { it.deletedAt != null })
    private val pickDismissal = pick(SyncDismissal.serializer(), { it.updatedAt }, { it.deletedAt != null })

    /** The winner of two versions of one row: later, then tombstone, then greater encoded row. */
    private fun <T> pick(serializer: KSerializer<T>, updatedAt: (T) -> Long, deleted: (T) -> Boolean): (T, T) -> T =
        { a, b ->
            val order = compareValuesBy(a, b, { updatedAt(it) }, { deleted(it) })
            when {
                order > 0 -> a
                order < 0 -> b
                SyncCodec.json.encodeToString(serializer, a) >= SyncCodec.json.encodeToString(serializer, b) -> a
                else -> b
            }
        }

    private fun <K, T> diff(before: Map<K, T>, after: Map<K, T>): List<Change<T>> =
        (before.keys + after.keys).mapNotNull { key ->
            val old = before[key]
            val new = after[key]
            if (old == new) null else Change(old, new)
        }
}

/** The latest date in [this] document: its [SyncDocument.newestAt] or any date it holds. */
fun SyncDocument.newestDate(): Long {
    var newest = newestAt
    for (p in profiles) {
        newest = maxOf(newest, p.createdAt, p.updatedAt, p.deletedAt ?: 0L, p.settings?.updatedAt ?: 0L)
        p.region?.let { newest = maxOf(newest, it.regionAt, it.territoryAt) }
        p.progress.forEach { newest = maxOf(newest, it.updatedAt, it.deletedAt ?: 0L) }
        p.favorites.forEach { newest = maxOf(newest, it.addedAt, it.updatedAt, it.deletedAt ?: 0L) }
        p.dismissals.forEach { newest = maxOf(newest, it.updatedAt, it.deletedAt ?: 0L) }
    }
    return newest
}
