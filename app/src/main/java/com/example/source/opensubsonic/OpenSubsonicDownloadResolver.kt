package com.example.source.opensubsonic

import com.example.data.local.TrackEntity
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

/**
 * Pure-Kotlin helper resolving OpenSubsonic raw stream URLs, bit-identical offline download
 * candidates (`/rest/download` with graceful `/rest/stream?format=raw` fallback), safe file
 * extensions, and Subsonic HTTP-200 error payload detection.
 */
object OpenSubsonicDownloadResolver {

    private val ALLOWED_AUDIO_EXTENSIONS = setOf(
        "flac", "wav", "wave", "aiff", "aif", "alac", "m4a", "wv", "ape", "dsf", "dff",
        "mp3", "opus", "ogg", "oga", "aac"
    )

    private val NON_AUDIO_ERROR_MIMES = listOf(
        "application/json",
        "text/json",
        "application/xml",
        "text/xml",
        "text/html",
        "text/plain"
    )

    /**
     * Returns true if [track] originates from an OpenSubsonic / Subsonic server.
     */
    fun isOpenSubsonicTrack(track: TrackEntity): Boolean {
        if (track.sourceId.startsWith("opensubsonic_", ignoreCase = true)) return true
        val parsed = track.streamUri.toHttpUrlOrNull() ?: return false
        val segments = parsed.pathSegments.filter { it.isNotEmpty() }
        val restIdx = segments.indexOfFirst { it.equals("rest", ignoreCase = true) }
        val endpoint = if (restIdx >= 0 && restIdx + 1 < segments.size) segments[restIdx + 1] else ""
        return (endpoint.equals("stream", ignoreCase = true) || endpoint.equals("download", ignoreCase = true)) &&
            !parsed.queryParameter("id").isNullOrBlank()
    }

    /**
     * Ensures an OpenSubsonic playback stream URL always requests `format=raw` so servers never
     * transcode lossless recordings. Non-OpenSubsonic URLs are returned untouched.
     */
    fun ensureRawPlaybackStreamUrl(track: TrackEntity): String {
        if (!isOpenSubsonicTrack(track)) return track.streamUri
        val songId = OpenSubsonicAuthSigner.extractSongIdFromUrl(track.streamUri) ?: return track.streamUri
        val baseUrl = runCatching { OpenSubsonicAuthSigner.normalizeBaseUrl(track.streamUri) }
            .getOrNull() ?: return track.streamUri
        return OpenSubsonicAuthSigner.buildUnsignedStreamUrl(baseUrl, songId)
    }

    /**
     * Builds the ordered list of download URLs for [track]:
     * - For OpenSubsonic tracks:
     *   1. `/rest/download?id=<songId>` (bit-identical original file directly from server)
     *   2. `/rest/stream?id=<songId>&format=raw` (graceful fallback if a custom server disables `/rest/download`)
     * - For WebDAV / Direct HTTPS tracks: `[track.streamUri]` unchanged.
     */
    fun resolveDownloadCandidates(track: TrackEntity): List<String> {
        if (!isOpenSubsonicTrack(track)) return listOf(track.streamUri)
        val songId = OpenSubsonicAuthSigner.extractSongIdFromUrl(track.streamUri)
            ?: return listOf(track.streamUri)
        val baseUrl = runCatching { OpenSubsonicAuthSigner.normalizeBaseUrl(track.streamUri) }
            .getOrNull() ?: return listOf(track.streamUri)

        val primaryDownload = OpenSubsonicAuthSigner.buildUnsignedDownloadUrl(baseUrl, songId)
        val fallbackRawStream = OpenSubsonicAuthSigner.buildUnsignedStreamUrl(baseUrl, songId)
        return listOf(primaryDownload, fallbackRawStream)
    }

    /**
     * Returns true if an HTTP 200 response from `/rest/download` is actually a Subsonic JSON/XML
     * error payload rather than binary audio (e.g., user lacks download permission on server).
     */
    fun isSubsonicErrorContentType(contentTypeHeader: String?): Boolean {
        val normalized = contentTypeHeader?.substringBefore(';')?.trim()?.lowercase(Locale.US)
            ?: return false
        return NON_AUDIO_ERROR_MIMES.any { normalized == it }
    }

    /**
     * Resolves a strictly allowlisted, path-traversal-safe audio file extension for offline storage.
     */
    fun resolveSafeFileExtension(
        track: TrackEntity,
        contentTypeHeader: String? = null,
        contentDispositionHeader: String? = null
    ): String {
        extractAllowedExtension(track.relativePath)?.let { return it }
        extractDispositionFilename(contentDispositionHeader)
            ?.let { extractAllowedExtension(it) }
            ?.let { return it }
        extensionFromContentType(contentTypeHeader)?.let { return it }
        extensionFromCodec(track.codec)?.let { return it }
        return "audio"
    }

    private fun extractAllowedExtension(pathOrName: String): String? {
        val lastSegment = pathOrName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .trim()
        if (!lastSegment.contains('.')) return null
        val ext = lastSegment.substringAfterLast('.').lowercase(Locale.US)
        return ext.takeIf { it in ALLOWED_AUDIO_EXTENSIONS }
    }

    private fun extractDispositionFilename(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val match = Regex("""filename\*?=(?:UTF-8''|"?)([^";\r\n]+)""", RegexOption.IGNORE_CASE)
            .find(header)
        return match?.groupValues?.getOrNull(1)?.trim()?.trim('"')
    }

    private fun extensionFromContentType(contentTypeHeader: String?): String? {
        val mime = contentTypeHeader?.substringBefore(';')?.trim()?.lowercase(Locale.US)
            ?: return null
        return when {
            mime.contains("flac") -> "flac"
            mime.contains("wav") || mime.contains("wave") -> "wav"
            mime.contains("aiff") || mime.contains("aif") -> "aiff"
            mime.contains("alac") || mime.contains("mp4") ||
                mime.contains("eac3") || mime.contains("ec-3") || mime.contains("ac3") -> "m4a"
            mime.contains("wavpack") -> "wv"
            mime.contains("dsf") || mime.contains("dsd") -> "dsf"
            mime.contains("opus") -> "opus"
            mime.contains("ogg") || mime.contains("vorbis") -> "ogg"
            mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
            mime.contains("aac") -> "aac"
            else -> null
        }
    }

    private fun extensionFromCodec(codec: String): String? {
        return when (codec.trim().uppercase(Locale.US)) {
            "FLAC" -> "flac"
            "WAV", "WAVE" -> "wav"
            "AIFF", "AIF" -> "aiff"
            "ALAC", "M4A", "E-AC-3", "EAC3", "AC-3", "AC3" -> "m4a"
            "WAVPACK", "WV" -> "wv"
            "APE" -> "ape"
            "DSD", "DSF" -> "dsf"
            "OPUS" -> "opus"
            "VORBIS", "OGG" -> "ogg"
            "MP3" -> "mp3"
            "AAC" -> "aac"
            else -> null
        }
    }
}
