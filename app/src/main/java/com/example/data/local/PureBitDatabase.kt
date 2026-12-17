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
        VaultTrackLinkEntity::class,
        PlaybackHistoryEntity::class
    ],
    version = 5,
    exportSchema = false
)
abstract class PureBitDatabase : RoomDatabase() {
    abstract fun mediaSourceDao(): MediaSourceDao
    abstract fun trackDao(): TrackDao
    abstract fun downloadDao(): DownloadDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun playbackSessionDao(): PlaybackSessionDao
    abstract fun vaultLinkDao(): VaultLinkDao
    abstract fun playbackHistoryDao(): PlaybackHistoryDao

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

        /**
         * Non-destructive upgrade from v3 → v4.
         * Adds 11 nullable ReplayGain & Neon Archive acoustic forensics columns to `tracks`
         * while preserving 100% of existing sources, tracks, downloads, playlists, sessions, and Vault links.
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `rg_track_gain` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `rg_track_peak` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `rg_album_gain` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `rg_album_peak` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `forensics_mastering_grade` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `forensics_dr_score` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `forensics_lufs` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `forensics_true_peak_dbtp` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `forensics_transcode_verdict` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `forensics_authenticity_badge` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `forensics_nyquist_khz` REAL DEFAULT NULL")
            }
        }

        /**
         * Non-destructive upgrade from v4 → v5.
         * Adds `forensics_quality_badge` to `tracks` and creates the 200-entry `playback_history`
         * table with zero loss of existing sources, tracks, downloads, playlists, or Vault links.
         */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `forensics_quality_badge` TEXT DEFAULT NULL")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `playback_history` (
                        `history_key` TEXT NOT NULL,
                        `track_id` TEXT,
                        `source_id` TEXT NOT NULL,
                        `source_type` TEXT NOT NULL,
                        `played_at` INTEGER NOT NULL,
                        `play_count` INTEGER NOT NULL,
                        `title` TEXT NOT NULL,
                        `artist` TEXT NOT NULL,
                        `album` TEXT NOT NULL,
                        `artwork_path` TEXT,
                        `codec` TEXT NOT NULL,
                        `sample_rate_hz` INTEGER NOT NULL,
                        `bit_depth` INTEGER NOT NULL,
                        `bitrate_kbps` INTEGER NOT NULL,
                        `duration_ms` INTEGER NOT NULL,
                        `is_lossless` INTEGER NOT NULL,
                        `is_hi_res` INTEGER NOT NULL,
                        PRIMARY KEY(`history_key`),
                        FOREIGN KEY(`track_id`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_playback_history_track_id` ON `playback_history` (`track_id`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_playback_history_played_at` ON `playback_history` (`played_at`)"
                )
            }
        }

        fun getInstance(context: Context): PureBitDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    PureBitDatabase::class.java,
                    "purebit_library.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                    .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}

