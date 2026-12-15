package com.example.source.opensubsonic

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-Kotlin JSON parser for OpenSubsonic & classic Subsonic 1.16.1 REST responses.
 *
 * Resilient against real-world server dialect quirks across Navidrome, Gonic, LMS,
 * Airsonic-Advanced, Ampache, Funkwhale, Jellyfin plugins, and custom servers:
 * - Handles both JSONArray and single JSONObject children (classic Subsonic JSON quirk).
 * - Extracts OpenSubsonic audiophile metadata (`bitDepth`, `samplingRate`, `channelCount`,
 *   `contributors` for composer, `displayAlbumArtist`/`albumArtists`) with graceful fallbacks.
 */
object OpenSubsonicJsonParser {

    /**
     * Extracts and validates the `subsonic-response` envelope, throwing [OpenSubsonicException]
     * if `status != "ok"` or the payload is malformed.
     */
    fun parseEnvelope(rawJson: String): JSONObject {
        val root = try {
            JSONObject(rawJson)
        } catch (e: Exception) {
            throw OpenSubsonicException(
                message = "Server did not return valid Subsonic JSON. Check the server URL and subpath.",
                cause = e
            )
        }

        val response = root.optJSONObject("subsonic-response")
            ?: throw OpenSubsonicException(
                message = "Missing 'subsonic-response' envelope. Verify this URL hosts an OpenSubsonic/Subsonic server."
            )

        val status = response.optString("status", "")
        if (!status.equals("ok", ignoreCase = true)) {
            val errorObj = response.optJSONObject("error")
            val code = errorObj?.optInt("code", -1)?.takeIf { it >= 0 }
            val serverMsg = errorObj?.optString("message", "").orEmpty().trim()
            throw OpenSubsonicException(
                subsonicCode = code,
                message = formatSubsonicError(code, serverMsg)
            )
        }
        return response
    }

    fun parsePing(normalizedBaseUrl: String, rawJson: String): OpenSubsonicServerInfo {
        val resp = parseEnvelope(rawJson)
        return OpenSubsonicServerInfo(
            normalizedBaseUrl = normalizedBaseUrl,
            status = resp.optString("status", "ok"),
            serverType = resp.optString("type", "").trim(),
            serverVersion = resp.optString("serverVersion", "").trim(),
            apiVersion = resp.optString("version", "").trim(),
            isOpenSubsonic = resp.optBoolean("openSubsonic", false)
        )
    }

    /**
     * Parses a Discovery JSON document (e.g. private GitHub Gist or status JSON) containing
     * `{"web_url": "https://..."}` and returns the normalized OpenSubsonic server base URL.
     */
    fun parseDiscoveryWebUrl(rawJson: String): String {
        val root = try {
            JSONObject(rawJson)
        } catch (e: Exception) {
            throw OpenSubsonicException(
                message = "Discovery URL did not return valid JSON.",
                cause = e
            )
        }
        val rawWebUrl = root.optString("web_url", "").trim()
        if (rawWebUrl.isEmpty()) {
            throw OpenSubsonicException(
                message = "Discovery JSON is missing a non-empty 'web_url' field."
            )
        }
        return try {
            OpenSubsonicAuthSigner.normalizeBaseUrl(rawWebUrl)
        } catch (e: IllegalArgumentException) {
            throw OpenSubsonicException(
                message = "Discovery JSON 'web_url' is invalid: ${e.localizedMessage ?: "unsupported URL"}",
                cause = e
            )
        }
    }

    fun parseExtensions(rawJson: String): List<OpenSubsonicExtension> {
        val resp = parseEnvelope(rawJson)
        val extObjects = optJsonObjects(resp, "openSubsonicExtensions")
        return extObjects.mapNotNull { obj ->
            val name = obj.optString("name", "").trim()
            if (name.isEmpty()) return@mapNotNull null
            val versionsArr = obj.optJSONArray("versions")
            val versions = buildList {
                if (versionsArr != null) {
                    for (i in 0 until versionsArr.length()) {
                        val v = versionsArr.optInt(i, -1)
                        if (v >= 0) add(v)
                    }
                }
            }
            OpenSubsonicExtension(name = name, versions = versions)
        }
    }

    fun parseAlbumList2(rawJson: String): List<OpenSubsonicAlbumSummary> {
        val resp = parseEnvelope(rawJson)
        val container = resp.optJSONObject("albumList2") ?: return emptyList()
        return optJsonObjects(container, "album").mapNotNull { obj ->
            val id = obj.optString("id", "").trim()
            if (id.isEmpty()) return@mapNotNull null
            OpenSubsonicAlbumSummary(
                id = id,
                name = obj.optString("name", obj.optString("title", "Unknown Album")).trim(),
                artist = obj.optString("artist", "Unknown Artist").trim(),
                year = obj.optInt("year", 0).coerceAtLeast(0),
                genre = obj.optString("genre", "").trim(),
                coverArtId = obj.optString("coverArt", "").trim(),
                songCount = obj.optInt("songCount", 0).coerceAtLeast(0),
                durationSec = obj.optInt("duration", 0).coerceAtLeast(0)
            )
        }
    }

