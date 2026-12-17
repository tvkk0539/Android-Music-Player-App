package com.example.data.vault

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.BuildConfig
import java.io.File
import java.util.UUID

/**
 * Physically separate, portable Lifetime Vault SQLite database (`purebit_vault.db`).
 *
 * Completely isolated from `purebit_library.db` so it can be cleanly WAL-checkpointed,
 * backed up to Google Drive / SAF, and restored on any device without touching the local
 * discovery scan index.
 */
@Database(
    entities = [
        VaultTrackEntity::class,
        VaultPlaylistEntity::class,
        VaultPlaylistTrackCrossRef::class,
        VaultMetaEntity::class,
        VaultPlaybackHistoryEntity::class
    ],
    version = 4,
    exportSchema = false
)
abstract class PureBitVaultDatabase : RoomDatabase() {
    abstract fun vaultTrackDao(): VaultTrackDao
    abstract fun vaultPlaylistDao(): VaultPlaylistDao
    abstract fun vaultMetaDao(): VaultMetaDao
    abstract fun vaultHistoryDao(): VaultHistoryDao

    companion object {
        const val DB_NAME = "purebit_vault.db"
        const val SCHEMA_TAG = "purebit_vault_v4"

        /**
         * Non-destructive upgrade from v1 → v2.
         * Preserves 100% of curated Vault tracks, playlists, favorites, and restored v1 backup
         * files while adding the portable `composer` metadata column.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `vault_tracks` ADD COLUMN `composer` TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    "INSERT OR REPLACE INTO `vault_meta` (`key`, `value`) VALUES ('schema_tag', ?)",
                    arrayOf("purebit_vault_v2")
                )
            }
        }

        /**
         * Non-destructive upgrade from v2 → v3.
         * Preserves 100% of curated Vault tracks, playlists, favorites, and restored v1/v2 backup
         * files while creating the portable `vault_playback_history` table (200-entry rolling cap).
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `vault_playback_history` (
                        `vault_track_id` TEXT NOT NULL,
                        `played_at` INTEGER NOT NULL,
                        `play_count` INTEGER NOT NULL,
                        `delivery_mode` TEXT NOT NULL,
                        PRIMARY KEY(`vault_track_id`),
                        FOREIGN KEY(`vault_track_id`) REFERENCES `vault_tracks`(`vault_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_vault_playback_history_played_at` ON `vault_playback_history` (`played_at`)"
                )
                db.execSQL(
                    "INSERT OR REPLACE INTO `vault_meta` (`key`, `value`) VALUES ('schema_tag', ?)",
                    arrayOf("purebit_vault_v3")
                )
            }
        }

        /**
         * Non-destructive upgrade from v3 → v4.
         * Preserves 100% of curated Vault tracks, playlists, favorites, and portable history while
         * adding zero-path ReplayGain loudness & provenance columns (`rg_*`, `rg_source`) so
         * purebit_vault.db retains PureBit R128 / server / file loudness metadata across backups.
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `vault_tracks` ADD COLUMN `rg_track_gain` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `vault_tracks` ADD COLUMN `rg_track_peak` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `vault_tracks` ADD COLUMN `rg_album_gain` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `vault_tracks` ADD COLUMN `rg_album_peak` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `vault_tracks` ADD COLUMN `rg_source` TEXT NOT NULL DEFAULT 'NONE'")
                db.execSQL(
                    "INSERT OR REPLACE INTO `vault_meta` (`key`, `value`) VALUES ('schema_tag', ?)",
                    arrayOf(SCHEMA_TAG)
                )
            }
        }

        @Volatile
        private var INSTANCE: PureBitVaultDatabase? = null

        fun getDatabaseFile(context: Context): File =
            context.applicationContext.getDatabasePath(DB_NAME)

        fun getInstance(context: Context): PureBitVaultDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: buildDatabase(context.applicationContext).also { INSTANCE = it }
            }
        }

        /**
         * Safely closes and clears the singleton so atomic backup restore (Phase 4/5)
         * can swap `purebit_vault.db` on disk and reopen a fresh handle cleanly.
         */
        fun closeAndReset() {
            synchronized(this) {
                INSTANCE?.let { db ->
                    if (db.isOpen) {
                        db.close()
                    }
                }
                INSTANCE = null
            }
        }

        private fun buildDatabase(appContext: Context): PureBitVaultDatabase {
            return Room.databaseBuilder(
                appContext,
                PureBitVaultDatabase::class.java,
                DB_NAME
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .addCallback(object : Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        super.onCreate(db)
                        val now = System.currentTimeMillis().toString()
                        val vaultUuid = UUID.randomUUID().toString()
                        db.execSQL(
                            "INSERT OR REPLACE INTO vault_meta (`key`, `value`) VALUES ('schema_tag', ?)",
                            arrayOf(SCHEMA_TAG)
                        )
                        db.execSQL(
                            "INSERT OR REPLACE INTO vault_meta (`key`, `value`) VALUES ('vault_uuid', ?)",
                            arrayOf(vaultUuid)
                        )
                        db.execSQL(
                            "INSERT OR REPLACE INTO vault_meta (`key`, `value`) VALUES ('created_at', ?)",
                            arrayOf(now)
                        )
                        db.execSQL(
                            "INSERT OR REPLACE INTO vault_meta (`key`, `value`) VALUES ('last_modified_ms', ?)",
                            arrayOf(now)
                        )
                        db.execSQL(
                            "INSERT OR REPLACE INTO vault_meta (`key`, `value`) VALUES ('app_version', ?)",
                            arrayOf(BuildConfig.VERSION_NAME)
                        )
                    }
                })
                .build()
        }
    }
}
