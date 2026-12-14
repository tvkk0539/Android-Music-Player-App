package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        MediaSourceEntity::class,
        TrackEntity::class,
        DownloadEntity::class,
        PlaylistEntity::class,
        PlaylistTrackCrossRef::class,
        PlaybackSessionEntity::class,
        PlaybackQueueItemEntity::class,
        VaultTrackLinkEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class PureBitDatabase : RoomDatabase() {
    abstract fun mediaSourceDao(): MediaSourceDao
    abstract fun trackDao(): TrackDao
    abstract fun downloadDao(): DownloadDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun playbackSessionDao(): PlaybackSessionDao
    abstract fun vaultLinkDao(): VaultLinkDao

    companion object {
        @Volatile
        private var INSTANCE: PureBitDatabase? = null

        /**
         * Non-destructive upgrade from v1 → v2.
         * Preserves 100% of existing sources, tracks, downloads, playlists, and playback session,
         * while creating the device-local `vault_track_links` bridge table.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `vault_track_links` (
                        `vault_track_id` TEXT NOT NULL,
                        `local_track_id` TEXT,
                        `match_status` TEXT NOT NULL,
                        `match_tier` TEXT NOT NULL,
                        `confidence` INTEGER NOT NULL,
                        `candidate_track_id` TEXT,
                        `candidate_confidence` INTEGER NOT NULL,
                        `match_reason` TEXT NOT NULL,
                        `is_manual_pin` INTEGER NOT NULL,
                        `linked_at` INTEGER NOT NULL,
                        PRIMARY KEY(`vault_track_id`),
                        FOREIGN KEY(`local_track_id`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL,
                        FOREIGN KEY(`candidate_track_id`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_vault_track_links_local_track_id` ON `vault_track_links` (`local_track_id`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_vault_track_links_candidate_track_id` ON `vault_track_links` (`candidate_track_id`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_vault_track_links_match_status` ON `vault_track_links` (`match_status`)"
                )
            }
        }

        /**
         * Non-destructive upgrade from v2 → v3.
         * Adds `composer` metadata column to `tracks` while preserving 100% of existing rows.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `composer` TEXT NOT NULL DEFAULT ''")
            }
        }

        fun getInstance(context: Context): PureBitDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    PureBitDatabase::class.java,
                    "purebit_library.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}

