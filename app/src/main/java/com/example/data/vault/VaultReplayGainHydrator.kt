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

        val localSource = localTrack.replayGainSourceEnum
        val localHasRg = localTrack.hasReplayGain

        // Never downgrade a locally analyzed PureBit R128 Library track with a non-R128 Vault entry.
        if (localTrack.isAnalyzedByR128 && vaultSource != ReplayGainSource.PUREBIT_R128_ENGINE) {
            return null
        }

        val targetSource: ReplayGainSource
        val nextTrackGain: Double?
        val nextTrackPeak: Double?
        val nextAlbumGain: Double?
        val nextAlbumPeak: Double?

        when {
            !localHasRg || localSource == ReplayGainSource.NONE -> {
                targetSource = vaultSource
                nextTrackGain = vaultTrack.replayGainTrackGainDb
                nextTrackPeak = vaultTrack.replayGainTrackPeak
                nextAlbumGain = vaultTrack.replayGainAlbumGainDb
                nextAlbumPeak = vaultTrack.replayGainAlbumPeak
            }

            vaultSource == ReplayGainSource.PUREBIT_R128_ENGINE &&
                localSource != ReplayGainSource.PUREBIT_R128_ENGINE -> {
                targetSource = ReplayGainSource.PUREBIT_R128_ENGINE
                nextTrackGain = vaultTrack.replayGainTrackGainDb
                nextTrackPeak = vaultTrack.replayGainTrackPeak
                nextAlbumGain = vaultTrack.replayGainAlbumGainDb
                nextAlbumPeak = vaultTrack.replayGainAlbumPeak
            }

            vaultSource == ReplayGainSource.PUREBIT_R128_ENGINE &&
                localSource == ReplayGainSource.PUREBIT_R128_ENGINE -> {
                targetSource = ReplayGainSource.PUREBIT_R128_ENGINE
                nextTrackGain = localTrack.replayGainTrackGainDb ?: vaultTrack.replayGainTrackGainDb
                nextTrackPeak = localTrack.replayGainTrackPeak ?: vaultTrack.replayGainTrackPeak
                nextAlbumGain = localTrack.replayGainAlbumGainDb ?: vaultTrack.replayGainAlbumGainDb
                nextAlbumPeak = localTrack.replayGainAlbumPeak ?: vaultTrack.replayGainAlbumPeak
            }

            else -> return null
        }

        if (nextTrackGain == null && nextTrackPeak == null && nextAlbumGain == null && nextAlbumPeak == null) {
            return null
        }

        val unchanged = localSource == targetSource &&
            nearlyEqual(localTrack.replayGainTrackGainDb, nextTrackGain) &&
            nearlyEqual(localTrack.replayGainTrackPeak, nextTrackPeak) &&
            nearlyEqual(localTrack.replayGainAlbumGainDb, nextAlbumGain) &&
            nearlyEqual(localTrack.replayGainAlbumPeak, nextAlbumPeak)
        if (unchanged) return null

        return VaultReplayGainHydrationItem(
            trackId = localTrack.id,
            trackGainDb = nextTrackGain,
            trackPeak = nextTrackPeak,
            albumGainDb = nextAlbumGain,
            albumPeak = nextAlbumPeak,
            source = targetSource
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
