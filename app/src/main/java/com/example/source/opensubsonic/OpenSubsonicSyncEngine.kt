package com.example.source.opensubsonic

import android.util.Log
import com.example.data.local.MediaSourceEntity
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.repo.PureBitRepository
import com.example.source.LocalFolderScanner
import com.example.source.ScanProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

/**
 * Result emitted after successfully connecting and indexing an OpenSubsonic server.
 */
data class OpenSubsonicSyncResult(
    val source: MediaSourceEntity,
    val serverInfo: OpenSubsonicServerInfo,
    val syncedTrackCount: Int
)

/**
 * Pure-Kotlin mapper converting normalized [OpenSubsonicSong] DTOs into Room [TrackEntity] rows.
 *
 * Security & durability guarantees:
 * - Writes ONLY unsigned logical `/rest/stream?id=...&format=raw` and `/rest/getCoverArt` URLs
 *   (zero passwords, salts, MD5 tokens, or API keys ever enter `purebit_library.db`).
 * - Preserves local `isFavorite`, `addedAt`, and previously-probed lossless specs across rescans.
 */
object OpenSubsonicTrackMapper {

    fun sourceIdFor(normalizedBaseUrl: String): String {
        val canonical = OpenSubsonicAuthSigner.normalizeBaseUrl(normalizedBaseUrl)
        return "opensubsonic_" + LocalFolderScanner.sha256(canonical).take(16)
    }

    fun trackIdFor(sourceId: String, songId: String): String {
        return LocalFolderScanner.sha256("$sourceId|os|$songId").take(24)
    }

    fun inferCodecAndLossless(
        suffix: String,
        contentType: String,
        bitDepth: Int = 0,
        bitRateKbps: Int = 0
    ): Pair<String, Boolean> {
        val ext = suffix.trim().trimStart('.').lowercase(Locale.US)
        val mime = contentType.trim().lowercase(Locale.US)

        return when (ext) {
            "flac" -> "FLAC" to true
            "wav", "wave" -> "WAV" to true
            "aiff", "aif", "aifc" -> "AIFF" to true
            "alac" -> "ALAC" to true
            "wv" -> "WAVPACK" to true
            "ape" -> "APE" to true
            "dsf", "dff" -> "DSD" to true
            "m4a", "mp4" -> {
                val isAlac = mime.contains("alac") || bitDepth >= 16 || bitRateKbps >= 500
                if (isAlac) "ALAC" to true else "M4A" to false
            }
            "opus" -> "OPUS" to false
            "ogg", "oga" -> "VORBIS" to false
            "mp3" -> "MP3" to false
            "aac" -> "AAC" to false
            else -> when {
                mime.contains("flac") -> "FLAC" to true
                mime.contains("wav") || mime.contains("wave") -> "WAV" to true
                mime.contains("aiff") || mime.contains("aif") -> "AIFF" to true
                mime.contains("alac") -> "ALAC" to true
                mime.contains("wavpack") -> "WAVPACK" to true
                mime.contains("dsd") || mime.contains("dsf") -> "DSD" to true
                mime.contains("opus") -> "OPUS" to false
                mime.contains("ogg") || mime.contains("vorbis") -> "VORBIS" to false
                mime.contains("mpeg") || mime.contains("mp3") -> "MP3" to false
                mime.contains("aac") || mime.contains("mp4") -> "M4A" to false
                else -> ext.uppercase(Locale.US).ifBlank { "AUDIO" } to false
            }
        }
    }

