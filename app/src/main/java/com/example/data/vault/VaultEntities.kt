package com.example.data.vault

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import com.example.audio.ReplayGainSource
import com.example.data.local.TrackEntity

/**
 * Portable, lifetime curated track stored inside the physically separate `purebit_vault.db`.
 *
 * CRITICAL INVARIANT:
 * This entity MUST NEVER store device-specific file paths, SAF `content://` URIs,
 * `source_id`, `relative_path`, or local artwork cache paths.
 */
@Entity(
    tableName = "vault_tracks",
    indices = [
        Index(value = ["signature_hash"]),
        Index(value = ["norm_title"]),
        Index(value = ["norm_artist"]),
        Index(value = ["norm_album"]),
        Index(value = ["is_favorite"])
    ]
)
data class VaultTrackEntity(
    @PrimaryKey
    @ColumnInfo(name = "vault_id") val vaultId: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "artist") val artist: String,
    @ColumnInfo(name = "album") val album: String,
    @ColumnInfo(name = "album_artist") val albumArtist: String = "",
    @ColumnInfo(name = "composer") val composer: String = "",
    @ColumnInfo(name = "track_number") val trackNumber: Int = 0,
    @ColumnInfo(name = "disc_number") val discNumber: Int = 1,
    @ColumnInfo(name = "year") val year: Int = 0,
    @ColumnInfo(name = "genre") val genre: String = "",
    @ColumnInfo(name = "duration_ms") val durationMs: Long = 0L,
    @ColumnInfo(name = "codec") val codec: String = "AUDIO",
    @ColumnInfo(name = "sample_rate_hz") val sampleRateHz: Int = 0,
    @ColumnInfo(name = "bit_depth") val bitDepth: Int = 0,
    @ColumnInfo(name = "bitrate_kbps") val bitrateKbps: Int = 0,
    @ColumnInfo(name = "channels") val channels: Int = 2,
    @ColumnInfo(name = "file_size_bytes") val fileSizeBytes: Long = 0L,
    @ColumnInfo(name = "is_lossless") val isLossless: Boolean = false,
    @ColumnInfo(name = "is_hi_res") val isHiRes: Boolean = false,
    @ColumnInfo(name = "is_favorite") val isFavorite: Boolean = false,
    @ColumnInfo(name = "norm_title") val normTitle: String,
    @ColumnInfo(name = "norm_artist") val normArtist: String,
    @ColumnInfo(name = "norm_album") val normAlbum: String,
    @ColumnInfo(name = "signature_hash") val signatureHash: String,
    @ColumnInfo(name = "curated_at") val curatedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at") val updatedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "notes") val notes: String = "",
    @ColumnInfo(name = "rg_track_gain") val replayGainTrackGainDb: Double? = null,
    @ColumnInfo(name = "rg_track_peak") val replayGainTrackPeak: Double? = null,
    @ColumnInfo(name = "rg_album_gain") val replayGainAlbumGainDb: Double? = null,
    @ColumnInfo(name = "rg_album_peak") val replayGainAlbumPeak: Double? = null,
    @ColumnInfo(name = "rg_source") val replayGainSource: String = ReplayGainSource.NONE.dbValue
) {
    val hasReplayGain: Boolean
        get() = replayGainTrackGainDb != null ||
            replayGainTrackPeak != null ||
            replayGainAlbumGainDb != null ||
            replayGainAlbumPeak != null

    val replayGainSourceEnum: ReplayGainSource
        get() = ReplayGainSource.fromDbValue(replayGainSource).let { explicit ->
            if (explicit != ReplayGainSource.NONE) explicit
            else if (hasReplayGain) ReplayGainSource.PUREBIT_R128_ENGINE
            else ReplayGainSource.NONE
        }

    val isAnalyzedByR128: Boolean
        get() = replayGainSourceEnum == ReplayGainSource.PUREBIT_R128_ENGINE
    val technicalBadge: String
        get() {
            val parts = mutableListOf(codec.uppercase())
            if (bitDepth > 0 && sampleRateHz > 0) {
                parts.add("$bitDepth-bit/${TrackEntity.formatSampleRateKhz(sampleRateHz)}")
            } else if (sampleRateHz > 0) {
                parts.add(TrackEntity.formatSampleRateKhz(sampleRateHz))
            } else if (bitrateKbps > 0) {
                parts.add("${bitrateKbps} kbps")
            }
            return parts.joinToString(" • ")
        }
}

