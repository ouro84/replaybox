package com.replaybox.core.sync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Episode
import com.replaybox.core.data.CatalogStore
import com.replaybox.core.data.FavoriteEntity
import com.replaybox.core.data.ProfileEntity
import com.replaybox.core.data.ProfileRegionEntity
import com.replaybox.core.data.ProfileSettingsEntity
import com.replaybox.core.data.ProgressEntity
import com.replaybox.core.data.ReplayboxDatabase
import com.replaybox.core.data.RoomCatalogDao
import com.replaybox.core.data.RoomProfileDao
import com.replaybox.core.data.UpNextDismissalEntity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

        assertThat(store.snapshot()).isEqualTo(result.merged.copy(newestAt = 0)) // only merges set newestAt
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
        val box = SyncMerge.merge(store.snapshot(), null, now = 1_000).merged // the file the box uploaded
        val phoneDb = database()
        val phone = RoomSyncStore(phoneDb, phoneDb.rawDao())

        val result = SyncMerge.merge(phone.snapshot(), box, now = 1_000)
        phone.apply(result.changes)

        assertThat(phone.snapshot()).isEqualTo(box.copy(newestAt = 0))
        assertThat(result.rewriteRemote).isFalse()
    }

    /** Issue #114's criterion: a Saison marked on the phone is marked on the box after the Sync. */
    @Test
    fun `a Saison marked on one device, then unmarked, follows on the other`() = runBlocking<Unit> {
        profiles.putProfile(ProfileEntity("foyer", "Foyer", 2, createdAt = 10, updatedAt = 10))
        val boxDb = database()
        val boxRows = RoomCatalogDao(boxDb, boxDb.rawDao())
        val box = RoomSyncStore(boxDb, boxDb.rawDao())
        box.apply(SyncMerge.merge(box.snapshot(), store.snapshot(), now = 50).changes)
        val season = (1..3).map { Episode(EpisodeId("e$it"), SeasonId("s1"), "Épisode $it", null, null, 3000, null, number = it) }
        val ids = season.map { it.id.value }
        // On the box, the last Épisode is watched after the phone marks the Saison.
        boxRows.putProgress(ProgressEntity("foyer", "e3", 600, 3000, updatedAt = 300, showId = "show"))

        var now = 200L
        val phone = CatalogStore(catalog, currentProfileId = { "foyer" }, clock = { now })
        phone.markSeasonWatched(season, ShowId("show"), "Marleau")
        box.apply(SyncMerge.merge(box.snapshot(), store.snapshot(), now = 1_000).changes)

        assertThat(boxRows.progressFor("foyer", ids).associate { it.episodeId to it.positionSeconds })
            .containsExactly("e1", 3000L, "e2", 3000L, "e3", 600L)

        now = 400
        phone.markSeasonUnwatched(season)
        box.apply(SyncMerge.merge(box.snapshot(), store.snapshot(), now = 1_000).changes)

        assertThat(boxRows.progressFor("foyer", ids)).isEmpty()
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
        val now = 200 + SyncMerge.TOMBSTONE_TTL_MS
        catalog.putFavorite("foyer", "s9", at = now) // the household's latest change: every trace of seed() is 180 days older

        store.apply(SyncMerge.merge(store.snapshot(), null, now).changes)

        val document = store.snapshot()
        assertThat(document.profiles.map { it.id }).containsExactly("foyer")
        assertThat(document.profile("foyer").progress.map { it.episodeId }).containsExactly("e1")
        assertThat(document.profile("foyer").favorites.map { it.showId }).containsExactly("s1", "s9")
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
    fun `a Foyer nobody edited since its migration is pristine for the Sync`() = runBlocking<Unit> {
        // The 1.1.0 migration stamped « Foyer » updatedAt = createdAt = migration time; a later
        // upgrade elsewhere must not beat a real rename with it. Only an unedited « foyer » row.
        profiles.putProfile(ProfileEntity("foyer", "Foyer", 2, createdAt = 500, updatedAt = 500))
        profiles.putProfile(ProfileEntity("anna", "Anna", 1, createdAt = 600, updatedAt = 600))

        val document = store.snapshot()

        assertThat(document.profile("foyer").updatedAt).isEqualTo(0)
        assertThat(document.profile("anna").updatedAt).isEqualTo(600)
        assertThat(profiles.profiles().single { it.id == "foyer" }.updatedAt).isEqualTo(0) // stored, so apply agrees
        assertThat(store.apply(SyncMerge.merge(document, document, now = 1_000).changes).isEmpty).isTrue()
    }

    @Test
    fun `a renamed or recreated Foyer keeps its date`() = runBlocking<Unit> {
        profiles.putProfile(ProfileEntity("foyer", "Famille", 2, createdAt = 500, updatedAt = 700))

        assertThat(store.snapshot().profile("foyer").updatedAt).isEqualTo(700)
    }

    @Test
    fun `an orphan row is replaced by the merged one and never left stale`() = runBlocking<Unit> {
        catalog.putFavorite("anna", "s1", at = 10) // no « anna » row on this device
        val remote = SyncDocument(
            profiles = listOf(
                SyncProfile("anna", "Anna", 1, 5, 5, favorites = listOf(SyncFavorite("s1", 20, 20))),
            ),
        )
        val changes = SyncMerge.merge(store.snapshot(), remote, now = 1_000).changes

        val done = store.apply(changes)

        assertThat(done).isEqualTo(changes)
        assertThat(store.snapshot().profile("anna").favorites).containsExactly(SyncFavorite("s1", 20, 20))
    }

    @Test
    fun `a profile deleted here since the snapshot gets no live row`() = runBlocking<Unit> {
        seed()
        profiles.putProfile(ProfileEntity("anna", "Anna", 1, createdAt = 30, updatedAt = 30))
        val local = store.snapshot()
        val remote = local.copy(
            profiles = local.profiles.map {
                if (it.id == "anna") it.copy(favorites = listOf(SyncFavorite("s5", 400, 400))) else it
            },
        )
        val changes = SyncMerge.merge(local, remote, now = 1_000).changes
        profiles.deleteProfile("anna", at = 500) // on this device, between the snapshot and the apply

        val done = store.apply(changes)

        assertThat(done.favorites).isEmpty()
        assertThat(catalog.favoriteIds("anna")).isEmpty()
        assertThat(store.snapshot().profile("anna").favorites).isEmpty()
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

    @Test
    fun `a region arriving from elsewhere is stored, unless this device chose since`() = runBlocking<Unit> {
        profiles.putProfile(ProfileEntity("foyer", "Foyer", 2, createdAt = 10, updatedAt = 10))
        val bretagne = ProfileRegionEntity("foyer", "france-3-bretagne", null, 42, 0)
        val remote = store.snapshot().let { local ->
            local.copy(profiles = local.profiles.map { it.copy(region = SyncRegion("france-3-bretagne", null, 42)) })
        }
        val changes = SyncMerge.merge(store.snapshot(), remote, now = 1_000).changes

        assertThat(store.apply(changes)).isEqualTo(changes)
        assertThat(profiles.region("foyer")).isEqualTo(bretagne)
        assertThat(store.snapshot().profile("foyer").region).isEqualTo(SyncRegion("france-3-bretagne", null, 42))

        // Chosen on this device between the snapshot and the apply.
        val alsace = bretagne.copy(region = "france-3-alsace", regionAt = 60)
        val late = SyncMerge.merge(
            store.snapshot(),
            remote.copy(profiles = remote.profiles.map { it.copy(region = SyncRegion("noa", null, 50)) }),
            now = 1_000,
        ).changes
        profiles.putRegion(alsace)
        assertThat(store.apply(late).regions).isEmpty()
        assertThat(profiles.region("foyer")).isEqualTo(alsace)
    }

    @Test
    fun `a deleted Profile keeps no region, here or elsewhere`() = runBlocking<Unit> {
        for (id in listOf("foyer", "anna")) {
            profiles.putProfile(ProfileEntity(id, id, 2, createdAt = 10, updatedAt = 10))
            profiles.putRegion(ProfileRegionEntity(id, "france-3-bretagne", null, 42, 0))
        }
        val local = store.snapshot()
        assertThat(local.profile("foyer").region).isNotNull()
        val remote = local.copy(
            profiles = local.profiles.map { if (it.id == "foyer") SyncProfile("foyer", "foyer", 2, 10, 500, deletedAt = 500) else it },
        )

        store.apply(SyncMerge.merge(local, remote, now = 1_000).changes)
        profiles.deleteProfile("anna", at = 600)

        assertThat(profiles.region("foyer")).isNull()
        assertThat(profiles.region("anna")).isNull()
    }

    @Test
    fun `the in-memory state follows a write even when the Sync is cancelled meanwhile`() = runBlocking<Unit> {
        seed()
        var followed = false
        lateinit var sync: Job
        val cancelling = RoomSyncStore(db, db.rawDao()) {
            sync.cancel() // a sign-out lands while the app catches up with the rows written
            delay(1)
            followed = true
        }

        sync = launch { cancelling.apply(LocalChanges(favorites = listOf(Change(null, FavoriteEntity("foyer", "s7", 500, 500))))) }
        sync.join()

        assertThat(followed).isTrue()
    }
}
