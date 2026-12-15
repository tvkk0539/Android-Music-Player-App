package com.example

import com.example.audio.PlaybackService
import com.example.data.local.MediaSourceEntity
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.source.opensubsonic.NeonForensicsMetadata
import com.example.source.opensubsonic.OpenSubsonicDownloadResolver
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

    @Test
    fun `mapSongToTrackEntity classifies Apple E-AC-3 m4a as non-lossless E-AC-3 instead of ALAC`() {
        val eac3Song = OpenSubsonicSong(
            id = "4d34f285-0140-43b9-bbde-b8d55dbc99f4",
            title = "Dethadi Dethadi",
            album = "Dookudu (Original Motion Picture Soundtrack) [Apple · E-AC-3]",
            artist = "S.S. Thaman",
            contentType = "audio/mp4",
            suffix = "m4a",
            bitRateKbps = 810,
            bitDepth = 16,
            sampleRateHz = 48_000,
            channelCount = 2,
            path = "S.S. Thaman/Dookudu (Original Motion Picture Soundtrack) [Apple · E-AC-3]/1-01 Dethadi Dethadi.m4a",
            neonForensics = NeonForensicsMetadata(
                qualityBadge = "🔊 E-AC-3 (2-Channel Surround)"
            )
        )

        val entity = OpenSubsonicTrackMapper.mapSongToTrackEntity(
            source = testSource,
            song = eac3Song,
            prior = null,
            nowMs = 1_750_000_000_000L
        )

        assertEquals("E-AC-3", entity.codec)
        assertFalse(entity.isLossless)
        assertFalse(entity.isHiRes)
        assertEquals(48_000, entity.sampleRateHz)
        assertEquals(810, entity.bitrateKbps)
    }

    @Test
    fun `mapSongToTrackEntity keeps genuine Apple ALAC m4a lossless and avoids Atmos false positives`() {
        val alacSong = OpenSubsonicSong(
            id = "apple-alac-1",
            title = "One More Time",
            album = "Discovery [Apple · 24B/44.1kHz ALAC]",
            artist = "Daft Punk",
            contentType = "audio/mp4",
            suffix = "m4a",
            bitRateKbps = 1600,
            bitDepth = 24,
            sampleRateHz = 44_100,
            channelCount = 2,
            path = "Daft Punk/Discovery [Apple · 24B/44.1kHz ALAC]/01 One More Time.m4a"
        )
        val alacEntity = OpenSubsonicTrackMapper.mapSongToTrackEntity(
            source = testSource,
            song = alacSong
        )
        assertEquals("ALAC", alacEntity.codec)
        assertTrue(alacEntity.isLossless)
        assertTrue(alacEntity.isHiRes)

        // Word-boundary safety: album titled "Atmosphere" in ALAC/FLAC must not trigger Atmos E-AC-3
        val (atmosphereAlac, atmosphereAlacLossless) = OpenSubsonicTrackMapper.inferCodecAndLossless(
            suffix = "m4a",
            contentType = "audio/mp4",
            bitDepth = 16,
            bitRateKbps = 900,
            qualityHint = "Atmosphere"
        )
        assertEquals("ALAC", atmosphereAlac)
        assertTrue(atmosphereAlacLossless)

        // Explicit Dolby Atmos / AC-3 / AAC m4a tracks stay non-lossless
        val (atmosCodec, atmosLossless) = OpenSubsonicTrackMapper.inferCodecAndLossless(
            suffix = "m4a",
            contentType = "audio/mp4",
            bitDepth = 16,
            bitRateKbps = 768,
            qualityHint = "Midnights [Apple · Dolby Atmos]"
        )
        assertEquals("E-AC-3", atmosCodec)
        assertFalse(atmosLossless)

        val (ac3Codec, ac3Lossless) = OpenSubsonicTrackMapper.inferCodecAndLossless(
            suffix = "m4a",
            contentType = "audio/mp4",
            bitDepth = 16,
            bitRateKbps = 640,
            qualityHint = "Soundtrack [Apple · AC-3]"
        )
        assertEquals("AC-3", ac3Codec)
        assertFalse(ac3Lossless)

        val (explicitAac, explicitAacLossless) = OpenSubsonicTrackMapper.inferCodecAndLossless(
            suffix = "m4a",
            contentType = "audio/mp4",
            bitDepth = 16,
            bitRateKbps = 256,
            qualityHint = "Single [Apple · AAC]"
        )
        assertEquals("AAC", explicitAac)
        assertFalse(explicitAacLossless)
    }

    @Test
    fun `OpenSubsonicDownloadResolver resolves E-AC-3 and AC-3 to safe m4a extension`() {
        val eac3TrackNoExt = TrackEntity(
            id = "tr-eac3",
            sourceId = testSource.id,
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://music.studio.local:4533/navidrome/rest/stream?id=tr-eac3&format=raw",
            relativePath = "S.S. Thaman/Dookudu/01 Dethadi Dethadi",
            title = "Dethadi Dethadi",
            artist = "S.S. Thaman",
            album = "Dookudu [Apple · E-AC-3]",
            codec = "E-AC-3",
            isLossless = false,
            isHiRes = false
        )
        assertEquals("m4a", OpenSubsonicDownloadResolver.resolveSafeFileExtension(eac3TrackNoExt))
        assertEquals(
            "m4a",
            OpenSubsonicDownloadResolver.resolveSafeFileExtension(
                track = eac3TrackNoExt.copy(codec = "AC-3"),
                contentTypeHeader = "audio/ac3"
            )
        )
    }

    @Test
    fun `PlaybackService normalizes E-AC-3 and AC-3 MIME types and prevents lossless flip`() {
        assertEquals("E-AC-3", PlaybackService.normalizeMimeToCodec("audio/eac3"))
        assertEquals("E-AC-3", PlaybackService.normalizeMimeToCodec("audio/eac3-joc"))
        assertEquals("E-AC-3", PlaybackService.normalizeMimeToCodec("audio/ec-3"))
        assertEquals("AC-3", PlaybackService.normalizeMimeToCodec("audio/ac3"))
        assertEquals("FLAC", PlaybackService.normalizeMimeToCodec("audio/flac"))
        assertEquals("ALAC", PlaybackService.normalizeMimeToCodec("audio/alac"))

        assertFalse(PlaybackService.resolveLosslessFlag(existingIsLossless = true, displayCodec = "E-AC-3"))
        assertFalse(PlaybackService.resolveLosslessFlag(existingIsLossless = false, displayCodec = "EAC3"))
        assertFalse(PlaybackService.resolveLosslessFlag(existingIsLossless = true, displayCodec = "AC-3"))
        assertTrue(PlaybackService.resolveLosslessFlag(existingIsLossless = false, displayCodec = "FLAC"))
        assertTrue(PlaybackService.resolveLosslessFlag(existingIsLossless = false, displayCodec = "ALAC"))
    }
}
