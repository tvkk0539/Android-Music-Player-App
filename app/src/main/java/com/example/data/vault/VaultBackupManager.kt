package com.example.data.vault

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.OpenableColumns
import com.example.diagnostics.CrashReportManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class VaultExportSnapshot(
    val stagedFile: File,
    val fileSizeBytes: Long,
    val trackCount: Int,
    val albumCount: Int,
    val playlistCount: Int,
    val schemaTag: String,
    val exportedAtMs: Long = System.currentTimeMillis()
)

data class StagedVaultBackup(
    val stagedFile: File,
    val displayName: String,
    val fileSizeBytes: Long,
    val trackCount: Int,
    val albumCount: Int,
    val playlistCount: Int,
    val favoriteCount: Int,
    val schemaTag: String,
    val appVersion: String,
    val lastModifiedMs: Long
)

data class VaultRestoreResult(
    val sourceDisplayName: String,
    val restoredTracks: Int,
    val restoredPlaylists: Int,
    val reconciliation: ReconciliationRunResult
)

/**
 * Atomic SQLite Backup & Restore Engine for `purebit_vault.db`.
 *
 * Guarantees:
 * - Export flushes WAL via `PRAGMA wal_checkpoint(TRUNCATE)` under [VaultRepository.vaultMutex],
 *   copies to staging, and validates `PRAGMA integrity_check == "ok"` before leaving the device.
 * - Restore stages incoming bytes into an isolated temp file, verifies the 16-byte SQLite magic
 *   header, runs `PRAGMA integrity_check`, validates required Vault tables, saves a `.pre_restore.bak`
 *   rollback shield, atomically replaces `purebit_vault.db`, hot-reloads all reactive UIs via
 *   [VaultRepository.notifyDatabaseReplaced], and immediately triggers [VaultReconciliationEngine.reconcileAll].
 */
