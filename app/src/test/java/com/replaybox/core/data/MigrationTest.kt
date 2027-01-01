package com.replaybox.core.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.profile.Profiles
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Room migrations on a real SQLite (Robolectric), checked against the exported schemas
 * (app/schemas): the household's Progression, pins and « À suivre » dismissals survive
 * every update and land in the « Foyer » Profile.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        ReplayboxDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    private val db = "migration-test.db"
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `v7 to v8 moves every row to the Foyer profile`() {
        helper.createDatabase(db, 7).use { v7 ->
            v7.execSQL(
                "INSERT INTO progress (episodeId, positionSeconds, durationSeconds, updatedAt, showId, showTitle, " +
                    "episodeTitle, thumbnailUrl) VALUES ('e1', 754, 3600, 1000, 's1', 'Koh-Lanta', 'Épisode 3', 'https://t/1.jpg')",
            )
            v7.execSQL(
                "INSERT INTO progress (episodeId, positionSeconds, durationSeconds, updatedAt) VALUES ('legacy', 120, NULL, 900)",
            )
            v7.execSQL("INSERT INTO favorites (showId, addedAt) VALUES ('s1', 500)")
            v7.execSQL("INSERT INTO favorites (showId, addedAt) VALUES ('s2', 700)")
            v7.execSQL("INSERT INTO up_next_dismissals (showId, episodeId) VALUES ('s2', 'e9')")
        }

        val before = System.currentTimeMillis()
        val v8 = helper.runMigrationsAndValidate(db, 8, true, ReplayboxDatabase.MIGRATION_7_8)
        val after = System.currentTimeMillis()

        v8.query("SELECT id, name, colorIndex, createdAt, updatedAt, deletedAt FROM profiles").use { c ->
            assertThat(c.count).isEqualTo(1)
            c.moveToFirst()
            assertThat(c.getString(0)).isEqualTo(Profiles.FOYER_ID)
            assertThat(c.getString(1)).isEqualTo("Foyer")
            assertThat(c.getInt(2)).isIn(0 until Profiles.COLOR_COUNT)
            assertThat(c.getLong(3)).isIn(before..after)
            // Pristine: a later upgrade on another device never beats a real edit of « Foyer ».
            assertThat(c.getLong(4)).isEqualTo(Profiles.PRISTINE_AT)
            assertThat(c.isNull(5)).isTrue()
        }
        assertThat(v8.rows("SELECT profileId, episodeId, positionSeconds, durationSeconds, updatedAt, showId, showTitle, episodeTitle, thumbnailUrl, deletedAt FROM progress ORDER BY episodeId"))
            .containsExactly(
                listOf("foyer", "e1", 754L, 3600L, 1000L, "s1", "Koh-Lanta", "Épisode 3", "https://t/1.jpg", null),
                listOf("foyer", "legacy", 120L, null, 900L, null, null, null, null, null),
            ).inOrder()
        assertThat(v8.rows("SELECT profileId, showId, addedAt, updatedAt, deletedAt FROM favorites ORDER BY showId"))
            .containsExactly(
                listOf("foyer", "s1", 500L, 500L, null),
                listOf("foyer", "s2", 700L, 700L, null),
            ).inOrder()
        val dismissals = v8.rows("SELECT profileId, showId, episodeId, updatedAt, deletedAt FROM up_next_dismissals")
        assertThat(dismissals).hasSize(1)
        assertThat(dismissals[0].take(3)).containsExactly("foyer", "s2", "e9").inOrder()
        assertThat(dismissals[0][3] as Long).isIn(before..after)
        assertThat(dismissals[0][4]).isNull()
        assertThat(v8.rows("SELECT * FROM profile_settings")).isEmpty()
        v8.close()
    }

    @Test
    fun `v8 to v9 adds the regions and keeps every row`() {
        helper.createDatabase(db, 8).use { v8 ->
            v8.execSQL("INSERT INTO profiles (id, name, colorIndex, createdAt, updatedAt) VALUES ('foyer', 'Foyer', 2, 10, 20)")
            v8.execSQL("INSERT INTO progress (profileId, episodeId, positionSeconds, updatedAt) VALUES ('foyer', 'e1', 754, 1000)")
            v8.execSQL("INSERT INTO favorites (profileId, showId, addedAt, updatedAt) VALUES ('foyer', 's1', 500, 500)")
            v8.execSQL(
                "INSERT INTO profile_settings (profileId, subtitlesOn, subtitleKind, subtitleSize, subtitleBackground, updatedAt) " +
                    "VALUES ('foyer', 1, 'FRENCH', 'LARGE', 'SEMI', 30)",
            )
        }

        val v9 = helper.runMigrationsAndValidate(db, 9, true, *ReplayboxDatabase.MIGRATIONS)

        assertThat(v9.rows("SELECT id, name, colorIndex, createdAt, updatedAt FROM profiles"))
            .containsExactly(listOf("foyer", "Foyer", 2L, 10L, 20L))
        assertThat(v9.rows("SELECT profileId, episodeId, positionSeconds, updatedAt FROM progress"))
            .containsExactly(listOf("foyer", "e1", 754L, 1000L))
        assertThat(v9.rows("SELECT profileId, showId, addedAt FROM favorites")).containsExactly(listOf("foyer", "s1", 500L))
        assertThat(v9.rows("SELECT profileId, subtitleSize, updatedAt FROM profile_settings"))
            .containsExactly(listOf("foyer", "LARGE", 30L))
        assertThat(v9.rows("SELECT * FROM profile_regions")).isEmpty()
        v9.close()
    }

    @Test
    fun `the migrated database opens in Room and reads as the Foyer profile`() {
        helper.createDatabase(db, 7).use { v7 ->
            v7.execSQL(
                "INSERT INTO progress (episodeId, positionSeconds, durationSeconds, updatedAt, showId) " +
                    "VALUES ('e1', 754, 3600, 1000, 's1')",
            )
            v7.execSQL("INSERT INTO favorites (showId, addedAt) VALUES ('s1', 500)")
            v7.execSQL("INSERT INTO up_next_dismissals (showId, episodeId) VALUES ('s2', 'e9')")
        }
        val room = ReplayboxDatabase.open(context, db)
        try {
            val dao = RoomCatalogDao(room, room.rawDao())
            runBlocking {
                assertThat(dao.progress(Profiles.FOYER_ID, "e1")?.positionSeconds).isEqualTo(754)
                assertThat(dao.favoriteIds(Profiles.FOYER_ID)).containsExactly("s1")
                assertThat(dao.dismissals(Profiles.FOYER_ID)).containsExactly("s2", "e9")
                assertThat(dao.progress("someone-else", "e1")).isNull()
            }
        } finally {
            room.close()
        }
    }

    @Test
    fun `every migration from v1 chains to the current schema`() {
        createV1()

        val current = helper.runMigrationsAndValidate(db, 9, true, *ReplayboxDatabase.MIGRATIONS)

        assertThat(current.rows("SELECT profileId, episodeId, positionSeconds, showId, deletedAt FROM progress"))
            .containsExactly(listOf("foyer", "e1", 754L, null, null))
        assertThat(current.rows("SELECT profileId, showId, updatedAt FROM favorites"))
            .containsExactly(listOf("foyer", "s1", 500L))
        assertThat(current.rows("SELECT id FROM profiles")).containsExactly(listOf("foyer"))
        current.close()
    }

    /**
     * The guard of every later schema: nothing is erased on a missing migration, so the app would
     * crash at startup instead. Opened as the app does, at the version the code declares: a new
     * version without its migration, or a migration left out of MIGRATIONS, fails here.
     */
    @Test
    fun `the app opens the oldest database and keeps its rows`() {
        createV1()
        val room = ReplayboxDatabase.open(context, db)
        try {
            val dao = RoomCatalogDao(room, room.rawDao())
            runBlocking {
                assertThat(dao.progress(Profiles.FOYER_ID, "e1")?.positionSeconds).isEqualTo(754)
                assertThat(dao.favoriteIds(Profiles.FOYER_ID)).containsExactly("s1")
            }
        } finally {
            room.close()
        }
    }

    @Test
    fun `a database newer than the app is refused, never erased`() {
        val newer = 1_000
        helper.createDatabase(db, 9).use { v9 ->
            v9.execSQL("INSERT INTO profiles (id, name, colorIndex, createdAt, updatedAt) VALUES ('foyer', 'Foyer', 2, 10, 20)")
            v9.execSQL("INSERT INTO progress (profileId, episodeId, positionSeconds, updatedAt) VALUES ('foyer', 'e1', 754, 1000)")
            v9.execSQL("INSERT INTO favorites (profileId, showId, addedAt, updatedAt) VALUES ('foyer', 's1', 500, 500)")
            v9.version = newer
        }

        val room = ReplayboxDatabase.open(context, db)
        try {
            assertThrows(IllegalStateException::class.java) { room.openHelper.writableDatabase }
        } finally {
            room.close()
        }

        SQLiteDatabase.openDatabase(context.getDatabasePath(db).path, null, SQLiteDatabase.OPEN_READONLY).use { kept ->
            assertThat(kept.version).isEqualTo(newer)
            for (table in listOf("profiles", "progress", "favorites")) {
                kept.rawQuery("SELECT COUNT(*) FROM $table", null).use { c ->
                    c.moveToFirst()
                    assertThat(c.getInt(0)).isEqualTo(1)
                }
            }
        }
    }

    /** v1 was never exported: rebuilt from the v1 entities (commit fcd6e13). */
    private fun createV1() {
        val path = context.getDatabasePath(db)
        path.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(path, null).use { v1 ->
            V1_DDL.forEach(v1::execSQL)
            v1.execSQL("INSERT INTO progress (episodeId, positionSeconds, durationSeconds, updatedAt) VALUES ('e1', 754, 3600, 1000)")
            v1.execSQL("INSERT INTO favorites (showId, addedAt) VALUES ('s1', 500)")
            v1.version = 1
        }
    }

    private companion object {
        val V1_DDL = listOf(
            "CREATE TABLE shows (id TEXT NOT NULL, channelId TEXT NOT NULL, title TEXT NOT NULL, posterUrl TEXT, synopsis TEXT, PRIMARY KEY(id))",
            "CREATE TABLE genre_map (showId TEXT NOT NULL, genre TEXT NOT NULL, PRIMARY KEY(showId, genre))",
            "CREATE TABLE listings (channelId TEXT NOT NULL, fetchedAt INTEGER NOT NULL, PRIMARY KEY(channelId))",
            "CREATE TABLE seasons (id TEXT NOT NULL, showId TEXT NOT NULL, number INTEGER, title TEXT NOT NULL, PRIMARY KEY(id))",
            "CREATE TABLE episodes (id TEXT NOT NULL, seasonId TEXT, title TEXT NOT NULL, synopsis TEXT, broadcastDate TEXT, " +
                "durationSeconds INTEGER, thumbnailUrl TEXT, PRIMARY KEY(id))",
            "CREATE TABLE programs (`key` TEXT NOT NULL, fetchedAt INTEGER NOT NULL, PRIMARY KEY(`key`))",
            "CREATE TABLE progress (episodeId TEXT NOT NULL, positionSeconds INTEGER NOT NULL, durationSeconds INTEGER, " +
                "updatedAt INTEGER NOT NULL, PRIMARY KEY(episodeId))",
            "CREATE TABLE favorites (showId TEXT NOT NULL, addedAt INTEGER NOT NULL, PRIMARY KEY(showId))",
        )
    }

    private fun SupportSQLiteDatabase.rows(sql: String): List<List<Any?>> = query(sql).use { c ->
        buildList {
            while (c.moveToNext()) add((0 until c.columnCount).map { c.value(it) })
        }
    }

    private fun Cursor.value(index: Int): Any? = when (getType(index)) {
        Cursor.FIELD_TYPE_NULL -> null
        Cursor.FIELD_TYPE_INTEGER -> getLong(index)
        else -> getString(index)
    }
}
