package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface MediaSourceDao {
    @Query("SELECT * FROM media_sources ORDER BY type ASC, name ASC")
    fun observeAllSources(): Flow<List<MediaSourceEntity>>

    @Query("SELECT * FROM media_sources WHERE id = :id LIMIT 1")
    suspend fun getSourceById(id: String): MediaSourceEntity?

    @Query("SELECT * FROM media_sources")
    suspend fun getAllSourcesOnce(): List<MediaSourceEntity>

    @Upsert
    suspend fun upsertSource(source: MediaSourceEntity)

    @Query("UPDATE media_sources SET last_scanned_at = :timestamp, track_count = :trackCount WHERE id = :sourceId")
    suspend fun updateScanStats(sourceId: String, timestamp: Long, trackCount: Int)

    @Query("UPDATE media_sources SET root_uri = :newRootUri WHERE id = :sourceId")
    suspend fun updateRootUri(sourceId: String, newRootUri: String)

    @Query("DELETE FROM media_sources WHERE id = :sourceId")
    suspend fun deleteSource(sourceId: String)
}

@Dao
interface TrackDao {
    @Transaction
    @Query("SELECT * FROM tracks ORDER BY album ASC, disc_number ASC, track_number ASC, title ASC")
    fun observeAllTracksWithDownloads(): Flow<List<TrackWithDownload>>

