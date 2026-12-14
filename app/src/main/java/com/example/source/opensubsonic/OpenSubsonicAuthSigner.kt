package com.example.source.opensubsonic

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/**
 * Pure-Kotlin OpenSubsonic / Subsonic 1.16.1 URL normalizer, credential signer,
 * strict origin matcher, and log-safe redactor.
 *
 * Security invariants:
 * - Only `http` and `https` schemes are permitted.
 * - Salted MD5 tokens use [SecureRandom] salts per request.
 * - Outgoing interceptor matching validates exact scheme, host, port, and `/rest/` path boundary
 *   so credentials can never leak to lookalike domains (e.g., `music.com.evil.net`).
 * - Sensitive query params (`t`, `s`, `p`, `apiKey`) are stripped before logging or display.
 */
object OpenSubsonicAuthSigner {

    const val CLIENT_NAME = "PureBit"
    const val API_VERSION = "1.16.1"

    private const val SALT_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
    private const val DEFAULT_SALT_LENGTH = 12
    private val SENSITIVE_QUERY_PARAMS = setOf("u", "t", "s", "p", "apikey", "password")
    private val EMBEDDED_URL_REGEX = Regex("""https?://[^\s"'<>)\]]+""", RegexOption.IGNORE_CASE)
    private val AUTH_HEADER_REGEX = Regex(
        """(?i)(Authorization\s*[:=]\s*(?:Basic|Bearer|Token)\s+)[^\s,;'"\r\n]+"""
    )
    private val QUERY_SECRET_FALLBACK_REGEX = Regex(
        """(?i)([?&])(u|t|s|p|apiKey|password)=[^&\s"'<>)\]]*"""
    )
    private val secureRandom = SecureRandom()

    /**
     * Normalizes a user-supplied OpenSubsonic server URL into a canonical base URL
     * without trailing slash and without any accidental `/rest/...` suffix.
     *
     * Supports custom ports (e.g. `:4533`) and reverse-proxy base subpaths (e.g. `/music`).
     */
    fun normalizeBaseUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        require(trimmed.isNotEmpty()) { "Server URL cannot be empty" }

        val candidate = if (trimmed.contains("://")) {
            trimmed
        } else {
            val lower = trimmed.lowercase(Locale.US)
            require(
                !lower.startsWith("javascript:") &&
                    !lower.startsWith("data:") &&
                    !lower.startsWith("file:") &&
                    !lower.startsWith("content:")
            ) {
                "Only http:// and https:// server URLs are supported"
            }
            "https://$trimmed"
        }

        val parsed = candidate.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid server URL format")

        require(parsed.scheme.equals("http", ignoreCase = true) || parsed.scheme.equals("https", ignoreCase = true)) {
            "Only http:// and https:// server URLs are supported"
        }
        require(parsed.host.isNotBlank()) { "Server host cannot be empty" }

        // Strip any accidental `/rest` or `/rest/...` suffix and trailing empty path segments
        val rawSegments = parsed.pathSegments.filter { it.isNotEmpty() }
        val restIdx = rawSegments.indexOfFirst { it.equals("rest", ignoreCase = true) }
        val cleanSegments = if (restIdx >= 0) rawSegments.subList(0, restIdx) else rawSegments

        val builder = parsed.newBuilder()
            .username("")
            .password("")
            .query(null)
            .fragment(null)
            .encodedPath("/")

        cleanSegments.forEach { segment ->
            builder.addPathSegment(segment)
        }

