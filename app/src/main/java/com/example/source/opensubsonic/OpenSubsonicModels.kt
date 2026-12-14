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
    val twoWayStarSyncEnabled: Boolean = false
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
    val isStarred: Boolean = false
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
 * Domain exception representing an OpenSubsonic / Subsonic protocol or transport failure.
 */
class OpenSubsonicException(
    val subsonicCode: Int? = null,
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)
