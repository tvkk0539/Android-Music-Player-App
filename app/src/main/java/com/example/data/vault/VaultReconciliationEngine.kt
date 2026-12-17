package com.example.data.vault

import com.example.data.local.TrackEntity
import com.example.data.local.TrackWithDownload
import com.example.data.local.VaultMatchStatus
import com.example.data.local.VaultMatchTier
import com.example.data.local.VaultTrackLinkEntity
import com.example.data.repo.PureBitRepository
import com.example.diagnostics.CrashReportManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Joined reactive representation of a curated track inside `purebit_vault.db` paired with
 * its device-local bridge state (`vault_track_links`) and live playable `TrackWithDownload`.
 * Consumed by both Phase 2 (Review & Link Sheet) and Phase 3 (Vault Mode playback).
 */
data class VaultResolvedTrack(
    val vaultTrack: VaultTrackEntity,
    val link: VaultTrackLinkEntity?,
    val matchedTrack: TrackWithDownload?,
    val candidateTrack: TrackWithDownload?
) {
    val effectiveStatus: String
        get() = when {
            matchedTrack != null -> VaultMatchStatus.MATCHED
            candidateTrack != null && link?.matchStatus == VaultMatchStatus.REVIEW_NEEDED -> VaultMatchStatus.REVIEW_NEEDED
            else -> VaultMatchStatus.UNMATCHED
        }

    val isPlayable: Boolean get() = matchedTrack != null
    val isManualPin: Boolean get() = link?.isManualPin == true && matchedTrack != null
    val matchTier: String get() = link?.matchTier ?: VaultMatchTier.NONE
    val confidence: Int get() = if (matchedTrack != null) (link?.confidence ?: 0) else (link?.candidateConfidence ?: 0)
    val matchReason: String get() = link?.matchReason.orEmpty()
}

data class VaultReconciliationSummary(
    val totalVaultTracks: Int = 0,
    val matchedCount: Int = 0,
    val reviewNeededCount: Int = 0,
    val unmatchedCount: Int = 0,
    val manualPinCount: Int = 0,
    val isReconciling: Boolean = false,
    val lastReconciledAt: Long = 0L,
    val lastDurationMs: Long = 0L
) {
    val needsAttentionCount: Int get() = reviewNeededCount + unmatchedCount
    val matchFraction: Float
        get() = if (totalVaultTracks <= 0) 1f else (matchedCount.toFloat() / totalVaultTracks.toFloat()).coerceIn(0f, 1f)
}

data class ReconciliationRunResult(
    val totalVaultTracks: Int,
    val matchedCount: Int,
    val reviewNeededCount: Int,
    val unmatchedCount: Int,
    val durationMs: Long,
    val hydratedReplayGainCount: Int = 0
) {
    val needsAttentionCount: Int get() = reviewNeededCount + unmatchedCount
}

data class VaultResolvedAlbum(
    val album: String,
    val artist: String,
    val artworkPath: String?,
    val trackCount: Int,
    val playableCount: Int,
    val missingCount: Int,
    val reviewCount: Int,
    val maxBitDepth: Int,
    val maxSampleRateHz: Int,
    val isHiRes: Boolean,
    val isLossless: Boolean,
    val codec: String,
    val tracks: List<VaultResolvedTrack>
)

data class VaultResolvedArtist(
    val artist: String,
    val artworkPath: String?,
    val trackCount: Int,
    val playableCount: Int,
    val albumCount: Int,
    val tracks: List<VaultResolvedTrack>
)

/**
 * Cross-Database Smart Reconciliation Orchestrator ("Vault Bridge").
 *
 * Bridges the portable `purebit_vault.db` (zero file paths) with the device-local
 * `purebit_library.db` via `vault_track_links`. Serializes reconciliation runs under a
 * [Mutex] so scans, curation saves, and manual pin edits never race.
 */
