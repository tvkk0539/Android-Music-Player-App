package com.example.data.local

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import com.example.audio.ReplayGainSource

object SourceType {
    const val LOCAL_FOLDER = "LOCAL_FOLDER"
    const val WEBDAV = "WEBDAV"
    const val DIRECT_URL = "DIRECT_URL"
    const val OPENSUBSONIC = "OPENSUBSONIC"
}

object TrackOrigin {
    const val LOCAL = "LOCAL"
    const val CLOUD = "CLOUD"
}

object DownloadStatus {
    const val QUEUED = "QUEUED"
    const val DOWNLOADING = "DOWNLOADING"
    const val PAUSED = "PAUSED"
    const val COMPLETED = "COMPLETED"
    const val FAILED = "FAILED"
}

@Entity(tableName = "media_sources")
data class MediaSourceEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "type") val type: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "root_uri") val rootUri: String,
    @ColumnInfo(name = "username") val username: String? = null,
    @ColumnInfo(name = "last_scanned_at") val lastScannedAt: Long = 0L,
    @ColumnInfo(name = "track_count") val trackCount: Int = 0,
    @ColumnInfo(name = "is_enabled") val isEnabled: Boolean = true
)

@Entity(
    tableName = "tracks",
    foreignKeys = [
        ForeignKey(
            entity = MediaSourceEntity::class,
            parentColumns = ["id"],
            childColumns = ["source_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["source_id"]),
        Index(value = ["album"]),
        Index(value = ["artist"]),
        Index(value = ["is_favorite"])
    ]
)
data class TrackEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "source_id") val sourceId: String,
    @ColumnInfo(name = "source_type") val sourceType: String,
    @ColumnInfo(name = "stream_uri") val streamUri: String,
    @ColumnInfo(name = "relative_path") val relativePath: String = "",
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
    @ColumnInfo(name = "artwork_path") val artworkPath: String? = null,
    @ColumnInfo(name = "codec") val codec: String = "AUDIO",
    @ColumnInfo(name = "sample_rate_hz") val sampleRateHz: Int = 0,
    @ColumnInfo(name = "bit_depth") val bitDepth: Int = 0,
    @ColumnInfo(name = "bitrate_kbps") val bitrateKbps: Int = 0,
    @ColumnInfo(name = "channels") val channels: Int = 2,
    @ColumnInfo(name = "file_size_bytes") val fileSizeBytes: Long = 0L,
    @ColumnInfo(name = "is_lossless") val isLossless: Boolean = false,
    @ColumnInfo(name = "is_hi_res") val isHiRes: Boolean = false,
    @ColumnInfo(name = "is_favorite") val isFavorite: Boolean = false,
    @ColumnInfo(name = "added_at") val addedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "modified_at") val modifiedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "rg_track_gain") val replayGainTrackGainDb: Double? = null,
    @ColumnInfo(name = "rg_track_peak") val replayGainTrackPeak: Double? = null,
    @ColumnInfo(name = "rg_album_gain") val replayGainAlbumGainDb: Double? = null,
    @ColumnInfo(name = "rg_album_peak") val replayGainAlbumPeak: Double? = null,
    @ColumnInfo(name = "rg_source") val replayGainSource: String = ReplayGainSource.NONE.dbValue,
    @ColumnInfo(name = "rg_analyzed_at") val replayGainAnalyzedAt: Long? = null,
    @ColumnInfo(name = "forensics_mastering_grade") val forensicsMasteringGrade: String? = null,
    @ColumnInfo(name = "forensics_dr_score") val forensicsDrScore: Double? = null,
    @ColumnInfo(name = "forensics_lufs") val forensicsLufs: Double? = null,
    @ColumnInfo(name = "forensics_true_peak_dbtp") val forensicsTruePeakDbtp: Double? = null,
    @ColumnInfo(name = "forensics_transcode_verdict") val forensicsTranscodeVerdict: String? = null,
    @ColumnInfo(name = "forensics_authenticity_badge") val forensicsAuthenticityBadge: String? = null,
    @ColumnInfo(name = "forensics_nyquist_khz") val forensicsNyquistKhz: Double? = null,
    @ColumnInfo(name = "forensics_quality_badge") val forensicsQualityBadge: String? = null
) {
    val hasReplayGain: Boolean
        get() = replayGainTrackGainDb != null ||
            replayGainTrackPeak != null ||
            replayGainAlbumGainDb != null ||
            replayGainAlbumPeak != null

    val replayGainSourceEnum: ReplayGainSource
        get() = ReplayGainSource.inferForTrack(this)

    val isAnalyzedByR128: Boolean
        get() = ReplayGainSource.fromDbValue(replayGainSource) == ReplayGainSource.PUREBIT_R128_ENGINE

    val hasNeonForensics: Boolean
        get() = !forensicsMasteringGrade.isNullOrBlank() ||
            forensicsDrScore != null ||
            forensicsLufs != null ||
            forensicsTruePeakDbtp != null ||
            !forensicsTranscodeVerdict.isNullOrBlank() ||
            !forensicsAuthenticityBadge.isNullOrBlank() ||
            forensicsNyquistKhz != null ||
            !forensicsQualityBadge.isNullOrBlank()

    val technicalBadge: String
        get() {
            val parts = mutableListOf(codec.uppercase())
            if (bitDepth > 0 && sampleRateHz > 0) {
                val khz = formatSampleRateKhz(sampleRateHz)
                parts.add("$bitDepth-bit/$khz")
            } else if (sampleRateHz > 0) {
                parts.add(formatSampleRateKhz(sampleRateHz))
            } else if (bitrateKbps > 0) {
                parts.add("${bitrateKbps} kbps")
            }
            return parts.joinToString(" • ")
        }

    val detailedSpecLine: String
        get() {
            val parts = mutableListOf(codec.uppercase())
            if (bitDepth > 0) parts.add("${bitDepth}-BIT")
            if (sampleRateHz > 0) parts.add(formatSampleRateKhz(sampleRateHz).uppercase())
            if (bitrateKbps > 0) parts.add("${bitrateKbps} KBPS")
            return parts.joinToString(" · ")
        }

    companion object {
        fun formatSampleRateKhz(sampleRateHz: Int): String {
            if (sampleRateHz <= 0) return "--"
            val khz = sampleRateHz / 1000.0
            return if (sampleRateHz % 1000 == 0) {
                "${sampleRateHz / 1000} kHz"
            } else {
                String.format("%.1f kHz", khz)
            }
        }
    }
}

