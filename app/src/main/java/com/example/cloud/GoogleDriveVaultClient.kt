package com.example.cloud

import android.os.Build
import com.example.BuildConfig
import com.example.data.vault.VaultExportSnapshot
import com.example.diagnostics.CrashReportManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

data class DriveVaultSnapshot(
    val fileId: String,
    val name: String,
    val sizeBytes: Long,
    val modifiedTimeMs: Long,
    val trackCount: Int,
    val albumCount: Int,
    val playlistCount: Int,
    val deviceModel: String,
    val appVersion: String
)

class DriveUnauthorizedException : Exception("Google Drive session expired — please reconnect")

/**
 * Lightweight OkHttp Google Drive REST v3 client dedicated to `PureBit Vault Backups/`.
 *
 * Security & architecture highlights:
 * - Zero heavy Drive Java SDK dependency bloat.
 * - Pinned exclusively to `https://www.googleapis.com/drive/v3` and `https://www.googleapis.com/upload/drive/v3`.
 * - Validates all Drive file/folder IDs against [SAFE_DRIVE_ID_REGEX] before embedding in paths or queries.
 * - Enforces a 256 MB download safety cap before staging files for SQLite integrity verification.
 */
class GoogleDriveVaultClient(
    private val okHttpClient: OkHttpClient
) {
    @Volatile
    private var cachedFolderId: String? = null

    fun clearCachedFolder() {
        cachedFolderId = null
    }

    /**
     * Finds or creates the visible `PureBit Vault Backups` folder in the user's Google Drive root.
     */
    suspend fun ensureBackupFolder(accessToken: String): String = withContext(Dispatchers.IO) {
        cachedFolderId?.takeIf { isValidDriveId(it) }?.let { return@withContext it }

        val queryUrl = DRIVE_FILES_ENDPOINT.toHttpUrl().newBuilder()
            .addQueryParameter(
                "q",
                "name='$BACKUP_FOLDER_NAME' and mimeType='$FOLDER_MIME_TYPE' and trashed=false"
            )
            .addQueryParameter("spaces", "drive")
            .addQueryParameter("fields", "files(id,name)")
            .addQueryParameter("pageSize", "10")
            .build()

        val searchReq = Request.Builder()
            .url(queryUrl)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        okHttpClient.newCall(searchReq).execute().use { resp ->
            if (resp.code == 401) throw DriveUnauthorizedException()
            if (!resp.isSuccessful) error("Unable to query Google Drive folder (HTTP ${resp.code})")
            val root = JSONObject(resp.body?.string().orEmpty())
            val files = root.optJSONArray("files")
            if (files != null && files.length() > 0) {
                val id = files.getJSONObject(0).optString("id", "")
                if (isValidDriveId(id)) {
                    cachedFolderId = id
                    return@withContext id
                }
            }
        }

        // Folder does not exist yet — create visible `PureBit Vault Backups` folder
        val createMeta = JSONObject().apply {
            put("name", BACKUP_FOLDER_NAME)
            put("mimeType", FOLDER_MIME_TYPE)
            put("appProperties", JSONObject().apply {
                put("purebit_vault_folder", "1")
            })
        }
        val createUrl = DRIVE_FILES_ENDPOINT.toHttpUrl().newBuilder()
            .addQueryParameter("fields", "id,name")
            .build()
        val createReq = Request.Builder()
            .url(createUrl)
            .header("Authorization", "Bearer $accessToken")
            .post(createMeta.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        okHttpClient.newCall(createReq).execute().use { resp ->
            if (resp.code == 401) throw DriveUnauthorizedException()
            if (!resp.isSuccessful) error("Unable to create '$BACKUP_FOLDER_NAME' folder (HTTP ${resp.code})")
            val id = JSONObject(resp.body?.string().orEmpty()).optString("id", "")
            require(isValidDriveId(id)) { "Google Drive returned an invalid folder ID" }
            cachedFolderId = id
            CrashReportManager.recordBreadcrumb("GDRIVE_CLIENT", "Created visible folder '$BACKUP_FOLDER_NAME'")
            id
        }
    }

    /**
     * Uploads a verified WAL-checkpointed `purebit_vault.db` snapshot into `PureBit Vault Backups/`
     * via Google Drive REST v3 multipart/related upload.
     */
    suspend fun uploadVaultSnapshot(
        accessToken: String,
        snapshot: VaultExportSnapshot,
        fileName: String
    ): DriveVaultSnapshot = withContext(Dispatchers.IO) {
        val folderId = ensureBackupFolder(accessToken)
        val deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(48)

        val metadataJson = JSONObject().apply {
            put("name", fileName)
            put("parents", JSONArray().put(folderId))
            put("mimeType", SQLITE_MIME_TYPE)
            put("appProperties", JSONObject().apply {
                put("purebit_vault", "1")
                put("track_count", snapshot.trackCount.toString())
                put("album_count", snapshot.albumCount.toString())
                put("playlist_count", snapshot.playlistCount.toString())
                put("device_model", deviceModel)
                put("app_version", BuildConfig.VERSION_NAME)
            })
        }.toString()

        val boundary = "purebit_vault_${UUID.randomUUID().toString().replace("-", "")}"
        val dbBytes = snapshot.stagedFile.readBytes()

        val buffer = Buffer()
        buffer.writeUtf8("--$boundary\r\n")
        buffer.writeUtf8("Content-Type: application/json; charset=UTF-8\r\n\r\n")
        buffer.writeUtf8(metadataJson)
        buffer.writeUtf8("\r\n--$boundary\r\n")
        buffer.writeUtf8("Content-Type: $SQLITE_MIME_TYPE\r\n\r\n")
        buffer.write(dbBytes)
        buffer.writeUtf8("\r\n--$boundary--\r\n")

        val uploadUrl = DRIVE_UPLOAD_ENDPOINT.toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", SNAPSHOT_FIELDS)
            .build()

        val body = buffer.readByteArray()
            .toRequestBody("multipart/related; boundary=$boundary".toMediaType())

        val req = Request.Builder()
            .url(uploadUrl)
            .header("Authorization", "Bearer $accessToken")
            .post(body)
            .build()

        okHttpClient.newCall(req).execute().use { resp ->
            if (resp.code == 401) throw DriveUnauthorizedException()
            if (!resp.isSuccessful) {
                error("Google Drive upload failed (HTTP ${resp.code})")
            }
            val parsed = parseSnapshotJson(JSONObject(resp.body?.string().orEmpty()))
            CrashReportManager.recordBreadcrumb(
                "GDRIVE_CLIENT",
                "Uploaded cloud Vault snapshot (${parsed.trackCount} tracks, ${parsed.sizeBytes} bytes)"
            )
            parsed
        }
    }

    /**
     * Lists all PureBit Vault snapshots inside `PureBit Vault Backups/` ordered newest-first.
     */
    suspend fun listVaultSnapshots(accessToken: String): List<DriveVaultSnapshot> = withContext(Dispatchers.IO) {
        val folderId = ensureBackupFolder(accessToken)
        require(isValidDriveId(folderId)) { "Invalid Drive folder ID" }

        val listUrl = DRIVE_FILES_ENDPOINT.toHttpUrl().newBuilder()
            .addQueryParameter("q", "'$folderId' in parents and trashed=false")
            .addQueryParameter("orderBy", "modifiedTime desc")
            .addQueryParameter("spaces", "drive")
            .addQueryParameter("fields", "files($SNAPSHOT_FIELDS)")
            .addQueryParameter("pageSize", "30")
            .build()

        val req = Request.Builder()
            .url(listUrl)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        okHttpClient.newCall(req).execute().use { resp ->
            if (resp.code == 401) throw DriveUnauthorizedException()
            if (!resp.isSuccessful) {
                error("Unable to list Google Drive backups (HTTP ${resp.code})")
            }
            val root = JSONObject(resp.body?.string().orEmpty())
            val array = root.optJSONArray("files") ?: return@withContext emptyList()
            val out = ArrayList<DriveVaultSnapshot>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val item = parseSnapshotJson(obj)
                if (item.fileId.isNotBlank() && item.name.endsWith(".db", ignoreCase = true)) {
                    out.add(item)
                }
            }
            out
        }
    }

    /**
     * Downloads a Drive snapshot into a local staging file (capped at 256 MB) so [VaultBackupManager]
     * can run SQLite header + `PRAGMA integrity_check` before showing the Restore confirmation dialog.
     */
    suspend fun downloadSnapshotToFile(
        accessToken: String,
        fileId: String,
        destinationFile: File
    ): File = withContext(Dispatchers.IO) {
        require(isValidDriveId(fileId)) { "Invalid Google Drive file ID" }

        val downloadUrl = "$DRIVE_FILES_ENDPOINT/$fileId".toHttpUrl().newBuilder()
            .addQueryParameter("alt", "media")
            .build()

        val req = Request.Builder()
            .url(downloadUrl)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        okHttpClient.newCall(req).execute().use { resp ->
            if (resp.code == 401) throw DriveUnauthorizedException()
            if (!resp.isSuccessful) {
                error("Unable to download cloud backup (HTTP ${resp.code})")
            }
            val bodyStream = resp.body?.byteStream() ?: error("Empty response from Google Drive")
            var totalBytes = 0L
            destinationFile.parentFile?.mkdirs()
            bodyStream.use { input ->
                FileOutputStream(destinationFile).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        totalBytes += read
                        if (totalBytes > MAX_DOWNLOAD_BYTES) {
                            error("Cloud backup exceeds 256 MB safety limit")
                        }
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                    output.fd.sync()
                }
            }
            destinationFile
        }
    }

    /**
     * Permanently deletes a single cloud Vault snapshot inside `PureBit Vault Backups/`.
     */
    suspend fun deleteSnapshot(accessToken: String, fileId: String) = withContext(Dispatchers.IO) {
        require(isValidDriveId(fileId)) { "Invalid Google Drive file ID" }
        val deleteUrl = "$DRIVE_FILES_ENDPOINT/$fileId".toHttpUrl()
        val req = Request.Builder()
            .url(deleteUrl)
            .header("Authorization", "Bearer $accessToken")
            .delete()
            .build()
        okHttpClient.newCall(req).execute().use { resp ->
            if (resp.code == 401) throw DriveUnauthorizedException()
            if (!resp.isSuccessful && resp.code != 404) {
                error("Could not delete cloud snapshot (HTTP ${resp.code})")
            }
        }
    }

    internal fun parseSnapshotJson(obj: JSONObject): DriveVaultSnapshot {
        val props = obj.optJSONObject("appProperties")
        return DriveVaultSnapshot(
            fileId = obj.optString("id", ""),
            name = obj.optString("name", "purebit_vault.db"),
            sizeBytes = obj.optString("size", "0").toLongOrNull() ?: 0L,
            modifiedTimeMs = parseRfc3339Millis(obj.optString("modifiedTime", "")),
            trackCount = props?.optString("track_count", "-1")?.toIntOrNull() ?: -1,
            albumCount = props?.optString("album_count", "-1")?.toIntOrNull() ?: -1,
            playlistCount = props?.optString("playlist_count", "-1")?.toIntOrNull() ?: -1,
            deviceModel = props?.optString("device_model", "").orEmpty(),
            appVersion = props?.optString("app_version", "").orEmpty()
        )
    }

    companion object {
        const val BACKUP_FOLDER_NAME = "PureBit Vault Backups"
        private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
        private const val SQLITE_MIME_TYPE = "application/vnd.sqlite3"
        private const val DRIVE_FILES_ENDPOINT = "https://www.googleapis.com/drive/v3/files"
        private const val DRIVE_UPLOAD_ENDPOINT = "https://www.googleapis.com/upload/drive/v3/files"
        private const val SNAPSHOT_FIELDS = "id,name,size,modifiedTime,appProperties"
        private const val MAX_DOWNLOAD_BYTES = 256L * 1024L * 1024L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val SAFE_DRIVE_ID_REGEX = Regex("^[A-Za-z0-9_-]{8,128}$")

        fun isValidDriveId(id: String): Boolean = SAFE_DRIVE_ID_REGEX.matches(id)

        fun parseRfc3339Millis(raw: String): Long {
            if (raw.isBlank()) return 0L
            val patterns = listOf(
                "yyyy-MM-dd'T'HH:mm:ss.SSSX",
                "yyyy-MM-dd'T'HH:mm:ssX"
            )
            for (pattern in patterns) {
                runCatching {
                    val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                        timeZone = TimeZone.getTimeZone("UTC")
                    }
                    val date: Date? = sdf.parse(raw)
                    if (date != null) return date.time
                }
            }
            return 0L
        }
    }
}
