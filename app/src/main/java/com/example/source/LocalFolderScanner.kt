package com.example.source

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.example.audio.AudioHeaderParser
import com.example.audio.AudioTagInspector
import com.example.audio.EmbeddedArtworkExtractor
import com.example.audio.ExtendedAudioTags
import com.example.audio.ReplayGainSource
import com.example.data.local.MediaSourceEntity
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.repo.PureBitRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

data class ScanProgress(
    val isScanning: Boolean = false,
    val sourceName: String = "",
    val scannedFiles: Int = 0,
    val currentFileName: String = ""
)

class LocalFolderScanner(
    private val context: Context,
    private val repository: PureBitRepository
) {
    private val artworkCacheDir: File by lazy {
        File(context.filesDir, "artwork_cache").apply { mkdirs() }
    }

    suspend fun registerAndScanFolder(
        treeUri: Uri,
        onProgress: (ScanProgress) -> Unit = {}
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
                ?: throw IllegalStateException("Unable to access selected folder.")
            val folderName = rootDoc.name?.ifBlank { null } ?: "Local Music Folder"
            val sourceId = "local_" + sha256(treeUri.toString()).take(16)

            val source = MediaSourceEntity(
                id = sourceId,
                type = SourceType.LOCAL_FOLDER,
                name = folderName,
                rootUri = treeUri.toString(),
                lastScannedAt = System.currentTimeMillis()
            )
            repository.upsertSource(source)
            scanExistingSource(source, onProgress).getOrThrow()
        }
    }

    suspend fun scanExistingSource(
        source: MediaSourceEntity,
        onProgress: (ScanProgress) -> Unit = {}
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val treeUri = Uri.parse(source.rootUri)
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
                ?: throw IllegalStateException("Folder permission expired or folder moved: ${source.name}")

            val discovered = mutableListOf<TrackEntity>()
            val keepIds = mutableListOf<String>()

            fun walk(dir: DocumentFile, relPrefix: String) {
                val children = dir.listFiles()
                val folderCoverPath = findAndCacheFolderCover(dir, children, source.id, relPrefix)
                for (child in children) {
                    val name = child.name ?: continue
                    if (name.startsWith(".")) continue
                    val relPath = if (relPrefix.isEmpty()) name else "$relPrefix/$name"
                    if (child.isDirectory) {
                        walk(child, relPath)
                    } else if (child.isFile && AudioHeaderParser.isAudioFileName(name)) {
                        onProgress(
                            ScanProgress(
                                isScanning = true,
                                sourceName = source.name,
                                scannedFiles = discovered.size,
                                currentFileName = name
                            )
                        )
                        val track = extractTrackMetadata(
                            sourceId = source.id,
                            doc = child,
                            fileName = name,
                            relativePath = relPath,
                            parentFolderName = dir.name ?: source.name,
                            fallbackFolderCoverPath = folderCoverPath
                        )
                        if (track != null) {
                            discovered.add(track)
                            keepIds.add(track.id)
                        }
                    }
                }
            }

            walk(rootDoc, "")

            // Preserve existing favorite states, PureBit R128 Engine analysis, and Vault-hydrated ReplayGain cleanly
            val existingTracks = discovered.map { track ->
                val prior = repository.getTrackWithDownload(track.id)?.track
                mergeScannedTrackWithPrior(scanned = track, prior = prior)
            }

            if (existingTracks.isNotEmpty()) {
                repository.upsertTracks(existingTracks)
            }
            repository.pruneMissingSourceTracks(source.id, keepIds)
            repository.updateSourceScanStats(
                sourceId = source.id,
                timestamp = System.currentTimeMillis(),
                trackCount = existingTracks.size
            )
            onProgress(ScanProgress(isScanning = false))
            existingTracks.size
        }.onFailure {
            onProgress(ScanProgress(isScanning = false))
            Log.e("LocalFolderScanner", "Scan failed for ${source.name}", it)
        }
    }

    private fun extractTrackMetadata(
        sourceId: String,
        doc: DocumentFile,
        fileName: String,
        relativePath: String,
        parentFolderName: String,
        fallbackFolderCoverPath: String?
    ): TrackEntity? {
        val uri = doc.uri
        val fileSize = doc.length().coerceAtLeast(0L)
        val trackId = sha256("$sourceId|$relativePath").take(24)

        // 1. Parse raw binary FLAC/WAV headers for genuine bit depth & sample rate
        val parsedHeader = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                AudioHeaderParser.parseStreamHeader(stream, fileName, fileSize)
            }
        }.getOrNull() ?: run {
            val (codec, lossless) = AudioHeaderParser.inferCodecFromExtension(fileName)
            com.example.audio.ParsedAudioHeader(codec = codec, isLossless = lossless)
        }

        // 2. Extract embedded tags & cover art via MediaMetadataRetriever
        val retriever = MediaMetadataRetriever()
        var title = cleanTitleFromFileName(fileName)
        var artist = "Unknown Artist"
        var album = parentFolderName.ifBlank { "Local Library" }
        var albumArtist = ""
        var composer = ""
        var trackNumber = parseLeadingTrackNumber(fileName)
        var discNumber = 1
        var year = 0
        var genre = ""
        var durationMs = parsedHeader.durationMs
        var bitrateKbps = parsedHeader.bitrateKbps
        var sampleRateHz = parsedHeader.sampleRateHz
        var bitDepth = parsedHeader.bitDepth
        var artworkPath: String? = null
        var extractedTags = ExtendedAudioTags()

        try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() }?.let { title = it.trim() }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.takeIf { it.isNotBlank() }?.let { artist = it.trim() }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                ?.takeIf { it.isNotBlank() }?.let { album = it.trim() }

            extractedTags = AudioTagInspector.extractFromRetriever(retriever)
            val binaryTags = runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    AudioTagInspector.parseStreamTags(stream)
                }
            }.getOrNull()
            if (binaryTags != null) {
                extractedTags = AudioTagInspector.merge(extractedTags, binaryTags)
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

            // Extract embedded cover art purely in Kotlin (FLAC PICTURE / ID3v2 APIC / MP4 covr)
            // without invoking MediaMetadataRetriever.embeddedPicture() to prevent JNI error logs
            val artKey = sha256("${album.lowercase()}|${(albumArtist.ifBlank { artist }).lowercase()}").take(20)
            val artFile = File(artworkCacheDir, "art_$artKey.jpg")
            if (artFile.exists()) {
                artworkPath = artFile.absolutePath
            } else {
                val artBytes = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        EmbeddedArtworkExtractor.extractArtworkBytes(stream)
                    }
                }.getOrNull()
                if (artBytes != null && artBytes.isNotEmpty()) {
                    runCatching {
                        artFile.parentFile?.let { dir -> if (!dir.exists()) dir.mkdirs() }
                        artFile.writeBytes(artBytes)
                    }
                    artworkPath = if (artFile.exists() && artFile.length() > 0L) {
                        artFile.absolutePath
                    } else {
                        fallbackFolderCoverPath
                    }
                } else {
                    artworkPath = fallbackFolderCoverPath
                }
            }
        } catch (e: Exception) {
            Log.w("LocalFolderScanner", "Metadata fallback for $fileName: ${e.message}")
            if (artworkPath == null) artworkPath = fallbackFolderCoverPath
        } finally {
            runCatching { retriever.release() }
        }

        val effectiveBitrate = if (bitrateKbps > 0) {
            bitrateKbps
        } else if (durationMs > 0L && fileSize > 0L) {
            ((fileSize * 8L) / durationMs).toInt()
        } else {
            0
        }

        val isLossless = parsedHeader.isLossless
        val isHiRes = isLossless && (bitDepth >= 24 || sampleRateHz > 48_000)

        return TrackEntity(
            id = trackId,
            sourceId = sourceId,
            sourceType = TrackOrigin.LOCAL,
            streamUri = uri.toString(),
            relativePath = relativePath,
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
            modifiedAt = doc.lastModified(),
            replayGainTrackGainDb = extractedTags.replayGainTrackGainDb,
            replayGainTrackPeak = extractedTags.replayGainTrackPeak,
            replayGainAlbumGainDb = extractedTags.replayGainAlbumGainDb,
            replayGainAlbumPeak = extractedTags.replayGainAlbumPeak,
            replayGainSource = if (extractedTags.hasReplayGain) {
                ReplayGainSource.EMBEDDED_TAG.dbValue
            } else {
                ReplayGainSource.NONE.dbValue
            },
            embeddedRgTrackGainDb = extractedTags.replayGainTrackGainDb,
            embeddedRgTrackPeak = extractedTags.replayGainTrackPeak,
            embeddedRgAlbumGainDb = extractedTags.replayGainAlbumGainDb,
            embeddedRgAlbumPeak = extractedTags.replayGainAlbumPeak
        )
    }

    private fun findAndCacheFolderCover(
        dir: DocumentFile,
        children: Array<DocumentFile>,
        sourceId: String,
        relPrefix: String
    ): String? {
        val preferredNames = setOf(
            "cover.jpg", "cover.jpeg", "cover.png",
            "folder.jpg", "folder.jpeg", "folder.png",
            "front.jpg", "front.jpeg", "front.png",
            "album.jpg", "album.png", "artwork.jpg", "artwork.png"
        )
        val coverDoc = children.firstOrNull { child ->
            child.isFile && (child.name?.lowercase() in preferredNames)
        } ?: return null

        val key = sha256("folder_cover|$sourceId|$relPrefix|${dir.name.orEmpty()}").take(20)
        val outFile = File(artworkCacheDir, "folder_$key.jpg")
        if (outFile.exists()) return outFile.absolutePath

        return runCatching {
            context.contentResolver.openInputStream(coverDoc.uri)?.use { input ->
                val bytes = input.readBytes()
                if (bytes.isNotEmpty()) {
                    outFile.writeBytes(bytes)
                    outFile.absolutePath
                } else null
            }
        }.getOrNull()
    }

    companion object {
        fun mergeScannedTrackWithPrior(
            scanned: TrackEntity,
            prior: TrackEntity?
        ): TrackEntity {
            if (prior == null) return scanned
            val priorR128 = prior.r128ReplayGainProfile
            val priorServer = prior.serverReplayGainProfile
            val scannedEmbedded = scanned.embeddedReplayGainProfile
            val keepPriorReplayGain = prior.isAnalyzedByR128 || (!scanned.hasReplayGain && prior.hasReplayGain)
            return scanned.copy(
                isFavorite = prior.isFavorite,
                addedAt = prior.addedAt,
                embeddedRgTrackGainDb = scannedEmbedded?.trackGainDb,
                embeddedRgTrackPeak = scannedEmbedded?.trackPeak,
                embeddedRgAlbumGainDb = scannedEmbedded?.albumGainDb,
                embeddedRgAlbumPeak = scannedEmbedded?.albumPeak,
                serverRgTrackGainDb = priorServer?.trackGainDb,
                serverRgTrackPeak = priorServer?.trackPeak,
                serverRgAlbumGainDb = priorServer?.albumGainDb,
                serverRgAlbumPeak = priorServer?.albumPeak,
                r128RgTrackGainDb = priorR128?.trackGainDb,
                r128RgTrackPeak = priorR128?.trackPeak,
                r128RgAlbumGainDb = priorR128?.albumGainDb,
                r128RgAlbumPeak = priorR128?.albumPeak,
                replayGainTrackGainDb = if (keepPriorReplayGain) prior.replayGainTrackGainDb else scanned.replayGainTrackGainDb,
                replayGainTrackPeak = if (keepPriorReplayGain) prior.replayGainTrackPeak else scanned.replayGainTrackPeak,
                replayGainAlbumGainDb = if (keepPriorReplayGain) prior.replayGainAlbumGainDb else scanned.replayGainAlbumGainDb,
                replayGainAlbumPeak = if (keepPriorReplayGain) prior.replayGainAlbumPeak else scanned.replayGainAlbumPeak,
                replayGainSource = if (keepPriorReplayGain) prior.replayGainSource else scanned.replayGainSource,
                replayGainAnalyzedAt = prior.replayGainAnalyzedAt ?: scanned.replayGainAnalyzedAt
            )
        }

        fun cleanTitleFromFileName(fileName: String): String {
            val base = fileName.substringBeforeLast('.')
            return base
                .replace(Regex("^\\d{1,3}[\\s._-]+"), "")
                .replace('_', ' ')
                .trim()
                .ifBlank { base }
        }

        fun parseLeadingTrackNumber(fileName: String): Int {
            val match = Regex("^(\\d{1,3})[\\s._-]").find(fileName)
            return match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        }

        fun sha256(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
