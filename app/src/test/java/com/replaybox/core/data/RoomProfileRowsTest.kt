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
    private val profiles = RoomProfileDao(db, db.rawDao())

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

    @Test
    fun `deleting a profile keeps a dated tombstone and removes its rows only`() = runBlocking<Unit> {
        profiles.putProfile(ProfileEntity("anna", "Anna", 2, createdAt = 10, updatedAt = 10))
        profiles.putProfile(ProfileEntity("zoe", "Zoé", 3, createdAt = 20, updatedAt = 20))
        for (id in listOf("anna", "zoe")) {
            dao.putProgress(ProgressEntity(id, "e1", 754, 3600, updatedAt = 100))
            dao.putFavorite(id, "s1", at = 100)
            dao.putDismissal(id, "s2", "e9", at = 100)
            profiles.putSettings(ProfileSettingsEntity(id, true, "FRENCH", "LARGE", "SEMI", null, 100))
        }

        profiles.deleteProfile("anna", at = 900)

        assertThat(profiles.profiles().first { it.id == "anna" })
            .isEqualTo(ProfileEntity("anna", "Anna", 2, createdAt = 10, updatedAt = 900, deletedAt = 900))
        assertThat(row("SELECT COUNT(*) FROM progress WHERE profileId = 'anna'")).containsExactly(0L)
        assertThat(row("SELECT COUNT(*) FROM favorites WHERE profileId = 'anna'")).containsExactly(0L)
        assertThat(row("SELECT COUNT(*) FROM up_next_dismissals WHERE profileId = 'anna'")).containsExactly(0L)
        assertThat(profiles.settings("anna")).isNull()
        assertThat(dao.progress("zoe", "e1")).isNotNull()
        assertThat(dao.favoriteIds("zoe")).containsExactly("s1")
        assertThat(dao.dismissals("zoe")).containsExactly("s2", "e9")
        assertThat(profiles.settings("zoe")).isNotNull()
    }

    @Test
    fun `profile settings round-trip`() = runBlocking<Unit> {
        val settings = ProfileSettingsEntity("anna", false, "HEARING_IMPAIRED", "XLARGE", "OUTLINE", "ORIGINAL", 100)

        profiles.putSettings(settings)

        assertThat(profiles.settings("anna")).isEqualTo(settings)
        assertThat(profiles.settings("zoe")).isNull()
    }

    @Test
    fun `the household's Programmes are its pins and what it watched since`() = runBlocking<Unit> {
        dao.putFavorite("anna", "pinned", at = 100)
        dao.putFavorite("leo", "unpinned", at = 100)
        dao.removeFavorite("leo", "unpinned", at = 200)
        dao.putProgress(ProgressEntity("leo", "e1", 754, 3600, updatedAt = 900, showId = "watched"))
        dao.putProgress(ProgressEntity("leo", "e2", 754, 3600, updatedAt = 400, showId = "long ago"))

        assertThat(dao.householdShowIds(since = 500)).containsExactly("pinned", "watched")
    }

    @Test
    fun `a Programme added to a listing keeps its Genres and never replaces a listed one`() = runBlocking<Unit> {
        dao.putListing("arte", listOf(show("a", "A")), at = 100)

        dao.addShow("arte", show("b", "B", com.replaybox.core.model.Genre.CONCERTS_AND_SHOWS), at = 200)
        dao.addShow("arte", show("a", "Autre", com.replaybox.core.model.Genre.MOVIES), at = 200)

        assertThat(dao.shows("arte").associate { it.title to it.genres })
            .containsExactly("A", emptySet<Any>(), "B", setOf(com.replaybox.core.model.Genre.CONCERTS_AND_SHOWS))
        assertThat(dao.listingAt("arte")).isEqualTo(100)
    }

    @Test
    fun `a listing cached with a Genre this version does not know still loads`() = runBlocking<Unit> {
        dao.putListing("tf1", listOf(show("a", "A", com.replaybox.core.model.Genre.SERIES)), at = 100)
        db.openHelper.writableDatabase.execSQL("INSERT INTO genre_map (showId, genre) VALUES ('a', 'FROM_THE_FUTURE')")

        assertThat(dao.shows("tf1").single().genres).containsExactly(com.replaybox.core.model.Genre.SERIES)
    }
}
