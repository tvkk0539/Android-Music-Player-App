package com.example.data.repo

import androidx.room.withTransaction
import com.example.audio.ReplayGainSource
import com.example.data.local.AlbumSummary
import com.example.data.local.ArtistSummary
import com.example.data.local.DownloadEntity
import com.example.data.local.DownloadStatus
import com.example.data.local.DownloadWithTrack
import com.example.data.local.MediaSourceEntity
import com.example.data.local.PlaybackHistoryEntity
import com.example.data.local.PlaybackHistoryItem
import com.example.data.local.PlaybackSessionEntity
import com.example.data.local.PlaylistEntity
import com.example.data.local.PlaylistTrackCrossRef
import com.example.data.local.PlaylistWithCount
import com.example.data.local.PureBitDatabase
import com.example.data.local.TrackEntity
import com.example.data.local.TrackWithDownload
import com.example.data.local.VaultTrackLinkEntity
import com.example.data.prefs.AudioEngineSettings
import com.example.data.prefs.BufferProfile
import com.example.data.prefs.LibraryWorkspaceMode
import com.example.data.prefs.PureBitPreferences
import com.example.data.prefs.ReplayGainMode
import com.example.data.prefs.ReplayGainNeonPriority
import com.example.source.ExternalAudioResolver
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File
import java.util.UUID

data class VaultReplayGainHydrationItem(
    val trackId: String,
    val trackGainDb: Double?,
    val trackPeak: Double?,
    val albumGainDb: Double?,
    val albumPeak: Double?,
    val source: ReplayGainSource
)