class VaultReconciliationEngine(
    private val vaultRepository: VaultRepository,
    private val libraryRepository: PureBitRepository,
    private val onLibraryTracksHydrated: (List<TrackWithDownload>) -> Unit = {}
) {
    private val reconcileMutex = Mutex()

    private val _isReconciling = MutableStateFlow(false)
    val isReconciling: StateFlow<Boolean> = _isReconciling.asStateFlow()

    private val _lastRunMeta = MutableStateFlow(0L to 0L) // (timestampMs, durationMs)

    /**
     * Live, reactive joined stream of every curated Vault track with its resolved local playable
     * track (or fuzzy review candidate). Automatically updates whenever EITHER database changes.
     */
    val resolvedVaultTracksFlow: Flow<List<VaultResolvedTrack>> = combine(
        vaultRepository.allVaultTracksFlow,
        libraryRepository.vaultLinksFlow,
        libraryRepository.allTracksFlow
    ) { vaultTracks, links, localTracks ->
        val linkByVaultId = links.associateBy { it.vaultTrackId }
        val localById = localTracks.associateBy { it.track.id }

        vaultTracks.map { vt ->
            val link = linkByVaultId[vt.vaultId]
            val matched = link?.localTrackId?.let { localById[it] }
            val candidate = link?.candidateTrackId?.let { localById[it] }
            VaultResolvedTrack(
                vaultTrack = vt,
                link = link,
                matchedTrack = matched,
                candidateTrack = candidate
            )
        }
    }

    val summaryFlow: Flow<VaultReconciliationSummary> = combine(
        resolvedVaultTracksFlow,
        isReconciling,
        _lastRunMeta
    ) { resolved, running, (lastAt, lastDur) ->
        var matched = 0
        var review = 0
        var unmatched = 0
        var pinned = 0
        for (item in resolved) {
            when (item.effectiveStatus) {
                VaultMatchStatus.MATCHED -> {
                    matched++
                    if (item.isManualPin) pinned++
                }
                VaultMatchStatus.REVIEW_NEEDED -> review++
                else -> unmatched++
            }
        }
        VaultReconciliationSummary(
            totalVaultTracks = resolved.size,
            matchedCount = matched,
            reviewNeededCount = review,
            unmatchedCount = unmatched,
            manualPinCount = pinned,
            isReconciling = running,
            lastReconciledAt = lastAt,
            lastDurationMs = lastDur
        )
    }

    val resolvedVaultAlbumsFlow: Flow<List<VaultResolvedAlbum>> = resolvedVaultTracksFlow.map { items ->
        items
            .groupBy { it.vaultTrack.album.ifBlank { "Single / Unknown Album" } }
            .map { (albumName, group) ->
                val ordered = group.sortedWith(
                    compareBy<VaultResolvedTrack> { it.vaultTrack.discNumber }
                        .thenBy { it.vaultTrack.trackNumber }
                        .thenBy { it.vaultTrack.title.lowercase() }
                )
                val first = ordered.first().vaultTrack
                val playable = ordered.count { it.isPlayable }
                val review = ordered.count { it.effectiveStatus == VaultMatchStatus.REVIEW_NEEDED }
                val missing = ordered.size - playable - review
                VaultResolvedAlbum(
                    album = albumName,
                    artist = first.albumArtist.ifBlank { first.artist },
                    artworkPath = ordered.firstNotNullOfOrNull { it.matchedTrack?.track?.artworkPath },
                    trackCount = ordered.size,
                    playableCount = playable,
                    missingCount = missing,
                    reviewCount = review,
                    maxBitDepth = ordered.maxOfOrNull {
                        maxOf(it.vaultTrack.bitDepth, it.matchedTrack?.track?.bitDepth ?: 0)
                    } ?: 0,
                    maxSampleRateHz = ordered.maxOfOrNull {
                        maxOf(it.vaultTrack.sampleRateHz, it.matchedTrack?.track?.sampleRateHz ?: 0)
                    } ?: 0,
                    isHiRes = ordered.any { it.vaultTrack.isHiRes || it.matchedTrack?.track?.isHiRes == true },
                    isLossless = ordered.any { it.vaultTrack.isLossless || it.matchedTrack?.track?.isLossless == true },
                    codec = ordered.firstNotNullOfOrNull { it.matchedTrack?.track?.codec } ?: first.codec,
                    tracks = ordered
                )
            }
            .sortedBy { it.album.lowercase() }
    }

    val resolvedVaultArtistsFlow: Flow<List<VaultResolvedArtist>> = resolvedVaultTracksFlow.map { items ->
        items
            .groupBy { it.vaultTrack.artist.ifBlank { "Unknown Artist" } }
            .map { (artistName, group) ->
                val ordered = group.sortedWith(
                    compareBy<VaultResolvedTrack> { it.vaultTrack.album.lowercase() }
                        .thenBy { it.vaultTrack.discNumber }
                        .thenBy { it.vaultTrack.trackNumber }
                        .thenBy { it.vaultTrack.title.lowercase() }
                )
                VaultResolvedArtist(
                    artist = artistName,
                    artworkPath = ordered.firstNotNullOfOrNull { it.matchedTrack?.track?.artworkPath },
                    trackCount = ordered.size,
                    playableCount = ordered.count { it.isPlayable },
                    albumCount = ordered.map { it.vaultTrack.album }.distinct().size,
                    tracks = ordered
                )
            }
            .sortedBy { it.artist.lowercase() }
    }

    /**
     * Resolves a curated Vault Playlist's tracks (in exact saved order) against live device files.
     */
    fun observeResolvedVaultPlaylistTracks(playlistId: String): Flow<List<VaultResolvedTrack>> =
        combine(
            vaultRepository.observeVaultPlaylistTracks(playlistId),
            resolvedVaultTracksFlow
        ) { playlistVaultTracks, allResolved ->
            val resolvedById = allResolved.associateBy { it.vaultTrack.vaultId }
            playlistVaultTracks.map { vt ->
                resolvedById[vt.vaultId] ?: VaultResolvedTrack(
                    vaultTrack = vt,
                    link = null,
                    matchedTrack = null,
                    candidateTrack = null
                )
            }
        }

    /**
     * Runs full multi-tier reconciliation across all tracks in `purebit_vault.db` against
     * `purebit_library.db`, preserving all valid manual pins and persisting the result atomically.
     */
    suspend fun reconcileAll(triggerReason: String = "manual"): ReconciliationRunResult =
        reconcileMutex.withLock {
            _isReconciling.value = true
            val startedMs = System.currentTimeMillis()
            try {
                val vaultTracks = withContext(Dispatchers.IO) {
                    vaultRepository.getAllVaultTracksOnce()
                }
                if (vaultTracks.isEmpty()) {
                    withContext(Dispatchers.IO) {
                        libraryRepository.replaceAllVaultLinks(emptyList())
                    }
                    val elapsed = (System.currentTimeMillis() - startedMs).coerceAtLeast(0L)
                    _lastRunMeta.value = System.currentTimeMillis() to elapsed
                    return@withLock ReconciliationRunResult(0, 0, 0, 0, elapsed)
                }

                val (localTracks, existingLinks) = withContext(Dispatchers.IO) {
                    libraryRepository.getAllTracksOnce() to libraryRepository.getAllVaultLinksOnce()
                }

                val computedLinks = withContext(Dispatchers.Default) {
                    val catalog = LocalTrackCatalogIndex(localTracks)
                    val existingByVaultId = existingLinks.associateBy { it.vaultTrackId }
                    val now = System.currentTimeMillis()
                    vaultTracks.map { vt ->
                        VaultTrackMatcher.reconcileSingle(
                            vaultTrack = vt,
                            catalog = catalog,
                            existingLink = existingByVaultId[vt.vaultId],
                            nowMs = now
                        )
                    }
                }

                val hydrationPlan = withContext(Dispatchers.Default) {
                    VaultReplayGainHydrator.planBatch(
                        links = computedLinks,
                        vaultTracksById = vaultTracks.associateBy { it.vaultId },
                        localTracksById = localTracks.associateBy { it.id }
                    )
                }

                val hydratedTracks = withContext(Dispatchers.IO) {
                    libraryRepository.replaceAllVaultLinks(computedLinks)
                    if (hydrationPlan.isNotEmpty()) {
                        libraryRepository.hydrateReplayGainFromVaultBatch(hydrationPlan)
                    } else {
                        emptyList()
                    }
                }
                if (hydratedTracks.isNotEmpty()) {
                    onLibraryTracksHydrated(hydratedTracks)
                }

                val matched = computedLinks.count { it.matchStatus == VaultMatchStatus.MATCHED }
                val review = computedLinks.count { it.matchStatus == VaultMatchStatus.REVIEW_NEEDED }
                val unmatched = computedLinks.count { it.matchStatus == VaultMatchStatus.UNMATCHED }
                val elapsed = (System.currentTimeMillis() - startedMs).coerceAtLeast(0L)
                _lastRunMeta.value = System.currentTimeMillis() to elapsed

                CrashReportManager.recordBreadcrumb(
                    "VAULT_BRIDGE",
                    "Reconciled(${triggerReason}) ${vaultTracks.size} vault tracks in ${elapsed}ms: matched=$matched review=$review missing=$unmatched rgHydrated=${hydratedTracks.size}"
                )

                ReconciliationRunResult(
                    totalVaultTracks = vaultTracks.size,
                    matchedCount = matched,
                    reviewNeededCount = review,
                    unmatchedCount = unmatched,
                    durationMs = elapsed,
                    hydratedReplayGainCount = hydratedTracks.size
                )
            } finally {
                _isReconciling.value = false
            }
        }

    /**
     * Confirms a `REVIEW_NEEDED` fuzzy suggestion and pins it as a verified manual link
     * so future scans never demote it back to review.
     */
    suspend fun approveCandidate(vaultTrackId: String): Boolean = reconcileMutex.withLock {
        withContext(Dispatchers.IO) {
            val link = libraryRepository.getVaultLink(vaultTrackId) ?: return@withContext false
            val candidateId = link.candidateTrackId ?: return@withContext false
            val targetTrack = libraryRepository.getTrackWithDownload(candidateId) ?: return@withContext false
            val confirmedLink = VaultTrackLinkEntity(
                vaultTrackId = vaultTrackId,
                localTrackId = targetTrack.track.id,
                matchStatus = VaultMatchStatus.MATCHED,
                matchTier = VaultMatchTier.MANUAL,
                confidence = 100,
                candidateTrackId = null,
                candidateConfidence = 0,
                matchReason = "Confirmed from review · ${targetTrack.track.technicalBadge}",
                isManualPin = true,
                linkedAt = System.currentTimeMillis()
            )
            libraryRepository.upsertVaultLink(confirmedLink)
            hydrateMatchedLinksLocked(listOf(confirmedLink to targetTrack.track))
            CrashReportManager.recordBreadcrumb("VAULT_BRIDGE", "Confirmed review candidate for $vaultTrackId")
            true
        }
    }

    /**
     * Confirms every currently pending `REVIEW_NEEDED` candidate in one atomic pass.
     */
    suspend fun approveAllCandidates(): Int = reconcileMutex.withLock {
        withContext(Dispatchers.IO) {
            val allLinks = libraryRepository.getAllVaultLinksOnce()
            val pending = allLinks.filter {
                it.matchStatus == VaultMatchStatus.REVIEW_NEEDED && !it.candidateTrackId.isNullOrBlank()
            }
            if (pending.isEmpty()) return@withContext 0
            val tracksById = libraryRepository.getAllTracksOnce().associateBy { it.id }
            val now = System.currentTimeMillis()
            val confirmedPairs = mutableListOf<Pair<VaultTrackLinkEntity, com.example.data.local.TrackEntity>>()
            var approved = 0
            for (link in pending) {
                val target = link.candidateTrackId?.let { tracksById[it] } ?: continue
                val confirmedLink = VaultTrackLinkEntity(
                    vaultTrackId = link.vaultTrackId,
                    localTrackId = target.id,
                    matchStatus = VaultMatchStatus.MATCHED,
                    matchTier = VaultMatchTier.MANUAL,
                    confidence = 100,
                    candidateTrackId = null,
                    candidateConfidence = 0,
                    matchReason = "Confirmed from review · ${target.technicalBadge}",
                    isManualPin = true,
                    linkedAt = now
                )
                libraryRepository.upsertVaultLink(confirmedLink)
                confirmedPairs.add(confirmedLink to target)
                approved++
            }
            hydrateMatchedLinksLocked(confirmedPairs)
            if (approved > 0) {
                CrashReportManager.recordBreadcrumb("VAULT_BRIDGE", "Bulk confirmed $approved review candidates")
            }
            approved
        }
    }

    /**
     * Dismisses an incorrect fuzzy candidate, moving the Vault track cleanly to `UNMATCHED`
     * so the user can pick the right file manually or wait until the right folder is scanned.
     */
    suspend fun rejectCandidate(vaultTrackId: String) = reconcileMutex.withLock {
        withContext(Dispatchers.IO) {
            libraryRepository.upsertVaultLink(
                VaultTrackLinkEntity(
                    vaultTrackId = vaultTrackId,
                    localTrackId = null,
                    matchStatus = VaultMatchStatus.UNMATCHED,
                    matchTier = VaultMatchTier.NONE,
                    confidence = 0,
                    candidateTrackId = null,
                    candidateConfidence = 0,
                    matchReason = "Suggested match dismissed — link manually",
                    isManualPin = false,
                    linkedAt = System.currentTimeMillis()
                )
            )
        }
    }

    /**
     * Manually pins any Vault track to any track in `purebit_library.db`.
     * Pinned links are never overwritten by automatic reconciliation while the file exists.
     */
    suspend fun pinManualLink(vaultTrackId: String, localTrackId: String): Boolean = reconcileMutex.withLock {
        withContext(Dispatchers.IO) {
            val target = libraryRepository.getTrackWithDownload(localTrackId) ?: return@withContext false
            val pinnedLink = VaultTrackLinkEntity(
                vaultTrackId = vaultTrackId,
                localTrackId = target.track.id,
                matchStatus = VaultMatchStatus.MATCHED,
                matchTier = VaultMatchTier.MANUAL,
                confidence = 100,
                candidateTrackId = null,
                candidateConfidence = 0,
                matchReason = "Pinned manually · ${target.track.technicalBadge}",
                isManualPin = true,
                linkedAt = System.currentTimeMillis()
            )
            libraryRepository.upsertVaultLink(pinnedLink)
            hydrateMatchedLinksLocked(listOf(pinnedLink to target.track))
            CrashReportManager.recordBreadcrumb("VAULT_BRIDGE", "Pinned manual link for $vaultTrackId")
            true
        }
    }

    /**
     * Removes a manual pin and immediately re-computes the automatic match for that single Vault track.
     */
    suspend fun clearManualPin(vaultTrackId: String) = reconcileMutex.withLock {
        val vaultTrack = withContext(Dispatchers.IO) {
            vaultRepository.getAllVaultTracksOnce().firstOrNull { it.vaultId == vaultTrackId }
        } ?: return@withLock

        val localTracks = withContext(Dispatchers.IO) {
            libraryRepository.getAllTracksOnce()
        }
        val recomputed = withContext(Dispatchers.Default) {
            val catalog = LocalTrackCatalogIndex(localTracks)
            VaultTrackMatcher.reconcileSingle(
                vaultTrack = vaultTrack,
                catalog = catalog,
                existingLink = null
            )
        }
        withContext(Dispatchers.IO) {
            libraryRepository.upsertVaultLink(recomputed)
            if (recomputed.matchStatus == VaultMatchStatus.MATCHED && recomputed.localTrackId != null) {
                val matchedLocal = localTracks.firstOrNull { it.id == recomputed.localTrackId }
                if (matchedLocal != null) {
                    hydrateMatchedLinksLocked(listOf(recomputed to matchedLocal))
                }
            }
        }
    }

    private suspend fun hydrateMatchedLinksLocked(
        pairs: List<Pair<VaultTrackLinkEntity, TrackEntity>>
    ) {
        val matchedPairs = pairs.filter { (link, _) ->
            link.matchStatus == VaultMatchStatus.MATCHED && !link.localTrackId.isNullOrBlank()
        }
        if (matchedPairs.isEmpty()) return

        val vaultIds = matchedPairs.mapTo(LinkedHashSet()) { it.first.vaultTrackId }
        val vaultTracksById = vaultRepository.getAllVaultTracksOnce()
            .filter { it.vaultId in vaultIds }
            .associateBy { it.vaultId }
        val localTracksById = matchedPairs.associate { (_, local) -> local.id to local }

        val plan = VaultReplayGainHydrator.planBatch(
            links = matchedPairs.map { it.first },
            vaultTracksById = vaultTracksById,
            localTracksById = localTracksById
        )
        if (plan.isEmpty()) return

        val hydrated = libraryRepository.hydrateReplayGainFromVaultBatch(plan)
        if (hydrated.isNotEmpty()) {
            onLibraryTracksHydrated(hydrated)
            CrashReportManager.recordBreadcrumb(
                "VAULT_BRIDGE",
                "Hydrated ${hydrated.size} Library track(s) with Vault ReplayGain on link confirm"
            )
        }
    }
}