class VaultBackupManager(
    context: Context,
    private val vaultRepository: VaultRepository,
    private val reconciliationEngine: VaultReconciliationEngine
) {
    private val appContext = context.applicationContext
    private val stagingDir: File
        get() = File(appContext.cacheDir, "vault_backup_staging").apply { mkdirs() }

    fun suggestedBackupFileName(nowMs: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
        return "purebit_vault_$stamp.db"
    }

    fun createCloudRestoreStagingFile(): File =
        File(stagingDir, "cloud_restore_${System.currentTimeMillis()}.db")

    /**
     * Produces a WAL-checkpointed, integrity-verified staging copy of `purebit_vault.db`.
     * Shared by both Phase 4 (SAF export) and Phase 5 (Google Drive cloud backup).
     * Caller is responsible for deleting [VaultExportSnapshot.stagedFile] when done.
     */
    suspend fun createVerifiedExportSnapshot(): Result<VaultExportSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val exportFile = File(stagingDir, "export_${System.currentTimeMillis()}.db")
            try {
                // Step 1 & 2: Acquire Vault write lock, ensure DB exists, flush WAL cleanly, and copy
                vaultRepository.vaultMutex.withLock {
                    // Touch singleton so DB is guaranteed initialized even on a fresh install
                    PureBitVaultDatabase.getInstance(appContext).openHelper.writableDatabase
                    vaultRepository.checkpointWalLocked()

                    val liveFile = PureBitVaultDatabase.getDatabaseFile(appContext)
                    require(liveFile.exists() && liveFile.length() > 0L) {
                        "Vault database file is not initialized yet"
                    }
                    copyFileWithSync(liveFile, exportFile)
                }

                // Step 3: Independently verify the staged file's SQLite integrity outside the write lock
                val inspection = inspectSqliteVaultFile(exportFile, exportFile.name)
                    .getOrElse { throw it }

                CrashReportManager.recordBreadcrumb(
                    "VAULT_BACKUP",
                    "Staged verified export (${inspection.fileSizeBytes} bytes, ${inspection.trackCount} tracks, ${inspection.playlistCount} playlists)"
                )

                VaultExportSnapshot(
                    stagedFile = exportFile,
                    fileSizeBytes = inspection.fileSizeBytes,
                    trackCount = inspection.trackCount,
                    albumCount = inspection.albumCount,
                    playlistCount = inspection.playlistCount,
                    schemaTag = inspection.schemaTag
                )
            } catch (t: Throwable) {
                exportFile.delete()
                throw t
            }
        }
    }

    /**
     * Streams a verified atomic backup of `purebit_vault.db` directly to any Android SAF document URI
     * (Google Drive app, Local Downloads, SD card, USB OTG, or Nextcloud document provider).
     */
    suspend fun exportToDocumentUri(destinationUri: Uri): Result<VaultExportSnapshot> = withContext(Dispatchers.IO) {
        val snapshotResult = createVerifiedExportSnapshot()
        val snapshot = snapshotResult.getOrElse { return@withContext Result.failure(it) }
        try {
            val outStream = runCatching {
                appContext.contentResolver.openOutputStream(destinationUri, "wt")
            }.getOrNull() ?: appContext.contentResolver.openOutputStream(destinationUri)
                ?: error("Could not open selected destination file for writing")

            outStream.use { out ->
                FileInputStream(snapshot.stagedFile).use { input ->
                    input.copyTo(out, bufferSize = 32 * 1024)
                }
                out.flush()
            }

            CrashReportManager.recordBreadcrumb(
                "VAULT_BACKUP",
                "Exported Vault to SAF document (${snapshot.trackCount} tracks, ${snapshot.fileSizeBytes} bytes)"
            )
            Result.success(snapshot)
        } catch (t: Throwable) {
            CrashReportManager.recordBreadcrumb("VAULT_BACKUP", "SAF export failed: ${t.message}")
            Result.failure(t)
        } finally {
            snapshot.stagedFile.delete()
        }
    }

    /**
     * Stage 1 of Restore: Copies bytes from any SAF document URI into an isolated staging file
     * and validates SQLite header, integrity, and Vault schema WITHOUT touching the live database.
     */
    suspend fun stageAndInspectFromUri(sourceUri: Uri): Result<StagedVaultBackup> = withContext(Dispatchers.IO) {
        val displayName = queryDisplayName(sourceUri) ?: "purebit_vault.db"
        val stagedFile = File(stagingDir, "restore_${System.currentTimeMillis()}.db")
        try {
            val input = appContext.contentResolver.openInputStream(sourceUri)
                ?: return@withContext Result.failure(IllegalStateException("Could not open selected backup file"))

            var totalBytes = 0L
            input.use { src ->
                FileOutputStream(stagedFile).use { dst ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val read = src.read(buffer)
                        if (read < 0) break
                        totalBytes += read
                        if (totalBytes > MAX_VAULT_FILE_BYTES) {
                            error("File exceeds 256 MB safety limit — not a PureBit Vault database")
                        }
                        dst.write(buffer, 0, read)
                    }
                    dst.flush()
                    dst.fd.sync()
                }
            }

            stageAndInspectFile(stagedFile, displayName)
        } catch (t: Throwable) {
            stagedFile.delete()
            Result.failure(t)
        }
    }

    /**
     * Reusable file inspector for both Phase 4 (SAF) and Phase 5 (Google Drive downloaded file).
     */
    suspend fun stageAndInspectFile(stagedFile: File, displayName: String): Result<StagedVaultBackup> =
        withContext(Dispatchers.IO) {
            val result = inspectSqliteVaultFile(stagedFile, displayName)
            if (result.isFailure) {
                stagedFile.delete()
            }
            result
        }

    fun discardStagedBackup(staged: StagedVaultBackup?) {
        staged?.stagedFile?.let { file ->
            runCatching { file.delete() }
        }
    }

    /**
     * Stage 2 of Restore: Atomically replaces `purebit_vault.db` with an automatic `.pre_restore.bak`
     * rollback shield, hot-reloads reactive UI flows, and runs full cross-DB reconciliation.
     */
    suspend fun commitStagedRestore(staged: StagedVaultBackup): Result<VaultRestoreResult> =
        withContext(Dispatchers.IO) {
            if (!staged.stagedFile.exists() || !hasValidSqliteMagicHeader(staged.stagedFile)) {
                return@withContext Result.failure(
                    IllegalStateException("Staged Vault backup is no longer available or invalid")
                )
            }

            val liveFile = PureBitVaultDatabase.getDatabaseFile(appContext)
            val rollbackFile = File(liveFile.parentFile, "${PureBitVaultDatabase.DB_NAME}.pre_restore.bak")

            val swapResult = runCatching {
                vaultRepository.vaultMutex.withLock {
                    // Flush & close active Room handle cleanly
                    runCatching { vaultRepository.checkpointWalLocked() }
                    PureBitVaultDatabase.closeAndReset()

                    // Create rollback snapshot of current live Vault
                    val hadExistingVault = liveFile.exists() && liveFile.length() > 0L
                    if (hadExistingVault) {
                        copyFileWithSync(liveFile, rollbackFile)
                    } else {
                        rollbackFile.delete()
                    }

                    try {
                        deleteSidecarFiles(liveFile)
                        liveFile.parentFile?.mkdirs()
                        copyFileWithSync(staged.stagedFile, liveFile)
                        deleteSidecarFiles(liveFile)

                        // Verify Room opens and reads all v3 Vault tables (including migrated v1/v2 history) cleanly
                        val reopened = PureBitVaultDatabase.getInstance(appContext)
                        reopened.vaultTrackDao().getAllVaultTracksOnce()
                        reopened.vaultPlaylistDao().observeVaultPlaylistsWithCounts()
                        reopened.vaultHistoryDao().getHistoryCount()

                        // Trigger reactive UI hot-reload across the whole app
                        vaultRepository.notifyDatabaseReplaced()
                    } catch (swapError: Throwable) {
                        // Rollback immediately to preserve user's previous Vault
                        PureBitVaultDatabase.closeAndReset()
                        deleteSidecarFiles(liveFile)
                        liveFile.delete()
                        if (hadExistingVault && rollbackFile.exists()) {
                            copyFileWithSync(rollbackFile, liveFile)
                        }
                        PureBitVaultDatabase.getInstance(appContext)
                        vaultRepository.notifyDatabaseReplaced()
                        throw IllegalStateException(
                            "Restore aborted and rolled back safely: ${swapError.localizedMessage}",
                            swapError
                        )
                    } finally {
                        staged.stagedFile.delete()
                        rollbackFile.delete()
                    }
                }
            }

            swapResult.onFailure { err ->
                CrashReportManager.recordBreadcrumb("VAULT_RESTORE", "Restore failed: ${err.message}")
                return@withContext Result.failure(err)
            }

            // Immediately link restored Vault tracks against all scattered local/cloud folders on this device
            val reconciliation = reconciliationEngine.reconcileAll(triggerReason = "vault_restore")

            CrashReportManager.recordBreadcrumb(
                "VAULT_RESTORE",
                "Restored '${staged.displayName}': ${staged.trackCount} tracks, ${staged.playlistCount} playlists → matched=${reconciliation.matchedCount}, review=${reconciliation.reviewNeededCount}, missing=${reconciliation.unmatchedCount}"
            )

            Result.success(
                VaultRestoreResult(
                    sourceDisplayName = staged.displayName,
                    restoredTracks = staged.trackCount,
                    restoredPlaylists = staged.playlistCount,
                    reconciliation = reconciliation
                )
            )
        }

    private fun inspectSqliteVaultFile(file: File, displayName: String): Result<StagedVaultBackup> =
        runCatching {
            require(file.exists() && file.length() >= SQLITE_MAGIC_BYTES.size) {
                "Backup file is empty or unreadable"
            }
            require(hasValidSqliteMagicHeader(file)) {
                "Selected file is not a valid SQLite PureBit Vault database"
            }

            val db = SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
            try {
                // 1. Run full SQLite integrity check
                val integrity = db.rawQuery("PRAGMA integrity_check", null).use { c ->
                    if (c.moveToFirst()) c.getString(0) else "unknown"
                }
                require(integrity.equals("ok", ignoreCase = true)) {
                    "Database integrity check failed ($integrity)"
                }

                // 2. Verify required PureBit Vault tables exist
                val tables = HashSet<String>()
                db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                    while (c.moveToNext()) {
                        tables.add(c.getString(0))
                    }
                }
                val required = listOf("vault_tracks", "vault_playlists", "vault_playlist_tracks")
                val missingTables = required.filter { it !in tables }
                require(missingTables.isEmpty()) {
                    "Not a PureBit Lifetime Vault file (missing tables: ${missingTables.joinToString()})"
                }

                // 3. Extract rich preview stats
                val trackCount = querySingleInt(db, "SELECT COUNT(*) FROM vault_tracks")
                val albumCount = querySingleInt(
                    db,
                    "SELECT COUNT(DISTINCT CASE WHEN album = '' THEN 'Single / Unknown Album' ELSE album END) FROM vault_tracks"
                )
                val playlistCount = querySingleInt(db, "SELECT COUNT(*) FROM vault_playlists")
                val favoriteCount = querySingleInt(db, "SELECT COUNT(*) FROM vault_tracks WHERE is_favorite = 1")

                val meta = HashMap<String, String>()
                if ("vault_meta" in tables) {
                    db.rawQuery("SELECT key, value FROM vault_meta", null).use { c ->
                        while (c.moveToNext()) {
                            meta[c.getString(0)] = c.getString(1) ?: ""
                        }
                    }
                }

                StagedVaultBackup(
                    stagedFile = file,
                    displayName = displayName,
                    fileSizeBytes = file.length(),
                    trackCount = trackCount,
                    albumCount = albumCount,
                    playlistCount = playlistCount,
                    favoriteCount = favoriteCount,
                    schemaTag = meta["schema_tag"] ?: PureBitVaultDatabase.SCHEMA_TAG,
                    appVersion = meta["app_version"] ?: "PureBit",
                    lastModifiedMs = meta["last_modified_ms"]?.toLongOrNull() ?: 0L
                )
            } finally {
                db.close()
            }
        }

    private fun querySingleInt(db: SQLiteDatabase, sql: String): Int =
        db.rawQuery(sql, null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private fun deleteSidecarFiles(dbFile: File) {
        runCatching { File("${dbFile.absolutePath}-wal").delete() }
        runCatching { File("${dbFile.absolutePath}-shm").delete() }
        runCatching { File("${dbFile.absolutePath}-journal").delete() }
    }

    private fun copyFileWithSync(source: File, dest: File) {
        FileInputStream(source).use { input ->
            FileOutputStream(dest).use { output ->
                input.copyTo(output, bufferSize = 32 * 1024)
                output.flush()
                output.fd.sync()
            }
        }
    }

    companion object {
        private const val MAX_VAULT_FILE_BYTES = 256L * 1024L * 1024L
        internal val SQLITE_MAGIC_BYTES = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

        fun hasValidSqliteMagicHeader(file: File): Boolean {
            if (!file.exists() || file.length() < SQLITE_MAGIC_BYTES.size) return false
            return runCatching {
                val header = ByteArray(SQLITE_MAGIC_BYTES.size)
                FileInputStream(file).use { input ->
                    val read = input.read(header)
                    read == SQLITE_MAGIC_BYTES.size && header.contentEquals(SQLITE_MAGIC_BYTES)
                }
            }.getOrDefault(false)
        }
    }
}