    fun parseAlbumSongs(rawJson: String): List<OpenSubsonicSong> {
        val resp = parseEnvelope(rawJson)
        val albumObj = resp.optJSONObject("album") ?: return emptyList()
        val albumName = albumObj.optString("name", albumObj.optString("title", "")).trim()
        val albumArtist = albumObj.optString("displayArtist", albumObj.optString("artist", "")).trim()
        val albumCoverArt = albumObj.optString("coverArt", "").trim()
        val albumYear = albumObj.optInt("year", 0).coerceAtLeast(0)
        val albumGenre = albumObj.optString("genre", "").trim()

        return optJsonObjects(albumObj, "song").mapNotNull { songObj ->
            parseSongObject(
                obj = songObj,
                fallbackAlbum = albumName,
                fallbackAlbumArtist = albumArtist,
                fallbackCoverArt = albumCoverArt,
                fallbackYear = albumYear,
                fallbackGenre = albumGenre
            )
        }
    }

    /**
     * Parses `/rest/getIndexes` root artist/folder IDs for classic/custom folder-only servers.
     */
    fun parseIndexDirectoryIds(rawJson: String): List<String> {
        val resp = parseEnvelope(rawJson)
        val indexesObj = resp.optJSONObject("indexes") ?: return emptyList()
        val ids = LinkedHashSet<String>()
        optJsonObjects(indexesObj, "index").forEach { indexGroup ->
            optJsonObjects(indexGroup, "artist").forEach { artistObj ->
                val id = artistObj.optString("id", "").trim()
                if (id.isNotEmpty()) ids.add(id)
            }
        }
        optJsonObjects(indexesObj, "child").forEach { childObj ->
            if (childObj.optBoolean("isDir", false)) {
                val id = childObj.optString("id", "").trim()
                if (id.isNotEmpty()) ids.add(id)
            }
        }
        return ids.toList()
    }

    /**
     * Parses `/rest/getMusicDirectory` into nested folder IDs and audio songs.
     */
    fun parseMusicDirectory(rawJson: String): OpenSubsonicDirectoryResult {
        val resp = parseEnvelope(rawJson)
        val dirObj = resp.optJSONObject("directory") ?: return OpenSubsonicDirectoryResult(emptyList(), emptyList())
        val dirName = dirObj.optString("name", "").trim()
        val subDirs = mutableListOf<String>()
        val songs = mutableListOf<OpenSubsonicSong>()

        optJsonObjects(dirObj, "child").forEach { child ->
            if (child.optBoolean("isDir", false)) {
                val id = child.optString("id", "").trim()
                if (id.isNotEmpty()) subDirs.add(id)
            } else {
                val isVideo = child.optBoolean("isVideo", false)
                if (!isVideo) {
                    parseSongObject(
                        obj = child,
                        fallbackAlbum = dirName
                    )?.let { songs.add(it) }
                }
            }
        }
        return OpenSubsonicDirectoryResult(subDirectoryIds = subDirs, songs = songs)
    }

    fun parsePlaylists(rawJson: String): List<OpenSubsonicPlaylistSummary> {
        val resp = parseEnvelope(rawJson)
        val playlistsObj = resp.optJSONObject("playlists") ?: return emptyList()
        return optJsonObjects(playlistsObj, "playlist").mapNotNull { obj ->
            val id = obj.optString("id", "").trim()
            val name = obj.optString("name", "").trim()
            if (id.isEmpty() || name.isEmpty()) return@mapNotNull null
            OpenSubsonicPlaylistSummary(
                id = id,
                name = name,
                songCount = obj.optInt("songCount", 0).coerceAtLeast(0),
                durationSec = obj.optInt("duration", 0).coerceAtLeast(0),
                coverArtId = obj.optString("coverArt", "").trim()
            )
        }
    }

    fun parsePlaylistSongs(rawJson: String): List<OpenSubsonicSong> {
        val resp = parseEnvelope(rawJson)
        val playlistObj = resp.optJSONObject("playlist") ?: return emptyList()
        return optJsonObjects(playlistObj, "entry").mapNotNull { entryObj ->
            if (entryObj.optBoolean("isVideo", false)) return@mapNotNull null
            parseSongObject(entryObj)
        }
    }

