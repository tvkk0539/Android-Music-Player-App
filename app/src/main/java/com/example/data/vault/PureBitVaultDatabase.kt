package com.example.data.vault

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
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
        VaultMetaEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class PureBitVaultDatabase : RoomDatabase() {
    abstract fun vaultTrackDao(): VaultTrackDao
    abstract fun vaultPlaylistDao(): VaultPlaylistDao
    abstract fun vaultMetaDao(): VaultMetaDao

    companion object {
        const val DB_NAME = "purebit_vault.db"
        const val SCHEMA_TAG = "purebit_vault_v1"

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
