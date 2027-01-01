package com.replaybox.core.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.replaybox.core.profile.Profiles
import kotlin.random.Random

@Database(
    entities = [
        ShowEntity::class,
        GenreMapEntity::class,
        ListingEntity::class,
        SeasonEntity::class,
        EpisodeEntity::class,
        ProgramMetaEntity::class,
        ProgressEntity::class,
        FavoriteEntity::class,
        UpNextDismissalEntity::class,
        ProfileEntity::class,
        ProfileSettingsEntity::class,
        ProfileRegionEntity::class,
    ],
    version = 9,
    exportSchema = true,
)
abstract class ReplayboxDatabase : RoomDatabase() {
    abstract fun rawDao(): RoomRawDao

    companion object {
        /**
         * v1 → v2: Home backdrop art on shows, Programme context on progress,
         * listings marked stale so they refetch with their backdrops.
         * Additive only, so Progression and Favoris survive the update — a
         * destructive fallback would wipe the household's evening state.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE shows ADD COLUMN backdropUrl TEXT")
                db.execSQL("ALTER TABLE progress ADD COLUMN showId TEXT")
                db.execSQL("ALTER TABLE progress ADD COLUMN showTitle TEXT")
                db.execSQL("ALTER TABLE progress ADD COLUMN episodeTitle TEXT")
                db.execSQL("ALTER TABLE progress ADD COLUMN thumbnailUrl TEXT")
                // Cached listings predate backdropUrl: drop their freshness so
                // the next startup refetches them (the shows stay served meanwhile).
                db.execSQL("DELETE FROM listings")
            }
        }

        /**
         * v2 → v3: first-seen order of each Programme, so the Home rails stop
         * reshuffling with the Chaînes' editorial order. Existing rows keep
         * their current listing order as their first-seen rank.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE shows ADD COLUMN firstSeenAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE shows ADD COLUMN firstSeenRank INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE shows SET firstSeenRank = rowid")
            }
        }

        /**
         * v3 → v4: recent Épisode count of each Programme (search ranking of
         * the Index). Listings are marked stale so the next startup refetches
         * them with the count; the shows stay served meanwhile.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE shows ADD COLUMN recentEpisodeCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("DELETE FROM listings")
            }
        }

        /**
         * v4 → v5: freshness instants of each Épisode (broadcast, publication, end of
         * availability; epoch millis, nullable). The Seasons/Épisodes freshness markers are
         * cleared so cached Épisodes refetch with them; the rows stay served meanwhile.
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE episodes ADD COLUMN broadcastAt INTEGER")
                db.execSQL("ALTER TABLE episodes ADD COLUMN publishedAt INTEGER")
                db.execSQL("ALTER TABLE episodes ADD COLUMN availableUntil INTEGER")
                db.execSQL("DELETE FROM programs")
            }
        }

        /**
         * v5 → v6: Épisode number (play order of a numbered Saison) and the « À suivre »
         * dismissals. The Seasons/Épisodes freshness markers are cleared so cached Épisodes
         * refetch with their number; the rows stay served meanwhile.
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE episodes ADD COLUMN number INTEGER")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `up_next_dismissals` " +
                        "(`showId` TEXT NOT NULL, `episodeId` TEXT NOT NULL, PRIMARY KEY(`showId`))",
                )
                db.execSQL("DELETE FROM programs")
            }
        }

        /**
         * v6 → v7: recency of each Programme (Show.recencyAt, the « Tout voir » order).
         * Listings are marked stale so the next startup refetches them with it; the shows
         * stay served meanwhile and keep their first-seen order.
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE shows ADD COLUMN recencyAt INTEGER")
                db.execSQL("DELETE FROM listings")
            }
        }

        /**
         * v7 → v8: Profiles (1.1.0). Today's data becomes the « Foyer » Profile, whose id is the
         * same on every device ([Profiles.FOYER_ID]) so the Sync merges households without a
         * duplicate; its avatar colour is drawn at random. Progress, pins and « À suivre »
         * dismissals gain their Profile (composite keys), a modification date and a deletion
         * trace, so the Sync (1.1.1) never migrates them again. « Foyer » is pristine
         * (updatedAt [Profiles.PRISTINE_AT]): an upgrade never beats a rename made elsewhere. Each table is rebuilt once
         * (SQLite cannot change a primary key in place); every row moves to « Foyer »: a pin's
         * date is its pin date, a dismissal's the migration instant. Nothing is lost.
         */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val now = System.currentTimeMillis()
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `profiles` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                        "`colorIndex` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                        "`deletedAt` INTEGER, PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `profile_settings` (`profileId` TEXT NOT NULL, " +
                        "`subtitlesOn` INTEGER NOT NULL, `subtitleKind` TEXT NOT NULL, `subtitleSize` TEXT NOT NULL, " +
                        "`subtitleBackground` TEXT NOT NULL, `audio` TEXT, `updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`profileId`))",
                )
                db.execSQL(
                    "INSERT INTO profiles (id, name, colorIndex, createdAt, updatedAt, deletedAt) VALUES (?, ?, ?, ?, ?, NULL)",
                    arrayOf<Any?>(
                        Profiles.FOYER_ID, Profiles.DEFAULT_NAME, Random.nextInt(Profiles.COLOR_COUNT), now, Profiles.PRISTINE_AT,
                    ),
                )

                db.execSQL(
                    "CREATE TABLE `progress_v8` (`profileId` TEXT NOT NULL, `episodeId` TEXT NOT NULL, " +
                        "`positionSeconds` INTEGER NOT NULL, `durationSeconds` INTEGER, `updatedAt` INTEGER NOT NULL, " +
                        "`showId` TEXT, `showTitle` TEXT, `episodeTitle` TEXT, `thumbnailUrl` TEXT, `deletedAt` INTEGER, " +
                        "PRIMARY KEY(`profileId`, `episodeId`))",
                )
                db.execSQL(
                    "INSERT INTO progress_v8 (profileId, episodeId, positionSeconds, durationSeconds, updatedAt, " +
                        "showId, showTitle, episodeTitle, thumbnailUrl, deletedAt) " +
                        "SELECT ?, episodeId, positionSeconds, durationSeconds, updatedAt, " +
                        "showId, showTitle, episodeTitle, thumbnailUrl, NULL FROM progress",
                    arrayOf<Any?>(Profiles.FOYER_ID),
                )
                db.execSQL("DROP TABLE progress")
                db.execSQL("ALTER TABLE progress_v8 RENAME TO progress")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_progress_profileId_showId` ON `progress` (`profileId`, `showId`)")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_progress_profileId_updatedAt` ON `progress` (`profileId`, `updatedAt`)",
                )

