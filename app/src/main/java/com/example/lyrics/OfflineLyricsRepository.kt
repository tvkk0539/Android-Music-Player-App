package com.example.lyrics

import android.content.Context
import android.net.Uri
import android.util.LruCache
import androidx.documentfile.provider.DocumentFile
import com.example.data.local.DownloadStatus
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import com.example.data.repo.PureBitRepository
import com.example.data.vault.TrackMetadataNormalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.Locale

data class LyricsResolutionResult(
    val document: LyricsDocument? = null,
    val hasAttachedLyrics: Boolean = false
)

/**
 * 100% offline lyrics repository with deterministic 3-tier resolution and thread-safe LRU caching:
 * 1. Manual SAF Attachment (`filesDir/lyrics_attached/<portableSignature>.(ttml|lrc|txt)`)
 * 2. Sibling SAF Folder Sidecar (`.ttml` > `.xml` > `.lrc` > `.txt` matching the audio filename stem)
 * 3. Embedded Audio Tags (FLAC Vorbis Comment, MP3/AIFF ID3v2 SYLT/USLT/TXXX, M4A/ALAC ©lyr)
 *
 * Strictly zero network requests — cloud tracks only read embedded tags if an offline cached
 * file exists locally (or if the user manually attaches a `.ttml`/`.lrc` file).
 */