@Entity(
    tableName = "downloads",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["track_id"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class DownloadEntity(
    @PrimaryKey
    @ColumnInfo(name = "track_id") val trackId: String,
    @ColumnInfo(name = "local_file_path") val localFilePath: String? = null,
    @ColumnInfo(name = "status") val status: String = DownloadStatus.QUEUED,
    @ColumnInfo(name = "bytes_downloaded") val bytesDownloaded: Long = 0L,
    @ColumnInfo(name = "total_bytes") val totalBytes: Long = 0L,
    @ColumnInfo(name = "etag") val etag: String? = null,
    @ColumnInfo(name = "downloaded_at") val downloadedAt: Long = 0L,
    @ColumnInfo(name = "error_message") val errorMessage: String? = null
) {
    val progress: Float
        get() = when {
            status == DownloadStatus.COMPLETED -> 1f
            totalBytes > 0L -> (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
}

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "description") val description: String = "",
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at") val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "playlist_tracks",
    primaryKeys = ["playlist_id", "track_id"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlist_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["track_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["playlist_id"]),
        Index(value = ["track_id"])
    ]
)
data class PlaylistTrackCrossRef(
    @ColumnInfo(name = "playlist_id") val playlistId: String,
    @ColumnInfo(name = "track_id") val trackId: String,
    @ColumnInfo(name = "position") val position: Int,
    @ColumnInfo(name = "added_at") val addedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "playback_session")
data class PlaybackSessionEntity(
    @PrimaryKey val id: Int = 1,
    @ColumnInfo(name = "current_track_id") val currentTrackId: String? = null,
    @ColumnInfo(name = "current_index") val currentIndex: Int = 0,
    @ColumnInfo(name = "position_ms") val positionMs: Long = 0L,
    @ColumnInfo(name = "shuffle_enabled") val shuffleEnabled: Boolean = false,
    @ColumnInfo(name = "repeat_mode") val repeatMode: Int = 0,
    @ColumnInfo(name = "updated_at") val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "playback_queue_items")
data class PlaybackQueueItemEntity(
    @PrimaryKey
    @ColumnInfo(name = "queue_position") val queuePosition: Int,
    @ColumnInfo(name = "track_id") val trackId: String
)

data class TrackWithDownload(
    @Embedded val track: TrackEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "track_id"
    )
    val download: DownloadEntity?
) {
    val isOfflineReady: Boolean
        get() = track.sourceType == TrackOrigin.LOCAL ||
            (download?.status == DownloadStatus.COMPLETED && !download.localFilePath.isNullOrBlank())
}

data class DownloadWithTrack(
    @Embedded val download: DownloadEntity,
    @Relation(
        parentColumn = "track_id",
        entityColumn = "id"
    )
    val track: TrackEntity
)

data class PlaylistWithCount(
    @Embedded val playlist: PlaylistEntity,
    @ColumnInfo(name = "track_count") val trackCount: Int
)

data class AlbumSummary(
    val album: String,
    val artist: String,
    val artworkPath: String?,
    val trackCount: Int,
    val maxBitDepth: Int,
    val maxSampleRateHz: Int,
    val isHiRes: Boolean,
    val isLossless: Boolean,
    val codec: String
)

data class ArtistSummary(
    val artist: String,
    val trackCount: Int,
    val albumCount: Int,
    val artworkPath: String?
)

object VaultMatchStatus {
    const val MATCHED = "MATCHED"
    const val REVIEW_NEEDED = "REVIEW_NEEDED"
    const val UNMATCHED = "UNMATCHED"
}

object VaultMatchTier {
    const val EXACT = "EXACT"
    const val METADATA = "METADATA"
    const val FUZZY = "FUZZY"
    const val MANUAL = "MANUAL"
    const val NONE = "NONE"
}

/**
 * Device-local bridge table stored inside `purebit_library.db` (v2).
 * Maps each portable `vault_track_id` from `purebit_vault.db` to a live playable
 * `tracks.id` on this device without ever contaminating `purebit_vault.db` with paths.
 */
@Entity(
    tableName = "vault_track_links",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["local_track_id"],
            onDelete = ForeignKey.SET_NULL
        ),
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["candidate_track_id"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["local_track_id"]),
        Index(value = ["candidate_track_id"]),
        Index(value = ["match_status"])
    ]
)
data class VaultTrackLinkEntity(
    @PrimaryKey
    @ColumnInfo(name = "vault_track_id") val vaultTrackId: String,
    @ColumnInfo(name = "local_track_id") val localTrackId: String? = null,
    @ColumnInfo(name = "match_status") val matchStatus: String = VaultMatchStatus.UNMATCHED,
    @ColumnInfo(name = "match_tier") val matchTier: String = VaultMatchTier.NONE,
    @ColumnInfo(name = "confidence") val confidence: Int = 0,
    @ColumnInfo(name = "candidate_track_id") val candidateTrackId: String? = null,
    @ColumnInfo(name = "candidate_confidence") val candidateConfidence: Int = 0,
    @ColumnInfo(name = "match_reason") val matchReason: String = "",
    @ColumnInfo(name = "is_manual_pin") val isManualPin: Boolean = false,
    @ColumnInfo(name = "linked_at") val linkedAt: Long = System.currentTimeMillis()
)