class PureBitRepository(
    private val database: PureBitDatabase,
    val preferences: PureBitPreferences
) {
    private val sourceDao = database.mediaSourceDao()
    private val trackDao = database.trackDao()
    private val downloadDao = database.downloadDao()
    private val playlistDao = database.playlistDao()
    private val sessionDao = database.playbackSessionDao()
    private val vaultLinkDao = database.vaultLinkDao()
    private val historyDao = database.playbackHistoryDao()

    val settingsFlow: Flow<AudioEngineSettings> = preferences.settingsFlow
    val sourcesFlow: Flow<List<MediaSourceEntity>> = sourceDao.observeAllSources()
    val allTracksFlow: Flow<List<TrackWithDownload>> = trackDao.observeAllTracksWithDownloads()
    val downloadsFlow: Flow<List<DownloadWithTrack>> = downloadDao.observeAllDownloadsWithTracks()
    val playlistsFlow: Flow<List<PlaylistWithCount>> = playlistDao.observePlaylistsWithCounts()
    val totalTrackCountFlow: Flow<Int> = trackDao.observeTotalTrackCount()
    val vaultLinksFlow: Flow<List<VaultTrackLinkEntity>> = vaultLinkDao.observeAllLinks()
    val playbackHistoryFlow: Flow<List<PlaybackHistoryItem>> = historyDao.observeHistory()

    val albumsFlow: Flow<List<AlbumSummary>> = allTracksFlow.map { tracks ->
        tracks
            .groupBy { it.track.album.ifBlank { "Single / Unknown Album" } }
            .map { (albumName, items) ->
                val first = items.first().track
                AlbumSummary(
                    album = albumName,
                    artist = first.albumArtist.ifBlank { first.artist },
                    artworkPath = items.firstNotNullOfOrNull { it.track.artworkPath },
                    trackCount = items.size,
                    maxBitDepth = items.maxOfOrNull { it.track.bitDepth } ?: 0,
                    maxSampleRateHz = items.maxOfOrNull { it.track.sampleRateHz } ?: 0,
                    isHiRes = items.any { it.track.isHiRes },
                    isLossless = items.any { it.track.isLossless },
                    codec = first.codec
                )
            }
            .sortedBy { it.album.lowercase() }
    }

    val artistsFlow: Flow<List<ArtistSummary>> = allTracksFlow.map { tracks ->
        tracks
            .groupBy { it.track.artist.ifBlank { "Unknown Artist" } }
            .map { (artistName, items) ->
                ArtistSummary(
                    artist = artistName,
                    trackCount = items.size,
                    albumCount = items.map { it.track.album }.distinct().size,
                    artworkPath = items.firstNotNullOfOrNull { it.track.artworkPath }
                )
            }
            .sortedBy { it.artist.lowercase() }
    }

    fun observePlaylistTracks(playlistId: String): Flow<List<TrackWithDownload>> =
        playlistDao.observeTracksForPlaylist(playlistId)

    suspend fun getTrackWithDownload(trackId: String): TrackWithDownload? =
        trackDao.getTrackWithDownloadById(trackId)

    suspend fun getSourceById(sourceId: String): MediaSourceEntity? =
        sourceDao.getSourceById(sourceId)

    suspend fun getAllSourcesOnce(): List<MediaSourceEntity> =
        sourceDao.getAllSourcesOnce()

    suspend fun upsertSource(source: MediaSourceEntity) =
        sourceDao.upsertSource(source)

    suspend fun updateSourceScanStats(sourceId: String, timestamp: Long, trackCount: Int) =
        sourceDao.updateScanStats(sourceId, timestamp, trackCount)

    /**
     * Atomically updates an OpenSubsonic source's `root_uri` and rewrites `stream_uri` +
     * `artwork_path` for its existing tracks in a single Room transaction.
     * Preserves `sourceId`, all `TrackEntity.id`s, `DownloadEntity` records, playlists,
     * playback queue items, and Lifetime Vault links with zero CASCADE deletes.
     */
    suspend fun updateOpenSubsonicServerUrlAtomically(
        sourceId: String,
        newRootUri: String,
        rewrittenTrackUris: List<Triple<String, String, String?>>,
        nowMs: Long = System.currentTimeMillis()
    ) {
        database.withTransaction {
            sourceDao.updateRootUri(sourceId, newRootUri)
            rewrittenTrackUris.forEach { (trackId, newStreamUri, newArtworkPath) ->
                trackDao.updateTrackUris(
                    trackId = trackId,
                    streamUri = newStreamUri,
                    artworkPath = newArtworkPath,
                    modifiedAt = nowMs
                )
            }
        }
    }

    suspend fun deleteSource(source: MediaSourceEntity) {
        // Delete any downloaded files belonging to tracks in this source first
        val tracks = trackDao.getTracksBySource(source.id)
        tracks.forEach { track ->
            val download = downloadDao.getDownload(track.id)
            download?.localFilePath?.let { path -> runCatching { File(path).delete() } }
        }
        preferences.removeAuthHeaderForBaseUrl(source.rootUri)
        if (source.type == com.example.data.local.SourceType.OPENSUBSONIC) {
            preferences.removeOpenSubsonicCredentials(source.rootUri)
            preferences.clearPendingOpenSubsonicStarsForSource(source.id)
            preferences.clearPendingOpenSubsonicScrobblesForSource(source.id)
        }
        sourceDao.deleteSource(source.id)
    }

    suspend fun getTracksBySource(sourceId: String): List<TrackEntity> =
        trackDao.getTracksBySource(sourceId)

    suspend fun upsertTracks(tracks: List<TrackEntity>) {
        if (tracks.isEmpty()) return
        tracks.chunked(500).forEach { batch ->
            trackDao.upsertTracks(batch)
        }
    }

    suspend fun upsertTrack(track: TrackEntity) = trackDao.upsertTrack(track)

    suspend fun pruneMissingSourceTracks(sourceId: String, keepIds: List<String>) {
        if (keepIds.isEmpty()) {
            val staleTracks = trackDao.getTracksBySource(sourceId)
            staleTracks.forEach { track ->
                downloadDao.getDownload(track.id)?.localFilePath?.let { path ->
                    runCatching { File(path).delete() }
                }
            }
            trackDao.deleteTracksForSource(sourceId)
            return
        }
        // Guard against SQLite's 999 bind parameter limit on large catalogs
        val keepSet = keepIds.toHashSet()
        val existingTracks = trackDao.getTracksBySource(sourceId)
        val removedTracks = existingTracks.filter { it.id !in keepSet }
        if (removedTracks.isEmpty()) return

        removedTracks.forEach { track ->
            downloadDao.getDownload(track.id)?.localFilePath?.let { path ->
                runCatching { File(path).delete() }
            }
        }
        if (keepIds.size <= 900) {
            trackDao.pruneMissingSourceTracks(sourceId, keepIds)
        } else {
            removedTracks.forEach { stale ->
                trackDao.deleteTrack(stale.id)
            }
        }
    }

    suspend fun countTracksForSource(sourceId: String): Int =
        trackDao.countTracksForSource(sourceId)

    suspend fun toggleFavorite(trackId: String, currentlyFavorite: Boolean) {
        trackDao.setFavorite(trackId, !currentlyFavorite)
    }

    suspend fun updateTrackTechnicalSpecs(
        trackId: String,
        codec: String,
        sampleRateHz: Int,
        bitDepth: Int,
        bitrateKbps: Int,
        channels: Int,
        durationMs: Long,
        isLossless: Boolean,
        isHiRes: Boolean
    ) {
        trackDao.updateTechnicalSpecs(
            trackId = trackId,
            codec = codec,
            sampleRateHz = sampleRateHz,
            bitDepth = bitDepth,
            bitrateKbps = bitrateKbps,
            channels = channels,
            durationMs = durationMs,
            isLossless = isLossless,
            isHiRes = isHiRes
        )
    }

    /**
     * Persists embedded file-header ReplayGain tags (`REPLAYGAIN_*` from FLAC Vorbis, ID3v2 TXXX,
     * or MP4 `----`) into `embedded_rg_*` without overwriting `server_rg_*` or `r128_rg_*`.
     */
    suspend fun updateEmbeddedReplayGainTags(
        trackId: String,
        trackGainDb: Double?,
        trackPeak: Double?,
        albumGainDb: Double?,
        albumPeak: Double?
    ) {
        if (trackId.isBlank()) return
        if (trackGainDb == null && trackPeak == null && albumGainDb == null && albumPeak == null) return
        trackDao.updateEmbeddedReplayGainSlot(
            trackId = trackId,
            trackGainDb = trackGainDb,
            trackPeak = trackPeak,
            albumGainDb = albumGainDb,
            albumPeak = albumPeak
        )
    }

    suspend fun updateTrackReplayGainTags(
        trackId: String,
        trackGainDb: Double?,
        trackPeak: Double?,
        albumGainDb: Double?,
        albumPeak: Double?,
        source: ReplayGainSource = ReplayGainSource.EMBEDDED_TAG,
        analyzedAtMs: Long? = null
    ) {
        if (trackId.isBlank()) return
        if (trackGainDb == null && trackPeak == null && albumGainDb == null && albumPeak == null) return
        when (source) {
            ReplayGainSource.EMBEDDED_TAG -> trackDao.updateEmbeddedReplayGainSlot(
                trackId = trackId,
                trackGainDb = trackGainDb,
                trackPeak = trackPeak,
                albumGainDb = albumGainDb,
                albumPeak = albumPeak
            )
            ReplayGainSource.OPENSUBSONIC_SERVER -> trackDao.updateServerReplayGainSlot(
                trackId = trackId,
                trackGainDb = trackGainDb,
                trackPeak = trackPeak,
                albumGainDb = albumGainDb,
                albumPeak = albumPeak
            )
            ReplayGainSource.PUREBIT_R128_ENGINE -> {
                saveEngineReplayGain(
                    trackId = trackId,
                    trackGainDb = trackGainDb,
                    trackPeak = trackPeak,
                    albumGainDb = albumGainDb,
                    albumPeak = albumPeak,
                    analyzedAtMs = analyzedAtMs ?: System.currentTimeMillis()
                )
            }
            ReplayGainSource.NONE -> Unit
        }
    }

    /**
     * Persists explicit ReplayGain Engine (EBU R128) measurements into `r128_rg_*` for [trackId],
     * leaving any existing `embedded_rg_*` and `server_rg_*` identities untouched.
     */
    suspend fun saveEngineReplayGain(
        trackId: String,
        trackGainDb: Double?,
        trackPeak: Double?,
        albumGainDb: Double? = null,
        albumPeak: Double? = null,
        analyzedAtMs: Long = System.currentTimeMillis()
    ): TrackEntity? {
        if (trackId.isBlank()) return null
        val existing = trackDao.getTrackWithDownloadById(trackId)?.track ?: return null
        val existingR128 = existing.r128ReplayGainProfile
        val resolvedTrackGain = trackGainDb ?: existingR128?.trackGainDb
        val resolvedTrackPeak = trackPeak ?: existingR128?.trackPeak
        val resolvedAlbumGain = albumGainDb ?: existingR128?.albumGainDb
        val resolvedAlbumPeak = albumPeak ?: existingR128?.albumPeak

        trackDao.updateR128ReplayGainSlot(
            trackId = trackId,
            trackGainDb = resolvedTrackGain,
            trackPeak = resolvedTrackPeak,
            albumGainDb = resolvedAlbumGain,
            albumPeak = resolvedAlbumPeak,
            analyzedAtMs = analyzedAtMs
        )
        return trackDao.getTrackWithDownloadById(trackId)?.track
    }

    /**
     * Atomically commits unified EBU R128 Album Gain & Album Peak alongside each track's own
     * Track Gain & Track Peak into `r128_rg_*` inside a single Room transaction, preserving
     * `embedded_rg_*` and `server_rg_*` on every track.
     */
    suspend fun saveAlbumEngineReplayGain(
        albumGainDb: Double,
        albumPeak: Double,
        trackResults: List<Triple<String, Double, Double>>,
        analyzedAtMs: Long = System.currentTimeMillis()
    ): List<TrackWithDownload> {
        if (trackResults.isEmpty()) return emptyList()
        database.withTransaction {
            for ((trackId, trackGainDb, trackPeak) in trackResults) {
                if (trackId.isBlank()) continue
                trackDao.updateR128ReplayGainSlot(
                    trackId = trackId,
                    trackGainDb = trackGainDb,
                    trackPeak = trackPeak,
                    albumGainDb = albumGainDb,
                    albumPeak = albumPeak,
                    analyzedAtMs = analyzedAtMs
                )
            }
        }
        val ids = trackResults.map { it.first }.filter { it.isNotBlank() }
        return if (ids.isEmpty()) {
            emptyList()
        } else {
            ids.chunked(900).flatMap { trackDao.getTracksWithDownloadsByIds(it) }
        }
    }

    /**
     * Hydrates matched Library tracks inside `purebit_library.db` from curated Vault ReplayGain
     * records into the exact source identity slot (`r128_rg_*`, `server_rg_*`, or `embedded_rg_*`)
     * without clobbering sibling identity slots or Neon Archive `forensics_*` telemetry.
     */
    suspend fun hydrateReplayGainFromVaultBatch(
        items: List<VaultReplayGainHydrationItem>
    ): List<TrackWithDownload> {
        if (items.isEmpty()) return emptyList()
        val updatedIds = ArrayList<String>(items.size)
        database.withTransaction {
            for (item in items) {
                if (item.trackId.isBlank()) continue
                val existing = trackDao.getTrackWithDownloadById(item.trackId)?.track ?: continue
                when (item.source) {
                    ReplayGainSource.PUREBIT_R128_ENGINE -> trackDao.updateR128ReplayGainSlot(
                        trackId = item.trackId,
                        trackGainDb = item.trackGainDb,
                        trackPeak = item.trackPeak,
                        albumGainDb = item.albumGainDb,
                        albumPeak = item.albumPeak,
                        analyzedAtMs = existing.replayGainAnalyzedAt
                    )
                    ReplayGainSource.OPENSUBSONIC_SERVER -> trackDao.updateServerReplayGainSlot(
                        trackId = item.trackId,
                        trackGainDb = item.trackGainDb,
                        trackPeak = item.trackPeak,
                        albumGainDb = item.albumGainDb,
                        albumPeak = item.albumPeak
                    )
                    ReplayGainSource.EMBEDDED_TAG -> trackDao.updateEmbeddedReplayGainSlot(
                        trackId = item.trackId,
                        trackGainDb = item.trackGainDb,
                        trackPeak = item.trackPeak,
                        albumGainDb = item.albumGainDb,
                        albumPeak = item.albumPeak
                    )
                    ReplayGainSource.NONE -> continue
                }
                updatedIds.add(item.trackId)
            }
        }
        return if (updatedIds.isEmpty()) {
            emptyList()
        } else {
            updatedIds.distinct().chunked(900).flatMap { trackDao.getTracksWithDownloadsByIds(it) }
        }
    }

    suspend fun getAlbumTracksWithDownloads(albumName: String): List<TrackWithDownload> {
        val exact = trackDao.getTracksWithDownloadsByAlbum(albumName)
        return if (albumName == "Single / Unknown Album") {
            val blank = trackDao.getTracksWithDownloadsByAlbum("")
            (exact + blank).distinctBy { it.track.id }
        } else {
            exact
        }
    }

    suspend fun getTracksWithDownloadsByIds(trackIds: List<String>): List<TrackWithDownload> {
        if (trackIds.isEmpty()) return emptyList()
        return trackIds.chunked(900).flatMap { trackDao.getTracksWithDownloadsByIds(it) }
    }

    suspend fun getVaultLinkByLocalTrackId(localTrackId: String): VaultTrackLinkEntity? =
        vaultLinkDao.getLinkByLocalTrackId(localTrackId)

    suspend fun deleteTrack(trackId: String) {
        val download = downloadDao.getDownload(trackId)
        download?.localFilePath?.let { path -> runCatching { File(path).delete() } }
        trackDao.deleteTrack(trackId)
    }

    // Playlists
    suspend fun createPlaylist(name: String, description: String = ""): PlaylistEntity {
        val entity = PlaylistEntity(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            description = description.trim()
        )
        playlistDao.upsertPlaylist(entity)
        return entity
    }

    suspend fun addTrackToPlaylist(playlistId: String, trackId: String) {
        val nextPos = playlistDao.getMaxPosition(playlistId) + 1
        playlistDao.addTrackToPlaylist(
            PlaylistTrackCrossRef(
                playlistId = playlistId,
                trackId = trackId,
                position = nextPos
            )
        )
        playlistDao.touchPlaylist(playlistId)
    }

    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        playlistDao.removeTrackFromPlaylist(playlistId, trackId)
        playlistDao.touchPlaylist(playlistId)
    }

    suspend fun deletePlaylist(playlistId: String) {
        playlistDao.deletePlaylist(playlistId)
    }

    // Downloads
    suspend fun getDownload(trackId: String): DownloadEntity? = downloadDao.getDownload(trackId)

    suspend fun getPendingDownloads(): List<DownloadEntity> = downloadDao.getPendingDownloads()

    suspend fun upsertDownload(download: DownloadEntity) = downloadDao.upsertDownload(download)

    suspend fun updateDownloadProgress(
        trackId: String,
        status: String,
        bytesDownloaded: Long,
        totalBytes: Long,
        errorMessage: String? = null
    ) = downloadDao.updateProgress(trackId, status, bytesDownloaded, totalBytes, errorMessage)

    suspend fun markDownloadCompleted(
        trackId: String,
        localFilePath: String,
        bytesDownloaded: Long,
        totalBytes: Long
    ) = downloadDao.markCompleted(
        trackId = trackId,
        status = DownloadStatus.COMPLETED,
        localFilePath = localFilePath,
        bytesDownloaded = bytesDownloaded,
        totalBytes = totalBytes
    )

    suspend fun deleteDownloadRecordAndFile(trackId: String) {
        val download = downloadDao.getDownload(trackId)
        download?.localFilePath?.let { path ->
            runCatching {
                File(path).delete()
                File("$path.part").delete()
            }
        }
        downloadDao.deleteDownload(trackId)
    }

    suspend fun clearAllCompletedDownloads(offlineDir: File) {
        offlineDir.listFiles()?.forEach { file ->
            if (!file.name.endsWith(".part") && file.name != ".nomedia") {
                runCatching { file.delete() }
            }
        }
        downloadDao.deleteCompletedRecords()
    }

    // Playback Session Persistence
    suspend fun savePlaybackSession(
        currentTrackId: String?,
        currentIndex: Int,
        positionMs: Long,
        shuffleEnabled: Boolean,
        repeatMode: Int,
        queueTrackIds: List<String>
    ) {
        sessionDao.saveQueueAndSession(
            session = PlaybackSessionEntity(
                id = 1,
                currentTrackId = currentTrackId,
                currentIndex = currentIndex,
                positionMs = positionMs,
                shuffleEnabled = shuffleEnabled,
                repeatMode = repeatMode,
                updatedAt = System.currentTimeMillis()
            ),
            trackIds = queueTrackIds
        )
    }

    suspend fun loadSavedPlaybackSession(): Pair<PlaybackSessionEntity?, List<TrackWithDownload>> {
        val session = sessionDao.getSession()
        val queueItems = sessionDao.getQueueItems()
        if (queueItems.isEmpty()) return session to emptyList()
        val trackMap = trackDao.getTracksWithDownloadsByIds(queueItems.map { it.trackId })
            .associateBy { it.track.id }
        val ordered = queueItems.mapNotNull { trackMap[it.trackId] }
        return session to ordered
    }

    // Rolling 200-entry Playback History (purebit_library.db v5)
    suspend fun recordPlaybackHistory(
        track: TrackEntity,
        playedAtMs: Long = System.currentTimeMillis()
    ) {
        if (track.id.isBlank() || ExternalAudioResolver.isTransientExternalTrack(track)) return
        historyDao.recordAndTrim(
            PlaybackHistoryEntity(
                historyKey = track.id,
                trackId = track.id,
                sourceId = track.sourceId,
                sourceType = track.sourceType,
                playedAt = playedAtMs,
                title = track.title.ifBlank { "Untitled Track" },
                artist = track.artist.ifBlank { "Unknown Artist" },
                album = track.album.ifBlank { "Unknown Album" },
                artworkPath = track.artworkPath,
                codec = track.codec,
                sampleRateHz = track.sampleRateHz,
                bitDepth = track.bitDepth,
                bitrateKbps = track.bitrateKbps,
                durationMs = track.durationMs,
                isLossless = track.isLossless,
                isHiRes = track.isHiRes
            )
        )
    }

    suspend fun deleteHistoryEntry(historyKey: String) {
        historyDao.deleteByKey(historyKey)
    }

    suspend fun clearPlaybackHistory() {
        historyDao.clearAll()
    }

    // Vault Bridge (device-local link storage inside purebit_library.db)
    suspend fun getAllTracksOnce(): List<TrackEntity> = trackDao.getAllTracksOnce()

    suspend fun getAllVaultLinksOnce(): List<VaultTrackLinkEntity> = vaultLinkDao.getAllLinksOnce()

    suspend fun getVaultLink(vaultTrackId: String): VaultTrackLinkEntity? =
        vaultLinkDao.getLinkByVaultId(vaultTrackId)

    suspend fun findVaultLinkByLocalTrackId(localTrackId: String): VaultTrackLinkEntity? =
        vaultLinkDao.getLinkByLocalTrackId(localTrackId)

    suspend fun upsertVaultLink(link: VaultTrackLinkEntity) = vaultLinkDao.upsertLink(link)

    suspend fun replaceAllVaultLinks(links: List<VaultTrackLinkEntity>) =
        vaultLinkDao.replaceAllLinks(links)

    suspend fun deleteVaultLink(vaultTrackId: String) = vaultLinkDao.deleteLink(vaultTrackId)

    // Preferences pass-through
    suspend fun setOnboardingCompleted(completed: Boolean) = preferences.setOnboardingCompleted(completed)
    suspend fun setBitPerfectUsbEnabled(enabled: Boolean) = preferences.setBitPerfectUsbEnabled(enabled)
    suspend fun setGaplessEnabled(enabled: Boolean) = preferences.setGaplessEnabled(enabled)
    suspend fun setFloatPcmEnabled(enabled: Boolean) = preferences.setFloatPcmEnabled(enabled)
    suspend fun setWifiOnlyDownloads(enabled: Boolean) = preferences.setWifiOnlyDownloads(enabled)
    suspend fun setBufferProfile(profile: BufferProfile) = preferences.setBufferProfile(profile)
    suspend fun setOpenSubsonicServerLyricsFallback(enabled: Boolean) =
        preferences.setOpenSubsonicServerLyricsFallback(enabled)
    suspend fun setWorkspaceMode(mode: LibraryWorkspaceMode) = preferences.setWorkspaceMode(mode)
    suspend fun recordVaultBackup(timestampMs: Long, label: String) =
        preferences.recordVaultBackup(timestampMs, label)
    suspend fun saveGoogleDriveAccount(email: String, displayName: String) =
        preferences.saveGoogleDriveAccount(email, displayName)
    suspend fun clearGoogleDriveAccount() =
        preferences.clearGoogleDriveAccount()
    suspend fun setReplayGainMode(mode: ReplayGainMode) =
        preferences.setReplayGainMode(mode)
    suspend fun setReplayGainPreampDb(preampDb: Float) =
        preferences.setReplayGainPreampDb(preampDb)
    suspend fun setReplayGainPreventClipping(enabled: Boolean) =
        preferences.setReplayGainPreventClipping(enabled)
    suspend fun setReplayGainNeonPriority(priority: ReplayGainNeonPriority) =
        preferences.setReplayGainNeonPriority(priority)
}
