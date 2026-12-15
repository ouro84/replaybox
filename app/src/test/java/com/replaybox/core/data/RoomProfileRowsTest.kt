package com.replaybox.core.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The per-Profile rows on a real Room database (Robolectric): soft delete leaves a dated
 * deletion trace for the Sync, reads skip it, an upsert clears it, and Profiles never see
 * each other's rows.
 */
@RunWith(AndroidJUnit4::class)
class RoomProfileRowsTest {

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ReplayboxDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val dao = RoomCatalogDao(db, db.rawDao())

    @After
    fun close() = db.close()

    private fun row(sql: String): List<Long?> = db.openHelper.readableDatabase.query(sql).use { c ->
        if (!c.moveToFirst()) emptyList() else (0 until c.columnCount).map { if (c.isNull(it)) null else c.getLong(it) }
    }

    @Test
    fun `unpinning leaves a dated trace and pinning again clears it`() = runBlocking<Unit> {
        dao.putFavorite("anna", "s1", at = 100)

        dao.removeFavorite("anna", "s1", at = 200)

        assertThat(dao.favoriteIds("anna")).isEmpty()
        assertThat(row("SELECT addedAt, updatedAt, deletedAt FROM favorites WHERE profileId = 'anna'"))
            .containsExactly(100L, 200L, 200L).inOrder()

        dao.putFavorite("anna", "s1", at = 300)

        assertThat(dao.favoriteIds("anna")).containsExactly("s1")
        assertThat(row("SELECT addedAt, updatedAt, deletedAt FROM favorites WHERE profileId = 'anna'"))
            .containsExactly(300L, 300L, null).inOrder()
    }

    @Test
    fun `marking unwatched leaves a dated trace hidden from every read`() = runBlocking<Unit> {
        dao.putProgress(ProgressEntity("anna", "e1", 754, 3600, updatedAt = 100, showId = "s1"))

        dao.deleteProgress("anna", "e1", at = 500)

        assertThat(dao.progress("anna", "e1")).isNull()
        assertThat(dao.recentProgress("anna", 10)).isEmpty()
        assertThat(dao.progressOfShow("anna", "s1")).isEmpty()
        assertThat(dao.progressFor("anna", listOf("e1"))).isEmpty()
        assertThat(row("SELECT positionSeconds, updatedAt, deletedAt FROM progress WHERE profileId = 'anna'"))
            .containsExactly(754L, 500L, 500L).inOrder()
    }

    @Test
    fun `saving a playhead again clears the trace`() = runBlocking<Unit> {
        dao.putProgress(ProgressEntity("anna", "e1", 754, 3600, updatedAt = 100))
        dao.deleteProgress("anna", "e1", at = 500)

        dao.putProgress(ProgressEntity("anna", "e1", 60, 3600, updatedAt = 600))

        assertThat(dao.progress("anna", "e1")?.positionSeconds).isEqualTo(60)
        assertThat(row("SELECT deletedAt FROM progress WHERE profileId = 'anna'")).containsExactly(null)
    }

    @Test
    fun `a dismissal replaces the older one with its date`() = runBlocking<Unit> {
        dao.putDismissal("anna", "s1", "e1", at = 100)
        dao.putDismissal("anna", "s1", "e2", at = 200)

        assertThat(dao.dismissals("anna")).containsExactly("s1", "e2")
        assertThat(row("SELECT updatedAt, deletedAt FROM up_next_dismissals WHERE profileId = 'anna'"))
            .containsExactly(200L, null).inOrder()
    }

    @Test
    fun `profiles never read each other's rows`() = runBlocking<Unit> {
        dao.putProgress(ProgressEntity("anna", "e1", 754, 3600, updatedAt = 100, showId = "s1"))
        dao.putFavorite("anna", "s1", at = 100)
        dao.putDismissal("anna", "s2", "e9", at = 100)

        assertThat(dao.progress("zoe", "e1")).isNull()
        assertThat(dao.recentProgress("zoe", 10)).isEmpty()
        assertThat(dao.progressOfShow("zoe", "s1")).isEmpty()
        assertThat(dao.favoriteIds("zoe")).isEmpty()
        assertThat(dao.dismissals("zoe")).isEmpty()

        dao.removeFavorite("zoe", "s1", at = 200)
        dao.deleteProgress("zoe", "e1", at = 200)
        assertThat(dao.favoriteIds("anna")).containsExactly("s1")
        assertThat(dao.progress("anna", "e1")).isNotNull()
    }
}