    @Transaction
    @Query("SELECT * FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun getTrackWithDownloadById(trackId: String): TrackWithDownload?

    @Transaction
    @Query("SELECT * FROM tracks WHERE id IN (:trackIds)")
    suspend fun getTracksWithDownloadsByIds(trackIds: List<String>): List<TrackWithDownload>

    @Transaction
    @Query("SELECT * FROM tracks WHERE album = :albumName ORDER BY disc_number ASC, track_number ASC, title ASC")
    suspend fun getTracksWithDownloadsByAlbum(albumName: String): List<TrackWithDownload>

    @Query("SELECT * FROM tracks WHERE source_id = :sourceId")
    suspend fun getTracksBySource(sourceId: String): List<TrackEntity>

    @Query("SELECT * FROM tracks")
    suspend fun getAllTracksOnce(): List<TrackEntity>

    @Upsert
    suspend fun upsertTracks(tracks: List<TrackEntity>)

    @Upsert
    suspend fun upsertTrack(track: TrackEntity)

    @Query("UPDATE tracks SET is_favorite = :isFavorite WHERE id = :trackId")
    suspend fun setFavorite(trackId: String, isFavorite: Boolean)

    @Query("UPDATE tracks SET stream_uri = :streamUri, artwork_path = :artworkPath, modified_at = :modifiedAt WHERE id = :trackId")
    suspend fun updateTrackUris(
        trackId: String,
        streamUri: String,
        artworkPath: String?,
        modifiedAt: Long
    )

    @Query("UPDATE tracks SET codec = :codec, sample_rate_hz = :sampleRateHz, bit_depth = :bitDepth, bitrate_kbps = :bitrateKbps, channels = :channels, duration_ms = CASE WHEN :durationMs > 0 THEN :durationMs ELSE duration_ms END, is_lossless = :isLossless, is_hi_res = :isHiRes WHERE id = :trackId")
    suspend fun updateTechnicalSpecs(
        trackId: String,
        codec: String,
        sampleRateHz: Int,
        bitDepth: Int,
        bitrateKbps: Int,
        channels: Int,
        durationMs: Long,
        isLossless: Boolean,
        isHiRes: Boolean
    )

    @Query(
        """
        UPDATE tracks
        SET embedded_rg_track_gain = COALESCE(:trackGainDb, embedded_rg_track_gain),
            embedded_rg_track_peak = COALESCE(:trackPeak, embedded_rg_track_peak),
            embedded_rg_album_gain = COALESCE(:albumGainDb, embedded_rg_album_gain),
            embedded_rg_album_peak = COALESCE(:albumPeak, embedded_rg_album_peak),
            rg_track_gain = CASE
                WHEN rg_source IN ('NONE', 'EMBEDDED_TAG') THEN COALESCE(:trackGainDb, rg_track_gain)
                ELSE rg_track_gain
            END,
            rg_track_peak = CASE
                WHEN rg_source IN ('NONE', 'EMBEDDED_TAG') THEN COALESCE(:trackPeak, rg_track_peak)
                ELSE rg_track_peak
            END,
            rg_album_gain = CASE
                WHEN rg_source IN ('NONE', 'EMBEDDED_TAG') THEN COALESCE(:albumGainDb, rg_album_gain)
                ELSE rg_album_gain
            END,
            rg_album_peak = CASE
                WHEN rg_source IN ('NONE', 'EMBEDDED_TAG') THEN COALESCE(:albumPeak, rg_album_peak)
                ELSE rg_album_peak
            END,
            rg_source = CASE
                WHEN rg_source = 'NONE' THEN 'EMBEDDED_TAG'
                ELSE rg_source
            END
        WHERE id = :trackId
        """
    )
    suspend fun updateEmbeddedReplayGainSlot(
        trackId: String,
        trackGainDb: Double?,
        trackPeak: Double?,
        albumGainDb: Double?,
        albumPeak: Double?
    )

    @Query(
        """
        UPDATE tracks
        SET server_rg_track_gain = COALESCE(:trackGainDb, server_rg_track_gain),
            server_rg_track_peak = COALESCE(:trackPeak, server_rg_track_peak),
            server_rg_album_gain = COALESCE(:albumGainDb, server_rg_album_gain),
            server_rg_album_peak = COALESCE(:albumPeak, server_rg_album_peak),
            rg_track_gain = CASE
                WHEN rg_source IN ('NONE', 'OPENSUBSONIC_SERVER') THEN COALESCE(:trackGainDb, rg_track_gain)
                ELSE rg_track_gain
            END,
            rg_track_peak = CASE
                WHEN rg_source IN ('NONE', 'OPENSUBSONIC_SERVER') THEN COALESCE(:trackPeak, rg_track_peak)
                ELSE rg_track_peak
            END,
            rg_album_gain = CASE
                WHEN rg_source IN ('NONE', 'OPENSUBSONIC_SERVER') THEN COALESCE(:albumGainDb, rg_album_gain)
                ELSE rg_album_gain
            END,
            rg_album_peak = CASE
                WHEN rg_source IN ('NONE', 'OPENSUBSONIC_SERVER') THEN COALESCE(:albumPeak, rg_album_peak)
                ELSE rg_album_peak
            END,
            rg_source = CASE
                WHEN rg_source = 'NONE' THEN 'OPENSUBSONIC_SERVER'
                ELSE rg_source
            END
        WHERE id = :trackId
        """
    )
    suspend fun updateServerReplayGainSlot(
        trackId: String,
        trackGainDb: Double?,
        trackPeak: Double?,
        albumGainDb: Double?,
        albumPeak: Double?
    )

    @Query(
        """
        UPDATE tracks
        SET r128_rg_track_gain = :trackGainDb,
            r128_rg_track_peak = :trackPeak,
            r128_rg_album_gain = :albumGainDb,
            r128_rg_album_peak = :albumPeak,
            rg_track_gain = :trackGainDb,
            rg_track_peak = :trackPeak,
            rg_album_gain = :albumGainDb,
            rg_album_peak = :albumPeak,
            rg_source = 'PUREBIT_R128_ENGINE',
            rg_analyzed_at = :analyzedAtMs
        WHERE id = :trackId
        """
    )
    suspend fun updateR128ReplayGainSlot(
        trackId: String,
        trackGainDb: Double?,
        trackPeak: Double?,
        albumGainDb: Double?,
        albumPeak: Double?,
        analyzedAtMs: Long?
    )

    @Query(
        """
        UPDATE tracks
        SET rg_track_gain = COALESCE(:trackGainDb, rg_track_gain),
            rg_track_peak = COALESCE(:trackPeak, rg_track_peak),
            rg_album_gain = COALESCE(:albumGainDb, rg_album_gain),
            rg_album_peak = COALESCE(:albumPeak, rg_album_peak),
            rg_source = CASE
                WHEN rg_source = 'NONE' THEN :source
                ELSE rg_source
            END,
            rg_analyzed_at = COALESCE(:analyzedAtMs, rg_analyzed_at)
        WHERE id = :trackId
        """
    )
    suspend fun updateReplayGainTags(
        trackId: String,
        trackGainDb: Double?,
        trackPeak: Double?,
        albumGainDb: Double?,
        albumPeak: Double?,
        source: String = "EMBEDDED_TAG",
        analyzedAtMs: Long? = null
    )

    @Query(
        """
        UPDATE tracks
        SET rg_track_gain = :trackGainDb,
            rg_track_peak = :trackPeak,
            rg_album_gain = :albumGainDb,
            rg_album_peak = :albumPeak,
            rg_source = :source,
            rg_analyzed_at = :analyzedAtMs
        WHERE id = :trackId
        """
    )
    suspend fun replaceReplayGainTags(
        trackId: String,
        trackGainDb: Double?,
        trackPeak: Double?,
        albumGainDb: Double?,
        albumPeak: Double?,
        source: String,
        analyzedAtMs: Long?
    )

    @Query("DELETE FROM tracks WHERE source_id = :sourceId AND id NOT IN (:keepIds)")
    suspend fun pruneMissingSourceTracks(sourceId: String, keepIds: List<String>)

    @Query("DELETE FROM tracks WHERE source_id = :sourceId")
    suspend fun deleteTracksForSource(sourceId: String)

    @Query("DELETE FROM tracks WHERE id = :trackId")
    suspend fun deleteTrack(trackId: String)

    @Query("SELECT COUNT(*) FROM tracks WHERE source_id = :sourceId")
    suspend fun countTracksForSource(sourceId: String): Int

    @Query("SELECT COUNT(*) FROM tracks")
    fun observeTotalTrackCount(): Flow<Int>
}

@Dao
interface DownloadDao {
    @Transaction
    @Query("SELECT * FROM downloads ORDER BY CASE status WHEN 'DOWNLOADING' THEN 0 WHEN 'QUEUED' THEN 1 WHEN 'PAUSED' THEN 2 WHEN 'FAILED' THEN 3 ELSE 4 END, downloaded_at DESC")
    fun observeAllDownloadsWithTracks(): Flow<List<DownloadWithTrack>>