        return builder.build().toString().trimEnd('/')
    }

    /**
     * Generates a cryptographically random lowercase alphanumeric salt for Subsonic token auth.
     */
    fun generateSalt(length: Int = DEFAULT_SALT_LENGTH): String {
        require(length >= 6) { "Salt length must be at least 6 characters" }
        val chars = CharArray(length)
        for (i in 0 until length) {
            chars[i] = SALT_ALPHABET[secureRandom.nextInt(SALT_ALPHABET.length)]
        }
        return String(chars)
    }

    /**
     * Computes Subsonic salted MD5 token: lowercase hex of `MD5(password + salt)`.
     */
    fun computeSaltedToken(password: String, salt: String): String {
        val digest = MessageDigest.getInstance("MD5")
        val bytes = digest.digest((password + salt).toByteArray(Charsets.UTF_8))
        return bytes.toLowerHex()
    }

    /**
     * Encodes password in Subsonic legacy `enc:<hex>` format (UTF-8 bytes) for old/custom servers.
     */
    fun encodeLegacyHexPassword(password: String): String {
        return "enc:" + password.toByteArray(Charsets.UTF_8).toLowerHex()
    }

    /**
     * Builds an unsigned `/rest/<endpoint>` URL suitable for Room persistence or signing.
     */
    fun buildUnsignedEndpointUrl(
        baseUrl: String,
        endpoint: String,
        params: Map<String, String> = emptyMap(),
        includeJsonFormat: Boolean = true
    ): HttpUrl {
        val normalized = normalizeBaseUrl(baseUrl)
        val baseHttpUrl = normalized.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid normalized base URL")

        val cleanEndpoint = endpoint.trim().trimStart('/').removePrefix("rest/")
        val builder = baseHttpUrl.newBuilder()
            .addPathSegment("rest")
            .addPathSegment(cleanEndpoint)

        params.forEach { (k, v) ->
            builder.addQueryParameter(k, v)
        }
        builder.addQueryParameter("v", API_VERSION)
        builder.addQueryParameter("c", CLIENT_NAME)
        if (includeJsonFormat) {
            builder.addQueryParameter("f", "json")
        }
        return builder.build()
    }

    /**
     * Builds an unsigned raw lossless stream URL (`format=raw`, zero server transcoding).
     */
    fun buildUnsignedStreamUrl(baseUrl: String, songId: String): String {
        return buildUnsignedEndpointUrl(
            baseUrl = baseUrl,
            endpoint = "stream",
            params = mapOf(
                "id" to songId,
                "format" to "raw"
            ),
            includeJsonFormat = false
        ).toString()
    }

    /**
     * Builds an unsigned bit-identical file download URL (`/rest/download`).
     */
    fun buildUnsignedDownloadUrl(baseUrl: String, songId: String): String {
        return buildUnsignedEndpointUrl(
            baseUrl = baseUrl,
            endpoint = "download",
            params = mapOf("id" to songId),
            includeJsonFormat = false
        ).toString()
    }

    /**
     * Builds an unsigned cover art URL (`/rest/getCoverArt`).
     */
    fun buildUnsignedCoverArtUrl(baseUrl: String, coverArtId: String, sizePx: Int = 600): String {
        return buildUnsignedEndpointUrl(
            baseUrl = baseUrl,
            endpoint = "getCoverArt",
            params = mapOf(
                "id" to coverArtId,
                "size" to sizePx.coerceIn(128, 1200).toString()
            ),
            includeJsonFormat = false
        ).toString()
    }

    /**
     * Dynamically signs an OpenSubsonic `/rest/<endpoint>` URL using [credentials].
     * Strips any pre-existing auth parameters before applying fresh credentials.
     */
    fun signUrl(
        url: HttpUrl,
        credentials: OpenSubsonicCredentials,
        saltOverride: String? = null
    ): HttpUrl {
        val builder = url.newBuilder()
            .removeAllQueryParameters("u")
            .removeAllQueryParameters("t")
            .removeAllQueryParameters("s")
            .removeAllQueryParameters("p")
            .removeAllQueryParameters("apiKey")

        when (credentials.authMode) {
            OpenSubsonicAuthMode.SALTED_TOKEN -> {
                val salt = saltOverride ?: generateSalt()
                val token = computeSaltedToken(credentials.secret, salt)
                builder
                    .addQueryParameter("u", credentials.username)
                    .addQueryParameter("t", token)
                    .addQueryParameter("s", salt)
            }

            OpenSubsonicAuthMode.API_KEY -> {
                builder.addQueryParameter("apiKey", credentials.secret)
            }

            OpenSubsonicAuthMode.LEGACY_HEX_PASSWORD -> {
                builder
                    .addQueryParameter("u", credentials.username)
                    .addQueryParameter("p", encodeLegacyHexPassword(credentials.secret))
            }
        }

        if (url.queryParameter("v").isNullOrBlank()) {
            builder.addQueryParameter("v", API_VERSION)
        }
        if (url.queryParameter("c").isNullOrBlank()) {
            builder.addQueryParameter("c", CLIENT_NAME)
        }
        return builder.build()
    }

    /**
     * Returns true ONLY if [requestUrl] matches the exact origin (scheme, host, port) and
     * base path boundary `{basePath}/rest/...` of [serverBaseUrl].
     *
     * Prevents credential leakage to lookalike domains such as `example.com.attacker.tld`.
     */
    fun matchesServerRestEndpoint(requestUrl: HttpUrl, serverBaseUrl: String): Boolean {
        val base = serverBaseUrl.toHttpUrlOrNull() ?: return false
        if (!requestUrl.scheme.equals(base.scheme, ignoreCase = true)) return false
        if (!requestUrl.host.equals(base.host, ignoreCase = true)) return false
        if (requestUrl.port != base.port) return false

        val baseSegments = base.pathSegments.filter { it.isNotEmpty() }
        val reqSegments = requestUrl.pathSegments.filter { it.isNotEmpty() }

        // Request must have at least `{baseSegments}/rest/<endpoint>`
        if (reqSegments.size < baseSegments.size + 2) return false
        for (i in baseSegments.indices) {
            if (reqSegments[i] != baseSegments[i]) return false
        }
        return reqSegments[baseSegments.size].equals("rest", ignoreCase = true)
    }

    /**
     * Returns true if [url] already carries OpenSubsonic authentication query params.
     */
    fun hasAuthParams(url: HttpUrl): Boolean {
        return !url.queryParameter("t").isNullOrBlank() ||
            !url.queryParameter("apiKey").isNullOrBlank() ||
            !url.queryParameter("p").isNullOrBlank()
    }

    /**
     * Validates an optional Discovery JSON URL (e.g. a private Gist or endpoint returning
     * `{"web_url": "https://..."}`). Enforces `http://` or `https://` scheme and strips
     * accidental embedded authority credentials while preserving exact path and query params.
     */
    fun validateDiscoveryUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        require(trimmed.isNotEmpty()) { "Discovery JSON URL cannot be empty" }

        val candidate = if (trimmed.contains("://")) {
            trimmed
        } else {
            val lower = trimmed.lowercase(Locale.US)
            require(
                !lower.startsWith("javascript:") &&
                    !lower.startsWith("data:") &&
                    !lower.startsWith("file:") &&
                    !lower.startsWith("content:")
            ) {
                "Only http:// and https:// discovery URLs are supported"
            }
            "https://$trimmed"
        }

        val parsed = candidate.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid Discovery JSON URL format")
        require(parsed.scheme.equals("http", ignoreCase = true) || parsed.scheme.equals("https", ignoreCase = true)) {
            "Only http:// and https:// discovery URLs are supported"
        }
        require(parsed.host.isNotBlank()) { "Discovery URL host cannot be empty" }

        return parsed.newBuilder()
            .username("")
            .password("")
            .fragment(null)
            .build()
            .toString()
    }

    /**
     * Rewrites the scheme, host, port, and base-path prefix of an unsigned OpenSubsonic `/rest/...`
     * URL (`streamUri` or `artworkPath`) from [oldBaseUrl] to [newBaseUrl], preserving the `/rest/`
     * endpoint path and all non-sensitive query parameters (`id`, `format=raw`, `size`, `v`, `c`).
     *
     * URLs that do not belong to [oldBaseUrl]'s `/rest/` boundary (e.g. local `file://` or
     * `content://` artwork paths) are returned untouched.
     */
    fun rewriteEndpointBaseUrl(
        existingUrl: String,
        oldBaseUrl: String,
        newBaseUrl: String
    ): String {
        val existing = existingUrl.toHttpUrlOrNull() ?: return existingUrl
        val oldNormalized = normalizeBaseUrl(oldBaseUrl)
        val newNormalized = normalizeBaseUrl(newBaseUrl)
        if (!matchesServerRestEndpoint(existing, oldNormalized)) {
            return existingUrl
        }

        val oldParsed = oldNormalized.toHttpUrlOrNull() ?: return existingUrl
        val newParsed = newNormalized.toHttpUrlOrNull() ?: return existingUrl

        val oldBaseSegments = oldParsed.pathSegments.filter { it.isNotEmpty() }
        val existingSegments = existing.pathSegments.filter { it.isNotEmpty() }
        val restSuffixSegments = existingSegments.drop(oldBaseSegments.size)
        val newBaseSegments = newParsed.pathSegments.filter { it.isNotEmpty() }

        val builder = newParsed.newBuilder()
            .username("")
            .password("")
            .query(null)
            .fragment(null)
            .encodedPath("/")

        newBaseSegments.forEach { builder.addPathSegment(it) }
        restSuffixSegments.forEach { builder.addPathSegment(it) }

        for (i in 0 until existing.querySize) {
            val name = existing.queryParameterName(i)
            if (name.lowercase(Locale.US) !in SENSITIVE_QUERY_PARAMS) {
                builder.addQueryParameter(name, existing.queryParameterValue(i))
            }
        }
        return builder.build().toString()
    }

    /**
     * Extracts the `id` query parameter from an OpenSubsonic stream/download URL.
     */
    fun extractSongIdFromUrl(url: String): String? {
        return url.toHttpUrlOrNull()?.queryParameter("id")?.takeIf { it.isNotBlank() }
    }

    /**
     * Removes sensitive authentication query parameters (`u`, `t`, `s`, `p`, `apiKey`, `password`),
     * embedded URL credentials (`user:pass@`), and `Authorization: Basic/Bearer ...` tokens from
     * either a standalone URL or a freeform error message / stack trace so logs, snackbars,
     * metadata sheets, and crash reports never expose secrets.
     */
    fun redactUrl(urlOrMessage: String): String {
        if (urlOrMessage.isEmpty()) return urlOrMessage

        // Fast path: standalone valid URL
        val standalone = urlOrMessage.toHttpUrlOrNull()
        if (standalone != null) {
            return redactSingleHttpUrl(standalone)
        }

        // Freeform text / stack trace: scrub every embedded HTTP(S) URL, auth header, and query secret
        var sanitized = EMBEDDED_URL_REGEX.replace(urlOrMessage) { match ->
            val raw = match.value
            val trimmedTrail = raw.trimEnd('.', ',', ';', ':')
            val suffix = raw.substring(trimmedTrail.length)
            val parsed = trimmedTrail.toHttpUrlOrNull()
            val cleaned = if (parsed != null) {
                redactSingleHttpUrl(parsed)
            } else {
                QUERY_SECRET_FALLBACK_REGEX.replace(trimmedTrail) { q ->
                    "${q.groupValues[1]}${q.groupValues[2]}=[REDACTED]"
                }
            }
            cleaned + suffix
        }
        sanitized = AUTH_HEADER_REGEX.replace(sanitized) { match ->
            "${match.groupValues[1]}[REDACTED]"
        }
        sanitized = QUERY_SECRET_FALLBACK_REGEX.replace(sanitized) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}=[REDACTED]"
        }
        return sanitized
    }

    private fun redactSingleHttpUrl(parsed: HttpUrl): String {
        val builder = parsed.newBuilder()
        var changed = false
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            builder.username("").password("")
            changed = true
        }
        for (name in parsed.queryParameterNames) {
            if (name.lowercase(Locale.US) in SENSITIVE_QUERY_PARAMS) {
                builder.removeAllQueryParameters(name)
                changed = true
            }
        }
        return if (changed) builder.build().toString() else parsed.toString()
    }

    private fun ByteArray.toLowerHex(): String {
        val out = CharArray(size * 2)
        val hexDigits = "0123456789abcdef"
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            out[i * 2] = hexDigits[v ushr 4]
            out[i * 2 + 1] = hexDigits[v and 0x0F]
        }
        return String(out)
    }
}
