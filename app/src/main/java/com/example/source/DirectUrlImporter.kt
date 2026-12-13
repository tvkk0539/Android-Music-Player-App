package com.example.source

import com.example.audio.AudioHeaderParser
import com.example.data.local.MediaSourceEntity
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.repo.PureBitRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder

class DirectUrlImporter(
    private val okHttpClient: OkHttpClient,
    private val webDavClient: WebDavClient,
    private val repository: PureBitRepository
) {
    /**
     * Imports either:
     * 1. A direct lossless HTTPS audio stream URL (.flac, .wav, .alac, .mp3, .opus, etc.)
     * 2. An .m3u / .m3u8 playlist URL containing direct audio links
     * 3. A JSON track catalog URL containing an array of track descriptors
     */
    suspend fun importDirectOrCatalogUrl(
        rawUrl: String,
        customTitle: String = "",
        customArtist: String = "",
        customAlbum: String = ""
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = rawUrl.trim()
            val parsedUrl = trimmed.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Please enter a valid HTTP or HTTPS URL.")

            val lowerPath = parsedUrl.encodedPath.lowercase()
            when {
                lowerPath.endsWith(".m3u") || lowerPath.endsWith(".m3u8") -> {
                    importM3uPlaylist(parsedUrl.toString(), customAlbum.ifBlank { parsedUrl.host })
                }
                lowerPath.endsWith(".json") -> {
                    importJsonCatalog(parsedUrl.toString(), customAlbum.ifBlank { parsedUrl.host })
                }
                else -> {
                    importSingleDirectTrack(
                        url = parsedUrl.toString(),
                        customTitle = customTitle,
                        customArtist = customArtist,
                        customAlbum = customAlbum
                    )
                }
            }
        }
    }

    private suspend fun importSingleDirectTrack(
        url: String,
        customTitle: String,
        customArtist: String,
        customAlbum: String
    ): Int {
        val parsedUrl = url.toHttpUrlOrNull()!!
        val sourceId = "direct_streams"
        val existingSource = repository.getSourceById(sourceId)
        if (existingSource == null) {
            repository.upsertSource(
                MediaSourceEntity(
                    id = sourceId,
                    type = SourceType.DIRECT_URL,
                    name = "Direct HTTPS Streams",
                    rootUri = "direct://https",
                    lastScannedAt = System.currentTimeMillis()
                )
            )
        }

        val rawFileName = parsedUrl.encodedPathSegments.lastOrNull { it.isNotBlank() }
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            ?: "stream.flac"

        // Probe Content-Length via HEAD request
        val contentLength = runCatching {
            val headReq = Request.Builder().url(url).head().build()
            okHttpClient.newCall(headReq).execute().use { resp ->
                resp.header("Content-Length")?.toLongOrNull() ?: 0L
            }
        }.getOrDefault(0L)

        // Probe FLAC/WAV headers via 128-byte Range request
        val header = webDavClient.probeRemoteAudioHeader(url, rawFileName, contentLength, null)

        val trackId = LocalFolderScanner.sha256("$sourceId|$url").take(24)
        val track = TrackEntity(
            id = trackId,
            sourceId = sourceId,
            sourceType = TrackOrigin.CLOUD,
            streamUri = url,
            relativePath = rawFileName,
            title = customTitle.trim().ifBlank { LocalFolderScanner.cleanTitleFromFileName(rawFileName) },
            artist = customArtist.trim().ifBlank { parsedUrl.host },
            album = customAlbum.trim().ifBlank { "Direct Lossless Streams" },
            durationMs = header.durationMs,
            codec = header.codec,
            sampleRateHz = header.sampleRateHz,
            bitDepth = header.bitDepth,
            bitrateKbps = header.bitrateKbps,
            channels = header.channels,
            fileSizeBytes = contentLength,
            isLossless = header.isLossless,
            isHiRes = header.isHiRes
        )

        repository.upsertTrack(track)
        val count = repository.countTracksForSource(sourceId)
        repository.updateSourceScanStats(sourceId, System.currentTimeMillis(), count)
        return 1
    }

    private suspend fun importM3uPlaylist(playlistUrl: String, catalogName: String): Int {
        val req = Request.Builder().url(playlistUrl).get().build()
        val content = okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Failed to fetch playlist (HTTP ${resp.code})")
            resp.body?.string().orEmpty()
        }

        val baseHttpUrl = playlistUrl.toHttpUrlOrNull()!!
        val sourceId = "catalog_" + LocalFolderScanner.sha256(playlistUrl).take(16)
        repository.upsertSource(
            MediaSourceEntity(
                id = sourceId,
                type = SourceType.DIRECT_URL,
                name = catalogName,
                rootUri = playlistUrl,
                lastScannedAt = System.currentTimeMillis()
            )
        )

        val tracks = mutableListOf<TrackEntity>()
        var pendingTitle: String? = null
        var pendingArtist: String? = null
        var trackIndex = 1

        content.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                val info = line.substringAfter(',', "").trim()
                if (info.contains(" - ")) {
                    pendingArtist = info.substringBefore(" - ").trim()
                    pendingTitle = info.substringAfter(" - ").trim()
                } else if (info.isNotBlank()) {
                    pendingTitle = info
                }
            } else if (!line.startsWith("#")) {
                val resolved = baseHttpUrl.resolve(line)?.toString() ?: line
                val fileName = resolved.substringAfterLast('/').substringBefore('?')
                val (codec, isLossless) = AudioHeaderParser.inferCodecFromExtension(fileName)
                tracks.add(
                    TrackEntity(
                        id = LocalFolderScanner.sha256("$sourceId|$resolved").take(24),
                        sourceId = sourceId,
                        sourceType = TrackOrigin.CLOUD,
                        streamUri = resolved,
                        relativePath = fileName,
                        title = pendingTitle ?: LocalFolderScanner.cleanTitleFromFileName(fileName),
                        artist = pendingArtist ?: catalogName,
                        album = catalogName,
                        trackNumber = trackIndex++,
                        codec = codec,
                        isLossless = isLossless,
                        isHiRes = false
                    )
                )
                pendingTitle = null
                pendingArtist = null
            }
        }

        if (tracks.isEmpty()) {
            throw IllegalStateException("No playable audio URLs found in playlist.")
        }
        repository.upsertTracks(tracks)
        repository.updateSourceScanStats(sourceId, System.currentTimeMillis(), tracks.size)
        return tracks.size
    }

    private suspend fun importJsonCatalog(catalogUrl: String, catalogName: String): Int {
        val req = Request.Builder().url(catalogUrl).get().build()
        val body = okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Failed to fetch JSON catalog (HTTP ${resp.code})")
            resp.body?.string().orEmpty()
        }

        val rootTrimmed = body.trim()
        val array = if (rootTrimmed.startsWith("[")) {
            JSONArray(rootTrimmed)
        } else {
            JSONObject(rootTrimmed).optJSONArray("tracks")
                ?: throw IllegalStateException("JSON catalog must be a track array or contain a 'tracks' array.")
        }

        val sourceId = "catalog_" + LocalFolderScanner.sha256(catalogUrl).take(16)
        repository.upsertSource(
            MediaSourceEntity(
                id = sourceId,
                type = SourceType.DIRECT_URL,
                name = catalogName,
                rootUri = catalogUrl,
                lastScannedAt = System.currentTimeMillis()
            )
        )

        val tracks = mutableListOf<TrackEntity>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val url = obj.optString("url").ifBlank { obj.optString("streamUrl") }
            if (url.isBlank()) continue
            val fileName = url.substringAfterLast('/').substringBefore('?')
            val (inferredCodec, inferredLossless) = AudioHeaderParser.inferCodecFromExtension(fileName)
            val codec = obj.optString("codec").ifBlank { inferredCodec }.uppercase()
            val sampleRate = obj.optInt("sampleRateHz", 0)
            val bitDepth = obj.optInt("bitDepth", 0)
            val isLossless = obj.optBoolean("isLossless", inferredLossless || codec in setOf("FLAC", "WAV", "ALAC", "AIFF"))
            val isHiRes = isLossless && (bitDepth >= 24 || sampleRate > 48_000)

            tracks.add(
                TrackEntity(
                    id = LocalFolderScanner.sha256("$sourceId|$url").take(24),
                    sourceId = sourceId,
                    sourceType = TrackOrigin.CLOUD,
                    streamUri = url,
                    relativePath = fileName,
                    title = obj.optString("title").ifBlank { LocalFolderScanner.cleanTitleFromFileName(fileName) },
                    artist = obj.optString("artist").ifBlank { catalogName },
                    album = obj.optString("album").ifBlank { catalogName },
                    trackNumber = obj.optInt("trackNumber", i + 1),
                    durationMs = obj.optLong("durationMs", 0L),
                    codec = codec,
                    sampleRateHz = sampleRate,
                    bitDepth = bitDepth,
                    bitrateKbps = obj.optInt("bitrateKbps", 0),
                    fileSizeBytes = obj.optLong("fileSizeBytes", 0L),
                    isLossless = isLossless,
                    isHiRes = isHiRes
                )
            )
        }

        if (tracks.isEmpty()) {
            throw IllegalStateException("No valid tracks found in JSON catalog.")
        }
        repository.upsertTracks(tracks)
        repository.updateSourceScanStats(sourceId, System.currentTimeMillis(), tracks.size)
        return tracks.size
    }
}