    @Query("SELECT * FROM downloads WHERE track_id = :trackId LIMIT 1")
    suspend fun getDownload(trackId: String): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE status IN ('QUEUED', 'DOWNLOADING')")
    suspend fun getPendingDownloads(): List<DownloadEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDownload(download: DownloadEntity)

    @Query("UPDATE downloads SET status = :status, bytes_downloaded = :bytesDownloaded, total_bytes = :totalBytes, error_message = :errorMessage WHERE track_id = :trackId")
    suspend fun updateProgress(
        trackId: String,
        status: String,
        bytesDownloaded: Long,
        totalBytes: Long,
        errorMessage: String? = null
    )

    @Query("UPDATE downloads SET status = :status, local_file_path = :localFilePath, bytes_downloaded = :bytesDownloaded, total_bytes = :totalBytes, downloaded_at = :downloadedAt, error_message = NULL WHERE track_id = :trackId")
    suspend fun markCompleted(
        trackId: String,
        status: String = DownloadStatus.COMPLETED,
        localFilePath: String,
        bytesDownloaded: Long,
        totalBytes: Long,
        downloadedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM downloads WHERE track_id = :trackId")
    suspend fun deleteDownload(trackId: String)

    @Query("DELETE FROM downloads WHERE status = 'COMPLETED'")
    suspend fun deleteCompletedRecords()
}

@Dao
interface PlaylistDao {
    @Query(
        """
        SELECT p.*, COUNT(pt.track_id) AS track_count
        FROM playlists p
        LEFT JOIN playlist_tracks pt ON p.id = pt.playlist_id
        GROUP BY p.id
        ORDER BY p.updated_at DESC
        """
    )
    fun observePlaylistsWithCounts(): Flow<List<PlaylistWithCount>>

    @Transaction
    @Query(
        """
        SELECT t.* FROM tracks t
        INNER JOIN playlist_tracks pt ON t.id = pt.track_id
        WHERE pt.playlist_id = :playlistId
        ORDER BY pt.position ASC
        """
    )
    fun observeTracksForPlaylist(playlistId: String): Flow<List<TrackWithDownload>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaylist(playlist: PlaylistEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addTrackToPlaylist(crossRef: PlaylistTrackCrossRef)

    @Query("SELECT COALESCE(MAX(position), -1) FROM playlist_tracks WHERE playlist_id = :playlistId")
    suspend fun getMaxPosition(playlistId: String): Int

    @Query("DELETE FROM playlist_tracks WHERE playlist_id = :playlistId AND track_id = :trackId")
    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String)

    @Query("DELETE FROM playlists WHERE id = :playlistId")
    suspend fun deletePlaylist(playlistId: String)

