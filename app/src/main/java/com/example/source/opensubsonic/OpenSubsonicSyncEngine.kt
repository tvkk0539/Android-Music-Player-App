package com.example.source.opensubsonic

import android.util.Log
import com.example.audio.ReplayGainSource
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
import kotlin.math.pow

/**
 * Result emitted after successfully connecting and indexing an OpenSubsonic server.
 */
data class OpenSubsonicSyncResult(
    val source: MediaSourceEntity,
    val serverInfo: OpenSubsonicServerInfo,
    val syncedTrackCount: Int
)

/**
 * Live capability, catalog telemetry, and server playlist snapshot shown in the
 * editorial OpenSubsonic Server Inspector sheet.
 */
data class OpenSubsonicServerInspection(
    val source: MediaSourceEntity,
    val serverInfo: OpenSubsonicServerInfo,
    val authMode: OpenSubsonicAuthMode,
    val discoveryUrl: String = "",
    val twoWayStarSyncEnabled: Boolean = false,
    val pendingStarOutboxCount: Int = 0,
    val scrobbleSyncEnabled: Boolean = false,
    val pendingScrobbleOutboxCount: Int = 0,
    val indexedTrackCount: Int,
    val indexedAlbumCount: Int,
    val indexedArtistCount: Int,
    val hiResTrackCount: Int,
    val losslessTrackCount: Int,
    val playlists: List<OpenSubsonicPlaylistSummary>,
    val playlistFetchWarning: String? = null
)

/**
 * Pure entry representing a track whose `streamUri` and/or `artworkPath` must be rewritten
 * in place during an OpenSubsonic server URL rotation.
 */
data class RewrittenTrackUriEntry(
    val trackId: String,
    val streamUri: String,
    val artworkPath: String?
)

/**
 * Result returned after validating and atomically rotating an OpenSubsonic server URL in place.
 */
data class OpenSubsonicUrlUpdateResult(
    val updatedSource: MediaSourceEntity,
    val serverInfo: OpenSubsonicServerInfo,
    val rewrittenTrackCount: Int,
    val discoveryUrl: String
)

/**
 * Pure import plan for bringing a server playlist into PureBit's local Library Playlists
 * while guaranteeing every playlist entry points to a valid unsigned `TrackEntity`.
 */
data class OpenSubsonicPlaylistImportPlan(
    val orderedTrackIds: List<String>,
    val tracksToUpsert: List<TrackEntity>
)

/**
 * Outcome returned after importing an OpenSubsonic server playlist into Library Playlists.
 */
