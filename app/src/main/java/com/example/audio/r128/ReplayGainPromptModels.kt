package com.example.audio.r128

import com.example.audio.ReplayGainProfile
import com.example.audio.ReplayGainSource
import com.example.data.local.TrackEntity
import com.example.data.local.TrackWithDownload
import com.example.data.vault.VaultResolvedAlbum
import com.example.data.vault.VaultResolvedTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class StoredReplayGainSummary(
    val source: ReplayGainSource,
    val isNeonArchive: Boolean,
    val trackGainDb: Double?,
    val albumGainDb: Double?
) {
    val displayTitle: String
        get() = when {
            source == ReplayGainSource.OPENSUBSONIC_SERVER && isNeonArchive ->
                "Neon Archive (+ Forensics)"
            else -> source.displayLabel
        }
}

sealed interface PendingReplayGainAnalysisPrompt {

    data class SingleTrack(
        val target: TrackWithDownload,
        val explicitVaultId: String? = null,
        val existingProfiles: List<StoredReplayGainSummary>,
        val isVaultScope: Boolean = false
    ) : PendingReplayGainAnalysisPrompt {
        val hasNeonArchive: Boolean get() = existingProfiles.any { it.isNeonArchive }
        val hasEmbedded: Boolean get() = existingProfiles.any { it.source == ReplayGainSource.EMBEDDED_TAG }
        val hasR128: Boolean get() = existingProfiles.any { it.source == ReplayGainSource.PUREBIT_R128_ENGINE }
    }

    data class Album(
        val albumName: String,
        val albumTracks: List<TrackWithDownload>,
        val vaultAlbum: VaultResolvedAlbum? = null,
        val requestedMode: ReplayGainAlbumPassMode,
        val totalTrackCount: Int,
        val offlineTrackCount: Int,
        val taggedOfflineCount: Int,
        val missingOfflineCount: Int,
        val neonServerTaggedCount: Int,
        val embeddedTaggedCount: Int,
        val r128TaggedCount: Int
    ) : PendingReplayGainAnalysisPrompt {
        val isVaultScope: Boolean get() = vaultAlbum != null
        val isAllOfflineTagged: Boolean get() = offlineTrackCount > 0 && missingOfflineCount == 0
        val hasBothMissingAndTagged: Boolean get() = taggedOfflineCount > 0 && missingOfflineCount > 0
    }
}

/**
 * Pure pre-flight analyzer inspecting whether a single track, Vault track, or album already
 * holds ReplayGain measurements in any identity slot (`Embedded`, `Neon Archive / Server`,
 * or `PureBit R128 Engine`) before launching CPU-intensive decoding.
 */
object ReplayGainPreFlightInspector {

    fun inspectTrack(track: TrackEntity): List<StoredReplayGainSummary> {
        val profiles = track.allStoredReplayGainProfiles()
        if (profiles.isNotEmpty()) {
            return profiles.map { profile ->
                profile.toSummary(isNeonArchive = track.hasNeonForensics)
            }
        }
        val legacySource = track.replayGainSourceEnum
        if (track.hasAnyReplayGain && legacySource != ReplayGainSource.NONE) {
            return listOf(
                StoredReplayGainSummary(
                    source = legacySource,
                    isNeonArchive = legacySource == ReplayGainSource.OPENSUBSONIC_SERVER && track.hasNeonForensics,
                    trackGainDb = track.replayGainTrackGainDb,
                    albumGainDb = track.replayGainAlbumGainDb
                )
            )
        }
        return emptyList()
    }

    fun inspectVaultTrack(resolved: VaultResolvedTrack): List<StoredReplayGainSummary> {
        val matched = resolved.matchedTrack?.track
        val trackProfiles = matched?.let { inspectTrack(it) }.orEmpty()
        if (trackProfiles.isNotEmpty()) {
            return trackProfiles
        }
        val vaultTrack = resolved.vaultTrack
        val vaultSource = vaultTrack.replayGainSourceEnum
        if (vaultTrack.hasReplayGain && vaultSource != ReplayGainSource.NONE) {
            return listOf(
                StoredReplayGainSummary(
                    source = vaultSource,
                    isNeonArchive = vaultSource == ReplayGainSource.OPENSUBSONIC_SERVER &&
                        (matched?.hasNeonForensics == true),
                    trackGainDb = vaultTrack.replayGainTrackGainDb,
                    albumGainDb = vaultTrack.replayGainAlbumGainDb
                )
            )
        }
        return emptyList()
    }

    fun inspectSingleTrackPrompt(
        target: TrackWithDownload,
        explicitVaultId: String? = null,
        isVaultScope: Boolean = false
    ): PendingReplayGainAnalysisPrompt.SingleTrack? {
        if (!target.isOfflineReady) return null
        val profiles = inspectTrack(target.track)
        if (profiles.isEmpty()) return null
        return PendingReplayGainAnalysisPrompt.SingleTrack(
            target = target,
            explicitVaultId = explicitVaultId,
            existingProfiles = profiles,
            isVaultScope = isVaultScope
        )
    }