    @Query("UPDATE playlists SET updated_at = :timestamp WHERE id = :playlistId")
    suspend fun touchPlaylist(playlistId: String, timestamp: Long = System.currentTimeMillis())
}

@Dao
interface PlaybackSessionDao {
    @Query("SELECT * FROM playback_session WHERE id = 1 LIMIT 1")
    suspend fun getSession(): PlaybackSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSession(session: PlaybackSessionEntity)

    @Query("SELECT * FROM playback_queue_items ORDER BY queue_position ASC")
    suspend fun getQueueItems(): List<PlaybackQueueItemEntity>

    @Query("DELETE FROM playback_queue_items")
    suspend fun clearQueueItems()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertQueueItems(items: List<PlaybackQueueItemEntity>)

    @Transaction
    suspend fun saveQueueAndSession(session: PlaybackSessionEntity, trackIds: List<String>) {
        saveSession(session)
        clearQueueItems()
        insertQueueItems(
            trackIds.mapIndexed { idx, trackId ->
                PlaybackQueueItemEntity(queuePosition = idx, trackId = trackId)
            }
        )
    }
}

@Dao
interface VaultLinkDao {
    @Query("SELECT * FROM vault_track_links")
    fun observeAllLinks(): Flow<List<VaultTrackLinkEntity>>

    @Query("SELECT * FROM vault_track_links")
    suspend fun getAllLinksOnce(): List<VaultTrackLinkEntity>

    @Query("SELECT * FROM vault_track_links WHERE vault_track_id = :vaultTrackId LIMIT 1")
    suspend fun getLinkByVaultId(vaultTrackId: String): VaultTrackLinkEntity?

    @Query("SELECT * FROM vault_track_links WHERE local_track_id = :localTrackId LIMIT 1")
    suspend fun getLinkByLocalTrackId(localTrackId: String): VaultTrackLinkEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLink(link: VaultTrackLinkEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLinks(links: List<VaultTrackLinkEntity>)

    @Query("DELETE FROM vault_track_links WHERE vault_track_id = :vaultTrackId")
    suspend fun deleteLink(vaultTrackId: String)

    @Query("DELETE FROM vault_track_links WHERE vault_track_id NOT IN (:activeVaultIds)")
    suspend fun pruneOrphanLinks(activeVaultIds: List<String>)

    @Query("DELETE FROM vault_track_links")
    suspend fun clearAllLinks()

    @Transaction
    suspend fun replaceAllLinks(links: List<VaultTrackLinkEntity>) {
        if (links.isEmpty()) {
            clearAllLinks()
        } else {
            upsertLinks(links)
            // Chunk pruning if a huge Vault ever exceeds SQLite's 999 bind parameter limit
            if (links.size <= 900) {
                pruneOrphanLinks(links.map { it.vaultTrackId })
            } else {
                val activeSet = links.mapTo(HashSet(links.size)) { it.vaultTrackId }
                getAllLinksOnce()
                    .filter { it.vaultTrackId !in activeSet }
                    .forEach { deleteLink(it.vaultTrackId) }
            }
        }
    }
}

@Dao
interface PlaybackHistoryDao {

    @Transaction
    @Query("SELECT * FROM playback_history ORDER BY played_at DESC, history_key ASC LIMIT :limit")
    fun observeHistory(limit: Int = MAX_HISTORY_ENTRIES): Flow<List<PlaybackHistoryItem>>

    @Query("SELECT play_count FROM playback_history WHERE history_key = :historyKey LIMIT 1")
    suspend fun getPlayCount(historyKey: String): Int?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: PlaybackHistoryEntity)

    @Query(
        """
        DELETE FROM playback_history
        WHERE history_key NOT IN (
            SELECT history_key FROM playback_history
            ORDER BY played_at DESC, history_key ASC
            LIMIT :maxEntries
        )
        """
    )
    suspend fun trimToLimit(maxEntries: Int = MAX_HISTORY_ENTRIES)

    @Transaction
    suspend fun recordAndTrim(entry: PlaybackHistoryEntity, maxEntries: Int = MAX_HISTORY_ENTRIES) {
        val priorCount = getPlayCount(entry.historyKey) ?: 0
        upsert(entry.copy(playCount = priorCount + 1))
        trimToLimit(maxEntries)
    }

    @Query("DELETE FROM playback_history WHERE history_key = :historyKey")
    suspend fun deleteByKey(historyKey: String)

    @Query("DELETE FROM playback_history")
    suspend fun clearAll()

    companion object {
        const val MAX_HISTORY_ENTRIES = 200
    }
}