    fun mapSongToTrackEntity(
        source: MediaSourceEntity,
        song: OpenSubsonicSong,
        prior: TrackEntity? = null,
        nowMs: Long = System.currentTimeMillis()
    ): TrackEntity {
        val trackId = trackIdFor(source.id, song.id)
        val unsignedStreamUrl = OpenSubsonicAuthSigner.buildUnsignedStreamUrl(
            baseUrl = source.rootUri,
            songId = song.id
        )
        val unsignedArtworkUrl = song.coverArtId
            .takeIf { it.isNotBlank() }
            ?.let { coverId ->
                OpenSubsonicAuthSigner.buildUnsignedCoverArtUrl(
                    baseUrl = source.rootUri,
                    coverArtId = coverId,
                    sizePx = 600
                )
            }

        val effectiveBitDepth = when {
            song.bitDepth > 0 -> song.bitDepth
            prior != null && prior.bitDepth > 0 -> prior.bitDepth
            else -> 0
        }
        val effectiveSampleRate = when {
            song.sampleRateHz > 0 -> song.sampleRateHz
            prior != null && prior.sampleRateHz > 0 -> prior.sampleRateHz
            else -> 0
        }
        val effectiveChannels = when {
            song.channelCount > 0 -> song.channelCount
            prior != null && prior.channels > 0 -> prior.channels
            else -> 2
        }
        val effectiveDurationMs = when {
            song.durationMs > 0L -> song.durationMs
            prior != null && prior.durationMs > 0L -> prior.durationMs
            else -> 0L
        }
        val effectiveBitrate = when {
            song.bitRateKbps > 0 -> song.bitRateKbps
            effectiveDurationMs > 0L && song.sizeBytes > 0L ->
                ((song.sizeBytes * 8L) / effectiveDurationMs).toInt().coerceAtLeast(0)
            prior != null && prior.bitrateKbps > 0 -> prior.bitrateKbps
            else -> 0
        }

        val (codec, isLossless) = inferCodecAndLossless(
            suffix = song.suffix,
            contentType = song.contentType,
            bitDepth = effectiveBitDepth,
            bitRateKbps = effectiveBitrate
        )
        val isHiRes = isLossless && (effectiveBitDepth >= 24 || effectiveSampleRate > 48_000)

        val fallbackRelPath = buildString {
            if (song.album.isNotBlank()) append(song.album).append('/')
            append(song.title.ifBlank { song.id })
            if (song.suffix.isNotBlank()) append('.').append(song.suffix)
        }

        return TrackEntity(
            id = trackId,
            sourceId = source.id,
            sourceType = TrackOrigin.CLOUD,
            streamUri = unsignedStreamUrl,
            relativePath = song.path.ifBlank { fallbackRelPath },
            title = song.title.ifBlank { "Untitled Track" },
            artist = song.artist.ifBlank { "Unknown Artist" },
            album = song.album.ifBlank { source.name },
            albumArtist = song.albumArtist,
            composer = song.composer,
            trackNumber = song.trackNumber.coerceAtLeast(0),
            discNumber = if (song.discNumber > 0) song.discNumber else 1,
            year = song.year.coerceAtLeast(0),
            genre = song.genre,
            durationMs = effectiveDurationMs,
            artworkPath = unsignedArtworkUrl,
            codec = codec,
            sampleRateHz = effectiveSampleRate,
            bitDepth = effectiveBitDepth,
            bitrateKbps = effectiveBitrate,
            channels = effectiveChannels,
            fileSizeBytes = song.sizeBytes.coerceAtLeast(0L),
            isLossless = isLossless,
            isHiRes = isHiRes,
            isFavorite = prior?.isFavorite ?: false,
            addedAt = prior?.addedAt ?: nowMs,
            modifiedAt = nowMs
        )
    }
}

/**
 * Orchestrates OpenSubsonic connection testing, credential persistence (DataStore-only),
 * full catalog indexing, incremental rescanning, and progress reporting on [Dispatchers.IO].
 */
