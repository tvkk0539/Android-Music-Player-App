package com.example.data.vault

import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/**
 * Deterministic, Unicode-safe metadata normalizer used to generate portable,
 * device-independent track identities for `purebit_vault.db` and fuzzy reconciliation
 * against `purebit_library.db`.
 */
object TrackMetadataNormalizer {

    private val LEADING_TRACK_NUM_REGEX = Regex("^\\s*(?:\\d{1,2}[-.])?\\d{1,3}\\s*[-._)]\\s+")
    private val NOISY_BRACKETS_REGEX = Regex(
        "\\s*[(\\[](?:[^()\\[\\]]*?(?:remaster(?:ed)?|deluxe|expanded|bonus|explicit|clean|official|audio|video|lyric|flac|alac|wav|mp3|hi[- ]?res|24[- ]?bit|16[- ]?bit|44\\.1|48khz|96khz|192khz|version|edition|mix|ost|soundtrack|feat\\.?|ft\\.?|explicit)[^()\\[\\]]*)[)\\]]",
        RegexOption.IGNORE_CASE
    )
    private val FEAT_SUFFIX_REGEX = Regex("\\s+(?:feat\\.?|ft\\.?|featuring)\\s+.*$", RegexOption.IGNORE_CASE)
    private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NON_ALNUM_REGEX = Regex("[^a-z0-9\\s]+")
    private val MULTI_SPACE_REGEX = Regex("\\s+")
    private val LEADING_THE_REGEX = Regex("^the\\s+")

    fun normalizeTitle(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val withoutTrackNum = LEADING_TRACK_NUM_REGEX.replace(trimmed, "")
        val withoutNoise = NOISY_BRACKETS_REGEX.replace(withoutTrackNum, "")
        val withoutFeat = FEAT_SUFFIX_REGEX.replace(withoutNoise, "")
        val cleaned = normalizeBase(withoutFeat)
        // Never collapse to empty if the entire title was inside brackets
        return cleaned.ifBlank { normalizeBase(withoutTrackNum).ifBlank { normalizeBase(trimmed) } }
    }

    fun normalizeArtist(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val lower = trimmed.lowercase(Locale.US)
        if (lower == "unknown artist" || lower == "unknown" || lower == "<unknown>") return ""
        val withoutFeat = FEAT_SUFFIX_REGEX.replace(trimmed, "")
        val base = normalizeBase(withoutFeat)
        val withoutThe = LEADING_THE_REGEX.replace(base, "")
        return withoutThe.ifBlank { base }
    }

    fun normalizeAlbum(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val lower = trimmed.lowercase(Locale.US)
        if (lower == "unknown album" || lower == "single / unknown album" || lower == "local library") return ""
        val withoutNoise = NOISY_BRACKETS_REGEX.replace(trimmed, "")
        val cleaned = normalizeBase(withoutNoise)
        return cleaned.ifBlank { normalizeBase(trimmed) }
    }

    /**
     * Generates a stable, device-independent 32-char SHA-256 signature from normalized
     * title, artist, and album. Intentionally excludes file paths, URIs, and folder names.
     */
    fun computeSignatureHash(title: String, artist: String, album: String): String {
        val normTitle = normalizeTitle(title)
        val normArtist = normalizeArtist(artist)
        val normAlbum = normalizeAlbum(album)
        val payload = "$normTitle|$normArtist|$normAlbum"
        return sha256Hex(payload).take(32)
    }

    /**
     * Deterministic portable primary key for a curated track inside `purebit_vault.db`.
     * Incorporates duration bucket (rounded to 5s) when available so two distinct tracks
     * sharing a title (e.g., radio edit vs. extended mix) remain cleanly distinct.
     */
    fun computePortableVaultTrackId(
        title: String,
        artist: String,
        album: String,
        durationMs: Long
    ): String {
        val sig = computeSignatureHash(title, artist, album)
        val durationBucket = if (durationMs > 0L) (durationMs / 5_000L) else 0L
        return "vt_" + sha256Hex("$sig|$durationBucket").take(24)
    }

    fun tokenize(normalized: String): Set<String> {
        if (normalized.isBlank()) return emptySet()
        return normalized.split(' ').filter { it.length >= 2 }.toSet()
    }

    /**
     * Sørensen–Dice token similarity in [0.0, 1.0] for fuzzy cross-database matching.
     */
    fun diceSimilarity(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() && b.isEmpty()) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val intersection = a.count { it in b }
        return (2.0 * intersection) / (a.size + b.size).toDouble()
    }

    private fun normalizeBase(input: String): String {
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFKD)
        val ascii = DIACRITICS_REGEX.replace(decomposed, "")
        return ascii
            .lowercase(Locale.US)
            .replace("&", " and ")
            .replace("_", " ")
            .let { NON_ALNUM_REGEX.replace(it, " ") }
            .let { MULTI_SPACE_REGEX.replace(it, " ") }
            .trim()
    }

    private fun sha256Hex(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
