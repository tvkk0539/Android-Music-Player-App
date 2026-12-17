package com.example.data.vault

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

@Dao
interface VaultTrackDao {

    @Query(
        """
        SELECT * FROM vault_tracks
        ORDER BY curated_at DESC, album COLLATE NOCASE ASC, disc_number ASC, track_number ASC, title COLLATE NOCASE ASC
        """
    )
    fun observeAllVaultTracks(): Flow<List<VaultTrackEntity>>

    @Query("SELECT * FROM vault_tracks ORDER BY album COLLATE NOCASE ASC, disc_number ASC, track_number ASC, title COLLATE NOCASE ASC")
    suspend fun getAllVaultTracksOnce(): List<VaultTrackEntity>

    @Query("SELECT signature_hash FROM vault_tracks")
    fun observeAllSignatureHashes(): Flow<List<String>>

    @Query("SELECT * FROM vault_tracks WHERE vault_id = :vaultId LIMIT 1")
    suspend fun getById(vaultId: String): VaultTrackEntity?

    @Query("SELECT * FROM vault_tracks WHERE signature_hash = :signatureHash")
    suspend fun findBySignatureHash(signatureHash: String): List<VaultTrackEntity>

    @Query(
        """
        SELECT
            CASE WHEN album = '' THEN 'Single / Unknown Album' ELSE album END AS album,
            CASE WHEN album_artist != '' THEN album_artist ELSE artist END AS artist,
            COUNT(*) AS trackCount,
            MAX(bit_depth) AS maxBitDepth,
            MAX(sample_rate_hz) AS maxSampleRateHz,
            MAX(is_hi_res) AS isHiRes,
            MAX(is_lossless) AS isLossless,
            MAX(codec) AS codec
        FROM vault_tracks
        GROUP BY CASE WHEN album = '' THEN 'Single / Unknown Album' ELSE album END
        ORDER BY album COLLATE NOCASE ASC
        """
    )
    fun observeVaultAlbums(): Flow<List<VaultAlbumSummary>>

    @Query(
        """
        SELECT
            CASE WHEN artist = '' THEN 'Unknown Artist' ELSE artist END AS artist,
            COUNT(*) AS trackCount,
            COUNT(DISTINCT album) AS albumCount
        FROM vault_tracks
        GROUP BY CASE WHEN artist = '' THEN 'Unknown Artist' ELSE artist END
        ORDER BY artist COLLATE NOCASE ASC
        """
    )
    fun observeVaultArtists(): Flow<List<VaultArtistSummary>>

    @Query("SELECT COUNT(*) FROM vault_tracks")
    fun observeTrackCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM vault_tracks WHERE is_favorite = 1")
    fun observeFavoriteCount(): Flow<Int>