    fun inspectVaultTrackPrompt(
        resolved: VaultResolvedTrack
    ): PendingReplayGainAnalysisPrompt.SingleTrack? {
        val matched = resolved.matchedTrack ?: return null
        if (!matched.isOfflineReady) return null
        val profiles = inspectVaultTrack(resolved)
        if (profiles.isEmpty()) return null
        return PendingReplayGainAnalysisPrompt.SingleTrack(
            target = matched,
            explicitVaultId = resolved.vaultTrack.vaultId,
            existingProfiles = profiles,
            isVaultScope = true
        )
    }

    fun inspectAlbumPrompt(
        albumName: String,
        albumTracks: List<TrackWithDownload>,
        requestedMode: ReplayGainAlbumPassMode
    ): PendingReplayGainAnalysisPrompt.Album? {
        val offlineTracks = albumTracks.filter { it.isOfflineReady }
        if (offlineTracks.isEmpty()) return null

        var taggedOfflineCount = 0
        var missingOfflineCount = 0
        var neonServerTaggedCount = 0
        var embeddedTaggedCount = 0
        var r128TaggedCount = 0

        for (item in offlineTracks) {
            val profiles = inspectTrack(item.track)
            if (profiles.isEmpty()) {
                missingOfflineCount++
            } else {
                taggedOfflineCount++
                if (profiles.any { it.source == ReplayGainSource.EMBEDDED_TAG }) embeddedTaggedCount++
                if (profiles.any { it.source == ReplayGainSource.OPENSUBSONIC_SERVER }) neonServerTaggedCount++
                if (profiles.any { it.source == ReplayGainSource.PUREBIT_R128_ENGINE }) r128TaggedCount++
            }
        }

        if (taggedOfflineCount == 0) return null

        return PendingReplayGainAnalysisPrompt.Album(
            albumName = albumName,
            albumTracks = albumTracks,
            vaultAlbum = null,
            requestedMode = requestedMode,
            totalTrackCount = albumTracks.size,
            offlineTrackCount = offlineTracks.size,
            taggedOfflineCount = taggedOfflineCount,
            missingOfflineCount = missingOfflineCount,
            neonServerTaggedCount = neonServerTaggedCount,
            embeddedTaggedCount = embeddedTaggedCount,
            r128TaggedCount = r128TaggedCount
        )
    }

    fun inspectVaultAlbumPrompt(
        album: VaultResolvedAlbum,
        requestedMode: ReplayGainAlbumPassMode
    ): PendingReplayGainAnalysisPrompt.Album? {
        val matchedOffline = album.tracks.mapNotNull { resolved ->
            resolved.matchedTrack?.takeIf { it.isOfflineReady }?.let { resolved to it }
        }
        if (matchedOffline.isEmpty()) return null

        var taggedOfflineCount = 0
        var missingOfflineCount = 0
        var neonServerTaggedCount = 0
        var embeddedTaggedCount = 0
        var r128TaggedCount = 0

        for ((resolved, _) in matchedOffline) {
            val profiles = inspectVaultTrack(resolved)
            if (profiles.isEmpty()) {
                missingOfflineCount++
            } else {
                taggedOfflineCount++
                if (profiles.any { it.source == ReplayGainSource.EMBEDDED_TAG }) embeddedTaggedCount++
                if (profiles.any { it.source == ReplayGainSource.OPENSUBSONIC_SERVER }) neonServerTaggedCount++
                if (profiles.any { it.source == ReplayGainSource.PUREBIT_R128_ENGINE }) r128TaggedCount++
            }
        }

        if (taggedOfflineCount == 0) return null

        return PendingReplayGainAnalysisPrompt.Album(
            albumName = album.album,
            albumTracks = album.tracks.mapNotNull { it.matchedTrack },
            vaultAlbum = album,
            requestedMode = requestedMode,
            totalTrackCount = album.tracks.size,
            offlineTrackCount = matchedOffline.size,
            taggedOfflineCount = taggedOfflineCount,
            missingOfflineCount = missingOfflineCount,
            neonServerTaggedCount = neonServerTaggedCount,
            embeddedTaggedCount = embeddedTaggedCount,
            r128TaggedCount = r128TaggedCount
        )
    }

    private fun ReplayGainProfile.toSummary(isNeonArchive: Boolean): StoredReplayGainSummary =
        StoredReplayGainSummary(
            source = source,
            isNeonArchive = source == ReplayGainSource.OPENSUBSONIC_SERVER && isNeonArchive,
            trackGainDb = trackGainDb,
            albumGainDb = albumGainDb
        )
}

/**
 * Owns pre-flight confirmation routing between UI ReplayGain triggers and
 * [ReplayGainAnalysisCoordinator] so tracks/albums with existing ReplayGain always prompt first,
 * while untagged offline targets start immediately.
 */
