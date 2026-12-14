package com.example

import com.example.data.local.MediaSourceEntity
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.source.opensubsonic.OpenSubsonicSong
import com.example.source.opensubsonic.OpenSubsonicTrackMapper
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenSubsonicSyncMapperTest {

    private val testSource = MediaSourceEntity(
        id = OpenSubsonicTrackMapper.sourceIdFor("https://music.studio.local:4533/navidrome"),
        type = SourceType.OPENSUBSONIC,
        name = "Studio Navidrome",
        rootUri = "https://music.studio.local:4533/navidrome",
        username = "audiophile"
    )

    @Test
    fun `sourceIdFor is deterministic across URL variations`() {
        val id1 = OpenSubsonicTrackMapper.sourceIdFor("https://music.example.com:4533/sub/")
        val id2 = OpenSubsonicTrackMapper.sourceIdFor("https://MUSIC.EXAMPLE.COM:4533/sub/rest/ping")
        val id3 = OpenSubsonicTrackMapper.sourceIdFor("https://other.example.com:4533/sub")

        assertTrue(id1.startsWith("opensubsonic_"))
        assertEquals(id1, id2)
        assertNotEquals(id1, id3)
    }

    @Test
    fun `mapSongToTrackEntity writes clean unsigned raw stream and artwork URLs with Hi-Res specs`() {
        val song = OpenSubsonicSong(
            id = "song-9001",
            title = "So What",
            album = "Kind of Blue",
            artist = "Miles Davis",
            albumArtist = "Miles Davis",
            composer = "Miles Davis",
            genre = "Jazz",
            year = 1959,
            trackNumber = 1,
            discNumber = 1,
            durationMs = 562_000L,
            sizeBytes = 198_000_000L,
            suffix = "flac",
            contentType = "audio/flac",
            bitRateKbps = 2819,
            bitDepth = 24,
            sampleRateHz = 96_000,
            channelCount = 2,
            coverArtId = "al-kind-of-blue",
            path = "Miles Davis/Kind of Blue/01 So What.flac"
        )

        val entity = OpenSubsonicTrackMapper.mapSongToTrackEntity(
            source = testSource,
            song = song,
            prior = null,
            nowMs = 1_700_000_000_000L
        )

        assertEquals(TrackOrigin.CLOUD, entity.sourceType)
        assertEquals(testSource.id, entity.sourceId)
        assertEquals("FLAC", entity.codec)
        assertTrue(entity.isLossless)
        assertTrue(entity.isHiRes)
        assertEquals(24, entity.bitDepth)
        assertEquals(96_000, entity.sampleRateHz)
        assertEquals("Miles Davis", entity.composer)
        assertEquals(1959, entity.year)

        // Unsigned raw stream URL: zero auth credentials persisted in SQLite
        val streamHttpUrl = entity.streamUri.toHttpUrl()
        assertEquals("/navidrome/rest/stream", streamHttpUrl.encodedPath)
        assertEquals("song-9001", streamHttpUrl.queryParameter("id"))
        assertEquals("raw", streamHttpUrl.queryParameter("format"))
        assertNull(streamHttpUrl.queryParameter("u"))
        assertNull(streamHttpUrl.queryParameter("t"))
        assertNull(streamHttpUrl.queryParameter("s"))
        assertNull(streamHttpUrl.queryParameter("p"))
        assertNull(streamHttpUrl.queryParameter("apiKey"))

        // Unsigned cover art URL
        val artHttpUrl = entity.artworkPath!!.toHttpUrl()
        assertEquals("/navidrome/rest/getCoverArt", artHttpUrl.encodedPath)
        assertEquals("al-kind-of-blue", artHttpUrl.queryParameter("id"))
        assertEquals("600", artHttpUrl.queryParameter("size"))
        assertNull(artHttpUrl.queryParameter("u"))
        assertNull(artHttpUrl.queryParameter("t"))
        assertNull(artHttpUrl.queryParameter("s"))
        assertNull(artHttpUrl.queryParameter("p"))
        assertNull(artHttpUrl.queryParameter("apiKey"))
    }

    @Test
    fun `mapSongToTrackEntity preserves local favorites, addedAt, and prior specs on rescan`() {
        val song = OpenSubsonicSong(
            id = "song-42",
            title = "Blue in Green",
            album = "Kind of Blue",
            artist = "Miles Davis",
            suffix = "flac",
            durationMs = 337_000L,
            sizeBytes = 42_000_000L,
            bitDepth = 0, // Classic Subsonic server omitted bitDepth
            sampleRateHz = 0,
            discNumber = 0,
            coverArtId = ""
        )
        val prior = TrackEntity(
            id = OpenSubsonicTrackMapper.trackIdFor(testSource.id, "song-42"),
            sourceId = testSource.id,
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://music.studio.local:4533/navidrome/rest/stream?id=song-42&format=raw",
            title = "Blue in Green",
            artist = "Miles Davis",
            album = "Kind of Blue",
            bitDepth = 16,
            sampleRateHz = 44_100,
            isLossless = true,
            isHiRes = false,
            isFavorite = true,
            addedAt = 1_600_000_000_000L
        )

        val updated = OpenSubsonicTrackMapper.mapSongToTrackEntity(
            source = testSource,
            song = song,
            prior = prior,
            nowMs = 1_750_000_000_000L
        )

        assertTrue(updated.isFavorite)
        assertEquals(1_600_000_000_000L, updated.addedAt)
        assertEquals(16, updated.bitDepth)
        assertEquals(44_100, updated.sampleRateHz)
        assertEquals(1, updated.discNumber)
        assertTrue(updated.isLossless)
        assertFalse(updated.isHiRes)
        assertNull(updated.artworkPath)
        assertTrue(updated.bitrateKbps > 0)
    }

    @Test
    fun `inferCodecAndLossless distinguishes ALAC m4a from lossy AAC m4a`() {
        val (alacCodec, alacLossless) = OpenSubsonicTrackMapper.inferCodecAndLossless(
            suffix = "m4a",
            contentType = "audio/mp4",
            bitDepth = 24,
            bitRateKbps = 1120
        )
        assertEquals("ALAC", alacCodec)
        assertTrue(alacLossless)

        val (aacCodec, aacLossless) = OpenSubsonicTrackMapper.inferCodecAndLossless(
            suffix = "m4a",
            contentType = "audio/mp4",
            bitDepth = 0,
            bitRateKbps = 256
        )
        assertEquals("M4A", aacCodec)
        assertFalse(aacLossless)
    }
}
