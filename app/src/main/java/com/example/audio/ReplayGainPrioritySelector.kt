package com.example.audio

import com.example.data.local.TrackEntity
import com.example.data.prefs.ReplayGainNeonPriority
import com.example.data.vault.VaultTrackEntity

data class ReplayGainPrioritySelection(
    val activeProfile: ReplayGainProfile? = null,
    val tagSource: ReplayGainTagSource = ReplayGainTagSource.NONE,
    val gainDb: Double? = null,
    val peak: Double? = null,
    val provenance: ReplayGainSource = ReplayGainSource.NONE,
    val selectionReason: String = "",
    val storedProfiles: List<ReplayGainProfile> = emptyList()
)

/**
 * Pure, deterministic multi-source ReplayGain priority router.
 *
 * Precedence contract:
 * 1. **Embedded File Tag** (`EMBEDDED_TAG`) always takes #1 priority whenever usable gain values
 *    exist inside the audio file (or synced embedded slot), overriding both Neon Server & Local R128.
 * 2. **Neon Archive tracks** (`track.hasNeonForensics == true`) honor [neonPriority] when Embedded is absent:
 *    - [ReplayGainNeonPriority.PREFER_NEON_SERVER] (Default): Server / Neon Archive → Local PureBit R128
 *    - [ReplayGainNeonPriority.PREFER_LOCAL_R128]: Local PureBit R128 → Server / Neon Archive
 * 3. **Standard servers & local libraries** (`Navidrome`, `Gonic`, `WebDAV`, `Local`,
 *    where `track.hasNeonForensics == false`) are unaffected by [neonPriority] and resolve
 *    Local PureBit R128 → Server Tag whenever Embedded is absent.
 */
object ReplayGainPrioritySelector {

    fun select(
        track: TrackEntity,
        vaultFallback: VaultTrackEntity? = null,
        preferAlbum: Boolean,
        neonPriority: ReplayGainNeonPriority = ReplayGainNeonPriority.PREFER_NEON_SERVER
    ): ReplayGainPrioritySelection {
        val vaultSource = vaultFallback?.takeIf { it.hasReplayGain }?.replayGainSourceEnum
        val vaultAsProfile = vaultFallback?.takeIf { it.hasReplayGain && vaultSource != ReplayGainSource.NONE }?.let { vt ->
            ReplayGainProfile(
                source = vt.replayGainSourceEnum,
                trackGainDb = vt.replayGainTrackGainDb?.takeIf { it.isFinite() },
                trackPeak = vt.replayGainTrackPeak?.takeIf { it.isFinite() && it > 0.0 },
                albumGainDb = vt.replayGainAlbumGainDb?.takeIf { it.isFinite() },
                albumPeak = vt.replayGainAlbumPeak?.takeIf { it.isFinite() && it > 0.0 }
            ).takeIf { it.hasUsableGain() }
        }

        val embedded = track.embeddedReplayGainProfile?.sanitized()?.takeIf { it.hasUsableGain() }
            ?: vaultAsProfile?.takeIf { it.source == ReplayGainSource.EMBEDDED_TAG }
        val server = track.serverReplayGainProfile?.sanitized()?.takeIf { it.hasUsableGain() }
            ?: vaultAsProfile?.takeIf { it.source == ReplayGainSource.OPENSUBSONIC_SERVER }
        val r128 = track.r128ReplayGainProfile?.sanitized()?.takeIf { it.hasUsableGain() }
            ?: vaultAsProfile?.takeIf { it.source == ReplayGainSource.PUREBIT_R128_ENGINE }

        val storedProfiles = listOfNotNull(embedded, server, r128)

        val winnerAndReason: Pair<ReplayGainProfile, String>? = when {
            embedded != null -> {
                val reason = if (server != null || r128 != null) {
                    "Active via Embedded Priority (overrides Server/Local)"
                } else {
                    "Active via Embedded File Tag"
                }
                embedded to reason
            }

            track.hasNeonForensics -> when (neonPriority) {
                ReplayGainNeonPriority.PREFER_NEON_SERVER -> when {
                    server != null -> {
                        val reason = if (r128 != null) {
                            "Active via Neon Archive Priority"
                        } else {
                            "Active via Neon Archive / Forensics"
                        }
                        server to reason
                    }
                    r128 != null -> r128 to "Active fallback · PureBit R128 Engine"
                    else -> null
                }

                ReplayGainNeonPriority.PREFER_LOCAL_R128 -> when {
                    r128 != null -> {
                        val reason = if (server != null) {
                            "Active via Local R128 Setting (overrides Neon)"
                        } else {
                            "Active via PureBit R128 Engine"
                        }
                        r128 to reason
                    }
                    server != null -> server to "Active fallback · Neon Archive (no Local R128 run)"
                    else -> null
                }
            }

            else -> when {
                r128 != null -> r128 to "Active · PureBit R128 Engine"
                server != null -> server to "Active · Server Tag"
                else -> null
            }
        }

        if (winnerAndReason == null) {
            return ReplayGainPrioritySelection(storedProfiles = storedProfiles)
        }

        val (winner, reason) = winnerAndReason
        val trackGain = winner.trackGainDb
        val trackPeak = winner.trackPeak
        val albumGain = winner.albumGainDb
        val albumPeak = winner.albumPeak

        val (tagSource, chosenGain, chosenPeak) = if (preferAlbum) {
            when {
                albumGain != null -> Triple(ReplayGainTagSource.ALBUM, albumGain, albumPeak ?: trackPeak)
                trackGain != null -> Triple(ReplayGainTagSource.TRACK, trackGain, trackPeak ?: albumPeak)
                else -> Triple(ReplayGainTagSource.NONE, null, null)
            }
        } else {
            when {
                trackGain != null -> Triple(ReplayGainTagSource.TRACK, trackGain, trackPeak ?: albumPeak)
                albumGain != null -> Triple(ReplayGainTagSource.ALBUM, albumGain, albumPeak ?: trackPeak)
                else -> Triple(ReplayGainTagSource.NONE, null, null)
            }
        }

        if (tagSource == ReplayGainTagSource.NONE || chosenGain == null) {
            return ReplayGainPrioritySelection(storedProfiles = storedProfiles)
        }

        return ReplayGainPrioritySelection(
            activeProfile = winner,
            tagSource = tagSource,
            gainDb = chosenGain,
            peak = chosenPeak,
            provenance = winner.source,
            selectionReason = reason,
            storedProfiles = storedProfiles
        )
    }

    private fun ReplayGainProfile.sanitized(): ReplayGainProfile = ReplayGainProfile(
        source = source,
        trackGainDb = trackGainDb?.takeIf { it.isFinite() },
        trackPeak = trackPeak?.takeIf { it.isFinite() && it > 0.0 },
        albumGainDb = albumGainDb?.takeIf { it.isFinite() },
        albumPeak = albumPeak?.takeIf { it.isFinite() && it > 0.0 }
    )

    private fun ReplayGainProfile.hasUsableGain(): Boolean =
        trackGainDb?.isFinite() == true || albumGainDb?.isFinite() == true
}
