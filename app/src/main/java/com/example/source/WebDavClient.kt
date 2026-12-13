package com.example.source

import android.util.Log
import com.example.audio.AudioHeaderParser
import com.example.data.local.MediaSourceEntity
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.repo.PureBitRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.net.URLDecoder

data class WebDavItem(
    val href: String,
    val absoluteUrl: String,
    val name: String,
    val isDirectory: Boolean,
    val contentLength: Long = 0L,
    val contentType: String = ""
)

class WebDavClient(
    private val okHttpClient: OkHttpClient,
    private val repository: PureBitRepository
) {
    private val propfindBody = """
        <?xml version="1.0" encoding="utf-8" ?>
        <D:propfind xmlns:D="DAV:">
            <D:prop>
                <D:displayname/>
                <D:resourcetype/>
                <D:getcontentlength/>
                <D:getcontenttype/>
            </D:prop>
        </D:propfind>
    """.trimIndent()

    fun buildBasicAuthHeader(username: String, password: String): String {
        return Credentials.basic(username, password)
    }

    suspend fun testConnection(
        baseUrl: String,
        username: String,
        password: String
    ): Result<List<WebDavItem>> {
        val normalized = normalizeUrl(baseUrl)
        val authHeader = if (username.isNotBlank() || password.isNotBlank()) {
            buildBasicAuthHeader(username, password)
        } else {
            null
        }
        return listDirectory(normalized, authHeader)
    }

    suspend fun listDirectory(
        directoryUrl: String,
        authHeader: String? = null
    ): Result<List<WebDavItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUrl = normalizeUrl(directoryUrl)
            val parsedBase = cleanUrl.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Invalid WebDAV URL: $directoryUrl")

            val reqBuilder = Request.Builder()
                .url(parsedBase)
                .method(
                    "PROPFIND",
                    propfindBody.toRequestBody("application/xml; charset=utf-8".toMediaType())
                )
                .header("Depth", "1")

            val effectiveAuth = authHeader ?: repository.preferences.getCachedAuthHeaderForUrl(cleanUrl)
            if (!effectiveAuth.isNullOrBlank()) {
                reqBuilder.header("Authorization", effectiveAuth)
            }

            okHttpClient.newCall(reqBuilder.build()).execute().use { response ->
                if (response.code !in 200..299 && response.code != 207) {
                    throw IllegalStateException("WebDAV server returned HTTP ${response.code} (${response.message})")
                }
                val xml = response.body?.string().orEmpty()
                parsePropfindXml(xml, cleanUrl)
            }
        }
    }

    suspend fun saveAndIndexWebDavSource(
        name: String,
        baseUrl: String,
        username: String,
        password: String,
        onProgress: (ScanProgress) -> Unit = {}
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = normalizeUrl(baseUrl)
            val sourceId = "webdav_" + LocalFolderScanner.sha256(normalized).take(16)
            val authHeader = if (username.isNotBlank() || password.isNotBlank()) {
                buildBasicAuthHeader(username, password)
            } else {
                null
            }

            if (authHeader != null) {
                repository.preferences.saveAuthHeaderForBaseUrl(normalized, authHeader)
            }

            val source = MediaSourceEntity(
                id = sourceId,
                type = SourceType.WEBDAV,
                name = name.trim().ifBlank { normalized.toHttpUrlOrNull()?.host ?: "WebDAV Server" },
                rootUri = normalized,
                username = username.ifBlank { null },
                lastScannedAt = System.currentTimeMillis()
            )
            repository.upsertSource(source)
            indexExistingSource(source, authHeader, onProgress).getOrThrow()
        }
    }

    suspend fun indexExistingSource(
        source: MediaSourceEntity,
        explicitAuthHeader: String? = null,
        onProgress: (ScanProgress) -> Unit = {}
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val authHeader = explicitAuthHeader
                ?: repository.preferences.getCachedAuthHeaderForUrl(source.rootUri)
            val discovered = mutableListOf<TrackEntity>()
            val keepIds = mutableListOf<String>()

            suspend fun crawl(url: String, parentFolder: String, grandParentFolder: String, depth: Int) {
                if (depth > 4) return
                val items = listDirectory(url, authHeader).getOrThrow()
                for (item in items) {
                    if (item.isDirectory) {
                        crawl(item.absoluteUrl, item.name, parentFolder, depth + 1)
                    } else if (AudioHeaderParser.isAudioFileName(item.name)) {
                        onProgress(
                            ScanProgress(
                                isScanning = true,
                                sourceName = source.name,
                                scannedFiles = discovered.size,
                                currentFileName = item.name
                            )
                        )
                        val track = buildCloudTrack(
                            source = source,
                            item = item,
                            albumHint = parentFolder,
                            artistHint = grandParentFolder,
                            authHeader = authHeader
                        )
                        discovered.add(track)
                        keepIds.add(track.id)
                    }
                }
            }

            crawl(source.rootUri, source.name, "", 0)

            val preserved = discovered.map { track ->
                val prior = repository.getTrackWithDownload(track.id)?.track
                if (prior != null) track.copy(isFavorite = prior.isFavorite, addedAt = prior.addedAt) else track
            }

            if (preserved.isNotEmpty()) {
                repository.upsertTracks(preserved)
            }
            repository.pruneMissingSourceTracks(source.id, keepIds)
            repository.updateSourceScanStats(
                sourceId = source.id,
                timestamp = System.currentTimeMillis(),
                trackCount = preserved.size
            )
            onProgress(ScanProgress(isScanning = false))
            preserved.size
        }.onFailure {
            onProgress(ScanProgress(isScanning = false))
            Log.e("WebDavClient", "WebDAV indexing failed for ${source.name}", it)
        }
    }

    private fun buildCloudTrack(
        source: MediaSourceEntity,
        item: WebDavItem,
        albumHint: String,
        artistHint: String,
        authHeader: String?
    ): TrackEntity {
        val trackId = LocalFolderScanner.sha256("${source.id}|${item.absoluteUrl}").take(24)

        // Probe first 128 bytes via HTTP Range request to read exact FLAC/WAV bit depth & sample rate
        val probedHeader = probeRemoteAudioHeader(item.absoluteUrl, item.name, item.contentLength, authHeader)

        val cleanedTitle = LocalFolderScanner.cleanTitleFromFileName(item.name)
        val trackNum = LocalFolderScanner.parseLeadingTrackNumber(item.name)
        val parsedArtist = artistHint.ifBlank { source.name }
        val parsedAlbum = albumHint.ifBlank { source.name }

        return TrackEntity(
            id = trackId,
            sourceId = source.id,
            sourceType = TrackOrigin.CLOUD,
            streamUri = item.absoluteUrl,
            relativePath = item.href,
            title = cleanedTitle,
            artist = parsedArtist,
            album = parsedAlbum,
            trackNumber = trackNum,
            durationMs = probedHeader.durationMs,
            codec = probedHeader.codec,
            sampleRateHz = probedHeader.sampleRateHz,
            bitDepth = probedHeader.bitDepth,
            bitrateKbps = probedHeader.bitrateKbps,
            channels = probedHeader.channels,
            fileSizeBytes = item.contentLength,
            isLossless = probedHeader.isLossless,
            isHiRes = probedHeader.isHiRes
        )
    }

    fun probeRemoteAudioHeader(
        url: String,
        fileName: String,
        contentLength: Long,
        authHeader: String?
    ): com.example.audio.ParsedAudioHeader {
        val (inferredCodec, inferredLossless) = AudioHeaderParser.inferCodecFromExtension(fileName)
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-127")
                .apply {
                    if (!authHeader.isNullOrBlank()) header("Authorization", authHeader)
                }
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful || resp.code == 206) {
                    val bodyStream = resp.body?.byteStream()
                    if (bodyStream != null) {
                        return@use AudioHeaderParser.parseStreamHeader(bodyStream, fileName, contentLength)
                    }
                }
                com.example.audio.ParsedAudioHeader(codec = inferredCodec, isLossless = inferredLossless)
            }
        }.getOrElse {
            com.example.audio.ParsedAudioHeader(codec = inferredCodec, isLossless = inferredLossless)
        }
    }

    private fun parsePropfindXml(xml: String, requestUrl: String): List<WebDavItem> {
        val results = mutableListOf<WebDavItem>()
        val baseHttpUrl = requestUrl.toHttpUrlOrNull() ?: return emptyList()
        val requestPathNorm = baseHttpUrl.encodedPath.trimEnd('/')

        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
        val parser = factory.newPullParser()
        parser.setInput(StringReader(xml))

        var inResponse = false
        var currentHref = ""
        var currentDisplayName = ""
        var currentLength = 0L
        var currentContentType = ""
        var currentIsDir = false
        var currentTag = ""

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val tagName = parser.name.lowercase()
                    currentTag = tagName
                    when (tagName) {
                        "response" -> {
                            inResponse = true
                            currentHref = ""
                            currentDisplayName = ""
                            currentLength = 0L
                            currentContentType = ""
                            currentIsDir = false
                        }
                        "collection" -> if (inResponse) currentIsDir = true
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inResponse) {
                        val text = parser.text.trim()
                        if (text.isNotEmpty()) {
                            when (currentTag) {
                                "href" -> currentHref = text
                                "displayname" -> currentDisplayName = text
                                "getcontentlength" -> currentLength = text.toLongOrNull() ?: 0L
                                "getcontenttype" -> currentContentType = text
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name.lowercase() == "response" && inResponse) {
                        inResponse = false
                        if (currentHref.isNotBlank()) {
                            val resolvedUrl = baseHttpUrl.resolve(currentHref)
                            if (resolvedUrl != null) {
                                val resolvedPathNorm = resolvedUrl.encodedPath.trimEnd('/')
                                // Skip self entry representing the queried directory itself
                                if (resolvedPathNorm != requestPathNorm) {
                                    val decodedName = currentDisplayName.ifBlank {
                                        val seg = resolvedUrl.encodedPathSegments
                                            .lastOrNull { it.isNotBlank() }.orEmpty()
                                        runCatching { URLDecoder.decode(seg, "UTF-8") }.getOrDefault(seg)
                                    }
                                    if (decodedName.isNotBlank()) {
                                        results.add(
                                            WebDavItem(
                                                href = currentHref,
                                                absoluteUrl = resolvedUrl.toString(),
                                                name = decodedName,
                                                isDirectory = currentIsDir || currentHref.endsWith("/"),
                                                contentLength = currentLength,
                                                contentType = currentContentType
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }
                    currentTag = ""
                }
            }
            eventType = parser.next()
        }
        return results.sortedWith(compareByDescending<WebDavItem> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    private fun normalizeUrl(url: String): String {
        val trimmed = url.trim()
        val withScheme = if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            trimmed
        } else {
            "https://$trimmed"
        }
        return if (withScheme.endsWith("/")) withScheme else "$withScheme/"
    }
}
