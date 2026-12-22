package com.replaybox.core.sync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.ProfileEntity
import com.replaybox.core.data.ProgressEntity
import com.replaybox.core.data.ReplayboxDatabase
import com.replaybox.core.data.RoomCatalogDao
import com.replaybox.core.data.blocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/**
 * An Arte family takes its collection's id on one device while the others still use the older one
 * (CatalogDao.moveShow): pins, Progress and dismissals must end up the same everywhere, whoever
 * syncs first, and stop changing.
 */
@RunWith(AndroidJUnit4::class)
class MovedProgrammeSyncTest {

    private val now = SyncMergeTest.NOW

    private inner class Device {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ReplayboxDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val dao = RoomCatalogDao(db, db.rawDao())
        val store = RoomSyncStore(db, db.rawDao())
        val syncer = Syncer(store, clock = { now })

        init {
            blocking { db.rawDao().insertProfile(ProfileEntity("anna", "Anna", 1, createdAt = 1, updatedAt = 1)) }
        }

        suspend fun move(at: Long = now) = dao.moveShow(OLD, NEW, at)
    }

    private val devices = ArrayList<Device>()
    private fun device() = Device().also { devices += it }

    @After
    fun close() = devices.forEach { it.db.close() }

    /** The remote file, synced by each device in turn until nobody changes anything. */
    private suspend fun settle(vararg order: Device, afterSync: suspend (Device) -> Unit = {}): String {
        var file: String? = null
        repeat(6) {
            var changed = false
            for (device in order) {
                val outcome = device.syncer.sync(file) as SyncOutcome.Merged
                outcome.upload?.let { file = it }
                changed = changed || outcome.upload != null || !outcome.applied.isEmpty
                afterSync(device)
            }
            if (!changed) return file!!
        }
        throw AssertionError("the devices never agree")
    }

    private suspend fun Device.watchAndPin(showId: String, at: Long) {
        dao.putFavorite("anna", showId, at)
        dao.putProgress(ProgressEntity("anna", "arte:7-001-A", 600, 3000, updatedAt = at + 1, showId = showId, showTitle = "Le magazine"))
        dao.putDismissal("anna", showId, "arte:7-001-A", at + 2)
    }

    private suspend fun Device.assertOnlyNew(addedAt: Long) {
        assertThat(dao.favoriteIds("anna")).containsExactly(NEW)
        assertThat(db.rawDao().favoriteRow("anna", NEW)!!.addedAt).isEqualTo(addedAt)
        assertThat(dao.progress("anna", "arte:7-001-A")!!.showId).isEqualTo(NEW)
        assertThat(dao.progress("anna", "arte:7-001-A")!!.updatedAt).isEqualTo(addedAt + 1)
        assertThat(dao.dismissals("anna")).containsExactly(NEW, "arte:7-001-A")
    }

    @Test
    fun `one device moved, the other never does, whoever syncs first`() = blocking<Unit> {
        for (movedFirst in listOf(true, false)) {
            val moved = device()
            // Also what the published 1.1.2 does: it merges the rows and moves nothing.
            val other = device()
            for (d in listOf(moved, other)) d.watchAndPin(OLD, at = now - 5_000)
            moved.move()

            if (movedFirst) settle(moved, other) else settle(other, moved)

            moved.assertOnlyNew(now - 5_000)
            other.assertOnlyNew(now - 5_000)
        }
    }

    @Test
    fun `two devices moving on their own agree`() = blocking<Unit> {
        val a = device()
        val b = device()
        for (d in listOf(a, b)) d.watchAndPin(OLD, at = now - 5_000)
        a.move(now - 100)
        b.move(now)
        settle(a, b)
        a.assertOnlyNew(now - 5_000)
        assertThat(a.store.snapshot().canonical()).isEqualTo(b.store.snapshot().canonical())
    }

    @Test
    fun `a row arriving later under the old id moves in its turn, and the file settles`() = blocking<Unit> {
        val moved = device()
        val late = device()
        late.watchAndPin(OLD, at = now - 5_000)
        moved.move()
        // As the app does after a Sync that wrote rows (CatalogStore.adoptHousehold).
        settle(moved, late) { if (it === moved) it.move() }
        moved.assertOnlyNew(now - 5_000)
        late.assertOnlyNew(now - 5_000)
    }

    @Test
    fun `pinned under both ids, one pin is left, the newer`() = blocking<Unit> {
        val d = device()
        d.dao.putFavorite("anna", OLD, now - 5_000)
        d.dao.putFavorite("anna", NEW, now - 3_000)
        d.move()
        assertThat(d.dao.favoriteIds("anna")).containsExactly(NEW)
        assertThat(d.db.rawDao().favoriteRow("anna", NEW)!!.addedAt).isEqualTo(now - 3_000)
    }

    @Test
    fun `an unpin of the collection made since is not undone by an older pin`() = blocking<Unit> {
        val d = device()
        d.dao.putFavorite("anna", OLD, now - 5_000)
        d.dao.putFavorite("anna", NEW, now - 4_000)
        d.dao.removeFavorite("anna", NEW, now - 3_000)
        d.move()
        assertThat(d.dao.favoriteIds("anna")).isEmpty()
    }

    @Test
    fun `every Profile moves, and a second move changes nothing`() = blocking<Unit> {
        val d = device()
        d.dao.putFavorite("anna", OLD, now - 5_000)
        d.dao.putFavorite("zoe", OLD, now - 4_000)
        assertThat(d.move()).isTrue()
        assertThat(d.dao.favoriteIds("anna")).containsExactly(NEW)
        assertThat(d.dao.favoriteIds("zoe")).containsExactly(NEW)
        assertThat(d.move()).isFalse()
        assertThat(d.dao.trackedShowIds()).containsExactly(NEW)
    }

    private companion object {
        const val OLD = "arte:7-002-A"
        const val NEW = "arte:RC-7"
    }
}
