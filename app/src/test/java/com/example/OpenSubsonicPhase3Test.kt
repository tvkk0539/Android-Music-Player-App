package com.example

import com.example.data.local.MediaSourceEntity
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import com.example.source.opensubsonic.OpenSubsonicDownloadResolver
import com.example.ui.screens.LibrarySourceFilter
import com.example.ui.screens.buildLibrarySourceFilterOptions
import com.example.ui.screens.deriveAlbumsFromTracks
import com.example.ui.screens.deriveArtistsFromTracks
import com.example.ui.screens.filterTracksBySource
import com.example.ui.screens.isSourceFilterStillValid
import com.example.ui.screens.resolveTrackOriginLabel
import com.example.ui.screens.sanitizeTrackDisplayLocation
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenSubsonicPhase3Test {

    private fun sampleTrack(
        id: String = "t1",
        sourceId: String = "opensubsonic_home",
        sourceType: String = TrackOrigin.CLOUD,
        streamUri: String = "https://music.example.com/navidrome/rest/stream?id=song-42&format=raw",
        relativePath: String = "Miles Davis/Kind of Blue/01 So What.flac",
        title: String = "So What",
        artist: String = "Miles Davis",
        album: String = "Kind of Blue",
        codec: String = "FLAC",
        bitDepth: Int = 24,
        sampleRateHz: Int = 96_000,
        isLossless: Boolean = true,
        isHiRes: Boolean = true
    ): TrackEntity = TrackEntity(
        id = id,
        sourceId = sourceId,
        sourceType = sourceType,
        streamUri = streamUri,
        relativePath = relativePath,
        title = title,
        artist = artist,
        album = album,
        codec = codec,
        bitDepth = bitDepth,
        sampleRateHz = sampleRateHz,
        isLossless = isLossless,
        isHiRes = isHiRes
    )

    @Test
    fun resolveDownloadCandidates_prefersDownloadEndpointWithRawStreamFallbackAndPreservesSubpath() {
        val track = sampleTrack()

        assertTrue(OpenSubsonicDownloadResolver.isOpenSubsonicTrack(track))
        val candidates = OpenSubsonicDownloadResolver.resolveDownloadCandidates(track)
        assertEquals(2, candidates.size)

        val primary = candidates[0].toHttpUrl()
        assertEquals(listOf("navidrome", "rest", "download"), primary.pathSegments)
        assertEquals("song-42", primary.queryParameter("id"))
        assertNull(primary.queryParameter("t"))
        assertNull(primary.queryParameter("p"))
        assertNull(primary.queryParameter("apiKey"))

        val fallback = candidates[1].toHttpUrl()
        assertEquals(listOf("navidrome", "rest", "stream"), fallback.pathSegments)
        assertEquals("song-42", fallback.queryParameter("id"))
        assertEquals("raw", fallback.queryParameter("format"))
        assertNull(fallback.queryParameter("t"))
    }

    @Test
    fun ensureRawPlaybackStreamUrl_enforcesFormatRawAndLeavesWebDavUntouched() {
        val legacySubsonic = sampleTrack(
            streamUri = "https://music.example.com/rest/stream?id=abc99&u=alice&t=deadbeef&s=123456"
        )
        val rawUrl = OpenSubsonicDownloadResolver.ensureRawPlaybackStreamUrl(legacySubsonic).toHttpUrl()
        assertEquals(listOf("rest", "stream"), rawUrl.pathSegments)
        assertEquals("abc99", rawUrl.queryParameter("id"))
        assertEquals("raw", rawUrl.queryParameter("format"))
        assertNull(rawUrl.queryParameter("u"))
        assertNull(rawUrl.queryParameter("t"))
        assertNull(rawUrl.queryParameter("s"))

        val webDavTrack = sampleTrack(
            sourceId = "webdav_nas",
            streamUri = "https://nas.local/webdav/01%20Track.flac"
        )
        assertFalse(OpenSubsonicDownloadResolver.isOpenSubsonicTrack(webDavTrack))
        assertEquals(
            "https://nas.local/webdav/01%20Track.flac",
            OpenSubsonicDownloadResolver.ensureRawPlaybackStreamUrl(webDavTrack)
        )
        assertEquals(
            listOf("https://nas.local/webdav/01%20Track.flac"),
            OpenSubsonicDownloadResolver.resolveDownloadCandidates(webDavTrack)
        )
    }

    @Test
    fun isSubsonicErrorContentType_detectsJsonXmlHtmlAndAllowsAudioStreams() {
        assertTrue(OpenSubsonicDownloadResolver.isSubsonicErrorContentType("application/json; charset=utf-8"))
        assertTrue(OpenSubsonicDownloadResolver.isSubsonicErrorContentType("application/xml"))
        assertTrue(OpenSubsonicDownloadResolver.isSubsonicErrorContentType("text/xml; charset=UTF-8"))
        assertTrue(OpenSubsonicDownloadResolver.isSubsonicErrorContentType("text/html"))

        assertFalse(OpenSubsonicDownloadResolver.isSubsonicErrorContentType("audio/flac"))
        assertFalse(OpenSubsonicDownloadResolver.isSubsonicErrorContentType("audio/x-wav"))
        assertFalse(OpenSubsonicDownloadResolver.isSubsonicErrorContentType("application/octet-stream"))
        assertFalse(OpenSubsonicDownloadResolver.isSubsonicErrorContentType(null))
    }

    @Test
    fun resolveSafeFileExtension_allowlistsLosslessFormatsAndBlocksTraversalOrUnsafeExtensions() {
        val flacTrack = sampleTrack(relativePath = "Artist/Album/01.FLAC")
        assertEquals("flac", OpenSubsonicDownloadResolver.resolveSafeFileExtension(flacTrack))

        val dispositionTrack = sampleTrack(relativePath = "", codec = "AUDIO")
        assertEquals(
            "wav",
            OpenSubsonicDownloadResolver.resolveSafeFileExtension(
                track = dispositionTrack,
                contentDispositionHeader = "attachment; filename=\"02 Master Take.wav\""
            )
        )

        val contentTypeTrack = sampleTrack(relativePath = "", codec = "AUDIO")
        assertEquals(
            "aiff",
            OpenSubsonicDownloadResolver.resolveSafeFileExtension(
                track = contentTypeTrack,
                contentTypeHeader = "audio/aiff; charset=binary"
            )
        )

        val maliciousTrack = sampleTrack(relativePath = "../../etc/passwd.sh", codec = "UNKNOWN")
        assertEquals(
            "audio",
            OpenSubsonicDownloadResolver.resolveSafeFileExtension(
                track = maliciousTrack,
                contentDispositionHeader = "attachment; filename=\"../../evil.exe\"",
                contentTypeHeader = "application/x-executable"
            )
        )
    }

    @Test
    fun librarySourceFilter_buildsOptionsFiltersTracksAndDerivesAlbumsAndArtists() {
        val localSource = MediaSourceEntity(
            id = "local_1",
            type = SourceType.LOCAL_FOLDER,
            name = "Internal FLAC",
            rootUri = "content://tree/local"
        )
        val navidrome = MediaSourceEntity(
            id = "opensubsonic_navi",
            type = SourceType.OPENSUBSONIC,
            name = "Home Navidrome",
            rootUri = "https://music.example.com"
        )
        val webdav = MediaSourceEntity(
            id = "webdav_nas",
            type = SourceType.WEBDAV,
            name = "Studio NAS",
            rootUri = "https://nas.example.com/webdav"
        )

        // Single local folder -> uncluttered (empty filter strip)
        assertTrue(buildLibrarySourceFilterOptions(listOf(localSource)).isEmpty())

        // Mixed local + OpenSubsonic + WebDAV -> All, Local, OpenSubsonic, WebDAV
        val options = buildLibrarySourceFilterOptions(listOf(webdav, localSource, navidrome))
        assertEquals(4, options.size)
        assertEquals(LibrarySourceFilter.AllSources, options[0])
        assertEquals(LibrarySourceFilter.LocalOnly, options[1])
        assertEquals("opensubsonic_navi", (options[2] as LibrarySourceFilter.SpecificSource).sourceId)
        assertEquals("webdav_nas", (options[3] as LibrarySourceFilter.SpecificSource).sourceId)

        // Validation detects deleted server
        val naviFilter = options[2]
        assertTrue(isSourceFilterStillValid(naviFilter, options))
        assertFalse(isSourceFilterStillValid(naviFilter, buildLibrarySourceFilterOptions(listOf(localSource, webdav))))

        val localTrack = TrackWithDownload(
            track = sampleTrack(
                id = "loc_1",
                sourceId = "local_1",
                sourceType = TrackOrigin.LOCAL,
                streamUri = "content://doc/1",
                artist = "Bill Evans",
                album = "Waltz for Debby",
                title = "My Foolish Heart"
            ),
            download = null
        )
        val subsonicTrack1 = TrackWithDownload(
            track = sampleTrack(
                id = "sub_1",
                sourceId = "opensubsonic_navi",
                artist = "Miles Davis",
                album = "Kind of Blue",
                title = "So What"
            ),
            download = null
        )
        val subsonicTrack2 = TrackWithDownload(
            track = sampleTrack(
                id = "sub_2",
                sourceId = "opensubsonic_navi",
                artist = "Miles Davis",
                album = "In a Silent Way",
                title = "Shhh/Peaceful"
            ),
            download = null
        )
        val all = listOf(localTrack, subsonicTrack1, subsonicTrack2)

        assertEquals(1, filterTracksBySource(all, LibrarySourceFilter.LocalOnly).size)
        val subsonicOnly = filterTracksBySource(all, naviFilter)
        assertEquals(2, subsonicOnly.size)

        val scopedAlbums = deriveAlbumsFromTracks(subsonicOnly)
        assertEquals(listOf("In a Silent Way", "Kind of Blue"), scopedAlbums.map { it.album })

        val scopedArtists = deriveArtistsFromTracks(subsonicOnly)
        assertEquals(1, scopedArtists.size)
        assertEquals("Miles Davis", scopedArtists.first().artist)
        assertEquals(2, scopedArtists.first().albumCount)
        assertEquals(2, scopedArtists.first().trackCount)
    }

    @Test
    fun trackDetailsHelpers_labelOpenSubsonicAndRedactCredentials() {
        val navidrome = MediaSourceEntity(
            id = "opensubsonic_navi",
            type = SourceType.OPENSUBSONIC,
            name = "Home Navidrome",
            rootUri = "https://music.example.com/navidrome"
        )
        val subsonicTrack = sampleTrack(sourceId = "opensubsonic_navi")

        assertEquals(
            "OpenSubsonic Server (Home Navidrome)",
            resolveTrackOriginLabel(subsonicTrack, navidrome, isExternal = false)
        )
        assertEquals(
            "OpenSubsonic Server",
            resolveTrackOriginLabel(subsonicTrack, source = null, isExternal = false)
        )
        assertEquals(
            "External File (Open with PureBit)",
            resolveTrackOriginLabel(subsonicTrack, navidrome, isExternal = true)
        )

        val leakedUrl = "https://music.example.com/rest/stream?id=42&u=alice&t=secretToken&s=salt99&apiKey=k123&format=raw"
        val sanitized = sanitizeTrackDisplayLocation(leakedUrl)
        assertFalse(sanitized.contains("secretToken"))
        assertFalse(sanitized.contains("salt99"))
        assertFalse(sanitized.contains("k123"))
        assertTrue(sanitized.contains("id=42"))
        assertTrue(sanitized.contains("format=raw"))

        assertEquals(
            "Miles Davis/Kind of Blue/01 So What.flac",
            sanitizeTrackDisplayLocation("Miles Davis/Kind of Blue/01 So What.flac")
        )
    }
}
