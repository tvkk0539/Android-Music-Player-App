package com.example.audio

import com.example.data.local.TrackEntity
import com.example.data.prefs.ReplayGainMode
import com.example.data.vault.VaultTrackEntity
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow

enum class ReplayGainTagSource(val label: String) {
    TRACK("Track Gain"),
    ALBUM("Album Gain"),
    NONE("None")
}

data class ReplayGainDecision(
    val mode: ReplayGainMode = ReplayGainMode.OFF,
    val tagSource: ReplayGainTagSource = ReplayGainTagSource.NONE,
    val provenance: ReplayGainSource = ReplayGainSource.NONE,
    val isApplied: Boolean = false,
    val isBypassedForBitPerfect: Boolean = false,
    val rawTagGainDb: Double? = null,
    val preampDb: Double = 0.0,
    val peakValue: Double? = null,
    val requestedGainDb: Double = 0.0,
    val appliedGainDb: Double = 0.0,
    val linearMultiplier: Float = 1.0f,
    val wasPeakLimited: Boolean = false,
    val signalStageLabel: String = "Bypassed · Off (Unity 0.0 dB)"
)

object ReplayGainResolver {

    const val MIN_PREAMP_DB = -6.0
    const val MAX_PREAMP_DB = 6.0
    private const val MIN_SAFE_APPLIED_DB = -30.0
    private const val MAX_SAFE_APPLIED_DB = 18.0
    private const val PEAK_HEADROOM_CEILING = 0.9999

    /**
     * Evaluates whether the active playback queue represents contiguous album playback.
     *
     * Auto-Smart uses Album Gain when shuffle is OFF and at least one adjacent queue neighbor
     * shares the current track's album (and album artist when specified), preserving dynamic
     * contrast across album tracks. Mixed playlists, shuffled queues, and single tracks use Track Gain.
     */
    fun isAlbumQueueContext(
        queue: List<TrackEntity>,
        currentIndex: Int,
        shuffleEnabled: Boolean
    ): Boolean {
        if (shuffleEnabled || queue.size < 2 || currentIndex !in queue.indices) return false
        val current = queue[currentIndex]
        val currentAlbum = normalizeAlbumKey(current.album)
        if (currentAlbum.isEmpty()) return false
        val currentAlbumArtist = normalizeArtistKey(current.albumArtist.ifBlank { current.artist })

        val prev = queue.getOrNull(currentIndex - 1)
        val next = queue.getOrNull(currentIndex + 1)
        return matchesSameAlbum(currentAlbum, currentAlbumArtist, prev) ||
            matchesSameAlbum(currentAlbum, currentAlbumArtist, next)
    }

    private fun matchesSameAlbum(
        albumKey: String,
        albumArtistKey: String,
        candidate: TrackEntity?
    ): Boolean {
        if (candidate == null) return false
        val candidateAlbum = normalizeAlbumKey(candidate.album)
        if (candidateAlbum != albumKey) return false
        val candidateArtist = normalizeArtistKey(candidate.albumArtist.ifBlank { candidate.artist })
        if (albumArtistKey.isEmpty() || candidateArtist.isEmpty()) return true
        if (albumArtistKey == "various artists" || candidateArtist == "various artists") return true
        // Allow per-track guest/featured artists when album_artist was empty and only album matches
        return if (candidate.albumArtist.isNotBlank()) {
            candidateArtist == albumArtistKey
        } else {
            true
        }
    }

    private fun normalizeAlbumKey(raw: String): String =
        raw.trim().lowercase(Locale.US)

    private fun normalizeArtistKey(raw: String): String =
        raw.trim().lowercase(Locale.US)