                db.execSQL(
                    "CREATE TABLE `favorites_v8` (`profileId` TEXT NOT NULL, `showId` TEXT NOT NULL, " +
                        "`addedAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `deletedAt` INTEGER, " +
                        "PRIMARY KEY(`profileId`, `showId`))",
                )
                db.execSQL(
                    "INSERT INTO favorites_v8 (profileId, showId, addedAt, updatedAt, deletedAt) " +
                        "SELECT ?, showId, addedAt, addedAt, NULL FROM favorites",
                    arrayOf<Any?>(Profiles.FOYER_ID),
                )
                db.execSQL("DROP TABLE favorites")
                db.execSQL("ALTER TABLE favorites_v8 RENAME TO favorites")

                db.execSQL(
                    "CREATE TABLE `up_next_dismissals_v8` (`profileId` TEXT NOT NULL, `showId` TEXT NOT NULL, " +
                        "`episodeId` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `deletedAt` INTEGER, " +
                        "PRIMARY KEY(`profileId`, `showId`))",
                )
                db.execSQL(
                    "INSERT INTO up_next_dismissals_v8 (profileId, showId, episodeId, updatedAt, deletedAt) " +
                        "SELECT ?, showId, episodeId, ?, NULL FROM up_next_dismissals",
                    arrayOf<Any?>(Profiles.FOYER_ID, now),
                )
                db.execSQL("DROP TABLE up_next_dismissals")
                db.execSQL("ALTER TABLE up_next_dismissals_v8 RENAME TO up_next_dismissals")
            }
        }

        /** v8 → v9: « Ma région » and « Mon territoire » (1.6.0). A new table alone: no row is touched. */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `profile_regions` (`profileId` TEXT NOT NULL, `region` TEXT, " +
                        "`territory` TEXT, `regionAt` INTEGER NOT NULL, `territoryAt` INTEGER NOT NULL, PRIMARY KEY(`profileId`))",
                )
            }
        }

        /** Every migration, oldest first ([open] registers them all). */
        val MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8,
            MIGRATION_8_9,
        )

        /**
         * The app's database, as the app opens it: MigrationTest goes through here too. No
         * destructive fallback: a missing migration must fail in that test, never empty the
         * household's Profils, Progression and Favoris.
         */
        fun open(context: Context, name: String = "replaybox.db"): ReplayboxDatabase =
            Room.databaseBuilder(context, ReplayboxDatabase::class.java, name)
                .addMigrations(*MIGRATIONS)
                // The Bbox reports ro.config.low_ram, so Room's AUTOMATIC mode picks a rollback
                // journal there and every listing write blocked Home's reads for seconds at
                // launch. WAL lets the cached Home read while a refresh writes.
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .build()
    }
}