data class OpenSubsonicPlaylistImportResult(
    val playlistId: String,
    val playlistName: String,
    val importedTrackCount: Int,
    val newlyIndexedTrackCount: Int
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

    private val EAC3_HINT_REGEX = Regex(
        pattern = """\b(e-?ac-?3|ec-?3|atmos)\b|dolby\s+digital\s+plus""",
        option = RegexOption.IGNORE_CASE
    )
    private val AC3_HINT_REGEX = Regex(
        pattern = """\bac-?3\b""",
        option = RegexOption.IGNORE_CASE
    )
    private val AAC_HINT_REGEX = Regex(
        pattern = """\b(aac|he-?aac|aac-?lc)\b|mp4a\.40""",
        option = RegexOption.IGNORE_CASE
    )
    private val ALAC_HINT_REGEX = Regex(
        pattern = """\balac\b""",
        option = RegexOption.IGNORE_CASE
    )

    fun inferCodecAndLossless(
        suffix: String,
        contentType: String,
        bitDepth: Int = 0,
        bitRateKbps: Int = 0,
        qualityHint: String = ""
    ): Pair<String, Boolean> {
        val ext = suffix.trim().trimStart('.').lowercase(Locale.US)
        val mime = contentType.trim().lowercase(Locale.US)
        val hint = qualityHint.trim()

        val isExplicitAlac = mime.contains("alac") || ALAC_HINT_REGEX.containsMatchIn(hint)
        val isEac3 = !isExplicitAlac && (
            mime.contains("eac3") ||
                mime.contains("e-ac-3") ||
                mime.contains("ec-3") ||
                EAC3_HINT_REGEX.containsMatchIn(hint)
            )
        val isAc3 = !isExplicitAlac && !isEac3 && (
            mime.contains("ac3") ||
                mime.contains("ac-3") ||
                AC3_HINT_REGEX.containsMatchIn(hint)
            )
        val isExplicitAac = !isExplicitAlac && (
            mime.contains("aac") ||
                mime.contains("mp4a") ||
                AAC_HINT_REGEX.containsMatchIn(hint)
            )

        return when (ext) {
            "flac" -> "FLAC" to true
            "wav", "wave" -> "WAV" to true
            "aiff", "aif", "aifc" -> "AIFF" to true
            "alac" -> "ALAC" to true
            "wv" -> "WAVPACK" to true
            "ape" -> "APE" to true
            "dsf", "dff" -> "DSD" to true
            "eac3", "ec3" -> "E-AC-3" to false
            "ac3" -> "AC-3" to false
            "m4a", "mp4" -> when {
                isEac3 -> "E-AC-3" to false
                isAc3 -> "AC-3" to false
                isExplicitAac -> "AAC" to false
                isExplicitAlac || bitDepth >= 16 || bitRateKbps >= 500 -> "ALAC" to true
                else -> "M4A" to false
            }
            "opus" -> "OPUS" to false
            "ogg", "oga" -> "VORBIS" to false
            "mp3" -> "MP3" to false
            "aac" -> "AAC" to false
            else -> when {
                isEac3 -> "E-AC-3" to false
                isAc3 -> "AC-3" to false
                mime.contains("flac") -> "FLAC" to true
                mime.contains("wav") || mime.contains("wave") -> "WAV" to true
                mime.contains("aiff") || mime.contains("aif") -> "AIFF" to true
                isExplicitAlac -> "ALAC" to true
                mime.contains("wavpack") -> "WAVPACK" to true
                mime.contains("dsd") || mime.contains("dsf") -> "DSD" to true
                mime.contains("opus") -> "OPUS" to false
                mime.contains("ogg") || mime.contains("vorbis") -> "VORBIS" to false
                mime.contains("mpeg") || mime.contains("mp3") -> "MP3" to false
                isExplicitAac -> "AAC" to false
                mime.contains("mp4") -> "M4A" to false
                else -> ext.uppercase(Locale.US).ifBlank { "AUDIO" } to false
            }
        }
    }

    fun mapSongToTrackEntity(
        source: MediaSourceEntity,
        song: OpenSubsonicSong,
        prior: TrackEntity? = null,
        nowMs: Long = System.currentTimeMillis(),
        mergeServerStarred: Boolean = false,
        suppressInboundStar: Boolean = false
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

        val qualityHint = listOfNotNull(
            song.neonForensics?.qualityBadge,
            song.album,
            song.path
        ).joinToString(" ")
        val (codec, isLossless) = inferCodecAndLossless(
            suffix = song.suffix,
            contentType = song.contentType,
            bitDepth = effectiveBitDepth,
            bitRateKbps = effectiveBitrate,
            qualityHint = qualityHint
        )
        val isHiRes = isLossless && (effectiveBitDepth >= 24 || effectiveSampleRate > 48_000)

        val fallbackRelPath = buildString {
            if (song.album.isNotBlank()) append(song.album).append('/')
            append(song.title.ifBlank { song.id })
            if (song.suffix.isNotBlank()) append('.').append(song.suffix)
        }

        val serverTrackGain = song.replayGain?.trackGain?.takeIf { it.isFinite() }
            ?: song.neonForensics?.lufs
                ?.takeIf { it.isFinite() }
                ?.let { (-18.0 - it).coerceIn(-30.0, 24.0) }
        val serverTrackPeak = song.replayGain?.trackPeak?.takeIf { it.isFinite() && it > 0.0 }
            ?: song.neonForensics?.truePeakDbtp
                ?.takeIf { it.isFinite() }
                ?.let { 10.0.pow(it / 20.0).coerceIn(0.0001, 2.0) }
        val serverAlbumGain = song.replayGain?.albumGain?.takeIf { it.isFinite() }
        val serverAlbumPeak = song.replayGain?.albumPeak?.takeIf { it.isFinite() && it > 0.0 }
        val serverHasReplayGain = serverTrackGain != null ||
            serverTrackPeak != null ||
            serverAlbumGain != null ||
            serverAlbumPeak != null

        val priorEmbedded = prior?.embeddedReplayGainProfile
        val priorR128 = prior?.r128ReplayGainProfile
        val preserveR128 = priorR128 != null || prior?.isAnalyzedByR128 == true
        val preserveLocalFileTags = !serverHasReplayGain && priorEmbedded != null

        val effectiveRgTrackGain = when {
            preserveR128 -> priorR128?.trackGainDb ?: prior?.replayGainTrackGainDb
            preserveLocalFileTags -> priorEmbedded?.trackGainDb
            serverHasReplayGain -> serverTrackGain
            else -> null
        }
        val effectiveRgTrackPeak = when {
            preserveR128 -> priorR128?.trackPeak ?: prior?.replayGainTrackPeak
            preserveLocalFileTags -> priorEmbedded?.trackPeak
            serverHasReplayGain -> serverTrackPeak
            else -> null
        }
        val effectiveRgAlbumGain = when {
            preserveR128 -> priorR128?.albumGainDb ?: prior?.replayGainAlbumGainDb
            preserveLocalFileTags -> priorEmbedded?.albumGainDb
            serverHasReplayGain -> serverAlbumGain
            else -> null
        }
        val effectiveRgAlbumPeak = when {
            preserveR128 -> priorR128?.albumPeak ?: prior?.replayGainAlbumPeak
            preserveLocalFileTags -> priorEmbedded?.albumPeak
            serverHasReplayGain -> serverAlbumPeak
            else -> null
        }
        val effectiveRgSource = when {
            preserveR128 -> ReplayGainSource.PUREBIT_R128_ENGINE.dbValue
            preserveLocalFileTags -> ReplayGainSource.EMBEDDED_TAG.dbValue
            serverHasReplayGain -> ReplayGainSource.OPENSUBSONIC_SERVER.dbValue
            else -> ReplayGainSource.NONE.dbValue
        }
        val effectiveRgAnalyzedAt = if (preserveR128) prior?.replayGainAnalyzedAt else null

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
            isFavorite = if (mergeServerStarred && !suppressInboundStar) {
                (prior?.isFavorite ?: false) || song.isStarred
            } else {
                prior?.isFavorite ?: false
            },
            addedAt = prior?.addedAt ?: nowMs,
            modifiedAt = nowMs,
            replayGainTrackGainDb = effectiveRgTrackGain,
            replayGainTrackPeak = effectiveRgTrackPeak,
            replayGainAlbumGainDb = effectiveRgAlbumGain,
            replayGainAlbumPeak = effectiveRgAlbumPeak,
            replayGainSource = effectiveRgSource,
            replayGainAnalyzedAt = effectiveRgAnalyzedAt,
            embeddedRgTrackGainDb = priorEmbedded?.trackGainDb,
            embeddedRgTrackPeak = priorEmbedded?.trackPeak,
            embeddedRgAlbumGainDb = priorEmbedded?.albumGainDb,
            embeddedRgAlbumPeak = priorEmbedded?.albumPeak,
            serverRgTrackGainDb = serverTrackGain,
            serverRgTrackPeak = serverTrackPeak,
            serverRgAlbumGainDb = serverAlbumGain,
            serverRgAlbumPeak = serverAlbumPeak,
            r128RgTrackGainDb = priorR128?.trackGainDb,
            r128RgTrackPeak = priorR128?.trackPeak,
            r128RgAlbumGainDb = priorR128?.albumGainDb,
            r128RgAlbumPeak = priorR128?.albumPeak,
            forensicsMasteringGrade = song.neonForensics?.masteringGrade?.trim()?.takeIf { it.isNotEmpty() },
            forensicsDrScore = song.neonForensics?.drScore,
            forensicsLufs = song.neonForensics?.lufs,
            forensicsTruePeakDbtp = song.neonForensics?.truePeakDbtp,
            forensicsTranscodeVerdict = song.neonForensics?.transcodeVerdict?.trim()?.takeIf { it.isNotEmpty() },
            forensicsAuthenticityBadge = song.neonForensics?.authenticityBadge?.trim()?.takeIf { it.isNotEmpty() },
            forensicsNyquistKhz = song.neonForensics?.nyquistKhz,
            forensicsQualityBadge = song.neonForensics?.qualityBadge?.trim()?.takeIf { it.isNotEmpty() }
        )
    }

    /**
     * Plans a deterministic, deduplicated playlist import preserving server song order.
     * Existing indexed tracks for [source] are reused directly; any server playlist songs
     * not yet in Room are mapped with unsigned logical URLs so they are immediately playable.
     */
    fun planPlaylistImport(
        source: MediaSourceEntity,
        serverSongs: List<OpenSubsonicSong>,
        existingSourceTracks: List<TrackEntity>,
        nowMs: Long = System.currentTimeMillis()
    ): OpenSubsonicPlaylistImportPlan {
        val existingById = existingSourceTracks.associateBy { it.id }
        val orderedIds = ArrayList<String>(serverSongs.size)
        val seenIds = HashSet<String>(serverSongs.size)
        val missingTracks = ArrayList<TrackEntity>()

        for (song in serverSongs) {
            if (song.id.isBlank()) continue
            val trackId = trackIdFor(source.id, song.id)
            if (!seenIds.add(trackId)) continue
            orderedIds.add(trackId)
            if (!existingById.containsKey(trackId)) {
                missingTracks.add(
                    mapSongToTrackEntity(
                        source = source,
                        song = song,
                        prior = null,
                        nowMs = nowMs
                    )
                )
            }
        }

        return OpenSubsonicPlaylistImportPlan(
            orderedTrackIds = orderedIds,
            tracksToUpsert = missingTracks
        )
    }

    /**
     * Computes deterministic in-place URI rewrites for all [tracks] belonging to a rotated
     * OpenSubsonic server, preserving `TrackEntity.id`, offline downloads, playlists, and Vault links.
     */
    fun planTrackUrlRewrite(
        tracks: List<TrackEntity>,
        oldBaseUrl: String,
        newBaseUrl: String
    ): List<RewrittenTrackUriEntry> {
        val normalizedOld = OpenSubsonicAuthSigner.normalizeBaseUrl(oldBaseUrl)
        val normalizedNew = OpenSubsonicAuthSigner.normalizeBaseUrl(newBaseUrl)
        if (normalizedOld.equals(normalizedNew, ignoreCase = true)) {
            return emptyList()
        }

        val updates = ArrayList<RewrittenTrackUriEntry>(tracks.size)
        for (track in tracks) {
            val rewrittenStream = OpenSubsonicAuthSigner.rewriteEndpointBaseUrl(
                existingUrl = track.streamUri,
                oldBaseUrl = normalizedOld,
                newBaseUrl = normalizedNew
            )
            val rewrittenArtwork = track.artworkPath?.let { art ->
                OpenSubsonicAuthSigner.rewriteEndpointBaseUrl(
                    existingUrl = art,
                    oldBaseUrl = normalizedOld,
                    newBaseUrl = normalizedNew
                )
            }
            if (rewrittenStream != track.streamUri || rewrittenArtwork != track.artworkPath) {
                updates.add(
                    RewrittenTrackUriEntry(
                        trackId = track.id,
                        streamUri = rewrittenStream,
                        artworkPath = rewrittenArtwork
                    )
                )
            }
        }
        return updates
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
        discoveryUrl: String = "",
        onProgress: (ScanProgress) -> Unit = {}
    ): Result<OpenSubsonicSyncResult> = withContext(Dispatchers.IO) {
        runCatching {
            val credentials = validateAndBuildCredentials(
                baseUrl = baseUrl,
                username = username,
                secret = secret,
                authMode = authMode,
                discoveryUrl = discoveryUrl
            )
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
            val credentials = resolveCredentials(source, explicitCredentials)

            // Step A: Replay any queued offline star/unstar & scrobble operations BEFORE pulling catalog updates
            val replayResult = replayPendingStars(
                source = source,
                credentials = credentials,
                onProgress = onProgress
            )
            replayPendingScrobbles(
                source = source,
                credentials = credentials,
                onProgress = onProgress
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
                    nowMs = nowMs,
                    mergeServerStarred = credentials.twoWayStarSyncEnabled,
                    suppressInboundStar = replayResult.failedUnstarSongIds.contains(song.id)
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

    /**
     * Probes live OpenSubsonic server metadata, supported extensions, local catalog telemetry,
     * and server playlists for the editorial Server Inspector sheet.
     */
    suspend fun inspectServer(
        source: MediaSourceEntity
    ): Result<OpenSubsonicServerInspection> = withContext(Dispatchers.IO) {
        runCatching {
            val credentials = resolveCredentials(source)
            val serverInfo = client.pingAndProbe(credentials)
            val indexedTracks = repository.getTracksBySource(source.id)

            val albumCount = indexedTracks
                .map { it.album.trim().lowercase(Locale.US) }
                .filter { it.isNotEmpty() }
                .toSet()
                .size
            val artistCount = indexedTracks
                .map { it.artist.trim().lowercase(Locale.US) }
                .filter { it.isNotEmpty() }
                .toSet()
                .size
            val hiResCount = indexedTracks.count { it.isHiRes }
            val losslessCount = indexedTracks.count { it.isLossless }

            var playlistWarning: String? = null
            val playlists = runCatching {
                client.fetchPlaylists(credentials)
            }.getOrElse { err ->
                playlistWarning = OpenSubsonicAuthSigner.redactUrl(
                    err.localizedMessage ?: "Playlists endpoint unavailable on this server."
                )
                emptyList()
            }

            val pendingOutboxCount = repository.preferences.getPendingOpenSubsonicStarCount(source.id)
            val pendingScrobbleCount = repository.preferences.getPendingOpenSubsonicScrobbleCount(source.id)

            OpenSubsonicServerInspection(
                source = source,
                serverInfo = serverInfo,
                authMode = credentials.authMode,
                discoveryUrl = credentials.discoveryUrl,
                twoWayStarSyncEnabled = credentials.twoWayStarSyncEnabled,
                pendingStarOutboxCount = pendingOutboxCount,
                scrobbleSyncEnabled = credentials.scrobbleSyncEnabled,
                pendingScrobbleOutboxCount = pendingScrobbleCount,
                indexedTrackCount = indexedTracks.size,
                indexedAlbumCount = albumCount,
                indexedArtistCount = artistCount,
                hiResTrackCount = hiResCount,
                losslessTrackCount = losslessCount,
                playlists = playlists,
                playlistFetchWarning = playlistWarning
            )
        }.onFailure { err ->
            Log.e(
                TAG,
                "OpenSubsonic inspection failed for ${source.name}: ${OpenSubsonicAuthSigner.redactUrl(err.message.orEmpty())}"
            )
        }.recoverCatching { err ->
            throw sanitizeThrowable(err)
        }
    }

    /**
     * Resolves an optional private Discovery JSON URL returning `{"web_url": "https://..."}`
     * without attaching OpenSubsonic credentials.
     */
    suspend fun resolveDiscoveryUrl(discoveryUrl: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            client.resolveDiscoveryWebUrl(discoveryUrl)
        }.recoverCatching { err ->
            throw sanitizeThrowable(err)
        }
    }

    /**
     * Returns the saved optional Discovery JSON URL for [source], if configured.
     */
    suspend fun getSavedDiscoveryUrl(source: MediaSourceEntity): String = withContext(Dispatchers.IO) {
        runCatching {
            resolveCredentials(source).discoveryUrl
        }.getOrDefault("")
    }

    /**
     * Validates `/rest/ping` on [newBaseUrl] first, then atomically rotates an existing
     * OpenSubsonic server's URL in place:
     * - Preserves `source.id`, all `TrackEntity.id`s, `DownloadEntity` offline files,
     *   Library playlists, playback queue entries, and Lifetime Vault links.
     * - Migrates cached credentials in [PureBitPreferences] with zero unauthenticated gap.
     * - Rewrites `media_sources.root_uri`, `tracks.stream_uri`, and `tracks.artwork_path`
     *   in a single Room transaction.
     */
    suspend fun updateServerUrl(
        source: MediaSourceEntity,
        newBaseUrl: String,
        discoveryUrl: String? = null
    ): Result<OpenSubsonicUrlUpdateResult> = withContext(Dispatchers.IO) {
        runCatching {
            require(source.type == SourceType.OPENSUBSONIC) {
                "Only OpenSubsonic sources support in-place server URL rotation."
            }
            val normalizedNewBase = OpenSubsonicAuthSigner.normalizeBaseUrl(newBaseUrl)
            val existingCreds = resolveCredentials(source)
            val validatedDiscoveryUrl = when {
                discoveryUrl == null -> existingCreds.discoveryUrl
                discoveryUrl.isBlank() -> ""
                else -> OpenSubsonicAuthSigner.validateDiscoveryUrl(discoveryUrl)
            }

            // Guard against base URL collision with a different saved OpenSubsonic source
            val duplicateSource = repository.getAllSourcesOnce().firstOrNull { other ->
                other.id != source.id &&
                    other.type == SourceType.OPENSUBSONIC &&
                    runCatching { OpenSubsonicAuthSigner.normalizeBaseUrl(other.rootUri) }
                        .getOrElse { other.rootUri.trimEnd('/') }
                        .equals(normalizedNewBase, ignoreCase = true)
            }
            if (duplicateSource != null) {
                throw OpenSubsonicException(
                    message = "Server URL is already configured under '${duplicateSource.name}'."
                )
            }

            val candidateCreds = existingCreds.copy(
                baseUrl = normalizedNewBase,
                discoveryUrl = validatedDiscoveryUrl
            )
            // Pre-flight validation: never mutate DataStore or Room if the new URL cannot authenticate
            val serverInfo = client.pingAndProbe(candidateCreds)
            val finalNewBase = serverInfo.normalizedBaseUrl
            val finalCreds = candidateCreds.copy(baseUrl = finalNewBase)

            val existingTracks = repository.getTracksBySource(source.id)
            val rewrites = OpenSubsonicTrackMapper.planTrackUrlRewrite(
                tracks = existingTracks,
                oldBaseUrl = source.rootUri,
                newBaseUrl = finalNewBase
            )

            // Zero-gap credential migration first, then atomic Room UPDATE transaction
            repository.preferences.migrateOpenSubsonicCredentials(
                oldBaseUrl = source.rootUri,
                newCredentials = finalCreds
            )
            repository.updateOpenSubsonicServerUrlAtomically(
                sourceId = source.id,
                newRootUri = finalNewBase,
                rewrittenTrackUris = rewrites.map { entry ->
                    Triple(entry.trackId, entry.streamUri, entry.artworkPath)
                }
            )

            OpenSubsonicUrlUpdateResult(
                updatedSource = source.copy(rootUri = finalNewBase),
                serverInfo = serverInfo,
                rewrittenTrackCount = rewrites.size,
                discoveryUrl = validatedDiscoveryUrl
            )
        }.onFailure { err ->
            Log.e(
                TAG,
                "Failed to rotate OpenSubsonic URL for ${source.name}: ${OpenSubsonicAuthSigner.redactUrl(err.message.orEmpty())}"
            )
        }.recoverCatching { err ->
            throw sanitizeThrowable(err)
        }
    }

    /**
     * Imports a server-hosted OpenSubsonic playlist into PureBit's local Library Playlists.
     * Any songs present in the playlist that have not yet been indexed are upserted cleanly
     * with unsigned stream/cover URLs so playback works immediately without re-scanning first.
     */
    suspend fun importServerPlaylist(
        source: MediaSourceEntity,
        playlist: OpenSubsonicPlaylistSummary
    ): Result<OpenSubsonicPlaylistImportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val credentials = resolveCredentials(source)
            val serverSongs = client.fetchPlaylistSongs(credentials, playlist.id)
            val existingTracks = repository.getTracksBySource(source.id)
            val nowMs = System.currentTimeMillis()
            val plan = OpenSubsonicTrackMapper.planPlaylistImport(
                source = source,
                serverSongs = serverSongs,
                existingSourceTracks = existingTracks,
                nowMs = nowMs
            )

            if (plan.orderedTrackIds.isEmpty()) {
                throw OpenSubsonicException(
                    message = "Server playlist '${playlist.name}' contains no playable tracks."
                )
            }

            if (plan.tracksToUpsert.isNotEmpty()) {
                repository.upsertTracks(plan.tracksToUpsert)
                repository.updateSourceScanStats(
                    sourceId = source.id,
                    timestamp = nowMs,
                    trackCount = existingTracks.size + plan.tracksToUpsert.size
                )
            }

            val (isCollection, classifiedName) = OpenSubsonicPlaylistBadge.classify(playlist.name)
            val cleanName = classifiedName.ifBlank { "OpenSubsonic Playlist" }
            val created = repository.createPlaylist(
                name = cleanName,
                description = if (isCollection) {
                    "Collection imported from ${source.name}"
                } else {
                    "Imported from ${source.name}"
                }
            )
            plan.orderedTrackIds.forEach { trackId ->
                repository.addTrackToPlaylist(created.id, trackId)
            }

            OpenSubsonicPlaylistImportResult(
                playlistId = created.id,
                playlistName = created.name,
                importedTrackCount = plan.orderedTrackIds.size,
                newlyIndexedTrackCount = plan.tracksToUpsert.size
            )
        }.onFailure { err ->
            Log.e(
                TAG,
                "Failed to import playlist '${playlist.name}': ${OpenSubsonicAuthSigner.redactUrl(err.message.orEmpty())}"
            )
        }.recoverCatching { err ->
            throw sanitizeThrowable(err)
        }
    }

    /**
     * Persists the per-server opt-in Two-Way Star Sync toggle in [PureBitPreferences]
     * (never stored in Room SQLite; defaults to `false`).
     */
    suspend fun setTwoWayStarSync(
        source: MediaSourceEntity,
        enabled: Boolean
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            require(source.type == SourceType.OPENSUBSONIC) {
                "Two-Way Star Sync is only available for OpenSubsonic servers."
            }
            val existing = resolveCredentials(source)
            val updated = existing.copy(twoWayStarSyncEnabled = enabled)
            repository.preferences.saveOpenSubsonicCredentials(updated)
            enabled
        }.recoverCatching { err ->
            throw sanitizeThrowable(err)
        }
    }

    /**
     * Replays any queued offline `/rest/star` or `/rest/unstar` operations for [source]
     * against [credentials] (strictly no-op if Two-Way Star Sync is OFF or the outbox is empty).
     *
     * Succeeded entries and permanently missing songs (Subsonic code 70) are removed immediately;
     * transient network failures remain queued for the next sync while recording failed unstar IDs
     * so stale server star flags cannot revert local unfavorites during the same sync pass.
     */
    suspend fun replayPendingStars(
        source: MediaSourceEntity,
        credentials: OpenSubsonicCredentials,
        onProgress: (ScanProgress) -> Unit = {}
    ): OpenSubsonicOutboxReplayResult = withContext(Dispatchers.IO) {
        if (!credentials.twoWayStarSyncEnabled) {
            return@withContext OpenSubsonicOutboxReplayResult()
        }
        val pending = repository.preferences.getPendingOpenSubsonicStars(source.id)
        if (pending.isEmpty()) {
            return@withContext OpenSubsonicOutboxReplayResult()
        }

        onProgress(
            ScanProgress(
                isScanning = true,
                sourceName = source.name,
                scannedFiles = 0,
                currentFileName = "Syncing ${pending.size} pending favorite${if (pending.size == 1) "" else "s"}..."
            )
        )

        var replayed = 0
        var failed = 0
        var droppedDead = 0
        val failedUnstars = HashSet<String>()

        for (entry in pending) {
            val attempt = runCatching {
                if (entry.starred) {
                    client.starSong(credentials, entry.songId)
                } else {
                    client.unstarSong(credentials, entry.songId)
                }
            }
            if (attempt.isSuccess) {
                repository.preferences.removePendingOpenSubsonicStar(source.id, entry.songId)
                replayed++
            } else {
                val err = attempt.exceptionOrNull()
                val subsonicCode = (err as? OpenSubsonicException)?.subsonicCode
                if (subsonicCode == 70) {
                    // Track no longer exists on server — drop dead entry so it does not retry forever
                    repository.preferences.removePendingOpenSubsonicStar(source.id, entry.songId)
                    droppedDead++
                } else {
                    failed++
                    if (!entry.starred) {
                        failedUnstars.add(entry.songId)
                    }
                    Log.w(
                        TAG,
                        "Pending OpenSubsonic ${if (entry.starred) "star" else "unstar"} replay failed for song ${entry.songId}: " +
                            OpenSubsonicAuthSigner.redactUrl(err?.message.orEmpty())
                    )
                }
            }
        }

        OpenSubsonicOutboxReplayResult(
            replayedCount = replayed,
            failedCount = failed,
            droppedDeadCount = droppedDead,
            failedUnstarSongIds = failedUnstars
        )
    }

    /**
     * Asynchronously pushes a local favorite change (`/rest/star` or `/rest/unstar`) back to
     * the track's OpenSubsonic server ONLY when the user has explicitly opted in for that server.
     *
     * When the server is offline or a rotating tunnel has expired, queues the coalesced
     * `(sourceId, songId, starred)` entry in [PureBitPreferences] to replay on the next Sync.
     */
    suspend fun syncTrackStarWithOutbox(
        track: TrackEntity,
        starred: Boolean
    ): Result<OpenSubsonicStarSyncOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            if (!OpenSubsonicDownloadResolver.isOpenSubsonicTrack(track)) {
                return@runCatching OpenSubsonicStarSyncOutcome.SKIPPED_DISABLED
            }
            val songId = OpenSubsonicAuthSigner.extractSongIdFromUrl(track.streamUri)
                ?: return@runCatching OpenSubsonicStarSyncOutcome.SKIPPED_DISABLED

            val sourceBaseUrl = repository.getAllSourcesOnce()
                .firstOrNull { it.id == track.sourceId && it.type == SourceType.OPENSUBSONIC }
                ?.rootUri
                ?: runCatching { OpenSubsonicAuthSigner.normalizeBaseUrl(track.streamUri) }.getOrNull()
                ?: return@runCatching OpenSubsonicStarSyncOutcome.SKIPPED_DISABLED

            val credentials = repository.preferences.getCachedOpenSubsonicCredentialsByBaseUrl(sourceBaseUrl)
                ?: run {
                    repository.preferences.preloadAuthCache()
                    repository.preferences.getCachedOpenSubsonicCredentialsByBaseUrl(sourceBaseUrl)
                }
                ?: return@runCatching OpenSubsonicStarSyncOutcome.SKIPPED_DISABLED

            if (!credentials.twoWayStarSyncEnabled) {
                return@runCatching OpenSubsonicStarSyncOutcome.SKIPPED_DISABLED
            }

            val attempt = runCatching {
                if (starred) {
                    client.starSong(credentials, songId)
                } else {
                    client.unstarSong(credentials, songId)
                }
            }
            if (attempt.isSuccess) {
                repository.preferences.removePendingOpenSubsonicStar(track.sourceId, songId)
                OpenSubsonicStarSyncOutcome.SYNCED_NOW
            } else {
                val err = attempt.exceptionOrNull()
                val subsonicCode = (err as? OpenSubsonicException)?.subsonicCode
                if (subsonicCode == 70) {
                    repository.preferences.removePendingOpenSubsonicStar(track.sourceId, songId)
                    throw sanitizeThrowable(err)
                }
                repository.preferences.enqueuePendingOpenSubsonicStar(
                    PendingOpenSubsonicStar(
                        sourceId = track.sourceId,
                        songId = songId,
                        starred = starred
                    )
                )
                Log.w(
                    TAG,
                    "Queued offline OpenSubsonic ${if (starred) "star" else "unstar"} for '${track.title}': " +
                        OpenSubsonicAuthSigner.redactUrl(err?.message.orEmpty())
                )
                OpenSubsonicStarSyncOutcome.QUEUED_OFFLINE
            }
        }.recoverCatching { err ->
            throw sanitizeThrowable(err)
        }
    }

    /**
     * Compatibility wrapper returning `true` when synced immediately, or `false` when disabled
     * or deferred into the offline pending outbox.
     */
    suspend fun syncTrackStarToServer(
        track: TrackEntity,
        starred: Boolean
    ): Result<Boolean> = syncTrackStarWithOutbox(track, starred).map { outcome ->
        outcome == OpenSubsonicStarSyncOutcome.SYNCED_NOW
    }

    /**
     * Persists the per-server opt-in Play History Scrobble Sync toggle in [PureBitPreferences]
     * (never stored in Room SQLite; defaults to `false`).
     */
    suspend fun setScrobbleSync(
        source: MediaSourceEntity,
        enabled: Boolean
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            require(source.type == SourceType.OPENSUBSONIC) {
                "Play History Scrobble Sync is only available for OpenSubsonic servers."
            }
            val existing = resolveCredentials(source)
            val updated = existing.copy(scrobbleSyncEnabled = enabled)
            repository.preferences.saveOpenSubsonicCredentials(updated)
            enabled
        }.recoverCatching { err ->
            throw sanitizeThrowable(err)
        }
    }

    /**
     * Sends a best-effort `/rest/scrobble?submission=false` Now Playing ping for [track]
     * ONLY when the track belongs to an OpenSubsonic server with Scrobble Sync enabled.
     *
     * Never writes to the offline outbox on failure because stale Now Playing pings have
     * no meaning once playback has moved on.
     */
    suspend fun sendNowPlayingIfEnabled(track: TrackEntity) = withContext(Dispatchers.IO) {
        val target = resolveTrackScrobbleTarget(track) ?: return@withContext
        val (credentials, songId) = target
        runCatching {
            client.scrobble(
                credentials = credentials,
                songId = songId,
                submission = false,
                timeMs = null
            )
        }.onFailure { err ->
            Log.w(
                TAG,
                "Best-effort OpenSubsonic now-playing ping failed for song $songId: " +
                    OpenSubsonicAuthSigner.redactUrl(err.message.orEmpty())
            )
        }
    }

    /**
     * Submits a completed listen (`/rest/scrobble?submission=true&time=<utcMs>`) for [track]
     * when the track belongs to an OpenSubsonic server with opt-in Scrobble Sync enabled.
     *
     * Works identically for both remote streams and offline-cached downloads (`track.sourceId`
     * + `track.streamUri` retain original server identity).
     *
     * - Disabled / non-OpenSubsonic / missing song ID -> [OpenSubsonicScrobbleOutcome.SKIPPED_DISABLED]
     * - Accepted immediately -> [OpenSubsonicScrobbleOutcome.SUBMITTED_NOW]
     * - Permanent protocol error (codes `0`, `10`, `50`, `70`) -> [OpenSubsonicScrobbleOutcome.DROPPED_UNSUPPORTED]
     * - Transient network / 5xx / tunnel error -> queued in DataStore outbox -> [OpenSubsonicScrobbleOutcome.QUEUED_OFFLINE]
     */
    suspend fun submitTrackScrobbleWithOutbox(
        track: TrackEntity,
        playedAtMs: Long = System.currentTimeMillis()
    ): Result<OpenSubsonicScrobbleOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            val target = resolveTrackScrobbleTarget(track)
                ?: return@runCatching OpenSubsonicScrobbleOutcome.SKIPPED_DISABLED
            val (credentials, songId) = target

            val attempt = runCatching {
                client.scrobble(
                    credentials = credentials,
                    songId = songId,
                    submission = true,
                    timeMs = playedAtMs
                )
            }
            if (attempt.isSuccess) {
                OpenSubsonicScrobbleOutcome.SUBMITTED_NOW
            } else {
                val err = attempt.exceptionOrNull()
                val subsonicCode = (err as? OpenSubsonicException)?.subsonicCode
                if (subsonicCode != null && subsonicCode in PERMANENT_SCROBBLE_ERROR_CODES) {
                    Log.w(
                        TAG,
                        "Dropped OpenSubsonic scrobble for song $songId (code=$subsonicCode): " +
                            OpenSubsonicAuthSigner.redactUrl(err.message.orEmpty())
                    )
                    OpenSubsonicScrobbleOutcome.DROPPED_UNSUPPORTED
                } else {
                    repository.preferences.enqueuePendingOpenSubsonicScrobble(
                        PendingOpenSubsonicScrobble(
                            sourceId = track.sourceId,
                            songId = songId,
                            playedAtMs = playedAtMs
                        )
                    )
                    Log.w(
                        TAG,
                        "Queued offline OpenSubsonic scrobble for '${track.title}': " +
                            OpenSubsonicAuthSigner.redactUrl(err?.message.orEmpty())
                    )
                    OpenSubsonicScrobbleOutcome.QUEUED_OFFLINE
                }
            }
        }.recoverCatching { err ->
            throw sanitizeThrowable(err)
        }
    }

    /**
     * Replays queued offline `/rest/scrobble` submissions chronologically (ascending `playedAtMs`)
     * for [source] using [credentials]. No-op if Scrobble Sync is OFF or the outbox is empty.
     *
     * Succeeded entries and permanent protocol errors (codes `0`, `10`, `50`, `70`) are removed;
     * transient network/5xx errors remain queued for subsequent replay.
     */
    suspend fun replayPendingScrobbles(
        source: MediaSourceEntity,
        credentials: OpenSubsonicCredentials,
        onProgress: (ScanProgress) -> Unit = {}
    ): OpenSubsonicScrobbleReplayResult = withContext(Dispatchers.IO) {
        if (!credentials.scrobbleSyncEnabled) {
            return@withContext OpenSubsonicScrobbleReplayResult()
        }
        val pending = repository.preferences.getPendingOpenSubsonicScrobbles(source.id)
        if (pending.isEmpty()) {
            return@withContext OpenSubsonicScrobbleReplayResult()
        }

        onProgress(
            ScanProgress(
                isScanning = true,
                sourceName = source.name,
                scannedFiles = 0,
                currentFileName = "Syncing ${pending.size} pending play${if (pending.size == 1) "" else "s"}..."
            )
        )

        var replayed = 0
        var failed = 0
        var droppedPermanent = 0

        for (entry in pending) {
            val attempt = runCatching {
                client.scrobble(
                    credentials = credentials,
                    songId = entry.songId,
                    submission = true,
                    timeMs = entry.playedAtMs
                )
            }
            if (attempt.isSuccess) {
                repository.preferences.removePendingOpenSubsonicScrobble(
                    sourceId = source.id,
                    songId = entry.songId,
                    playedAtMs = entry.playedAtMs
                )
                replayed++
            } else {
                val err = attempt.exceptionOrNull()
                val subsonicCode = (err as? OpenSubsonicException)?.subsonicCode
                if (subsonicCode != null && subsonicCode in PERMANENT_SCROBBLE_ERROR_CODES) {
                    repository.preferences.removePendingOpenSubsonicScrobble(
                        sourceId = source.id,
                        songId = entry.songId,
                        playedAtMs = entry.playedAtMs
                    )
                    droppedPermanent++
                    Log.w(
                        TAG,
                        "Dropped queued OpenSubsonic scrobble for song ${entry.songId} (code=$subsonicCode): " +
                            OpenSubsonicAuthSigner.redactUrl(err.message.orEmpty())
                    )
                } else {
                    failed++
                    Log.w(
                        TAG,
                        "Pending OpenSubsonic scrobble replay failed for song ${entry.songId}: " +
                            OpenSubsonicAuthSigner.redactUrl(err?.message.orEmpty())
                    )
                }
            }
        }

        OpenSubsonicScrobbleReplayResult(
            replayedCount = replayed,
            failedCount = failed,
            droppedPermanentCount = droppedPermanent
        )
    }

    /**
     * Replays queued offline star/unstar and scrobble outboxes for [source] using saved
     * credentials without pulling the full catalog (e.g. immediately after rotating a server URL).
     */
    suspend fun flushPendingOutboxes(
        source: MediaSourceEntity
    ): Result<Pair<OpenSubsonicOutboxReplayResult, OpenSubsonicScrobbleReplayResult>> = withContext(Dispatchers.IO) {
        runCatching {
            val credentials = resolveCredentials(source)
            val stars = replayPendingStars(source, credentials)
            val scrobbles = replayPendingScrobbles(source, credentials)
            stars to scrobbles
        }.recoverCatching { err ->
            throw sanitizeThrowable(err)
        }
    }

    private suspend fun resolveTrackScrobbleTarget(
        track: TrackEntity
    ): Pair<OpenSubsonicCredentials, String>? {
        if (!OpenSubsonicDownloadResolver.isOpenSubsonicTrack(track)) return null
        val songId = OpenSubsonicAuthSigner.extractSongIdFromUrl(track.streamUri) ?: return null

        val sourceBaseUrl = repository.getAllSourcesOnce()
            .firstOrNull { it.id == track.sourceId && it.type == SourceType.OPENSUBSONIC }
            ?.rootUri
            ?: runCatching { OpenSubsonicAuthSigner.normalizeBaseUrl(track.streamUri) }.getOrNull()
            ?: return null

        val credentials = repository.preferences.getCachedOpenSubsonicCredentialsByBaseUrl(sourceBaseUrl)
            ?: run {
                repository.preferences.preloadAuthCache()
                repository.preferences.getCachedOpenSubsonicCredentialsByBaseUrl(sourceBaseUrl)
            }
            ?: return null

        if (!credentials.scrobbleSyncEnabled) return null
        return credentials to songId
    }

    private suspend fun resolveCredentials(
        source: MediaSourceEntity,
        explicitCredentials: OpenSubsonicCredentials? = null
    ): OpenSubsonicCredentials {
        return explicitCredentials
            ?: repository.preferences.getCachedOpenSubsonicCredentialsByBaseUrl(source.rootUri)
            ?: run {
                repository.preferences.preloadAuthCache()
                repository.preferences.getCachedOpenSubsonicCredentialsByBaseUrl(source.rootUri)
            }
            ?: throw OpenSubsonicException(
                message = "Missing saved credentials for '${source.name}'. Remove and reconnect this server."
            )
    }

    private fun validateAndBuildCredentials(
        baseUrl: String,
        username: String,
        secret: String,
        authMode: OpenSubsonicAuthMode,
        discoveryUrl: String = ""
    ): OpenSubsonicCredentials {
        val normalizedBase = OpenSubsonicAuthSigner.normalizeBaseUrl(baseUrl)
        val trimmedUser = username.trim()
        val trimmedSecret = secret.trim()
        val validatedDiscovery = if (discoveryUrl.isBlank()) {
            ""
        } else {
            OpenSubsonicAuthSigner.validateDiscoveryUrl(discoveryUrl)
        }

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
            authMode = authMode,
            discoveryUrl = validatedDiscovery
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
        private val PERMANENT_SCROBBLE_ERROR_CODES = setOf(0, 10, 50, 70)
    }
}
