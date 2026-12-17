package com.example.source

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.example.audio.AudioHeaderParser
import com.example.audio.AudioTagInspector
import com.example.audio.EmbeddedArtworkExtractor
import com.example.audio.ExtendedAudioTags
import com.example.audio.ParsedAudioHeader
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import com.example.data.repo.PureBitRepository
import com.example.data.vault.TrackMetadataNormalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.abs

/**
 * Resolves external `ACTION_VIEW` audio URIs ("Open with PureBit" from file managers,
 * messengers, or cloud apps) into playable [TrackWithDownload] entries.
 *
 * - If the audio file already exists in PureBit's scanned library (exact URI or matching
 *   normalized metadata + duration), returns the existing library track so Vault, Favorites,
 *   and folder sidecar lyrics remain intact.
 * - Otherwise constructs a lightweight transient in-memory [TrackWithDownload] with real
 *   codec/bit-depth/sample-rate, embedded artwork, and embedded lyrics support — without
 *   polluting `purebit_library.db` or `purebit_vault.db`.
 */
class ExternalAudioResolver(
    private val context: Context,
    private val repository: PureBitRepository
) {

    // Use durable filesDir (matching LocalFolderScanner's artwork_cache) and always verify
    // the directory exists before writing so OS/OEM storage cleanups can never cause ENOENT.
    private fun ensureExternalArtworkDir(): File {
        return File(context.filesDir, "external_artwork").apply {
            if (!exists()) mkdirs()
        }
    }

    suspend fun resolveExternalUri(uri: Uri): Result<TrackWithDownload> = withContext(Dispatchers.IO) {
        runCatching {
            val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
            require(scheme == "content" || scheme == "file") {
                "Unsupported audio URI scheme: $scheme"
            }

            val allLibraryTracks = repository.getAllTracksOnce()

            // 1. Direct stream URI match against existing scanned library
            val uriString = uri.toString()
            val exactUriMatch = allLibraryTracks.firstOrNull { it.streamUri == uriString }
            if (exactUriMatch != null) {
                repository.getTrackWithDownload(exactUriMatch.id)?.let { return@runCatching it }
            }

            // 2. Inspect display name, file size, binary audio header, and embedded metadata
            val (fileName, fileSize) = queryDisplayNameAndSize(uri)

            val parsedHeader = runCatching {
                openInputStream(uri)?.use { stream ->
                    AudioHeaderParser.parseStreamHeader(stream, fileName, fileSize)
                }
            }.getOrNull() ?: run {
                val (codec, lossless) = AudioHeaderParser.inferCodecFromExtension(fileName)
                ParsedAudioHeader(codec = codec, isLossless = lossless)
            }

            val retriever = MediaMetadataRetriever()
            var title = LocalFolderScanner.cleanTitleFromFileName(fileName)
            var artist = "Unknown Artist"
            var album = "External Audio"
            var albumArtist = ""
            var composer = ""
            var trackNumber = 0
            var discNumber = 1
            var year = 0
            var genre = ""
            var durationMs = parsedHeader.durationMs
            var bitrateKbps = parsedHeader.bitrateKbps
            var sampleRateHz = parsedHeader.sampleRateHz
            var bitDepth = parsedHeader.bitDepth
            var artworkPath: String? = null
            var extractedTags = ExtendedAudioTags()

            var retrieverFallbackArt: ByteArray? = null

            try {
                retriever.setDataSource(context, uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    ?.takeIf { it.isNotBlank() }?.let { title = it.trim() }
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?.takeIf { it.isNotBlank() }?.let { artist = it.trim() }
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                    ?.takeIf { it.isNotBlank() }?.let { album = it.trim() }

                extractedTags = AudioTagInspector.extractFromRetriever(retriever)
                if (extractedTags.needsBinaryFallback()) {
                    val binaryTags = runCatching {
                        openInputStream(uri)?.use { stream ->
                            AudioTagInspector.parseStreamTags(stream)
                        }
                    }.getOrNull()
                    if (binaryTags != null) {
                        extractedTags = AudioTagInspector.merge(extractedTags, binaryTags)
                    }
                }

                if (extractedTags.albumArtist.isNotBlank()) albumArtist = extractedTags.albumArtist
                if (extractedTags.composer.isNotBlank()) composer = extractedTags.composer
                if (extractedTags.trackNumber > 0) trackNumber = extractedTags.trackNumber
                if (extractedTags.discNumber > 0) discNumber = extractedTags.discNumber
                if (extractedTags.year > 0) year = extractedTags.year
                if (extractedTags.genre.isNotBlank()) genre = extractedTags.genre

                if (durationMs <= 0L) {
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()?.let { durationMs = it }
                }
                if (bitrateKbps <= 0) {
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                        ?.toIntOrNull()?.let { bitrateKbps = it / 1000 }
                }
                if (sampleRateHz <= 0) {
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)
                        ?.toIntOrNull()?.let { sampleRateHz = it }
                }
                if (bitDepth <= 0) {
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)
                        ?.toIntOrNull()?.let { bitDepth = it }
                }
                retrieverFallbackArt = runCatching { retriever.embeddedPicture }.getOrNull()
            } catch (e: Exception) {
                Log.w("ExternalAudioResolver", "Metadata extraction fallback for $fileName: ${e.message}")
            } finally {
                runCatching { retriever.release() }
            }

            // Helper to extract and atomically persist cover art into durable filesDir storage.
            // Fully fault-isolated so an artwork I/O issue can never abort audio playback.
            fun resolveOrExtractExternalArtwork(): String? = runCatching {
                val artDir = ensureExternalArtworkDir()
                val artHash = sha256("$uriString|$title|$album").take(20)
                val cachedArtFile = File(artDir, "ext_art_$artHash.jpg")
                if (cachedArtFile.exists() && cachedArtFile.length() > 0L) {
                    return@runCatching cachedArtFile.absolutePath
                }
                val artBytes = runCatching {
                    openInputStream(uri)?.use { stream ->
                        EmbeddedArtworkExtractor.extractArtworkBytes(stream)
                    }
                }.getOrNull()?.takeIf { it.isNotEmpty() }
                    ?: retrieverFallbackArt?.takeIf { it.isNotEmpty() }
                if (artBytes != null && artBytes.isNotEmpty()) {
                    pruneExternalArtworkCacheIfNeeded(artDir)
                    if (!artDir.exists()) artDir.mkdirs()
                    val tempFile = File(artDir, "ext_art_$artHash.tmp")
                    runCatching {
                        tempFile.writeBytes(artBytes)
                        if (tempFile.length() > 0L) {
                            if (cachedArtFile.exists()) cachedArtFile.delete()
                            if (!tempFile.renameTo(cachedArtFile)) {
                                cachedArtFile.writeBytes(artBytes)
                                tempFile.delete()
                            }
                        }
                    }.onFailure { err ->
                        Log.w("ExternalAudioResolver", "Failed writing external artwork: ${err.message}")
                        runCatching { tempFile.delete() }
                    }
                    if (cachedArtFile.exists() && cachedArtFile.length() > 0L) {
                        return@runCatching cachedArtFile.absolutePath
                    }
                }
                null
            }.onFailure { err ->
                Log.w("ExternalAudioResolver", "Artwork resolution skipped: ${err.message}")
            }.getOrNull()

            // 3. Check if this file matches an existing track in the user's scanned library by signature + duration
            val incomingSig = TrackMetadataNormalizer.computeSignatureHash(title, artist, album)
            val libraryMatch = allLibraryTracks.firstOrNull { candidate ->
                val sigMatch = TrackMetadataNormalizer.computeSignatureHash(
                    candidate.title,
                    candidate.artist,
                    candidate.album
                ) == incomingSig
                if (!sigMatch) return@firstOrNull false
                if (durationMs > 0L && candidate.durationMs > 0L) {
                    abs(candidate.durationMs - durationMs) <= 2_500L
                } else {
                    true
                }
            }
            if (libraryMatch != null) {
                repository.getTrackWithDownload(libraryMatch.id)?.let { matched ->
                    val hasValidArt = matched.track.artworkPath
                        ?.let { File(it) }
                        ?.let { it.exists() && it.length() > 0L } == true
                    if (hasValidArt) {
                        return@runCatching matched
                    }
                    val recoveredArt = resolveOrExtractExternalArtwork()
                    return@runCatching if (recoveredArt != null) {
                        matched.copy(track = matched.track.copy(artworkPath = recoveredArt))
                    } else {
                        matched
                    }
                }
            }

            // 4. Extract embedded cover art into durable filesDir storage so Now Playing & Full-Screen Lyrics shine
            artworkPath = resolveOrExtractExternalArtwork()

            val effectiveBitrate = if (bitrateKbps > 0) {
                bitrateKbps
            } else if (durationMs > 0L && fileSize > 0L) {
                ((fileSize * 8L) / durationMs).toInt()
            } else {
                0
            }

            val isLossless = parsedHeader.isLossless
            val isHiRes = isLossless && (bitDepth >= 24 || sampleRateHz > 48_000)

            val transientTrack = TrackEntity(
                id = EXTERNAL_TRACK_ID_PREFIX + sha256(uriString).take(20),
                sourceId = EXTERNAL_SOURCE_ID,
                sourceType = TrackOrigin.LOCAL,
                streamUri = uriString,
                relativePath = fileName,
                title = title,
                artist = artist,
                album = album,
                albumArtist = albumArtist,
                composer = composer,
                trackNumber = trackNumber,
                discNumber = discNumber,
                year = year,
                genre = genre,
                durationMs = durationMs,
                artworkPath = artworkPath,
                codec = parsedHeader.codec,
                sampleRateHz = sampleRateHz,
                bitDepth = bitDepth,
                bitrateKbps = effectiveBitrate,
                channels = parsedHeader.channels,
                fileSizeBytes = fileSize,
                isLossless = isLossless,
                isHiRes = isHiRes,
                replayGainTrackGainDb = extractedTags.replayGainTrackGainDb,
                replayGainTrackPeak = extractedTags.replayGainTrackPeak,
                replayGainAlbumGainDb = extractedTags.replayGainAlbumGainDb,
                replayGainAlbumPeak = extractedTags.replayGainAlbumPeak,
                replayGainSource = if (extractedTags.hasReplayGain) {
                    com.example.audio.ReplayGainSource.EMBEDDED_TAG.dbValue
                } else {
                    com.example.audio.ReplayGainSource.NONE.dbValue
                },
                embeddedRgTrackGainDb = extractedTags.replayGainTrackGainDb,
                embeddedRgTrackPeak = extractedTags.replayGainTrackPeak,
                embeddedRgAlbumGainDb = extractedTags.replayGainAlbumGainDb,
                embeddedRgAlbumPeak = extractedTags.replayGainAlbumPeak
            )
            TrackWithDownload(track = transientTrack, download = null)
        }
    }

    private fun openInputStream(uri: Uri): InputStream? {
        return when (uri.scheme?.lowercase(Locale.US)) {
            "content" -> context.contentResolver.openInputStream(uri)
            "file" -> uri.path?.let { path ->
                val f = File(path)
                if (f.exists() && f.isFile) FileInputStream(f) else null
            }
            else -> null
        }
    }

    private fun queryDisplayNameAndSize(uri: Uri): Pair<String, Long> {
        var displayName: String? = null
        var sizeBytes = 0L

        if (uri.scheme.equals("content", ignoreCase = true)) {
            runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            displayName = cursor.getString(nameIdx)
                        }
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            sizeBytes = cursor.getLong(sizeIdx).coerceAtLeast(0L)
                        }
                    }
                }
            }
        } else if (uri.scheme.equals("file", ignoreCase = true)) {
            uri.path?.let { path ->
                val f = File(path)
                displayName = f.name
                sizeBytes = f.length().coerceAtLeast(0L)
            }
        }

        val resolvedName = displayName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Audio Track"

        return resolvedName to sizeBytes
    }

    private fun pruneExternalArtworkCacheIfNeeded(artDir: File) {
        val files = artDir.listFiles() ?: return
        if (files.size <= MAX_CACHED_EXTERNAL_COVERS) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_CACHED_EXTERNAL_COVERS + 4)
            .forEach { runCatching { it.delete() } }
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val EXTERNAL_SOURCE_ID = "__external_intent__"
        const val EXTERNAL_TRACK_ID_PREFIX = "ext_"
        private const val MAX_CACHED_EXTERNAL_COVERS = 24

        fun isTransientExternalTrack(track: TrackEntity?): Boolean {
            if (track == null) return false
            return track.sourceId == EXTERNAL_SOURCE_ID ||
                track.id.startsWith(EXTERNAL_TRACK_ID_PREFIX)
        }
    }
}
