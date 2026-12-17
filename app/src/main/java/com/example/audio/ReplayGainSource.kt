package com.example.audio

import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin

/**
 * Provenance classification for a track's active ReplayGain loudness & peak values.
 *
 * Allows Track Details and Signal Path telemetry to clearly distinguish between:
 * - [PUREBIT_R128_ENGINE]: Measured locally from offline audio by PureBit's BS.1770-4 / EBU R128 engine
 * - [OPENSUBSONIC_SERVER]: Supplied by an OpenSubsonic / Neon Archive server API payload
 * - [EMBEDDED_TAG]: Parsed directly from embedded file tags (FLAC Vorbis, ID3v2 TXXX, MP4 ----)
 * - [NONE]: No ReplayGain metadata present
 */
enum class ReplayGainSource(
    val dbValue: String,
    val displayLabel: String,
    val shortBadge: String
) {
    NONE("NONE", "None", "No Tags"),
    EMBEDDED_TAG("EMBEDDED_TAG", "Embedded File Tag", "File Tag"),
    OPENSUBSONIC_SERVER("OPENSUBSONIC_SERVER", "Neon Archive / Server Tag", "Server Tag"),
    PUREBIT_R128_ENGINE("PUREBIT_R128_ENGINE", "PureBit R128 Engine", "PureBit R128");

    companion object {
        fun fromDbValue(raw: String?): ReplayGainSource {
            if (raw.isNullOrBlank()) return NONE
            return entries.firstOrNull { it.dbValue.equals(raw.trim(), ignoreCase = true) } ?: NONE
        }

        /**
         * Resolves effective provenance for a [TrackEntity], inferring a sensible default when
         * numeric ReplayGain values exist on legacy/untagged rows.
         */
        fun inferForTrack(track: TrackEntity): ReplayGainSource {
            val explicit = fromDbValue(track.replayGainSource)
            if (explicit != NONE) return explicit
            if (!track.hasReplayGain) return NONE
            return if (track.sourceType == TrackOrigin.CLOUD) {
                OPENSUBSONIC_SERVER
            } else {
                EMBEDDED_TAG
            }
        }
    }
}
