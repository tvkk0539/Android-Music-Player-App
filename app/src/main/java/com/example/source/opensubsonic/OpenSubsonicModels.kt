package com.example.source.opensubsonic

import java.io.IOException

/**
 * Supported OpenSubsonic / Subsonic 1.16.1 authentication methods.
 */
enum class OpenSubsonicAuthMode(val label: String) {
    SALTED_TOKEN("Salted Token (Standard)"),
    API_KEY("API Key (OpenSubsonic)"),
    LEGACY_HEX_PASSWORD("Legacy Password (Compatibility)");

    companion object {
        fun fromName(name: String?): OpenSubsonicAuthMode =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: SALTED_TOKEN
    }
}

/**
 * Credentials for an OpenSubsonic / Subsonic server.
 * Stored exclusively in PureBitPreferences (never persisted in Room SQLite).
 */
data class OpenSubsonicCredentials(
    val baseUrl: String,
    val username: String,
    val secret: String,
    val authMode: OpenSubsonicAuthMode = OpenSubsonicAuthMode.SALTED_TOKEN,
    val discoveryUrl: String = "",
    val twoWayStarSyncEnabled: Boolean = false,
    val scrobbleSyncEnabled: Boolean = false
)

/**
 * Capability entry reported by `/rest/getOpenSubsonicExtensions`.
 */
data class OpenSubsonicExtension(
    val name: String,
    val versions: List<Int>
)

/**
 * Live server probe result returned by `/rest/ping` + `/rest/getOpenSubsonicExtensions`.
 */
data class OpenSubsonicServerInfo(
    val normalizedBaseUrl: String,
    val status: String,
    val serverType: String,
    val serverVersion: String,
    val apiVersion: String,
    val isOpenSubsonic: Boolean,
    val extensions: List<OpenSubsonicExtension> = emptyList()
) {
    val supportsStructuredLyrics: Boolean
        get() = extensions.any { it.name.equals("songLyrics", ignoreCase = true) }

    val supportsApiKeyAuth: Boolean
        get() = extensions.any { it.name.equals("apiKeyAuthentication", ignoreCase = true) }

    val displaySummary: String
        get() = buildString {
            append(serverType.ifBlank { if (isOpenSubsonic) "OpenSubsonic" else "Subsonic" })
            if (serverVersion.isNotBlank()) append(" $serverVersion")
            if (isOpenSubsonic) append(" · OpenSubsonic")
            if (apiVersion.isNotBlank()) append(" (API $apiVersion)")
        }
}

data class OpenSubsonicAlbumSummary(
    val id: String,
    val name: String,
    val artist: String,
    val year: Int = 0,
    val genre: String = "",
    val coverArtId: String = "",
    val songCount: Int = 0,
    val durationSec: Int = 0
)

/**
 * Standard OpenSubsonic `replayGain` loudness & peak telemetry (all fields optional).
 * Informational telemetry only — PureBit never injects lossy DSP scaling into Bit-Perfect output.
 */
data class OpenSubsonicReplayGain(
    val trackGain: Double? = null,
    val trackPeak: Double? = null,
    val albumGain: Double? = null,
    val albumPeak: Double? = null
) {
    val hasAnyValue: Boolean
        get() = trackGain != null || trackPeak != null || albumGain != null || albumPeak != null
}

/**
 * Optional Neon Archive acoustic forensics metadata attached to OpenSubsonic song payloads.
 * Remains null for standard Navidrome, Gonic, Airsonic, and classic Subsonic servers.
 */
data class NeonForensicsMetadata(
    val masteringGrade: String? = null,
    val drScore: Double? = null,
    val lufs: Double? = null,
    val truePeakDbtp: Double? = null,
    val transcodeVerdict: String? = null,
    val authenticityBadge: String? = null,
    val nyquistKhz: Double? = null,
    val qualityBadge: String? = null
) {
    val hasAnyValue: Boolean
        get() = !masteringGrade.isNullOrBlank() ||
            drScore != null ||
            lufs != null ||
            truePeakDbtp != null ||
            !transcodeVerdict.isNullOrBlank() ||
            !authenticityBadge.isNullOrBlank() ||
            nyquistKhz != null ||
            !qualityBadge.isNullOrBlank()
}

/**
 * Normalized audiophile track payload parsed from OpenSubsonic / Subsonic JSON.
 */
data class OpenSubsonicSong(
    val id: String,
    val title: String,
    val album: String,
    val artist: String,
    val albumArtist: String = "",
    val composer: String = "",
    val genre: String = "",
    val year: Int = 0,
    val trackNumber: Int = 0,
    val discNumber: Int = 0,
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val suffix: String = "",
    val contentType: String = "",
    val bitRateKbps: Int = 0,
    val bitDepth: Int = 0,
    val sampleRateHz: Int = 0,
    val channelCount: Int = 0,
    val coverArtId: String = "",
    val path: String = "",
    val isStarred: Boolean = false,
    val replayGain: OpenSubsonicReplayGain? = null,
    val neonForensics: NeonForensicsMetadata? = null
)