class OpenSubsonicSyncEngine(
    private val client: OpenSubsonicClient,
    private val repository: PureBitRepository
) {

    /**
     * Tests reachability and authentication without saving credentials or mutating Room.
     */
    suspend fun testConnection(
        baseUrl: String,
        username: String,
        secret: String,
        authMode: OpenSubsonicAuthMode
    ): Result<OpenSubsonicServerInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val credentials = validateAndBuildCredentials(baseUrl, username, secret, authMode)
            client.pingAndProbe(credentials)
        }.recoverCatching { err ->
            throw sanitizeThrowable(err)
        }
    }

    /**
     * Verifies server connectivity first, persists credentials exclusively in [PureBitPreferences],
     * upserts the [MediaSourceEntity], and indexes the full catalog into `purebit_library.db`.
     */
    suspend fun saveAndSyncServer(
        name: String,
        baseUrl: String,
        username: String,
        secret: String,
        authMode: OpenSubsonicAuthMode,
        onProgress: (ScanProgress) -> Unit = {}
    ): Result<OpenSubsonicSyncResult> = withContext(Dispatchers.IO) {
        runCatching {
            val credentials = validateAndBuildCredentials(baseUrl, username, secret, authMode)
            onProgress(
                ScanProgress(
                    isScanning = true,
                    sourceName = name.trim().ifBlank { "OpenSubsonic" },
                    scannedFiles = 0,
                    currentFileName = "Verifying server & OpenSubsonic capabilities..."
                )
            )
            val serverInfo = client.pingAndProbe(credentials)
            val normalizedBase = serverInfo.normalizedBaseUrl
            val normalizedCreds = credentials.copy(baseUrl = normalizedBase)

            repository.preferences.saveOpenSubsonicCredentials(normalizedCreds)

            val defaultHost = normalizedBase.toHttpUrlOrNull()?.host ?: "OpenSubsonic Server"
            val effectiveName = name.trim().ifBlank {
                if (serverInfo.serverType.isNotBlank()) {
                    "${serverInfo.serverType.replaceFirstChar { it.uppercase(Locale.US) }} ($defaultHost)"
                } else {
                    defaultHost
                }
            }

            val source = MediaSourceEntity(
                id = OpenSubsonicTrackMapper.sourceIdFor(normalizedBase),
                type = SourceType.OPENSUBSONIC,
                name = effectiveName,
                rootUri = normalizedBase,
                username = if (authMode == OpenSubsonicAuthMode.API_KEY) {
                    "API Key"
                } else {
                    normalizedCreds.username.ifBlank { null }
                },
                lastScannedAt = System.currentTimeMillis()
            )
            repository.upsertSource(source)

            val syncedCount = syncExistingSource(
                source = source,
                explicitCredentials = normalizedCreds,
                onProgress = onProgress
            ).getOrThrow()

            OpenSubsonicSyncResult(
                source = source.copy(trackCount = syncedCount),
                serverInfo = serverInfo,
                syncedTrackCount = syncedCount
            )
        }.onFailure { err ->
            onProgress(ScanProgress(isScanning = false))
            Log.e(TAG, "Failed to save and sync OpenSubsonic server: ${OpenSubsonicAuthSigner.redactUrl(err.message.orEmpty())}")
        }.recoverCatching { err ->
            throw sanitizeThrowable(err)
        }
    }

    /**
     * Rescans an existing OpenSubsonic [source], preserving existing offline download links,
     * playlist memberships, and local favorite flags via Room `@Upsert`.
     */
    suspend fun syncExistingSource(
        source: MediaSourceEntity,
        explicitCredentials: OpenSubsonicCredentials? = null,
        onProgress: (ScanProgress) -> Unit = {}
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val credentials = explicitCredentials
                ?: repository.preferences.getCachedOpenSubsonicCredentialsByBaseUrl(source.rootUri)
                ?: run {
                    repository.preferences.preloadAuthCache()
                    repository.preferences.getCachedOpenSubsonicCredentialsByBaseUrl(source.rootUri)
                }
                ?: throw OpenSubsonicException(
                    message = "Missing saved credentials for '${source.name}'. Remove and reconnect this server."
                )

            onProgress(
                ScanProgress(
                    isScanning = true,
                    sourceName = source.name,
                    scannedFiles = 0,
                    currentFileName = "Fetching album catalog..."
                )
            )

            val songs = client.fetchAllCatalogSongs(credentials) { scannedAlbums, scannedSongs, currentLabel ->
                onProgress(
                    ScanProgress(
                        isScanning = true,
                        sourceName = source.name,
                        scannedFiles = scannedSongs,
                        currentFileName = if (currentLabel.isNotBlank()) {
                            "$currentLabel ($scannedAlbums albums)"
                        } else {
                            "Scanned $scannedAlbums albums"
                        }
                    )
                )
            }

            // Load existing tracks once in O(1) map lookup to preserve local favorites & timestamps
            val priorMap = repository.getTracksBySource(source.id).associateBy { it.id }
            val nowMs = System.currentTimeMillis()
            val mappedTracks = songs.map { song ->
                val expectedId = OpenSubsonicTrackMapper.trackIdFor(source.id, song.id)
                OpenSubsonicTrackMapper.mapSongToTrackEntity(
                    source = source,
                    song = song,
                    prior = priorMap[expectedId],
                    nowMs = nowMs
                )
            }

            val keepIds = mappedTracks.map { it.id }
            if (mappedTracks.isNotEmpty()) {
                repository.upsertTracks(mappedTracks)
            }
            repository.pruneMissingSourceTracks(source.id, keepIds)
            repository.updateSourceScanStats(
                sourceId = source.id,
                timestamp = nowMs,
                trackCount = mappedTracks.size
            )
            onProgress(ScanProgress(isScanning = false))
            mappedTracks.size
        }.onFailure { err ->
            onProgress(ScanProgress(isScanning = false))
            Log.e(
                TAG,
                "OpenSubsonic sync failed for ${source.name}: ${OpenSubsonicAuthSigner.redactUrl(err.message.orEmpty())}"
            )
        }.recoverCatching { err ->
            throw sanitizeThrowable(err)
        }
    }

    private fun validateAndBuildCredentials(
        baseUrl: String,
        username: String,
        secret: String,
        authMode: OpenSubsonicAuthMode
    ): OpenSubsonicCredentials {
        val normalizedBase = OpenSubsonicAuthSigner.normalizeBaseUrl(baseUrl)
        val trimmedUser = username.trim()
        val trimmedSecret = secret.trim()

        when (authMode) {
            OpenSubsonicAuthMode.API_KEY -> {
                require(trimmedSecret.isNotEmpty()) { "API Key is required for API Key authentication." }
            }
            OpenSubsonicAuthMode.SALTED_TOKEN,
            OpenSubsonicAuthMode.LEGACY_HEX_PASSWORD -> {
                require(trimmedUser.isNotEmpty()) { "Username is required." }
                require(trimmedSecret.isNotEmpty()) { "Password is required." }
            }
        }

        return OpenSubsonicCredentials(
            baseUrl = normalizedBase,
            username = trimmedUser,
            secret = trimmedSecret,
            authMode = authMode
        )
    }

    private fun sanitizeThrowable(err: Throwable): Throwable {
        val rawMsg = err.message ?: return err
        val safeMsg = OpenSubsonicAuthSigner.redactUrl(rawMsg)
        return if (safeMsg == rawMsg) {
            err
        } else {
            OpenSubsonicException(
                subsonicCode = (err as? OpenSubsonicException)?.subsonicCode,
                message = safeMsg,
                cause = err.cause
            )
        }
    }

    companion object {
        private const val TAG = "OpenSubsonicSyncEngine"
    }
}