/**
 * Rolling 200-entry playback history stored inside `purebit_library.db` (v5).
 *
 * Uses Move-to-Top deduplication keyed by [historyKey] (`track.id`), keeps a nullable
 * `FOREIGN KEY(track_id) ON DELETE SET NULL` to the live track row, and snapshots core musical
 * attributes so history stays readable even if a source track is later removed during a rescan.
 */
@Entity(
    tableName = "playback_history",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["track_id"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["track_id"]),
        Index(value = ["played_at"])
    ]
)
data class PlaybackHistoryEntity(
    @PrimaryKey
    @ColumnInfo(name = "history_key") val historyKey: String,
    @ColumnInfo(name = "track_id") val trackId: String? = null,
    @ColumnInfo(name = "source_id") val sourceId: String = "",
    @ColumnInfo(name = "source_type") val sourceType: String = "",
    @ColumnInfo(name = "played_at") val playedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "play_count") val playCount: Int = 1,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "artist") val artist: String,
    @ColumnInfo(name = "album") val album: String,
    @ColumnInfo(name = "artwork_path") val artworkPath: String? = null,
    @ColumnInfo(name = "codec") val codec: String = "AUDIO",
    @ColumnInfo(name = "sample_rate_hz") val sampleRateHz: Int = 0,
    @ColumnInfo(name = "bit_depth") val bitDepth: Int = 0,
    @ColumnInfo(name = "bitrate_kbps") val bitrateKbps: Int = 0,
    @ColumnInfo(name = "duration_ms") val durationMs: Long = 0L,
    @ColumnInfo(name = "is_lossless") val isLossless: Boolean = false,
    @ColumnInfo(name = "is_hi_res") val isHiRes: Boolean = false
)

data class PlaybackHistoryItem(
    @Embedded val entry: PlaybackHistoryEntity,
    @Relation(
        parentColumn = "track_id",
        entityColumn = "id",
        entity = TrackEntity::class
    )
    val liveTrack: TrackWithDownload?
)