class OfflineLyricsRepository(
    private val context: Context,
    private val pureBitRepository: PureBitRepository
) {

    private val attachDir = File(context.filesDir, "lyrics_attached")
    private val cacheLock = Any()
    private val memoryCache = LruCache<String, LyricsResolutionResult>(CACHE_CAPACITY)

    suspend fun resolveLyrics(
        trackWithDownload: TrackWithDownload,
        forceRefresh: Boolean = false
    ): LyricsResolutionResult = withContext(Dispatchers.IO) {
        val track = trackWithDownload.track
        if (!forceRefresh) {
            synchronized(cacheLock) {
                memoryCache.get(track.id)?.let { return@withContext it }
            }
        }

        // Tier 1: Manual SAF Attachment
        val attached = loadAttachedLyrics(track)
        if (attached != null) {
            val result = LyricsResolutionResult(document = attached, hasAttachedLyrics = true)
            cachePut(track.id, result)
            return@withContext result
        }

        // Tier 2: Sibling SAF Folder Sidecar (.ttml > .xml > .lrc > .txt)
        val sidecar = loadSidecarLyrics(track)
        if (sidecar != null) {
            val result = LyricsResolutionResult(document = sidecar, hasAttachedLyrics = false)
            cachePut(track.id, result)
            return@withContext result
        }

        // Tier 3: Embedded Audio File Tags (100% offline local or downloaded cache file)
        val embedded = loadEmbeddedLyrics(trackWithDownload)
        val result = LyricsResolutionResult(document = embedded, hasAttachedLyrics = false)
        cachePut(track.id, result)
        return@withContext result
    }

    suspend fun attachLyricsFromUri(track: TrackEntity, uri: Uri): Result<LyricsDocument> =
        withContext(Dispatchers.IO) {
            runCatching {
                val displayName = resolveUriDisplayName(uri)
                val extHint = displayName.substringAfterLast('.', "").lowercase(Locale.US)

                val rawBytes = context.contentResolver.openInputStream(uri)?.use { stream ->
                    readCappedBytes(stream, MAX_LYRICS_FILE_BYTES)
                } ?: error("Could not open selected lyrics file")

                if (rawBytes.isEmpty()) error("Selected lyrics file is empty")

                val rawText = decodeTextWithBom(rawBytes)
                val parsed = LyricsParserEngine.parseAuto(
                    rawText = rawText,
                    sourceType = LyricsSourceType.ATTACHED_FILE,
                    sourceDetail = displayName.ifBlank { "Attached Lyrics" },
                    fileExtensionHint = extHint
                ) ?: error("No readable lyrics found in selected file")

                val canonicalExt = when {
                    parsed.syncMode == LyricsSyncMode.SYLLABLE_TTML || extHint == "ttml" || extHint == "xml" -> "ttml"
                    parsed.syncMode == LyricsSyncMode.SYLLABLE_ELRC ||
                        parsed.syncMode == LyricsSyncMode.LINE_LRC ||
                        extHint == "lrc" -> "lrc"
                    else -> "txt"
                }

                val sigHash = signatureKeyForTrack(track)
                if (!attachDir.exists()) attachDir.mkdirs()

                // Remove any previous attachment for this track across extensions
                deleteAttachedFilesForKey(sigHash)

                val targetFile = File(attachDir, "$sigHash.$canonicalExt")
                val tempFile = File(attachDir, "$sigHash.$canonicalExt.tmp")
                tempFile.writeText(rawText, Charsets.UTF_8)
                if (!tempFile.renameTo(targetFile)) {
                    tempFile.copyTo(targetFile, overwrite = true)
                    tempFile.delete()
                }

                val finalDoc = parsed.copy(
                    sourceType = LyricsSourceType.ATTACHED_FILE,
                    sourceDetail = "Attached .${canonicalExt.uppercase(Locale.US)}"
                )
                cachePut(track.id, LyricsResolutionResult(document = finalDoc, hasAttachedLyrics = true))
                finalDoc
            }
        }

    suspend fun clearAttachedLyrics(track: TrackEntity): Boolean = withContext(Dispatchers.IO) {
        val removed = deleteAttachedFilesForKey(signatureKeyForTrack(track))
        invalidateCache(track.id)
        removed
    }

    fun hasAttachedLyrics(track: TrackEntity): Boolean {
        val sigHash = signatureKeyForTrack(track)
        return ATTACH_EXTENSIONS.any { ext -> File(attachDir, "$sigHash.$ext").exists() }
    }

    fun invalidateCache(trackId: String? = null) {
        synchronized(cacheLock) {
            if (trackId == null) {
                memoryCache.evictAll()
            } else {
                memoryCache.remove(trackId)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Tier 1: Attached Store
    // -------------------------------------------------------------------------

    private fun loadAttachedLyrics(track: TrackEntity): LyricsDocument? {
        if (!attachDir.exists()) return null
        val sigHash = signatureKeyForTrack(track)
        for (ext in ATTACH_EXTENSIONS) {
            val file = File(attachDir, "$sigHash.$ext")
            if (!file.exists() || !file.isFile || file.length() > MAX_LYRICS_FILE_BYTES) continue
            val rawText = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: continue
            val parsed = LyricsParserEngine.parseAuto(
                rawText = rawText,
                sourceType = LyricsSourceType.ATTACHED_FILE,
                sourceDetail = "Attached .${ext.uppercase(Locale.US)}",
                fileExtensionHint = ext
            )
            if (parsed != null) return parsed
        }
        return null
    }

    private fun deleteAttachedFilesForKey(sigHash: String): Boolean {
        var deletedAny = false
        for (ext in ATTACH_EXTENSIONS) {
            val f = File(attachDir, "$sigHash.$ext")
            if (f.exists() && f.delete()) {
                deletedAny = true
            }
        }
        return deletedAny
    }

    // -------------------------------------------------------------------------
    // Tier 2: Sibling SAF Folder Sidecar
    // -------------------------------------------------------------------------

    private suspend fun loadSidecarLyrics(track: TrackEntity): LyricsDocument? {
        if (track.sourceType != TrackOrigin.LOCAL || track.sourceId.isBlank()) return null

        val source = pureBitRepository.getSourceById(track.sourceId) ?: return null
        if (source.type != SourceType.LOCAL_FOLDER || source.rootUri.isBlank()) return null

        return runCatching {
            val rootDoc = DocumentFile.fromTreeUri(context, Uri.parse(source.rootUri)) ?: return null
            val pathSegments = track.relativePath
                .split('/')
                .map { it.trim() }
                .filter { it.isNotEmpty() }

            val audioFileName = pathSegments.lastOrNull()
                ?: DocumentFile.fromSingleUri(context, Uri.parse(track.streamUri))?.name
                ?: return null

            val stem = audioFileName.substringBeforeLast('.', "").trim()
            if (stem.isEmpty()) return null

            var currentDir: DocumentFile = rootDoc
            if (pathSegments.size > 1) {
                for (folderName in pathSegments.dropLast(1)) {
                    val exact = currentDir.findFile(folderName)
                    val nextDir = if (exact != null && exact.isDirectory) {
                        exact
                    } else {
                        currentDir.listFiles().firstOrNull {
                            it.isDirectory && it.name.equals(folderName, ignoreCase = true)
                        }
                    }
                    if (nextDir == null) return null
                    currentDir = nextDir
                }
            }

            // Collect matching sidecar files in the same folder and pick highest priority format
            val siblings = currentDir.listFiles()
            var bestFile: DocumentFile? = null
            var bestPriority = Int.MAX_VALUE
            var bestExt = ""

            for (child in siblings) {
                if (!child.isFile) continue
                val childName = child.name ?: continue
                val dotIdx = childName.lastIndexOf('.')
                if (dotIdx <= 0 || dotIdx >= childName.lastIndex) continue
                val childStem = childName.substring(0, dotIdx)
                if (!childStem.equals(stem, ignoreCase = true)) continue

                val ext = childName.substring(dotIdx + 1).lowercase(Locale.US)
                val priority = SIDECAR_PRIORITY.indexOf(ext)
                if (priority in 0 until bestPriority) {
                    bestPriority = priority
                    bestFile = child
                    bestExt = ext
                    if (priority == 0) break // .ttml is highest priority
                }
            }

            val chosen = bestFile ?: return null
            if (chosen.length() > MAX_LYRICS_FILE_BYTES) return null

            val rawBytes = context.contentResolver.openInputStream(chosen.uri)?.use { stream ->
                readCappedBytes(stream, MAX_LYRICS_FILE_BYTES)
            } ?: return null
            if (rawBytes.isEmpty()) return null

            val rawText = decodeTextWithBom(rawBytes)
            LyricsParserEngine.parseAuto(
                rawText = rawText,
                sourceType = LyricsSourceType.SIDECAR_FILE,
                sourceDetail = chosen.name ?: "$stem.$bestExt",
                fileExtensionHint = bestExt
            )
        }.getOrNull()
    }

    // -------------------------------------------------------------------------
    // Tier 3: Embedded Audio Tags (100% Offline Stream Only)
    // -------------------------------------------------------------------------

    private fun loadEmbeddedLyrics(trackWithDownload: TrackWithDownload): LyricsDocument? {
        val stream = openOfflineAudioStream(trackWithDownload) ?: return null
        val extracted = stream.use { EmbeddedLyricsReader.extractLyrics(it) } ?: return null

        return when (extracted) {
            is EmbeddedLyricsResult.TextTag -> {
                LyricsParserEngine.parseAuto(
                    rawText = extracted.rawText,
                    sourceType = LyricsSourceType.EMBEDDED_TAG,
                    sourceDetail = extracted.tagLabel
                )
            }
            is EmbeddedLyricsResult.SyncedSylt -> {
                LyricsDocument(
                    syncMode = if (extracted.hasSyllables) LyricsSyncMode.SYLLABLE_ELRC else LyricsSyncMode.LINE_LRC,
                    sourceType = LyricsSourceType.EMBEDDED_TAG,
                    sourceDetail = extracted.tagLabel,
                    lines = extracted.lines
                )
            }
        }
    }

    private fun openOfflineAudioStream(trackWithDownload: TrackWithDownload): InputStream? {
        // 1. Prefer verified offline downloaded copy if present
        val download = trackWithDownload.download
        if (download?.status == DownloadStatus.COMPLETED && !download.localFilePath.isNullOrBlank()) {
            val file = File(download.localFilePath)
            if (file.exists() && file.isFile) {
                return runCatching { FileInputStream(file) }.getOrNull()
            }
        }

        // 2. Local SAF content:// or file:// stream only — never open network URLs
        val track = trackWithDownload.track
        if (track.sourceType != TrackOrigin.LOCAL) return null

        val uri = runCatching { Uri.parse(track.streamUri) }.getOrNull() ?: return null
        return when (uri.scheme?.lowercase(Locale.US)) {
            "content" -> runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
            "file" -> uri.path?.let { path ->
                val f = File(path)
                if (f.exists() && f.isFile) runCatching { FileInputStream(f) }.getOrNull() else null
            }
            else -> null
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun cachePut(trackId: String, entry: LyricsResolutionResult) {
        synchronized(cacheLock) {
            memoryCache.put(trackId, entry)
        }
    }

    /**
     * Generates a strictly safe lowercase hex filename stem (`[0-9a-f]{32}`) using PureBit's
     * portable track metadata signature, preventing path traversal and surviving folder moves.
     */
    private fun signatureKeyForTrack(track: TrackEntity): String {
        val sig = TrackMetadataNormalizer.computeSignatureHash(
            title = track.title,
            artist = track.artist,
            album = track.album
        )
        return sig.filter { it in '0'..'9' || it in 'a'..'f' }.ifEmpty { "track_${track.id.hashCode().toUInt().toString(16)}" }
    }

    private fun resolveUriDisplayName(uri: Uri): String {
        val fromDoc = runCatching { DocumentFile.fromSingleUri(context, uri)?.name }.getOrNull()
        if (!fromDoc.isNullOrBlank()) return fromDoc
        return uri.lastPathSegment?.substringAfterLast('/') ?: ""
    }

    private fun readCappedBytes(stream: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) {
                error("Lyrics file exceeds the 5 MB safety limit")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun decodeTextWithBom(bytes: ByteArray): String {
        return when {
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() ->
                String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            else -> String(bytes, Charsets.UTF_8)
        }
    }

    companion object {
        private const val CACHE_CAPACITY = 48
        private const val MAX_LYRICS_FILE_BYTES = 5 * 1024 * 1024 // 5 MB safety cap
        private val ATTACH_EXTENSIONS = listOf("ttml", "lrc", "txt")
        private val SIDECAR_PRIORITY = listOf("ttml", "xml", "lrc", "txt")
    }
}