    /**
     * Parses OpenSubsonic `/rest/getLyricsBySongId` (prefers synced lyrics if multiple tracks exist).
     */
    fun parseLyricsBySongId(rawJson: String): OpenSubsonicLyricsPayload? {
        val resp = parseEnvelope(rawJson)
        val lyricsListObj = resp.optJSONObject("lyricsList") ?: return null
        val structured = optJsonObjects(lyricsListObj, "structuredLyrics")
        if (structured.isEmpty()) return null

        val parsed = structured.mapNotNull { item ->
            val lineObjects = optJsonObjects(item, "line")
            val lines = lineObjects.mapNotNull { lineObj ->
                val text = lineObj.optString("value", "")
                val startMs = if (lineObj.has("start") && !lineObj.isNull("start")) {
                    lineObj.optLong("start", -1L).takeIf { it >= 0L }
                } else {
                    null
                }
                if (text.isBlank() && startMs == null) null
                else OpenSubsonicStructuredLyricLine(startMs = startMs, text = text)
            }
            if (lines.isEmpty()) return@mapNotNull null
            val synced = item.optBoolean("synced", lines.any { it.startMs != null })
            OpenSubsonicLyricsPayload(
                synced = synced,
                lang = item.optString("lang", "").trim(),
                displayArtist = item.optString("displayArtist", "").trim(),
                displayTitle = item.optString("displayTitle", "").trim(),
                offsetMs = item.optLong("offset", 0L),
                lines = lines
            )
        }

        // Prefer synced structured lyrics over plain text if the server provides multiple entries
        return parsed.firstOrNull { it.synced } ?: parsed.firstOrNull()
    }

    /**
     * Parses classic Subsonic `/rest/getLyrics` plain-text lyrics fallback.
     */
    fun parseClassicLyrics(rawJson: String): OpenSubsonicLyricsPayload? {
        val resp = parseEnvelope(rawJson)
        val lyricsObj = resp.optJSONObject("lyrics") ?: return null
        val rawText = lyricsObj.optString("value", "").trim()
        if (rawText.isEmpty()) return null

        val lines = rawText
            .replace("\r\n", "\n")
            .split('\n')
            .map { OpenSubsonicStructuredLyricLine(startMs = null, text = it.trimEnd()) }
            .filter { it.text.isNotBlank() }

        if (lines.isEmpty()) return null
        return OpenSubsonicLyricsPayload(
            synced = false,
            displayArtist = lyricsObj.optString("artist", "").trim(),
            displayTitle = lyricsObj.optString("title", "").trim(),
            lines = lines
        )
    }

    internal fun parseSongObject(
        obj: JSONObject,
        fallbackAlbum: String = "",
        fallbackAlbumArtist: String = "",
        fallbackCoverArt: String = "",
        fallbackYear: Int = 0,
        fallbackGenre: String = ""
    ): OpenSubsonicSong? {
        val id = obj.optString("id", "").trim()
        if (id.isEmpty()) return null

        val title = obj.optString("title", "").trim().ifEmpty { "Untitled Track" }
        val artist = obj.optString("displayArtist", "").trim()
            .ifEmpty { obj.optString("artist", "").trim() }
            .ifEmpty { "Unknown Artist" }

        val albumArtist = obj.optString("displayAlbumArtist", "").trim()
            .ifEmpty {
                optJsonObjects(obj, "albumArtists")
                    .mapNotNull { it.optString("name", "").trim().takeIf { n -> n.isNotEmpty() } }
                    .joinToString(", ")
            }
            .ifEmpty { fallbackAlbumArtist }

        val album = obj.optString("album", "").trim()
            .ifEmpty { fallbackAlbum }
            .ifEmpty { "Unknown Album" }

        val composer = obj.optString("displayComposer", "").trim()
            .ifEmpty {
                optJsonObjects(obj, "contributors")
                    .filter { it.optString("role", "").equals("composer", ignoreCase = true) }
                    .mapNotNull { contrib ->
                        contrib.optJSONObject("artist")?.optString("name", "")?.trim()
                            ?.takeIf { it.isNotEmpty() }
                    }
                    .distinct()
                    .joinToString(", ")
            }

        val genre = obj.optString("genre", "").trim()
            .ifEmpty {
                optJsonObjects(obj, "genres")
                    .mapNotNull { it.optString("name", "").trim().takeIf { g -> g.isNotEmpty() } }
                    .firstOrNull().orEmpty()
            }
            .ifEmpty { fallbackGenre }

        val durationSec = obj.optLong("duration", 0L).coerceAtLeast(0L)
        val sizeBytes = obj.optLong("size", 0L).coerceAtLeast(0L)
        val year = obj.optInt("year", 0).takeIf { it > 0 } ?: fallbackYear
        val trackNum = obj.optInt("track", 0).coerceAtLeast(0)
        val discNum = obj.optInt("discNumber", 0).coerceAtLeast(0)
        val bitRate = obj.optInt("bitRate", 0).coerceAtLeast(0)
        val bitDepth = obj.optInt("bitDepth", 0).coerceAtLeast(0)
        val sampleRate = obj.optInt("samplingRate", 0).coerceAtLeast(0)
        val channelCount = obj.optInt("channelCount", 0).coerceAtLeast(0)
        val coverArtId = obj.optString("coverArt", "").trim().ifEmpty { fallbackCoverArt }
        val suffix = obj.optString("suffix", "").trim().lowercase()
        val contentType = obj.optString("contentType", "").trim()
        val path = obj.optString("path", "").trim()
        val isStarred = obj.has("starred") && !obj.isNull("starred") &&
            obj.optString("starred", "").isNotBlank()
        val replayGain = parseReplayGain(obj.optJSONObject("replayGain"))
        val neonForensics = parseNeonForensics(obj.optJSONObject("neonForensics"))

        return OpenSubsonicSong(
            id = id,
            title = title,
            album = album,
            artist = artist,
            albumArtist = albumArtist,
            composer = composer,
            genre = genre,
            year = year,
            trackNumber = trackNum,
            discNumber = discNum,
            durationMs = durationSec * 1000L,
            sizeBytes = sizeBytes,
            suffix = suffix,
            contentType = contentType,
            bitRateKbps = bitRate,
            bitDepth = bitDepth,
            sampleRateHz = sampleRate,
            channelCount = channelCount,
            coverArtId = coverArtId,
            path = path,
            isStarred = isStarred,
            replayGain = replayGain,
            neonForensics = neonForensics
        )
    }