    @Query("SELECT COUNT(DISTINCT CASE WHEN album = '' THEN 'Single / Unknown Album' ELSE album END) FROM vault_tracks")
    fun observeAlbumCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(track: VaultTrackEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(tracks: List<VaultTrackEntity>)

    @Query("UPDATE vault_tracks SET is_favorite = :favorite, updated_at = :updatedAt WHERE vault_id = :vaultId")
    suspend fun setFavorite(vaultId: String, favorite: Boolean, updatedAt: Long = System.currentTimeMillis())

    @Query(
        """
        UPDATE vault_tracks
        SET rg_track_gain = :trackGainDb,
            rg_track_peak = :trackPeak,
            rg_album_gain = :albumGainDb,
            rg_album_peak = :albumPeak,
            rg_source = :source,
            updated_at = :updatedAt
        WHERE vault_id = :vaultId
        """
    )
    suspend fun updateReplayGain(
        vaultId: String,
        trackGainDb: Double?,
        trackPeak: Double?,
        albumGainDb: Double?,
        albumPeak: Double?,
        source: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM vault_tracks WHERE vault_id = :vaultId")
    suspend fun deleteById(vaultId: String)

    @Query("DELETE FROM vault_tracks WHERE signature_hash = :signatureHash")
    suspend fun deleteBySignatureHash(signatureHash: String)
}

@Dao
interface VaultPlaylistDao {

    @Query(
        """
        SELECT p.*, COUNT(pt.vault_track_id) AS track_count
        FROM vault_playlists p
        LEFT JOIN vault_playlist_tracks pt ON p.id = pt.playlist_id
        GROUP BY p.id
        ORDER BY p.updated_at DESC
        """
    )
    fun observeVaultPlaylistsWithCounts(): Flow<List<VaultPlaylistWithCount>>

    @Query(
        """
        SELECT t.* FROM vault_tracks t
        INNER JOIN vault_playlist_tracks pt ON t.vault_id = pt.vault_track_id
        WHERE pt.playlist_id = :playlistId
        ORDER BY pt.position ASC
        """
    )
    fun observeVaultPlaylistTracks(playlistId: String): Flow<List<VaultTrackEntity>>

    @Query("SELECT COUNT(*) FROM vault_playlists")
    fun observePlaylistCount(): Flow<Int>

    @Query("SELECT * FROM vault_playlists WHERE LOWER(name) = LOWER(:name) LIMIT 1")
    suspend fun findByNameIgnoreCase(name: String): VaultPlaylistEntity?

    @Query(
        """
        SELECT p.* FROM vault_playlists p
        INNER JOIN vault_playlist_tracks pt ON p.id = pt.playlist_id
        WHERE pt.vault_track_id = :vaultTrackId
        ORDER BY p.name COLLATE NOCASE ASC
        """
    )
    suspend fun getPlaylistsForTrack(vaultTrackId: String): List<VaultPlaylistEntity>

    @Query("SELECT COALESCE(MAX(position), -1) FROM vault_playlist_tracks WHERE playlist_id = :playlistId")
    suspend fun getMaxPosition(playlistId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaylist(playlist: VaultPlaylistEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addTrackCrossRef(crossRef: VaultPlaylistTrackCrossRef)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTrackCrossRefs(crossRefs: List<VaultPlaylistTrackCrossRef>)

    @Query("DELETE FROM vault_playlist_tracks WHERE playlist_id = :playlistId AND vault_track_id = :vaultTrackId")
    suspend fun removeTrackFromPlaylist(playlistId: String, vaultTrackId: String)

    @Query("DELETE FROM vault_playlists WHERE id = :playlistId")
    suspend fun deletePlaylist(playlistId: String)

    @Query("UPDATE vault_playlists SET updated_at = :timestamp WHERE id = :playlistId")
    suspend fun touchPlaylist(playlistId: String, timestamp: Long = System.currentTimeMillis())
}

@Dao
interface VaultMetaDao {

    @Query("SELECT value FROM vault_meta WHERE key = :key LIMIT 1")
    suspend fun get(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entry: VaultMetaEntity)

    @RawQuery
    suspend fun checkpoint(query: SupportSQLiteQuery): Int
}

@Dao
interface VaultHistoryDao {

    @Transaction
    @Query("SELECT * FROM vault_playback_history ORDER BY played_at DESC, vault_track_id ASC LIMIT :limit")
    fun observeVaultHistory(limit: Int = MAX_VAULT_HISTORY_ENTRIES): Flow<List<VaultHistoryEntryWithTrack>>

    @Query("SELECT COUNT(*) FROM vault_playback_history")
    suspend fun getHistoryCount(): Int

    @Query("SELECT play_count FROM vault_playback_history WHERE vault_track_id = :vaultTrackId LIMIT 1")
    suspend fun getPlayCount(vaultTrackId: String): Int?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: VaultPlaybackHistoryEntity)

    @Query(
        """
        DELETE FROM vault_playback_history
        WHERE vault_track_id NOT IN (
            SELECT vault_track_id FROM vault_playback_history
            ORDER BY played_at DESC, vault_track_id ASC
            LIMIT :maxEntries
        )
        """
    )
    suspend fun trimToLimit(maxEntries: Int = MAX_VAULT_HISTORY_ENTRIES)

    @Transaction
    suspend fun recordAndTrim(
        vaultTrackId: String,
        playedAt: Long,
        deliveryMode: String,
        maxEntries: Int = MAX_VAULT_HISTORY_ENTRIES
    ) {
        val priorCount = getPlayCount(vaultTrackId) ?: 0
        upsert(
            VaultPlaybackHistoryEntity(
                vaultTrackId = vaultTrackId,
                playedAt = playedAt,
                playCount = priorCount + 1,
                deliveryMode = deliveryMode
            )
        )
        trimToLimit(maxEntries)
    }

    @Query("DELETE FROM vault_playback_history WHERE vault_track_id = :vaultTrackId")
    suspend fun deleteEntry(vaultTrackId: String)

    @Query("DELETE FROM vault_playback_history")
    suspend fun clearAll()

    companion object {
        const val MAX_VAULT_HISTORY_ENTRIES = 200
    }
}

