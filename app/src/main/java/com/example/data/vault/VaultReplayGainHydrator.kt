package com.example.data.vault

import com.example.audio.ReplayGainSource
import com.example.data.local.TrackEntity
import com.example.data.local.VaultMatchStatus
import com.example.data.local.VaultTrackLinkEntity
import com.example.data.repo.VaultReplayGainHydrationItem
import kotlin.math.abs

/**
 * Pure, deterministic planner for Vault → Library ReplayGain reverse-hydration.
 *
 * Ensures that when `purebit_vault.db` is restored on a new device and reconciled against freshly
 * scanned offline/cloud tracks in `purebit_library.db`, saved ReplayGain measurements and their
 * exact provenance (`PUREBIT_R128_ENGINE`, `OPENSUBSONIC_SERVER`, `EMBEDDED_TAG`) are safely
 * hydrated back into `purebit_library.db` without ever overwriting higher-authority local R128 runs
 * or Neon Archive forensics metadata.
 */
object VaultReplayGainHydrator {

    fun planForSingleMatch(
        vaultTrack: VaultTrackEntity,
        localTrack: TrackEntity
    ): VaultReplayGainHydrationItem? {
        if (!vaultTrack.hasReplayGain) return null

        val vaultSource = vaultTrack.replayGainSourceEnum
        if (vaultSource == ReplayGainSource.NONE) return null

        // Never downgrade a locally analyzed PureBit R128 Library track with a non-R128 Vault entry.
        if (localTrack.hasR128ReplayGain && vaultSource != ReplayGainSource.PUREBIT_R128_ENGINE) {
            return null
        }

        val targetSlotProfile = when (vaultSource) {
            ReplayGainSource.PUREBIT_R128_ENGINE -> localTrack.r128ReplayGainProfile
            ReplayGainSource.OPENSUBSONIC_SERVER -> localTrack.serverReplayGainProfile
            ReplayGainSource.EMBEDDED_TAG -> localTrack.embeddedReplayGainProfile
            ReplayGainSource.NONE -> null
        }

        val nextTrackGain: Double?
        val nextTrackPeak: Double?
        val nextAlbumGain: Double?
        val nextAlbumPeak: Double?

        when (vaultSource) {
            ReplayGainSource.PUREBIT_R128_ENGINE -> {
                nextTrackGain = targetSlotProfile?.trackGainDb ?: vaultTrack.replayGainTrackGainDb
                nextTrackPeak = targetSlotProfile?.trackPeak ?: vaultTrack.replayGainTrackPeak
                nextAlbumGain = targetSlotProfile?.albumGainDb ?: vaultTrack.replayGainAlbumGainDb
                nextAlbumPeak = targetSlotProfile?.albumPeak ?: vaultTrack.replayGainAlbumPeak
            }

            ReplayGainSource.OPENSUBSONIC_SERVER,
            ReplayGainSource.EMBEDDED_TAG -> {
                if (targetSlotProfile != null) return null
                nextTrackGain = vaultTrack.replayGainTrackGainDb
                nextTrackPeak = vaultTrack.replayGainTrackPeak
                nextAlbumGain = vaultTrack.replayGainAlbumGainDb
                nextAlbumPeak = vaultTrack.replayGainAlbumPeak
            }

            ReplayGainSource.NONE -> return null
        }

        if (nextTrackGain == null && nextTrackPeak == null && nextAlbumGain == null && nextAlbumPeak == null) {
            return null
        }

        val slotAlreadyUnchanged = targetSlotProfile != null &&
            nearlyEqual(targetSlotProfile.trackGainDb, nextTrackGain) &&
            nearlyEqual(targetSlotProfile.trackPeak, nextTrackPeak) &&
            nearlyEqual(targetSlotProfile.albumGainDb, nextAlbumGain) &&
            nearlyEqual(targetSlotProfile.albumPeak, nextAlbumPeak)
        if (slotAlreadyUnchanged && (vaultSource != ReplayGainSource.PUREBIT_R128_ENGINE || localTrack.replayGainSourceEnum == ReplayGainSource.PUREBIT_R128_ENGINE)) {
            return null
        }

        return VaultReplayGainHydrationItem(
            trackId = localTrack.id,
            trackGainDb = nextTrackGain,
            trackPeak = nextTrackPeak,
            albumGainDb = nextAlbumGain,
            albumPeak = nextAlbumPeak,
            source = vaultSource
        )
    }

    fun planBatch(
        links: List<VaultTrackLinkEntity>,
        vaultTracksById: Map<String, VaultTrackEntity>,
        localTracksById: Map<String, TrackEntity>
    ): List<VaultReplayGainHydrationItem> {
        if (links.isEmpty()) return emptyList()
        val deduped = LinkedHashMap<String, VaultReplayGainHydrationItem>()
        for (link in links) {
            if (link.matchStatus != VaultMatchStatus.MATCHED) continue
            val localId = link.localTrackId ?: continue
            val vaultTrack = vaultTracksById[link.vaultTrackId] ?: continue
            val localTrack = localTracksById[localId] ?: continue
            val planned = planForSingleMatch(vaultTrack, localTrack) ?: continue
            val existing = deduped[localId]
            if (existing == null ||
                (planned.source == ReplayGainSource.PUREBIT_R128_ENGINE &&
                    existing.source != ReplayGainSource.PUREBIT_R128_ENGINE)
            ) {
                deduped[localId] = planned
            }
        }
        return deduped.values.toList()
    }

    private fun nearlyEqual(a: Double?, b: Double?): Boolean = when {
        a == null && b == null -> true
        a == null || b == null -> false
        else -> abs(a - b) <= 1e-6
    }
}
