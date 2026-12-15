package com.replaybox.core.sync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.FavoriteEntity
import com.replaybox.core.data.ProfileEntity
import com.replaybox.core.data.ProfileSettingsEntity
import com.replaybox.core.data.ProgressEntity
import com.replaybox.core.data.ReplayboxDatabase
import com.replaybox.core.data.RoomCatalogDao
import com.replaybox.core.data.RoomProfileDao
import com.replaybox.core.data.UpNextDismissalEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Sync's Room glue on a real database (Robolectric): the snapshot holds every row, deletion
 * traces and deleted Profiles included; applying writes the merged rows with their own dates
 * (a device that bumped them would make the household's devices ping-pong forever).
 */
@RunWith(AndroidJUnit4::class)
class RoomSyncStoreTest {

    private val databases = ArrayList<ReplayboxDatabase>()
    private val db = database()
    private val catalog = RoomCatalogDao(db, db.rawDao())
    private val profiles = RoomProfileDao(db, db.rawDao())
    private val applied = ArrayList<LocalChanges>()
    private val store = RoomSyncStore(db, db.rawDao()) { applied += it }

    @After
    fun close() = databases.forEach { it.close() }

    private fun database() = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ReplayboxDatabase::class.java)
        .allowMainThreadQueries()
        .build()
        .also { databases += it }

    private suspend fun seed() {
        profiles.putProfile(ProfileEntity("foyer", "Foyer", 2, createdAt = 10, updatedAt = 10))
        profiles.putProfile(ProfileEntity("zoe", "Zoé", 3, createdAt = 20, updatedAt = 20))
        profiles.putSettings(ProfileSettingsEntity("foyer", false, "FRENCH", "XLARGE", "OPAQUE", "ORIGINAL", 30))
        catalog.putProgress(ProgressEntity("foyer", "e1", 754, 3600, updatedAt = 100, showId = "s1", showTitle = "Koh-Lanta"))
        catalog.putProgress(ProgressEntity("foyer", "e2", 60, 3600, updatedAt = 110))
        catalog.deleteProgress("foyer", "e2", at = 120)
        catalog.putFavorite("foyer", "s1", at = 130)
        catalog.putFavorite("foyer", "s2", at = 140)
        catalog.removeFavorite("foyer", "s2", at = 150)
        catalog.putDismissal("foyer", "s3", "e9", at = 160)
        catalog.putProgress(ProgressEntity("zoe", "e1", 30, 3600, updatedAt = 170))
        profiles.deleteProfile("zoe", at = 180)
    }

    @Test
    fun `the snapshot holds every row, traces and deleted profiles included`() = runBlocking<Unit> {
        seed()

        val document = store.snapshot()

        assertThat(document.profiles.map { it.id }).containsExactly("foyer", "zoe").inOrder()
        val foyer = document.profile("foyer")
        assertThat(foyer.settings).isEqualTo(SyncSettings(false, "FRENCH", "XLARGE", "OPAQUE", "ORIGINAL", 30))
        assertThat(foyer.progress).containsExactly(
            SyncProgress("e1", 754, 3600, 100, showId = "s1", showTitle = "Koh-Lanta"),
            SyncProgress("e2", 60, 3600, 120, deletedAt = 120),
        ).inOrder()
        assertThat(foyer.favorites).containsExactly(SyncFavorite("s1", 130, 130), SyncFavorite("s2", 140, 150, 150)).inOrder()
        assertThat(foyer.dismissals).containsExactly(SyncDismissal("s3", "e9", 160))
        assertThat(document.profile("zoe")).isEqualTo(SyncProfile("zoe", "Zoé", 3, 20, 180, deletedAt = 180))
    }

    @Test
    fun `rows of a profile with no row of its own stay out`() = runBlocking<Unit> {
        catalog.putFavorite("ghost", "s1", at = 10)

        assertThat(store.snapshot()).isEqualTo(SyncDocument())
    }

    @Test
    fun `merged rows are written with their own dates, never the clock`() = runBlocking<Unit> {
        seed()
        val local = store.snapshot()
        val remote = local.copy(
            profiles = local.profiles.map { profile ->
                if (profile.id != "foyer") {
                    profile
                } else {
                    profile.copy(
                        name = "Maison",
                        updatedAt = 900,
                        progress = profile.progress.map { if (it.episodeId == "e1") it.copy(positionSeconds = 2000, updatedAt = 950) else it },
                        favorites = profile.favorites.map { if (it.showId == "s1") it.copy(updatedAt = 960, deletedAt = 960) else it },
                        dismissals = profile.dismissals + SyncDismissal("s4", "e4", 970),
                    )
                }
            },
        )
        val result = SyncMerge.merge(local, remote, now = 1_000)

        store.apply(result.changes)

        assertThat(store.snapshot()).isEqualTo(result.merged)
        assertThat(profiles.profiles().single { it.id == "foyer" })
            .isEqualTo(ProfileEntity("foyer", "Maison", 2, createdAt = 10, updatedAt = 900))
        assertThat(catalog.progress("foyer", "e1")?.updatedAt).isEqualTo(950)
        assertThat(catalog.favoriteIds("foyer")).isEmpty()
        assertThat(catalog.dismissals("foyer")).containsExactly("s3", "e9", "s4", "e4")
        // Merging again finds nothing to do: no ping-pong.
        assertThat(SyncMerge.merge(store.snapshot(), result.merged, now = 1_000).changes.isEmpty).isTrue()
    }

    @Test
    fun `a whole household round-trips into another device`() = runBlocking<Unit> {
        seed()
        val box = store.snapshot()
        val phoneDb = database()
        val phone = RoomSyncStore(phoneDb, phoneDb.rawDao())

        val result = SyncMerge.merge(phone.snapshot(), box, now = 1_000)
        phone.apply(result.changes)

        assertThat(phone.snapshot()).isEqualTo(box)
        assertThat(result.rewriteRemote).isFalse()
    }

    @Test
    fun `a profile deleted elsewhere loses its rows and settings here`() = runBlocking<Unit> {
        seed()
        val local = store.snapshot()
        val remote = local.copy(
            profiles = local.profiles.map {
                if (it.id == "foyer") SyncProfile("foyer", "Foyer", 2, 10, 500, deletedAt = 500) else it
            },
        )

        store.apply(SyncMerge.merge(local, remote, now = 1_000).changes)

        assertThat(profiles.profiles().single { it.id == "foyer" }.deletedAt).isEqualTo(500)
        assertThat(profiles.settings("foyer")).isNull()
        assertThat(store.snapshot().profile("foyer")).isEqualTo(SyncProfile("foyer", "Foyer", 2, 10, 500, deletedAt = 500))
    }

    @Test
    fun `garbage-collected tombstones leave the database`() = runBlocking<Unit> {
        seed()
        val now = 200 + SyncMerge.TOMBSTONE_TTL_MS // every trace of seed() is older than 180 days

        store.apply(SyncMerge.merge(store.snapshot(), null, now).changes)

        val document = store.snapshot()
        assertThat(document.profiles.map { it.id }).containsExactly("foyer")
        assertThat(document.profile("foyer").progress.map { it.episodeId }).containsExactly("e1")
        assertThat(document.profile("foyer").favorites.map { it.showId }).containsExactly("s1")
    }

    @Test
    fun `a row written since the snapshot is kept for the next sync`() = runBlocking<Unit> {
        seed()
        val local = store.snapshot()
        val remote = local.copy(
            profiles = local.profiles.map { p ->
                p.copy(progress = p.progress.map { if (it.episodeId == "e1") it.copy(positionSeconds = 2000, updatedAt = 950) else it })
            },
        )
        val changes = SyncMerge.merge(local, remote, now = 1_000).changes
        // The player saves a playhead between the snapshot and the apply.
        catalog.putProgress(ProgressEntity("foyer", "e1", 2100, 3600, updatedAt = 990))

        val done = store.apply(changes)

        assertThat(catalog.progress("foyer", "e1")?.positionSeconds).isEqualTo(2100)
        assertThat(done.progress).isEmpty()
    }

    @Test
    fun `listeners hear about applied changes only`() = runBlocking<Unit> {
        seed()
        val local = store.snapshot()

        store.apply(SyncMerge.merge(local, local, now = 1_000).changes)
        assertThat(applied).isEmpty()

        val change = Change(null, FavoriteEntity("foyer", "s7", 300, 300))
        store.apply(LocalChanges(favorites = listOf(change)))
        assertThat(applied).containsExactly(LocalChanges(favorites = listOf(change)))
    }

    @Test
    fun `a dismissal and settings arriving from elsewhere are stored as they are`() = runBlocking<Unit> {
        profiles.putProfile(ProfileEntity("foyer", "Foyer", 2, createdAt = 10, updatedAt = 10))
        val settings = ProfileSettingsEntity("foyer", true, "HEARING_IMPAIRED", "NORMAL", "OUTLINE", null, 42)
        val dismissal = UpNextDismissalEntity("foyer", "s1", "e1", 43, deletedAt = 43)

        store.apply(LocalChanges(settings = listOf(Change(null, settings)), dismissals = listOf(Change(null, dismissal))))

        assertThat(profiles.settings("foyer")).isEqualTo(settings)
        assertThat(store.snapshot().profile("foyer").dismissals).containsExactly(SyncDismissal("s1", "e1", 43, 43))
    }
}