    private fun parseReplayGain(obj: JSONObject?): OpenSubsonicReplayGain? {
        if (obj == null) return null
        val rg = OpenSubsonicReplayGain(
            trackGain = optFiniteDouble(obj, "trackGain"),
            trackPeak = optFiniteDouble(obj, "trackPeak"),
            albumGain = optFiniteDouble(obj, "albumGain"),
            albumPeak = optFiniteDouble(obj, "albumPeak")
        )
        return if (rg.hasAnyValue) rg else null
    }

    private fun parseNeonForensics(obj: JSONObject?): NeonForensicsMetadata? {
        if (obj == null) return null
        val forensics = NeonForensicsMetadata(
            masteringGrade = optNonBlankString(obj, "masteringGrade"),
            drScore = optFiniteDouble(obj, "drScore"),
            lufs = optFiniteDouble(obj, "lufs"),
            truePeakDbtp = optFiniteDouble(obj, "truePeakDbtp"),
            transcodeVerdict = optNonBlankString(obj, "transcodeVerdict"),
            authenticityBadge = optNonBlankString(obj, "authenticityBadge"),
            nyquistKhz = optFiniteDouble(obj, "nyquistKhz"),
            qualityBadge = optNonBlankString(obj, "qualityBadge")
        )
        return if (forensics.hasAnyValue) forensics else null
    }

    private fun optFiniteDouble(obj: JSONObject, key: String): Double? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.opt(key) ?: return null
        val parsed = when (raw) {
            is Number -> raw.toDouble()
            is String -> raw.trim().toDoubleOrNull()
            else -> null
        } ?: return null
        return parsed.takeIf { it.isFinite() }
    }

    private fun optNonBlankString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.optString(key, "").trim().takeIf { it.isNotEmpty() }
    }

    private fun optJsonObjects(parent: JSONObject, key: String): List<JSONObject> {
        val raw = parent.opt(key) ?: return emptyList()
        return when (raw) {
            is JSONArray -> buildList(raw.length()) {
                for (i in 0 until raw.length()) {
                    raw.optJSONObject(i)?.let { add(it) }
                }
            }
            is JSONObject -> listOf(raw)
            else -> emptyList()
        }
    }

    private fun formatSubsonicError(code: Int?, serverMessage: String): String {
        val hint = when (code) {
            40 -> "Wrong username or password."
            41 -> "Token authentication not supported by this server — try Legacy Password mode."
            44 -> "Invalid or unauthorized API key."
            50 -> "Account does not have permission for this action."
            70 -> "Requested media item was not found on the server."
            else -> null
        }
        return when {
            hint != null && serverMessage.isNotBlank() -> "$hint ($serverMessage)"
            hint != null -> hint
            serverMessage.isNotBlank() -> "Server error${code?.let { " ($it)" } ?: ""}: $serverMessage"
            else -> "OpenSubsonic server returned an error${code?.let { " (code $it)" } ?: ""}."
        }
    }
}