@Entity(
    tableName = "vault_playlists",
    indices = [Index(value = ["name"])]
)
data class VaultPlaylistEntity(
    @PrimaryKey
    @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "description") val description: String = "",
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at") val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "vault_playlist_tracks",
    primaryKeys = ["playlist_id", "vault_track_id"],
    foreignKeys = [
        ForeignKey(
            entity = VaultPlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlist_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = VaultTrackEntity::class,
            parentColumns = ["vault_id"],
            childColumns = ["vault_track_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["playlist_id"]),
        Index(value = ["vault_track_id"])
    ]
)
data class VaultPlaylistTrackCrossRef(
    @ColumnInfo(name = "playlist_id") val playlistId: String,
    @ColumnInfo(name = "vault_track_id") val vaultTrackId: String,
    @ColumnInfo(name = "position") val position: Int,
    @ColumnInfo(name = "added_at") val addedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "vault_meta")
data class VaultMetaEntity(
    @PrimaryKey
    @ColumnInfo(name = "key") val key: String,
    @ColumnInfo(name = "value") val value: String
)

data class VaultPlaylistWithCount(
    @Embedded val playlist: VaultPlaylistEntity,
    @ColumnInfo(name = "track_count") val trackCount: Int
)

data class VaultAlbumSummary(
    val album: String,
    val artist: String,
    val trackCount: Int,
    val maxBitDepth: Int,
    val maxSampleRateHz: Int,
    val isHiRes: Boolean,
    val isLossless: Boolean,
    val codec: String
)

data class VaultArtistSummary(
    val artist: String,
    val trackCount: Int,
    val albumCount: Int
)

data class VaultStats(
    val trackCount: Int = 0,
    val albumCount: Int = 0,
    val playlistCount: Int = 0,
    val favoriteCount: Int = 0
)

/**
 * Pure portable delivery category tags stored in [VaultPlaybackHistoryEntity].
 * Contains ZERO hostnames, URLs, `source_id`s, or device file paths.
 */
object VaultDeliveryMode {
    const val STREAM = "STREAM"
    const val OFFLINE = "OFFLINE"
    const val LOCAL = "LOCAL"
    const val VAULT = "VAULT"
}

/**
 * Portable 200-entry playback history stored inside `purebit_vault.db` (v3).
 *
 * Strictly linked to curated `vault_tracks(vault_id)` (`ON DELETE CASCADE`) with zero
 * file paths, URIs, or server identifiers so Vault backups remain 100% device-independent.
 */
@Entity(
    tableName = "vault_playback_history",
    foreignKeys = [
        ForeignKey(
            entity = VaultTrackEntity::class,
            parentColumns = ["vault_id"],
            childColumns = ["vault_track_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["played_at"])
    ]
)
data class VaultPlaybackHistoryEntity(
    @PrimaryKey
    @ColumnInfo(name = "vault_track_id") val vaultTrackId: String,
    @ColumnInfo(name = "played_at") val playedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "play_count") val playCount: Int = 1,
    @ColumnInfo(name = "delivery_mode") val deliveryMode: String = VaultDeliveryMode.VAULT
)

data class VaultHistoryEntryWithTrack(
    @Embedded val history: VaultPlaybackHistoryEntity,
    @Relation(
        parentColumn = "vault_track_id",
        entityColumn = "vault_id"
    )
    val vaultTrack: VaultTrackEntity
)

