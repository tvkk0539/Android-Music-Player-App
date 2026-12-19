package com.example.source.opensubsonic

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Universal, server-agnostic OpenSubsonic & Subsonic 1.16.1 REST client.
 *
 * All network and JSON parsing operations execute strictly on [Dispatchers.IO].
 * Supports Navidrome, Gonic, Airsonic-Advanced, LMS, Ampache, Funkwhale,
 * Jellyfin Subsonic plugins, and custom self-hosted servers.
 */
class OpenSubsonicClient(
    private val okHttpClient: OkHttpClient
) {

    /**
     * Verifies server reachability & credentials via `/rest/ping`, then probes
     * `/rest/getOpenSubsonicExtensions` (gracefully ignoring 404/unsupported on classic servers).
     */
    suspend fun pingAndProbe(credentials: OpenSubsonicCredentials): OpenSubsonicServerInfo =
        withContext(Dispatchers.IO) {
            val normalizedBase = OpenSubsonicAuthSigner.normalizeBaseUrl(credentials.baseUrl)
            val normalizedCreds = credentials.copy(baseUrl = normalizedBase)

            val pingBody = executeJsonGet(normalizedCreds, endpoint = "ping")
            val baseInfo = OpenSubsonicJsonParser.parsePing(normalizedBase, pingBody)

            val extensions = runCatching {
                val extBody = executeJsonGet(normalizedCreds, endpoint = "getOpenSubsonicExtensions")
                OpenSubsonicJsonParser.parseExtensions(extBody)
            }.getOrDefault(emptyList())

            baseInfo.copy(
                isOpenSubsonic = baseInfo.isOpenSubsonic || extensions.isNotEmpty(),
                extensions = extensions
            )
        }

    /**
     * Resolves an optional private Discovery JSON URL (e.g. a GitHub Gist returning
     * `{"web_url": "https://..."}`) via a plain unauthenticated GET with a strict 64 KB cap.
     * Never attaches OpenSubsonic credentials or tokens to the discovery host.
     */
    suspend fun resolveDiscoveryWebUrl(discoveryUrl: String): String = withContext(Dispatchers.IO) {
        val validatedUrl = try {
            OpenSubsonicAuthSigner.validateDiscoveryUrl(discoveryUrl)
        } catch (e: IllegalArgumentException) {
            throw OpenSubsonicException(
                message = e.localizedMessage ?: "Invalid Discovery JSON URL.",
                cause = e
            )
        }

        val discoveryClient = okHttpClient.newBuilder()
            .callTimeout(10, TimeUnit.SECONDS)
            .build()

        val request = Request.Builder()
            .url(validatedUrl)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache")
            .get()
            .build()

        val bodyText = try {
            discoveryClient.newCall(request).execute().use { response ->
                val body = response.body
                if (!response.isSuccessful) {
                    throw OpenSubsonicException(
                        message = "Discovery URL returned HTTP ${response.code}."
                    )
                }
                val contentLength = body?.contentLength() ?: -1L
                if (contentLength > MAX_DISCOVERY_RESPONSE_BYTES) {
                    throw OpenSubsonicException(
                        message = "Discovery JSON response exceeded 64 KB safety limit."
                    )
                }
                body?.source()?.let { source ->
                    val limited = source.peek()
                    if (limited.request(MAX_DISCOVERY_RESPONSE_BYTES.toLong() + 1L)) {
                        throw OpenSubsonicException(
                            message = "Discovery JSON response exceeded 64 KB safety limit."
                        )
                    }
                    source.readUtf8()
                }.orEmpty()
            }
        } catch (e: OpenSubsonicException) {
            throw e
        } catch (e: IOException) {
            val safeError = OpenSubsonicAuthSigner.redactUrl(e.localizedMessage ?: "Network error")
            throw OpenSubsonicException(
                message = "Could not fetch Discovery JSON: $safeError",
                cause = e
            )
        }

        if (bodyText.isBlank()) {
            throw OpenSubsonicException(message = "Discovery URL returned an empty response.")
        }
        OpenSubsonicJsonParser.parseDiscoveryWebUrl(bodyText)
    }

    /**
     * Fetches the full audio catalog from an OpenSubsonic/Subsonic server.
     *
     * Strategy:
     * 1. Primary fast path: Paginated `/rest/getAlbumList2?type=alphabeticalByName` + `/rest/getAlbum`.
     * 2. Universal fallback: If the server returns 0 albums or lacks ID3 tag endpoints, falls back
     *    to folder-based `/rest/getIndexes` + bounded BFS traversal of `/rest/getMusicDirectory`.
     */
    suspend fun fetchAllCatalogSongs(
        credentials: OpenSubsonicCredentials,
        onProgress: (scannedAlbums: Int, scannedSongs: Int, currentLabel: String) -> Unit = { _, _, _ -> }
    ): List<OpenSubsonicSong> = withContext(Dispatchers.IO) {
        val normalizedCreds = credentials.copy(
            baseUrl = OpenSubsonicAuthSigner.normalizeBaseUrl(credentials.baseUrl)
        )

        val albumResult = runCatching {
            fetchViaAlbumList2(normalizedCreds, onProgress)
        }

        val albumSongs = albumResult.getOrNull()
        if (!albumSongs.isNullOrEmpty()) {
            return@withContext albumSongs
        }

        // Fallback to classic directory tree traversal for minimal/custom Subsonic servers
        val folderSongs = runCatching {
            fetchViaMusicDirectories(normalizedCreds, onProgress)
        }.getOrNull()

        if (!folderSongs.isNullOrEmpty()) {
            return@withContext folderSongs
        }

        // Propagate original albumList2 failure if both strategies returned nothing and albumList2 errored
        albumResult.exceptionOrNull()?.let { throw it }
        emptyList()
    }

    suspend fun fetchPlaylists(credentials: OpenSubsonicCredentials): List<OpenSubsonicPlaylistSummary> =
        withContext(Dispatchers.IO) {
            val normalizedCreds = credentials.copy(
                baseUrl = OpenSubsonicAuthSigner.normalizeBaseUrl(credentials.baseUrl)
            )
            val body = executeJsonGet(normalizedCreds, endpoint = "getPlaylists")
            OpenSubsonicJsonParser.parsePlaylists(body)
        }

    suspend fun fetchPlaylistSongs(
        credentials: OpenSubsonicCredentials,
        playlistId: String
    ): List<OpenSubsonicSong> = withContext(Dispatchers.IO) {
        val normalizedCreds = credentials.copy(
            baseUrl = OpenSubsonicAuthSigner.normalizeBaseUrl(credentials.baseUrl)
        )
        val body = executeJsonGet(
            credentials = normalizedCreds,
            endpoint = "getPlaylist",
            params = mapOf("id" to playlistId)
        )
        OpenSubsonicJsonParser.parsePlaylistSongs(body)
    }

    /**
     * Stars a song on the OpenSubsonic server via `/rest/star?id=<songId>`.
     * Validates the `subsonic-response` envelope so protocol errors fail cleanly.
     */
    suspend fun starSong(
        credentials: OpenSubsonicCredentials,
        songId: String
    ): Unit = withContext(Dispatchers.IO) {
        val cleanId = songId.trim()
        require(cleanId.isNotEmpty()) { "Song ID cannot be blank." }
        val normalizedCreds = credentials.copy(
            baseUrl = OpenSubsonicAuthSigner.normalizeBaseUrl(credentials.baseUrl)
        )
        val body = executeJsonGet(
            credentials = normalizedCreds,
            endpoint = "star",
            params = mapOf("id" to cleanId)
        )
        OpenSubsonicJsonParser.parseEnvelope(body)
    }

    /**
     * Unstars a song on the OpenSubsonic server via `/rest/unstar?id=<songId>`.
     * Validates the `subsonic-response` envelope so protocol errors fail cleanly.
     */
    suspend fun unstarSong(
        credentials: OpenSubsonicCredentials,
        songId: String
    ): Unit = withContext(Dispatchers.IO) {
        val cleanId = songId.trim()
        require(cleanId.isNotEmpty()) { "Song ID cannot be blank." }
        val normalizedCreds = credentials.copy(
            baseUrl = OpenSubsonicAuthSigner.normalizeBaseUrl(credentials.baseUrl)
        )
        val body = executeJsonGet(
            credentials = normalizedCreds,
            endpoint = "unstar",
            params = mapOf("id" to cleanId)
        )
        OpenSubsonicJsonParser.parseEnvelope(body)
    }

    /** Alias for [starSong] matching Subsonic REST naming. */
    suspend fun star(credentials: OpenSubsonicCredentials, songId: String) =
        starSong(credentials, songId)

    /** Alias for [unstarSong] matching Subsonic REST naming. */
    suspend fun unstar(credentials: OpenSubsonicCredentials, songId: String) =
        unstarSong(credentials, songId)

    /**
     * Submits a Now Playing ping (`submission = false`) or completed play scrobble (`submission = true`)
     * to `/rest/scrobble` per the OpenSubsonic / Subsonic 1.16.1 specification.
     *
     * When [timeMs] is positive, passes standard UTC epoch milliseconds via the `time` query param.
     * Validates the `subsonic-response` envelope so protocol errors fail cleanly with `subsonicCode`.
     */
    suspend fun scrobble(
        credentials: OpenSubsonicCredentials,
        songId: String,
        submission: Boolean = true,
        timeMs: Long? = null
    ): Unit = withContext(Dispatchers.IO) {
        val cleanId = songId.trim()
        require(cleanId.isNotEmpty()) { "Song ID cannot be blank." }
        val normalizedCreds = credentials.copy(
            baseUrl = OpenSubsonicAuthSigner.normalizeBaseUrl(credentials.baseUrl)
        )
        val params = buildMap {
            put("id", cleanId)
            put("submission", submission.toString())
            if (timeMs != null && timeMs > 0L) {
                put("time", timeMs.toString())
            }
        }
        val body = executeJsonGet(
            credentials = normalizedCreds,
            endpoint = "scrobble",
            params = params
        )
        OpenSubsonicJsonParser.parseEnvelope(body)
    }

    /**
     * Strictly on-demand server lyrics fetch (called only when user manually requests it
     * or explicitly opts in; never invoked automatically during sync or playback by default).
     *
     * Prefers OpenSubsonic `/rest/getLyricsBySongId` (structured synced lyrics) and gracefully
     * falls back to classic Subsonic `/rest/getLyrics` by artist/title if unavailable.
     */
    suspend fun fetchLyricsBySongId(
        credentials: OpenSubsonicCredentials,
        songId: String,
        artist: String = "",
        title: String = ""
    ): OpenSubsonicLyricsPayload? = withContext(Dispatchers.IO) {
        val normalizedCreds = credentials.copy(
            baseUrl = OpenSubsonicAuthSigner.normalizeBaseUrl(credentials.baseUrl)
        )

        if (songId.isNotBlank()) {
            val structured = runCatching {
                val body = executeJsonGet(
                    credentials = normalizedCreds,
                    endpoint = "getLyricsBySongId",
                    params = mapOf("id" to songId),
                    maxResponseBytes = MAX_LYRICS_RESPONSE_BYTES
                )
                OpenSubsonicJsonParser.parseLyricsBySongId(body)
            }.getOrNull()

            if (structured != null) return@withContext structured
        }

        if (artist.isNotBlank() || title.isNotBlank()) {
            val params = buildMap {
                if (artist.isNotBlank()) put("artist", artist)
                if (title.isNotBlank()) put("title", title)
            }
            return@withContext runCatching {
                val body = executeJsonGet(
                    credentials = normalizedCreds,
                    endpoint = "getLyrics",
                    params = params,
                    maxResponseBytes = MAX_LYRICS_RESPONSE_BYTES
                )
                OpenSubsonicJsonParser.parseClassicLyrics(body)
            }.getOrNull()
        }

        null
    }

    /**
     * Alias for [fetchLyricsBySongId] preserving compatibility with Phase 1 callers.
     */
    suspend fun fetchOptionalLyrics(
        credentials: OpenSubsonicCredentials,
        songId: String,
        artist: String = "",
        title: String = ""
    ): OpenSubsonicLyricsPayload? = fetchLyricsBySongId(
        credentials = credentials,
        songId = songId,
        artist = artist,
        title = title
    )

    private suspend fun fetchViaAlbumList2(
        credentials: OpenSubsonicCredentials,
        onProgress: (scannedAlbums: Int, scannedSongs: Int, currentLabel: String) -> Unit
    ): List<OpenSubsonicSong> {
        val albums = mutableListOf<OpenSubsonicAlbumSummary>()
        val seenAlbumIds = HashSet<String>()
        var offset = 0
        var pages = 0

        while (pages < MAX_ALBUM_PAGES) {
            val pageBody = executeJsonGet(
                credentials = credentials,
                endpoint = "getAlbumList2",
                params = mapOf(
                    "type" to "alphabeticalByName",
                    "size" to ALBUM_PAGE_SIZE.toString(),
                    "offset" to offset.toString()
                )
            )
            val pageAlbums = OpenSubsonicJsonParser.parseAlbumList2(pageBody)
            if (pageAlbums.isEmpty()) break

            var newCount = 0
            pageAlbums.forEach { album ->
                if (seenAlbumIds.add(album.id)) {
                    albums.add(album)
                    newCount++
                }
            }
            // Protect against broken custom servers ignoring `offset` and looping the same page
            if (newCount == 0 || pageAlbums.size < ALBUM_PAGE_SIZE) break

            offset += pageAlbums.size
            pages++
        }

        if (albums.isEmpty()) return emptyList()

        val semaphore = Semaphore(permits = ALBUM_FETCH_CONCURRENCY)
        val completedAlbums = AtomicInteger(0)
        val discoveredSongs = AtomicInteger(0)
        val progressLock = Any()

        // Bounded concurrency (max 4 in-flight /rest/getAlbum calls) on Dispatchers.IO.
        // awaitAll() preserves exact album index order regardless of network completion order.
        val perAlbumSongs: List<List<OpenSubsonicSong>> = coroutineScope {
            albums.map { album ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val albumBody = executeJsonGet(
                            credentials = credentials,
                            endpoint = "getAlbum",
                            params = mapOf("id" to album.id)
                        )
                        val songs = OpenSubsonicJsonParser.parseAlbumSongs(albumBody)
                        synchronized(progressLock) {
                            val done = completedAlbums.incrementAndGet()
                            val totalSongs = discoveredSongs.addAndGet(songs.size)
                            onProgress(done, totalSongs, album.name)
                        }
                        songs
                    }
                }
            }.awaitAll()
        }

        val allSongs = LinkedHashMap<String, OpenSubsonicSong>()
        perAlbumSongs.forEach { songs ->
            songs.forEach { song ->
                allSongs[song.id] = song
            }
        }
        return allSongs.values.toList()
    }

    private fun fetchViaMusicDirectories(
        credentials: OpenSubsonicCredentials,
        onProgress: (scannedAlbums: Int, scannedSongs: Int, currentLabel: String) -> Unit
    ): List<OpenSubsonicSong> {
        val indexesBody = executeJsonGet(credentials, endpoint = "getIndexes")
        val rootIds = OpenSubsonicJsonParser.parseIndexDirectoryIds(indexesBody)
        if (rootIds.isEmpty()) return emptyList()

        val queue = ArrayDeque(rootIds)
        val visitedDirs = HashSet<String>(rootIds)
        val allSongs = LinkedHashMap<String, OpenSubsonicSong>()
        var dirsScanned = 0

        while (queue.isNotEmpty() && dirsScanned < MAX_DIRECTORY_VISITS) {
            val dirId = queue.removeFirst()
            dirsScanned++

            val dirResult = runCatching {
                val body = executeJsonGet(
                    credentials = credentials,
                    endpoint = "getMusicDirectory",
                    params = mapOf("id" to dirId)
                )
                OpenSubsonicJsonParser.parseMusicDirectory(body)
            }.getOrNull() ?: continue

            dirResult.subDirectoryIds.forEach { subId ->
                if (visitedDirs.add(subId)) {
                    queue.addLast(subId)
                }
            }
            dirResult.songs.forEach { song ->
                allSongs[song.id] = song
            }
            val label = dirResult.songs.lastOrNull()?.album ?: "Directory $dirsScanned"
            onProgress(dirsScanned, allSongs.size, label)
        }

        return allSongs.values.toList()
    }

    private fun executeJsonGet(
        credentials: OpenSubsonicCredentials,
        endpoint: String,
        params: Map<String, String> = emptyMap(),
        maxResponseBytes: Int = MAX_JSON_RESPONSE_BYTES
    ): String {
        val unsignedUrl = OpenSubsonicAuthSigner.buildUnsignedEndpointUrl(
            baseUrl = credentials.baseUrl,
            endpoint = endpoint,
            params = params,
            includeJsonFormat = true
        )
        val signedUrl = OpenSubsonicAuthSigner.signUrl(unsignedUrl, credentials)
        val request = Request.Builder()
            .url(signedUrl)
            .header("Accept", "application/json")
            .get()
            .build()

        return try {
            okHttpClient.newCall(request).execute().use { response ->
                val body = response.body
                if (!response.isSuccessful) {
                    val safeUrl = OpenSubsonicAuthSigner.redactUrl(unsignedUrl.toString())
                    throw OpenSubsonicException(
                        message = "HTTP ${response.code} from $safeUrl"
                    )
                }
                val contentLength = body?.contentLength() ?: -1L
                if (contentLength > maxResponseBytes) {
                    throw OpenSubsonicException(
                        message = "Server response exceeded safety size limit."
                    )
                }
                val bodyText = body?.source()?.let { source ->
                    val limited = source.peek()
                    if (limited.request(maxResponseBytes.toLong() + 1L)) {
                        throw OpenSubsonicException(
                            message = "Server response exceeded safety size limit."
                        )
                    }
                    source.readUtf8()
                }.orEmpty()
                if (bodyText.isBlank()) {
                    throw OpenSubsonicException(message = "Empty response from OpenSubsonic server.")
                }
                bodyText
            }
        } catch (e: OpenSubsonicException) {
            throw e
        } catch (e: IOException) {
            val safeUrl = OpenSubsonicAuthSigner.redactUrl(unsignedUrl.toString())
            val safeDetail = OpenSubsonicAuthSigner.redactUrl(e.localizedMessage ?: "Network error")
            throw OpenSubsonicException(
                message = "Could not reach server ($safeUrl): $safeDetail",
                cause = e
            )
        }
    }

    companion object {
        internal const val ALBUM_FETCH_CONCURRENCY = 4
        private const val ALBUM_PAGE_SIZE = 500
        private const val MAX_ALBUM_PAGES = 100
        private const val MAX_DIRECTORY_VISITS = 4_000
        private const val MAX_JSON_RESPONSE_BYTES = 16 * 1024 * 1024 // 16 MB safety cap for large album lists
        private const val MAX_LYRICS_RESPONSE_BYTES = 2 * 1024 * 1024 // 2 MB safety cap for lyrics payloads
        private const val MAX_DISCOVERY_RESPONSE_BYTES = 64 * 1024 // 64 KB safety cap for Discovery JSON
    }
}
