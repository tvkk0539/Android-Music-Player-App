package com.example.data.vault

import android.content.Context
import androidx.sqlite.db.SimpleSQLiteQuery
import com.example.BuildConfig
import com.example.audio.ReplayGainSource
import com.example.data.local.TrackEntity
import com.example.diagnostics.CrashReportManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

data class VaultBatchResult(
    val newlyAdded: Int,
    val alreadyPresent: Int,
    val totalProcessed: Int
)

data class VaultTrackInspection(
    val vaultTrack: VaultTrackEntity,
    val memberPlaylists: List<VaultPlaylistEntity>
)

/**
 * Repository for the separate `purebit_vault.db` Lifetime Vault database.
 *
 * Key architectural guarantees:
 * - Strictly copies portable metadata ONLY (zero file URIs, zero local paths, zero source IDs).
 * - All writes serialize through [vaultMutex] and stamp `last_modified_ms` in `vault_meta`.
 * - Reactive flows automatically rebind whenever [notifyDatabaseReplaced] increments [dbEpoch],
 *   enabling hot reload after atomic Google Drive / SAF restore in Phases 4 & 5.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VaultRepository(context: Context) {

    private val appContext = context.applicationContext
    val vaultMutex = Mutex()
    private val dbEpoch = MutableStateFlow(0L)

    private fun db(): PureBitVaultDatabase = PureBitVaultDatabase.getInstance(appContext)

    val allVaultTracksFlow: Flow<List<VaultTrackEntity>> = dbEpoch.flatMapLatest {
        db().vaultTrackDao().observeAllVaultTracks()
    }

    val vaultSignatureSetFlow: Flow<Set<String>> = dbEpoch.flatMapLatest {
        db().vaultTrackDao().observeAllSignatureHashes().map { it.toHashSet() }
    }

    val vaultAlbumsFlow: Flow<List<VaultAlbumSummary>> = dbEpoch.flatMapLatest {
        db().vaultTrackDao().observeVaultAlbums()
    }

    val vaultArtistsFlow: Flow<List<VaultArtistSummary>> = dbEpoch.flatMapLatest {
        db().vaultTrackDao().observeVaultArtists()
    }

    val vaultPlaylistsFlow: Flow<List<VaultPlaylistWithCount>> = dbEpoch.flatMapLatest {
        db().vaultPlaylistDao().observeVaultPlaylistsWithCounts()
    }

    val vaultStatsFlow: Flow<VaultStats> = dbEpoch.flatMapLatest {
        val trackDao = db().vaultTrackDao()
        val playlistDao = db().vaultPlaylistDao()
        combine(
            trackDao.observeTrackCount(),
            trackDao.observeAlbumCount(),
            playlistDao.observePlaylistCount(),
            trackDao.observeFavoriteCount()
        ) { tracks, albums, playlists, favorites ->
            VaultStats(
                trackCount = tracks,
                albumCount = albums,
                playlistCount = playlists,
                favoriteCount = favorites
            )
        }
    }

    fun observeVaultPlaylistTracks(playlistId: String): Flow<List<VaultTrackEntity>> =
        dbEpoch.flatMapLatest {
            db().vaultPlaylistDao().observeVaultPlaylistTracks(playlistId)
        }

    val vaultHistoryFlow: Flow<List<VaultHistoryEntryWithTrack>> = dbEpoch.flatMapLatest {
        db().vaultHistoryDao().observeVaultHistory()
    }

    suspend fun getAllVaultTracksOnce(): List<VaultTrackEntity> = vaultMutex.withLock {
        db().vaultTrackDao().getAllVaultTracksOnce()
    }

    /**
     * Manually curates a single track from the internal discovery index into `purebit_vault.db`.
     * Strips all device-specific path/URI fields and deduplicates by portable signature + duration.
     *
     * @return Pair(vaultTrackId, wasNewlyAdded)
     */
    suspend fun addTrackToVault(source: TrackEntity): Pair<String, Boolean> = vaultMutex.withLock {
        val result = upsertPortableTrackLocked(source)
        touchLastModifiedLocked()
        if (result.second) {
            CrashReportManager.recordBreadcrumb(
                "VAULT",
                "Added track codec=${source.codec} ${source.bitDepth}bit/${source.sampleRateHz}Hz"
            )
        }
        result
    }

    /**
     * Removes a track from `purebit_vault.db` matching the given internal track's portable signature.
     */
    suspend fun removeTrackFromVaultByTrack(source: TrackEntity): Boolean = vaultMutex.withLock {
        val dao = db().vaultTrackDao()
        val signature = TrackMetadataNormalizer.computeSignatureHash(source.title, source.artist, source.album)
        val matches = dao.findBySignatureHash(signature)
        if (matches.isEmpty()) return@withLock false
        matches.forEach { dao.deleteById(it.vaultId) }
        touchLastModifiedLocked()
        CrashReportManager.recordBreadcrumb("VAULT", "Removed track from Vault")
        true
    }

    suspend fun removeVaultTrack(vaultId: String) = vaultMutex.withLock {
        db().vaultTrackDao().deleteById(vaultId)
        touchLastModifiedLocked()
    }

    /**
     * Inspects an already-saved Vault track (matched from a live local/cloud track) along with all
     * Vault playlists it belongs to so the UI can present safe management & removal warnings.
     */
    suspend fun inspectVaultTrackByLocalTrack(source: TrackEntity): VaultTrackInspection? = vaultMutex.withLock {
        val signature = TrackMetadataNormalizer.computeSignatureHash(source.title, source.artist, source.album)
        val matches = db().vaultTrackDao().findBySignatureHash(signature)
        if (matches.isEmpty()) return@withLock null
        val best = matches.firstOrNull { candidate ->
            candidate.durationMs == 0L || source.durationMs == 0L ||
                kotlin.math.abs(candidate.durationMs - source.durationMs) <= 4_000L
        } ?: matches.first()
        val playlists = db().vaultPlaylistDao().getPlaylistsForTrack(best.vaultId)
        VaultTrackInspection(vaultTrack = best, memberPlaylists = playlists)
    }

    /**
     * Inspects a Vault track directly by its portable `vaultId` along with its Vault playlist memberships.
     */
    suspend fun inspectVaultTrackById(vaultId: String): VaultTrackInspection? = vaultMutex.withLock {
        val entity = db().vaultTrackDao().getById(vaultId) ?: return@withLock null
        val playlists = db().vaultPlaylistDao().getPlaylistsForTrack(entity.vaultId)
        VaultTrackInspection(vaultTrack = entity, memberPlaylists = playlists)
    }

    suspend fun toggleVaultFavorite(vaultId: String, currentFavorite: Boolean) = vaultMutex.withLock {
        db().vaultTrackDao().setFavorite(vaultId, !currentFavorite)
        touchLastModifiedLocked()
    }

    /**
     * Resolves the curated `vault_id` matching a local or cloud [TrackEntity] by normalized
     * signature + duration tolerance (or `null` if that track has not been curated into Vault).
     */
    suspend fun findVaultTrackIdForLocalTrack(source: TrackEntity): String? = vaultMutex.withLock {
        val signature = TrackMetadataNormalizer.computeSignatureHash(source.title, source.artist, source.album)
        val matches = db().vaultTrackDao().findBySignatureHash(signature)
        if (matches.isEmpty()) return@withLock null
        val best = matches.firstOrNull { candidate ->
            candidate.durationMs == 0L || source.durationMs == 0L ||
                kotlin.math.abs(candidate.durationMs - source.durationMs) <= 4_000L
        } ?: matches.first()
        best.vaultId
    }

    /**
     * Mirrors ReplayGain values and provenance from a local/downloaded [TrackEntity] into the
     * matching curated [VaultTrackEntity] in `purebit_vault.db` (zero file paths).
     *
     * @return `true` if a matching curated track existed in Vault and was updated.
     */
    suspend fun mirrorReplayGainToVault(
        source: TrackEntity,
        explicitVaultId: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = vaultMutex.withLock {
        val dao = db().vaultTrackDao()
        val target = explicitVaultId?.let { dao.getById(it) } ?: run {
            val signature = TrackMetadataNormalizer.computeSignatureHash(source.title, source.artist, source.album)
            val matches = dao.findBySignatureHash(signature)
            matches.firstOrNull { candidate ->
                candidate.durationMs == 0L || source.durationMs == 0L ||
                    kotlin.math.abs(candidate.durationMs - source.durationMs) <= 4_000L
            } ?: matches.firstOrNull()
        } ?: return@withLock false

        val resolvedSource = ReplayGainSource.inferForTrack(source)
        dao.updateReplayGain(
            vaultId = target.vaultId,
            trackGainDb = source.replayGainTrackGainDb,
            trackPeak = source.replayGainTrackPeak,
            albumGainDb = source.replayGainAlbumGainDb,
            albumPeak = source.replayGainAlbumPeak,
            source = resolvedSource.dbValue,
            updatedAt = nowMs
        )
        touchLastModifiedLocked()
        CrashReportManager.recordBreadcrumb(
            "VAULT_RG",
            "Mirrored ReplayGain (${resolvedSource.dbValue}) to vaultId=${target.vaultId}"
        )
        true
    }

    /**
     * Atomically mirrors ReplayGain values and provenance for a batch of curated tracks under a
     * single [vaultMutex] acquisition, returning how many Vault rows were updated.
     */
    suspend fun mirrorTracksReplayGainToVault(
        items: List<Pair<TrackEntity, String?>>,
        nowMs: Long = System.currentTimeMillis()
    ): Int = vaultMutex.withLock {
        if (items.isEmpty()) return@withLock 0
        val dao = db().vaultTrackDao()
        var mirroredCount = 0
        for ((source, explicitVaultId) in items) {
            val target = explicitVaultId?.let { dao.getById(it) } ?: run {
                val signature = TrackMetadataNormalizer.computeSignatureHash(source.title, source.artist, source.album)
                val matches = dao.findBySignatureHash(signature)
                matches.firstOrNull { candidate ->
                    candidate.durationMs == 0L || source.durationMs == 0L ||
                        kotlin.math.abs(candidate.durationMs - source.durationMs) <= 4_000L
                } ?: matches.firstOrNull()
            } ?: continue

            val resolvedSource = ReplayGainSource.inferForTrack(source)
            dao.updateReplayGain(
                vaultId = target.vaultId,
                trackGainDb = source.replayGainTrackGainDb,
                trackPeak = source.replayGainTrackPeak,
                albumGainDb = source.replayGainAlbumGainDb,
                albumPeak = source.replayGainAlbumPeak,
                source = resolvedSource.dbValue,
                updatedAt = nowMs
            )
            mirroredCount++
        }
        if (mirroredCount > 0) {
            touchLastModifiedLocked()
            CrashReportManager.recordBreadcrumb(
                "VAULT_RG",
                "Batch-mirrored ReplayGain to $mirroredCount curated Vault track(s)"
            )
        }
        mirroredCount
    }

    /**
     * Records a portable play event in `purebit_vault.db` (`vault_playback_history`),
     * moving replayed Vault tracks to the top and capping history at 200 distinct entries.
     */
    suspend fun recordVaultPlaybackHistory(
        vaultTrackId: String,
        deliveryMode: String = VaultDeliveryMode.VAULT,
        playedAtMs: Long = System.currentTimeMillis()
    ) = vaultMutex.withLock {
        val exists = db().vaultTrackDao().getById(vaultTrackId) != null
        if (!exists) return@withLock
        db().vaultHistoryDao().recordAndTrim(
            vaultTrackId = vaultTrackId,
            playedAt = playedAtMs,
            deliveryMode = deliveryMode
        )
        touchLastModifiedLocked()
    }

    suspend fun deleteVaultHistoryEntry(vaultTrackId: String) = vaultMutex.withLock {
        db().vaultHistoryDao().deleteEntry(vaultTrackId)
        touchLastModifiedLocked()
    }

    suspend fun clearVaultHistory() = vaultMutex.withLock {
        db().vaultHistoryDao().clearAll()
        touchLastModifiedLocked()
    }

    /**
     * Manually copies an entire Album or Artist's selected tracks into `purebit_vault.db`.
     */
    suspend fun addTracksBatchToVault(tracks: List<TrackEntity>): VaultBatchResult = vaultMutex.withLock {
        var added = 0
        var existing = 0
        for (track in tracks) {
            val (_, isNew) = upsertPortableTrackLocked(track)
            if (isNew) added++ else existing++
        }
        if (added > 0) {
            touchLastModifiedLocked()
            CrashReportManager.recordBreadcrumb("VAULT", "Batch curated $added new tracks ($existing already in Vault)")
        }
        VaultBatchResult(
            newlyAdded = added,
            alreadyPresent = existing,
            totalProcessed = tracks.size
        )
    }

    /**
     * Manually copies an internal playlist (and every track inside it) into `purebit_vault.db`,
     * preserving exact track ordering with zero device file paths.
     */
    suspend fun copyPlaylistToVault(
        playlistName: String,
        description: String,
        tracks: List<TrackEntity>
    ): VaultBatchResult = vaultMutex.withLock {
        val cleanName = playlistName.trim().ifBlank { "Curated Playlist" }
        val playlistDao = db().vaultPlaylistDao()
        val now = System.currentTimeMillis()

        val existingPlaylist = playlistDao.findByNameIgnoreCase(cleanName)
        val targetPlaylistId = existingPlaylist?.id ?: "vp_${UUID.randomUUID().toString().take(16)}"

        playlistDao.upsertPlaylist(
            VaultPlaylistEntity(
                id = targetPlaylistId,
                name = cleanName,
                description = description.trim().ifBlank { existingPlaylist?.description.orEmpty() },
                createdAt = existingPlaylist?.createdAt ?: now,
                updatedAt = now
            )
        )

        var addedTracks = 0
        var existingTracks = 0
        var nextPos = (playlistDao.getMaxPosition(targetPlaylistId) + 1).coerceAtLeast(0)
        val crossRefs = mutableListOf<VaultPlaylistTrackCrossRef>()

        for (track in tracks) {
            val (vaultTrackId, isNew) = upsertPortableTrackLocked(track)
            if (isNew) addedTracks++ else existingTracks++
            crossRefs.add(
                VaultPlaylistTrackCrossRef(
                    playlistId = targetPlaylistId,
                    vaultTrackId = vaultTrackId,
                    position = nextPos++,
                    addedAt = now
                )
            )
        }

        if (crossRefs.isNotEmpty()) {
            playlistDao.upsertTrackCrossRefs(crossRefs)
        }
        touchLastModifiedLocked()
        CrashReportManager.recordBreadcrumb(
            "VAULT",
            "Copied playlist ($cleanName) with ${tracks.size} tracks ($addedTracks new)"
        )
        VaultBatchResult(
            newlyAdded = addedTracks,
            alreadyPresent = existingTracks,
            totalProcessed = tracks.size
        )
    }

    suspend fun createVaultPlaylist(name: String, description: String = ""): String = vaultMutex.withLock {
        val id = "vp_${UUID.randomUUID().toString().take(16)}"
        val now = System.currentTimeMillis()
        db().vaultPlaylistDao().upsertPlaylist(
            VaultPlaylistEntity(
                id = id,
                name = name.trim(),
                description = description.trim(),
                createdAt = now,
                updatedAt = now
            )
        )
        touchLastModifiedLocked()
        id
    }

    suspend fun deleteVaultPlaylist(playlistId: String) = vaultMutex.withLock {
        db().vaultPlaylistDao().deletePlaylist(playlistId)
        touchLastModifiedLocked()
    }

    suspend fun addVaultTrackToPlaylist(playlistId: String, vaultTrackId: String) = vaultMutex.withLock {
        val dao = db().vaultPlaylistDao()
        val nextPos = (dao.getMaxPosition(playlistId) + 1).coerceAtLeast(0)
        dao.upsertTrackCrossRefs(
            listOf(
                VaultPlaylistTrackCrossRef(
                    playlistId = playlistId,
                    vaultTrackId = vaultTrackId,
                    position = nextPos,
                    addedAt = System.currentTimeMillis()
                )
            )
        )
        dao.touchPlaylist(playlistId)
        touchLastModifiedLocked()
    }

    suspend fun removeVaultTrackFromPlaylist(playlistId: String, vaultTrackId: String) = vaultMutex.withLock {
        val dao = db().vaultPlaylistDao()
        dao.removeTrackFromPlaylist(playlistId, vaultTrackId)
        dao.touchPlaylist(playlistId)
        touchLastModifiedLocked()
    }

    /**
     * Flushes WAL journal into `purebit_vault.db` before atomic backup (used by Phase 4/5).
     */
    suspend fun checkpointWalLocked() {
        db().vaultMetaDao().checkpoint(SimpleSQLiteQuery("PRAGMA wal_checkpoint(TRUNCATE)"))
    }

    /**
     * Notifies all reactive collectors to re-subscribe to a freshly reopened `purebit_vault.db`.
     */
    fun notifyDatabaseReplaced() {
        dbEpoch.value = dbEpoch.value + 1L
    }

    private suspend fun upsertPortableTrackLocked(source: TrackEntity): Pair<String, Boolean> {
        val dao = db().vaultTrackDao()
        val normTitle = TrackMetadataNormalizer.normalizeTitle(source.title)
        val normArtist = TrackMetadataNormalizer.normalizeArtist(source.artist)
        val normAlbum = TrackMetadataNormalizer.normalizeAlbum(source.album)
        val signatureHash = TrackMetadataNormalizer.computeSignatureHash(source.title, source.artist, source.album)

        // Check if an equivalent track is already curated in the Vault
        val existingMatches = dao.findBySignatureHash(signatureHash)
        val existing = existingMatches.firstOrNull { candidate ->
            candidate.durationMs == 0L || source.durationMs == 0L ||
                kotlin.math.abs(candidate.durationMs - source.durationMs) <= 4_000L
        }

        val now = System.currentTimeMillis()
        val sourceRgOrigin = ReplayGainSource.inferForTrack(source)
        if (existing != null) {
            // Enrich any missing technical specs or ReplayGain without losing curated timestamp or favorite state
            val shouldCopyReplayGain = when {
                !existing.hasReplayGain && source.hasReplayGain -> true
                sourceRgOrigin == ReplayGainSource.PUREBIT_R128_ENGINE && !existing.isAnalyzedByR128 -> true
                sourceRgOrigin == ReplayGainSource.PUREBIT_R128_ENGINE && existing.isAnalyzedByR128 -> {
                    (source.replayGainAlbumGainDb != null && existing.replayGainAlbumGainDb == null) ||
                        (source.replayGainTrackGainDb != null && existing.replayGainTrackGainDb == null)
                }
                else -> false
            }
            val enriched = existing.copy(
                albumArtist = existing.albumArtist.ifBlank { source.albumArtist.trim() },
                composer = existing.composer.ifBlank { source.composer.trim() },
                trackNumber = if (existing.trackNumber > 0) existing.trackNumber else source.trackNumber,
                discNumber = if (existing.discNumber > 1) existing.discNumber else source.discNumber,
                year = if (existing.year > 0) existing.year else source.year,
                genre = existing.genre.ifBlank { source.genre.trim() },
                durationMs = if (existing.durationMs > 0L) existing.durationMs else source.durationMs,
                codec = if (existing.codec == "AUDIO" && source.codec != "AUDIO") source.codec else existing.codec,
                sampleRateHz = maxOf(existing.sampleRateHz, source.sampleRateHz),
                bitDepth = maxOf(existing.bitDepth, source.bitDepth),
                bitrateKbps = maxOf(existing.bitrateKbps, source.bitrateKbps),
                channels = if (existing.channels > 0) existing.channels else source.channels,
                fileSizeBytes = if (existing.fileSizeBytes > 0L) existing.fileSizeBytes else source.fileSizeBytes,
                isLossless = existing.isLossless || source.isLossless,
                isHiRes = existing.isHiRes || source.isHiRes,
                isFavorite = existing.isFavorite || source.isFavorite,
                replayGainTrackGainDb = if (shouldCopyReplayGain) {
                    source.replayGainTrackGainDb ?: existing.replayGainTrackGainDb
                } else {
                    existing.replayGainTrackGainDb
                },
                replayGainTrackPeak = if (shouldCopyReplayGain) {
                    source.replayGainTrackPeak ?: existing.replayGainTrackPeak
                } else {
                    existing.replayGainTrackPeak
                },
                replayGainAlbumGainDb = if (shouldCopyReplayGain) {
                    source.replayGainAlbumGainDb ?: existing.replayGainAlbumGainDb
                } else {
                    existing.replayGainAlbumGainDb
                },
                replayGainAlbumPeak = if (shouldCopyReplayGain) {
                    source.replayGainAlbumPeak ?: existing.replayGainAlbumPeak
                } else {
                    existing.replayGainAlbumPeak
                },
                replayGainSource = if (shouldCopyReplayGain && sourceRgOrigin != ReplayGainSource.NONE) {
                    sourceRgOrigin.dbValue
                } else {
                    existing.replayGainSource
                },
                updatedAt = now
            )
            dao.upsert(enriched)
            return existing.vaultId to false
        }

        val portableId = TrackMetadataNormalizer.computePortableVaultTrackId(
            title = source.title,
            artist = source.artist,
            album = source.album,
            durationMs = source.durationMs
        )
        val entity = VaultTrackEntity(
            vaultId = portableId,
            title = source.title.trim(),
            artist = source.artist.trim(),
            album = source.album.trim(),
            albumArtist = source.albumArtist.trim(),
            composer = source.composer.trim(),
            trackNumber = source.trackNumber,
            discNumber = source.discNumber,
            year = source.year,
            genre = source.genre.trim(),
            durationMs = source.durationMs,
            codec = source.codec,
            sampleRateHz = source.sampleRateHz,
            bitDepth = source.bitDepth,
            bitrateKbps = source.bitrateKbps,
            channels = source.channels,
            fileSizeBytes = source.fileSizeBytes,
            isLossless = source.isLossless,
            isHiRes = source.isHiRes,
            isFavorite = source.isFavorite,
            normTitle = normTitle,
            normArtist = normArtist,
            normAlbum = normAlbum,
            signatureHash = signatureHash,
            curatedAt = now,
            updatedAt = now,
            replayGainTrackGainDb = source.replayGainTrackGainDb,
            replayGainTrackPeak = source.replayGainTrackPeak,
            replayGainAlbumGainDb = source.replayGainAlbumGainDb,
            replayGainAlbumPeak = source.replayGainAlbumPeak,
            replayGainSource = sourceRgOrigin.dbValue
        )
        dao.upsert(entity)
        return portableId to true
    }

    private suspend fun touchLastModifiedLocked() {
        val metaDao = db().vaultMetaDao()
        metaDao.put(VaultMetaEntity("last_modified_ms", System.currentTimeMillis().toString()))
        metaDao.put(VaultMetaEntity("app_version", BuildConfig.VERSION_NAME))
    }

    companion object {
        fun signatureFor(track: TrackEntity): String =
            TrackMetadataNormalizer.computeSignatureHash(track.title, track.artist, track.album)
    }
}