class ReplayGainPromptController(
    private val coordinator: ReplayGainAnalysisCoordinator,
    private val scope: CoroutineScope,
    private val loadAlbumTracks: suspend (String) -> List<TrackWithDownload>
) {
    private val _pendingPrompt = MutableStateFlow<PendingReplayGainAnalysisPrompt?>(null)
    val pendingPrompt: StateFlow<PendingReplayGainAnalysisPrompt?> = _pendingPrompt.asStateFlow()

    fun requestTrackAnalysis(trackWithDownload: TrackWithDownload): Job? {
        val prompt = ReplayGainPreFlightInspector.inspectSingleTrackPrompt(trackWithDownload)
        return if (prompt != null) {
            _pendingPrompt.value = prompt
            null
        } else {
            coordinator.analyzeSingleTrack(trackWithDownload)
        }
    }

    fun requestVaultTrackAnalysis(resolvedTrack: VaultResolvedTrack): Job? {
        val prompt = ReplayGainPreFlightInspector.inspectVaultTrackPrompt(resolvedTrack)
        return if (prompt != null) {
            _pendingPrompt.value = prompt
            null
        } else {
            coordinator.analyzeVaultTrack(resolvedTrack)
        }
    }

    fun requestAlbumAnalysis(
        albumName: String,
        albumTracks: List<TrackWithDownload> = emptyList(),
        mode: ReplayGainAlbumPassMode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED
    ): Job? {
        if (albumTracks.isNotEmpty()) {
            val prompt = ReplayGainPreFlightInspector.inspectAlbumPrompt(
                albumName = albumName,
                albumTracks = albumTracks,
                requestedMode = mode
            )
            return if (prompt != null) {
                _pendingPrompt.value = prompt
                null
            } else {
                coordinator.analyzeAlbum(
                    albumName = albumName,
                    albumTracks = albumTracks,
                    expectedTotalTrackCount = albumTracks.size,
                    mode = mode
                )
            }
        }
        return scope.launch {
            val resolvedTracks = withContext(Dispatchers.IO) {
                loadAlbumTracks(albumName)
            }
            val prompt = ReplayGainPreFlightInspector.inspectAlbumPrompt(
                albumName = albumName,
                albumTracks = resolvedTracks,
                requestedMode = mode
            )
            if (prompt != null) {
                _pendingPrompt.value = prompt
            } else {
                coordinator.analyzeAlbum(
                    albumName = albumName,
                    albumTracks = resolvedTracks,
                    expectedTotalTrackCount = resolvedTracks.size,
                    mode = mode
                )
            }
        }
    }

    fun requestVaultAlbumAnalysis(
        album: VaultResolvedAlbum,
        mode: ReplayGainAlbumPassMode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED
    ): Job? {
        val prompt = ReplayGainPreFlightInspector.inspectVaultAlbumPrompt(
            album = album,
            requestedMode = mode
        )
        return if (prompt != null) {
            _pendingPrompt.value = prompt
            null
        } else {
            coordinator.analyzeVaultAlbum(album = album, mode = mode)
        }
    }

    fun confirmSingleTrack(): Job? {
        val prompt = _pendingPrompt.value as? PendingReplayGainAnalysisPrompt.SingleTrack ?: return null
        _pendingPrompt.value = null
        return coordinator.analyzeSingleTrack(
            item = prompt.target,
            explicitVaultId = prompt.explicitVaultId
        )
    }

    fun confirmMissingOnlyAlbum(): Job? {
        val prompt = _pendingPrompt.value as? PendingReplayGainAnalysisPrompt.Album ?: return null
        _pendingPrompt.value = null
        val vaultAlbum = prompt.vaultAlbum
        return if (vaultAlbum != null) {
            coordinator.analyzeVaultAlbum(
                album = vaultAlbum,
                mode = ReplayGainAlbumPassMode.MISSING_ONLY_SKIP_EXISTING
            )
        } else {
            coordinator.analyzeAlbum(
                albumName = prompt.albumName,
                albumTracks = prompt.albumTracks,
                expectedTotalTrackCount = prompt.albumTracks.size,
                mode = ReplayGainAlbumPassMode.MISSING_ONLY_SKIP_EXISTING
            )
        }
    }

    fun confirmFullAlbum(): Job? {
        val prompt = _pendingPrompt.value as? PendingReplayGainAnalysisPrompt.Album ?: return null
        _pendingPrompt.value = null
        val vaultAlbum = prompt.vaultAlbum
        return if (vaultAlbum != null) {
            coordinator.analyzeVaultAlbum(
                album = vaultAlbum,
                mode = ReplayGainAlbumPassMode.FULL_ALBUM_RECALCULATE
            )
        } else {
            coordinator.analyzeAlbum(
                albumName = prompt.albumName,
                albumTracks = prompt.albumTracks,
                expectedTotalTrackCount = prompt.albumTracks.size,
                mode = ReplayGainAlbumPassMode.FULL_ALBUM_RECALCULATE
            )
        }
    }

    fun dismiss() {
        _pendingPrompt.value = null
    }
}
