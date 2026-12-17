package com.example.audio

import android.util.Log
import androidx.media3.common.Player
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import com.example.data.repo.PureBitRepository
import com.example.data.vault.VaultDeliveryMode
import com.example.data.vault.VaultRepository
import com.example.source.ExternalAudioResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pure, deterministic state machine that governs **when** an active track play-start counts
 * toward Playback History (matching streaming-platform immediate recording semantics):
 *
 * - Records immediately when user-initiated playback starts (`playQueue` with `autoPlay = true`).
 * - Records immediately when an active queue transitions (`AUTO`, `SEEK`, `REPEAT`).
 * - Records on first `isPlaying = true` when a cold-start restored session (`autoPlay = false`) begins playing.
 * - Strictly ignores passive cold-start session restores (`autoPlay = false`).
 * - Strictly deduplicates pause/resume toggles on the already-logged queue slot.
 * - Strictly excludes transient external `"Open with PureBit"` files.
 */
class PlaybackStartTracker {

    private var lastRecordedTrackId: String? = null
    private var lastRecordedQueueIndex: Int = -1

    fun onQueueApplied(
        track: TrackWithDownload?,
        index: Int,
        autoPlay: Boolean
    ): Boolean {
        if (!autoPlay || track == null || !isEligibleForHistory(track)) {
            lastRecordedTrackId = null
            lastRecordedQueueIndex = -1
            return false
        }
        lastRecordedTrackId = track.track.id
        lastRecordedQueueIndex = index
        return true
    }

    fun onMediaItemTransition(
        track: TrackWithDownload?,
        index: Int,
        reason: Int,
        isPlaybackActive: Boolean
    ): Boolean {
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
            return false
        }
        if (!isPlaybackActive || track == null || !isEligibleForHistory(track)) {
            return false
        }
        val trackId = track.track.id
        val isNewRepeat = reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        val isNewPosition = trackId != lastRecordedTrackId || index != lastRecordedQueueIndex
        if (!isNewRepeat && !isNewPosition) {
            return false
        }
        lastRecordedTrackId = trackId
        lastRecordedQueueIndex = index
        return true
    }

    fun onIsPlayingChanged(
        track: TrackWithDownload?,
        index: Int,
        isPlaying: Boolean
    ): Boolean {
        if (!isPlaying || track == null || !isEligibleForHistory(track)) {
            return false
        }
        val trackId = track.track.id
        if (trackId == lastRecordedTrackId && index == lastRecordedQueueIndex) {
            return false
        }
        lastRecordedTrackId = trackId
        lastRecordedQueueIndex = index
        return true
    }

    fun seedActiveTrack(
        track: TrackWithDownload?,
        index: Int,
        isPlaying: Boolean
    ) {
        if (isPlaying && track != null && isEligibleForHistory(track)) {
            lastRecordedTrackId = track.track.id
            lastRecordedQueueIndex = index
        } else {
            lastRecordedTrackId = null
            lastRecordedQueueIndex = -1
        }
    }

    companion object {
        fun isEligibleForHistory(item: TrackWithDownload): Boolean {
            return item.track.id.isNotBlank() &&
                !ExternalAudioResolver.isTransientExternalTrack(item.track)
        }
    }
}

/**
 * Coordinates asynchronous dual-database play-start history recording across:
 * 1. `purebit_library.db` (`playback_history`, rolling 200 unique tracks)
 * 2. `purebit_vault.db` (`vault_playback_history`, rolling 200 Vault entries, zero file paths/URLs)
 *
 * Always executes off the audio/main thread inside `runCatching` so history persistence never
 * stalls gapless transitions, Media3 callbacks, or USB DAC bit-perfect output.
 */
class PlaybackHistoryCoordinator(
    private val repository: PureBitRepository,
    private val vaultRepository: VaultRepository,
    private val scope: CoroutineScope
) {

    fun onTrackPlaybackStarted(item: TrackWithDownload, playedAtMs: Long = System.currentTimeMillis()) {
        if (!PlaybackStartTracker.isEligibleForHistory(item)) return
        scope.launch(Dispatchers.IO) {
            recordTrackStart(item, playedAtMs)
        }
    }

    suspend fun recordTrackStart(
        item: TrackWithDownload,
        playedAtMs: Long = System.currentTimeMillis()
    ) = withContext(Dispatchers.IO) {
        if (!PlaybackStartTracker.isEligibleForHistory(item)) return@withContext

        runCatching {
            repository.recordPlaybackHistory(item.track, playedAtMs)
        }.onFailure { err ->
            Log.w(TAG, "Library playback history write skipped: ${err.message}")
        }

        runCatching {
            val matchedVaultId = repository.findVaultLinkByLocalTrackId(item.track.id)?.vaultTrackId
                ?: vaultRepository.findVaultTrackIdForLocalTrack(item.track)
            if (!matchedVaultId.isNullOrBlank()) {
                val safeDeliveryMode = resolveVaultDeliveryMode(item)
                vaultRepository.recordVaultPlaybackHistory(
                    vaultTrackId = matchedVaultId,
                    deliveryMode = safeDeliveryMode,
                    playedAtMs = playedAtMs
                )
            }
        }.onFailure { err ->
            Log.w(TAG, "Vault playback history write skipped: ${err.message}")
        }
    }

    companion object {
        private const val TAG = "PlaybackHistoryCoord"

        /**
         * Derives a pure portable delivery tag with ZERO URLs, hostnames, or file paths.
         */
        fun resolveVaultDeliveryMode(item: TrackWithDownload): String = when {
            item.track.sourceType == TrackOrigin.LOCAL -> VaultDeliveryMode.LOCAL
            item.isOfflineReady -> VaultDeliveryMode.OFFLINE
            item.track.sourceType == TrackOrigin.CLOUD -> VaultDeliveryMode.STREAM
            else -> VaultDeliveryMode.VAULT
        }
    }
}