data class OpenSubsonicDirectoryResult(
    val subDirectoryIds: List<String>,
    val songs: List<OpenSubsonicSong>
)

data class OpenSubsonicPlaylistSummary(
    val id: String,
    val name: String,
    val songCount: Int = 0,
    val durationSec: Int = 0,
    val coverArtId: String = ""
)

/**
 * Classifies server playlists prefixed with `[Collection]` (case-insensitive),
 * allowing Neon Archive collections to render with a crisp editorial badge while
 * leaving standard Navidrome/Gonic/Subsonic playlist names untouched.
 */
object OpenSubsonicPlaylistBadge {
    private val COLLECTION_PREFIX_REGEX = Regex(
        pattern = """^\s*\[\s*collection\s*]\s*[-:–—]?\s*""",
        option = RegexOption.IGNORE_CASE
    )

    /**
     * Returns `(isCollection, displayName)` with the leading `[Collection]` prefix stripped
     * when present (falling back to the trimmed raw name if nothing follows the prefix).
     */
    fun classify(rawName: String): Pair<Boolean, String> {
        val trimmed = rawName.trim()
        if (trimmed.isEmpty()) return false to "Untitled Playlist"
        val match = COLLECTION_PREFIX_REGEX.find(trimmed) ?: return false to trimmed
        val stripped = trimmed.removeRange(match.range).trim()
        return true to stripped.ifEmpty { trimmed }
    }
}

data class OpenSubsonicStructuredLyricLine(
    val startMs: Long?,
    val text: String
)

data class OpenSubsonicLyricsPayload(
    val synced: Boolean,
    val lang: String = "",
    val displayArtist: String = "",
    val displayTitle: String = "",
    val offsetMs: Long = 0L,
    val lines: List<OpenSubsonicStructuredLyricLine> = emptyList()
)

/**
 * Queued outbound favorite change for an OpenSubsonic server whose Two-Way Star Sync is enabled,
 * captured when the server is offline or its rotating tunnel URL has expired.
 * Keyed by immutable `(sourceId, songId)` so it survives in-place URL rotations.
 */
data class PendingOpenSubsonicStar(
    val sourceId: String,
    val songId: String,
    val starred: Boolean,
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Outcome of attempting an outbound OpenSubsonic favorite sync for a single track.
 */
enum class OpenSubsonicStarSyncOutcome {
    /** Track is not OpenSubsonic or server has Two-Way Star Sync disabled (default OFF). */
    SKIPPED_DISABLED,
    /** Server accepted `/rest/star` or `/rest/unstar` immediately. */
    SYNCED_NOW,
    /** Server was unreachable; change was coalesced into the offline pending outbox for next Sync. */
    QUEUED_OFFLINE
}

/**
 * Summary returned after replaying queued offline star/unstar operations before catalog sync.
 */
data class OpenSubsonicOutboxReplayResult(
    val replayedCount: Int = 0,
    val failedCount: Int = 0,
    val droppedDeadCount: Int = 0,
    val failedUnstarSongIds: Set<String> = emptySet()
)

/**
 * Queued outbound `/rest/scrobble` submission for an OpenSubsonic server whose opt-in Play History
 * Scrobble Sync is enabled, captured when the server is unreachable or its tunnel URL rotated.
 * Keyed by immutable `sourceId` so queued listening history survives in-place URL rotations.
 */
data class PendingOpenSubsonicScrobble(
    val sourceId: String,
    val songId: String,
    val playedAtMs: Long
)

/**
 * Outcome of attempting an outbound OpenSubsonic `/rest/scrobble` submission for a single listen.
 */
enum class OpenSubsonicScrobbleOutcome {
    /** Track is not OpenSubsonic, song ID is missing, or server has Scrobble Sync disabled (default OFF). */
    SKIPPED_DISABLED,
    /** Server accepted `/rest/scrobble?submission=true` immediately. */
    SUBMITTED_NOW,
    /** Server was transiently unreachable; entry was queued in the offline DataStore outbox. */
    QUEUED_OFFLINE,
    /** Server returned a permanent unsupported/deleted/forbidden code; entry was dropped safely. */
    DROPPED_UNSUPPORTED
}

/**
 * Summary returned after replaying queued offline `/rest/scrobble` entries chronologically.
 */
data class OpenSubsonicScrobbleReplayResult(
    val replayedCount: Int = 0,
    val failedCount: Int = 0,
    val droppedPermanentCount: Int = 0
)

/**
 * Domain exception representing an OpenSubsonic / Subsonic protocol or transport failure.
 */
class OpenSubsonicException(
    val subsonicCode: Int? = null,
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)