    fun resolve(
        track: TrackEntity?,
        queue: List<TrackEntity>,
        currentIndex: Int,
        shuffleEnabled: Boolean,
        mode: ReplayGainMode,
        preampDb: Float,
        preventClipping: Boolean,
        bitPerfectStatus: BitPerfectStatus,
        vaultFallback: VaultTrackEntity? = null
    ): ReplayGainDecision {
        val clampedPreamp = preampDb.toDouble()
            .takeIf { it.isFinite() }
            ?.coerceIn(MIN_PREAMP_DB, MAX_PREAMP_DB)
            ?: 0.0

        if (track == null) {
            return ReplayGainDecision(
                mode = mode,
                preampDb = clampedPreamp,
                signalStageLabel = if (mode == ReplayGainMode.OFF) {
                    "Bypassed · Off (Unity 0.0 dB)"
                } else {
                    "Standby · Awaiting Track"
                }
            )
        }

        if (mode == ReplayGainMode.OFF) {
            return ReplayGainDecision(
                mode = mode,
                preampDb = clampedPreamp,
                signalStageLabel = "Bypassed · Off (Unity 0.0 dB)"
            )
        }

        val preferAlbum = when (mode) {
            ReplayGainMode.ALBUM -> true
            ReplayGainMode.TRACK -> false
            ReplayGainMode.AUTO_SMART -> isAlbumQueueContext(queue, currentIndex, shuffleEnabled)
            ReplayGainMode.OFF -> false
        }

        val (selectedSource, rawGain, selectedPeak, provenance) = selectTags(
            track = track,
            vaultFallback = vaultFallback,
            preferAlbum = preferAlbum
        )
        if (selectedSource == ReplayGainTagSource.NONE || rawGain == null) {
            return ReplayGainDecision(
                mode = mode,
                tagSource = ReplayGainTagSource.NONE,
                provenance = ReplayGainSource.NONE,
                preampDb = clampedPreamp,
                signalStageLabel = "Bypassed · No ReplayGain Tags"
            )
        }

        if (bitPerfectStatus == BitPerfectStatus.BIT_PERFECT_LOCKED) {
            return ReplayGainDecision(
                mode = mode,
                tagSource = selectedSource,
                provenance = provenance,
                isApplied = false,
                isBypassedForBitPerfect = true,
                rawTagGainDb = rawGain,
                preampDb = clampedPreamp,
                peakValue = selectedPeak,
                requestedGainDb = 0.0,
                appliedGainDb = 0.0,
                linearMultiplier = 1.0f,
                wasPeakLimited = false,
                signalStageLabel = "Bypassed · Bit-Perfect USB Lock (${selectedSource.label} ${formatDb(rawGain)} skipped)"
            )
        }

        val requestedDb = (rawGain + clampedPreamp).coerceIn(MIN_SAFE_APPLIED_DB, MAX_SAFE_APPLIED_DB)
        val requestedLinear = 10.0.pow(requestedDb / 20.0)

        var appliedLinear = requestedLinear
        var appliedDb = requestedDb
        var wasPeakLimited = false

        if (preventClipping && selectedPeak != null && selectedPeak > 0.0 && selectedPeak.isFinite()) {
            val maxSafeLinear = PEAK_HEADROOM_CEILING / selectedPeak
            if (requestedLinear > maxSafeLinear) {
                appliedLinear = maxSafeLinear.coerceAtLeast(0.001)
                appliedDb = 20.0 * log10(appliedLinear)
                wasPeakLimited = (requestedDb - appliedDb) > 0.05
            }
        }

        val finalFloat = appliedLinear.toFloat().coerceIn(0.01f, 8.0f)
        val isUnity = abs(appliedDb) < 0.01

        val stageLabel = buildString {
            append(selectedSource.label)
            append(" · ")
            append(formatDb(appliedDb))
            if (wasPeakLimited) {
                append(" (Peak Limited from ")
                append(formatDb(requestedDb))
                append(")")
            } else if (abs(clampedPreamp) >= 0.05) {
                append(" (")
                append(formatDb(rawGain))
                append(" + ")
                append(formatDb(clampedPreamp))
                append(" preamp)")
            } else if (isUnity) {
                append(" (Unity)")
            }
            if (provenance != ReplayGainSource.NONE) {
                append(" · ")
                append(provenance.shortBadge)
            }
        }

        return ReplayGainDecision(
            mode = mode,
            tagSource = selectedSource,
            provenance = provenance,
            isApplied = !isUnity,
            isBypassedForBitPerfect = false,
            rawTagGainDb = rawGain,
            preampDb = clampedPreamp,
            peakValue = selectedPeak,
            requestedGainDb = requestedDb,
            appliedGainDb = appliedDb,
            linearMultiplier = finalFloat,
            wasPeakLimited = wasPeakLimited,
            signalStageLabel = stageLabel
        )
    }

    private data class ResolvedTagTuple(
        val tagSource: ReplayGainTagSource,
        val gainDb: Double?,
        val peak: Double?,
        val provenance: ReplayGainSource
    )

    private fun selectTags(
        track: TrackEntity,
        vaultFallback: VaultTrackEntity?,
        preferAlbum: Boolean
    ): ResolvedTagTuple {
        val useVault = !track.hasReplayGain && vaultFallback?.hasReplayGain == true
        val trackGain: Double?
        val trackPeak: Double?
        val albumGain: Double?
        val albumPeak: Double?
        val provenance: ReplayGainSource

        if (useVault && vaultFallback != null) {
            trackGain = vaultFallback.replayGainTrackGainDb?.takeIf { it.isFinite() }
            trackPeak = vaultFallback.replayGainTrackPeak?.takeIf { it.isFinite() && it > 0.0 }
            albumGain = vaultFallback.replayGainAlbumGainDb?.takeIf { it.isFinite() }
            albumPeak = vaultFallback.replayGainAlbumPeak?.takeIf { it.isFinite() && it > 0.0 }
            provenance = vaultFallback.replayGainSourceEnum
        } else {
            trackGain = track.replayGainTrackGainDb?.takeIf { it.isFinite() }
            trackPeak = track.replayGainTrackPeak?.takeIf { it.isFinite() && it > 0.0 }
            albumGain = track.replayGainAlbumGainDb?.takeIf { it.isFinite() }
            albumPeak = track.replayGainAlbumPeak?.takeIf { it.isFinite() && it > 0.0 }
            provenance = ReplayGainSource.inferForTrack(track)
        }

        return if (preferAlbum) {
            when {
                albumGain != null -> ResolvedTagTuple(ReplayGainTagSource.ALBUM, albumGain, albumPeak ?: trackPeak, provenance)
                trackGain != null -> ResolvedTagTuple(ReplayGainTagSource.TRACK, trackGain, trackPeak ?: albumPeak, provenance)
                else -> ResolvedTagTuple(ReplayGainTagSource.NONE, null, null, ReplayGainSource.NONE)
            }
        } else {
            when {
                trackGain != null -> ResolvedTagTuple(ReplayGainTagSource.TRACK, trackGain, trackPeak ?: albumPeak, provenance)
                albumGain != null -> ResolvedTagTuple(ReplayGainTagSource.ALBUM, albumGain, albumPeak ?: trackPeak, provenance)
                else -> ResolvedTagTuple(ReplayGainTagSource.NONE, null, null, ReplayGainSource.NONE)
            }
        }
    }

    fun formatDb(db: Double): String {
        val clean = if (abs(db) < 0.05) 0.0 else db
        return String.format(Locale.US, "%+.1f dB", clean)
    }
}
