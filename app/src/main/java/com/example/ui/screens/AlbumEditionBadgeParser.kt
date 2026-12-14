package com.example.ui.screens

/**
 * Presentation-layer parsed representation of a Neon Archive style edition suffix on an album
 * title, e.g. `"Discovery [Qobuz · 24B/96kHz FLAC]"`.
 *
 * Raw [com.example.data.local.TrackEntity.album] and [com.example.data.local.AlbumSummary.album]
 * values are intentionally NEVER mutated in Room or grouping keys so multi-platform and
 * multi-quality editions remain completely distinct albums.
 */
data class ParsedAlbumEdition(
    val baseTitle: String,
    val provider: String? = null,
    val qualitySpec: String? = null
) {
    val hasEditionTag: Boolean
        get() = !provider.isNullOrBlank() && !qualitySpec.isNullOrBlank()

    val pillLabel: String?
        get() = if (hasEditionTag) "$provider · $qualitySpec" else null
}

/**
 * Pure, allocation-light parser for trailing Neon Archive `[Provider · Quality]` edition tags.
 *
 * Only extracts a trailing bracketed tag when:
 * 1. A non-blank base album title precedes the trailing `[...]` group,
 * 2. The bracketed content contains a recognized separator (`·`, `•`, or `|`),
 * 3. The left-hand token matches the known streaming/mastering provider allowlist, and
 * 4. The right-hand quality specification is non-empty.
 *
 * Standard Navidrome, Gonic, and local album brackets such as `"Abbey Road [2019 Mix]"` or
 * `"Kind of Blue [Remastered]"` are returned completely untouched.
 */
object AlbumEditionBadgeParser {

    private val WHITESPACE_RUN = Regex("\\s+")
    private val SEPARATOR_CHARS = charArrayOf('·', '•', '|')

    /**
     * Normalized lowercase provider key -> canonical editorial display label.
     */
    private val PROVIDER_ALLOWLIST: Map<String, String> = mapOf(
        "qobuz" to "Qobuz",
        "tidal" to "Tidal",
        "amazon" to "Amazon",
        "amazon music" to "Amazon",
        "amazon hd" to "Amazon",
        "apple" to "Apple",
        "apple music" to "Apple",
        "deezer" to "Deezer",
        "bandcamp" to "Bandcamp",
        "hdtracks" to "HDtracks",
        "beatport" to "Beatport",
        "7digital" to "7digital",
        "presto" to "Presto",
        "presto music" to "Presto",
        "mora" to "Mora",
        "ototoy" to "OTOTOY",
        "spotify" to "Spotify",
        "youtube" to "YouTube",
        "youtube music" to "YouTube",
        "soundcloud" to "SoundCloud",
        "sacd" to "SACD",
        "vinyl" to "Vinyl",
        "cd" to "CD",
        "web" to "WEB"
    )

    fun parse(rawAlbumTitle: String): ParsedAlbumEdition {
        val trimmed = rawAlbumTitle.trim()
        if (trimmed.isEmpty() || !trimmed.endsWith(']')) {
            return ParsedAlbumEdition(baseTitle = rawAlbumTitle)
        }

        val openIdx = trimmed.lastIndexOf('[')
        if (openIdx <= 0) {
            return ParsedAlbumEdition(baseTitle = trimmed)
        }

        val baseTitle = trimmed.substring(0, openIdx).trimEnd()
        if (baseTitle.isEmpty()) {
            return ParsedAlbumEdition(baseTitle = trimmed)
        }

        val inside = trimmed.substring(openIdx + 1, trimmed.length - 1).trim()
        if (inside.isEmpty() || '[' in inside || ']' in inside) {
            return ParsedAlbumEdition(baseTitle = trimmed)
        }

        val sepIdx = inside.indexOfAny(SEPARATOR_CHARS)
        if (sepIdx <= 0 || sepIdx >= inside.lastIndex) {
            return ParsedAlbumEdition(baseTitle = trimmed)
        }

        val rawProvider = inside.substring(0, sepIdx)
            .trim()
            .replace(WHITESPACE_RUN, " ")
        val canonicalProvider = PROVIDER_ALLOWLIST[rawProvider.lowercase()]
            ?: return ParsedAlbumEdition(baseTitle = trimmed)

        val qualitySpec = inside.substring(sepIdx + 1)
            .trim()
            .replace(WHITESPACE_RUN, " ")
        if (qualitySpec.isEmpty()) {
            return ParsedAlbumEdition(baseTitle = trimmed)
        }

        return ParsedAlbumEdition(
            baseTitle = baseTitle,
            provider = canonicalProvider,
            qualitySpec = qualitySpec
        )
    }
}
