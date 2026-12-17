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
    version = 7,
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

        /**
         * Non-destructive upgrade from v5 → v6.
         * Adds `rg_source` provenance and `rg_analyzed_at` timestamp to `tracks`, and backfills
         * provenance cleanly for any pre-existing server or embedded ReplayGain rows.
         */
        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `rg_source` TEXT NOT NULL DEFAULT 'NONE'")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `rg_analyzed_at` INTEGER DEFAULT NULL")
                db.execSQL(
                    """
                    UPDATE `tracks`
                    SET `rg_source` = 'OPENSUBSONIC_SERVER'
                    WHERE (`rg_track_gain` IS NOT NULL OR `rg_track_peak` IS NOT NULL OR `rg_album_gain` IS NOT NULL OR `rg_album_peak` IS NOT NULL)
                      AND `source_type` = 'CLOUD'
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    UPDATE `tracks`
                    SET `rg_source` = 'EMBEDDED_TAG'
                    WHERE (`rg_track_gain` IS NOT NULL OR `rg_track_peak` IS NOT NULL OR `rg_album_gain` IS NOT NULL OR `rg_album_peak` IS NOT NULL)
                      AND `source_type` != 'CLOUD'
                    """.trimIndent()
                )
            }
        }

        /**
         * Non-destructive upgrade from v6 → v7.
         * Adds 12 source-isolated ReplayGain identity columns (`embedded_rg_*`, `server_rg_*`,
         * `r128_rg_*`) on `tracks` and backfills existing v6 ReplayGain rows into their matching
         * source slot while preserving 100% of existing tracks, forensics telemetry, and Vault links.
         */
        val MIGRATION_6_7: Migration = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `embedded_rg_track_gain` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `embedded_rg_track_peak` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `embedded_rg_album_gain` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `embedded_rg_album_peak` REAL DEFAULT NULL")

                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `server_rg_track_gain` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `server_rg_track_peak` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `server_rg_album_gain` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `server_rg_album_peak` REAL DEFAULT NULL")

                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `r128_rg_track_gain` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `r128_rg_track_peak` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `r128_rg_album_gain` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `r128_rg_album_peak` REAL DEFAULT NULL")

                db.execSQL(
                    """
                    UPDATE `tracks`
                    SET `embedded_rg_track_gain` = `rg_track_gain`,
                        `embedded_rg_track_peak` = `rg_track_peak`,
                        `embedded_rg_album_gain` = `rg_album_gain`,
                        `embedded_rg_album_peak` = `rg_album_peak`
                    WHERE `rg_source` = 'EMBEDDED_TAG'
                       OR (`rg_source` = 'NONE' AND `source_type` != 'CLOUD'
                           AND (`rg_track_gain` IS NOT NULL OR `rg_track_peak` IS NOT NULL OR `rg_album_gain` IS NOT NULL OR `rg_album_peak` IS NOT NULL))
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    UPDATE `tracks`
                    SET `server_rg_track_gain` = `rg_track_gain`,
                        `server_rg_track_peak` = `rg_track_peak`,
                        `server_rg_album_gain` = `rg_album_gain`,
                        `server_rg_album_peak` = `rg_album_peak`
                    WHERE `rg_source` = 'OPENSUBSONIC_SERVER'
                       OR (`rg_source` = 'NONE' AND `source_type` = 'CLOUD'
                           AND (`rg_track_gain` IS NOT NULL OR `rg_track_peak` IS NOT NULL OR `rg_album_gain` IS NOT NULL OR `rg_album_peak` IS NOT NULL))
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    UPDATE `tracks`
                    SET `r128_rg_track_gain` = `rg_track_gain`,
                        `r128_rg_track_peak` = `rg_track_peak`,
                        `r128_rg_album_gain` = `rg_album_gain`,
                        `r128_rg_album_peak` = `rg_album_peak`
                    WHERE `rg_source` = 'PUREBIT_R128_ENGINE'
                    """.trimIndent()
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
                    .addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7
                    )
                    .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}

