package com.example

import com.example.source.opensubsonic.OpenSubsonicException
import com.example.source.opensubsonic.OpenSubsonicJsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenSubsonicParserTest {

    @Test
    fun parsePingAndExtensionsDetectsNavidromeOpenSubsonicCapabilities() {
        val pingJson = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "type": "navidrome",
                "serverVersion": "0.54.3",
                "openSubsonic": true
              }
            }
        """.trimIndent()
        val extJson = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "openSubsonic": true,
                "openSubsonicExtensions": [
                  { "name": "songLyrics", "versions": [1] },
                  { "name": "apiKeyAuthentication", "versions": [1] }
                ]
              }
            }
        """.trimIndent()

        val info = OpenSubsonicJsonParser.parsePing("https://music.example.com", pingJson)
            .copy(extensions = OpenSubsonicJsonParser.parseExtensions(extJson))

        assertTrue(info.isOpenSubsonic)
        assertEquals("navidrome", info.serverType)
        assertEquals("0.54.3", info.serverVersion)
        assertTrue(info.supportsStructuredLyrics)
        assertTrue(info.supportsApiKeyAuth)
    }

    @Test
    fun parseAlbumSongsExtractsRichAudiophileMetadataAndComposerContributors() {
        val albumJson = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "album": {
                  "id": "al-100",
                  "name": "Kind of Blue",
                  "artist": "Miles Davis",
                  "year": 1959,
                  "genre": "Jazz",
                  "coverArt": "al-100",
                  "song": [
                    {
                      "id": "tr-1",
                      "title": "So What",
                      "album": "Kind of Blue",
                      "artist": "Miles Davis",
                      "displayAlbumArtist": "Miles Davis Quintet",
                      "track": 1,
                      "discNumber": 1,
                      "year": 1959,
                      "duration": 562,
                      "size": 198423110,
                      "suffix": "FLAC",
                      "contentType": "audio/flac",
                      "bitRate": 2824,
                      "bitDepth": 24,
                      "samplingRate": 192000,
                      "channelCount": 2,
                      "coverArt": "mf-tr-1",
                      "path": "Miles Davis/Kind of Blue/01 So What.flac",
                      "contributors": [
                        { "role": "composer", "artist": { "id": "ar-1", "name": "Miles Davis" } },
                        { "role": "producer", "artist": { "id": "ar-2", "name": "Teo Macero" } }
                      ]
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val songs = OpenSubsonicJsonParser.parseAlbumSongs(albumJson)
        assertEquals(1, songs.size)
        val song = songs.first()
        assertEquals("tr-1", song.id)
        assertEquals("So What", song.title)
        assertEquals("Miles Davis Quintet", song.albumArtist)
        assertEquals("Miles Davis", song.composer)
        assertEquals(24, song.bitDepth)
        assertEquals(192000, song.sampleRateHz)
        assertEquals(2, song.channelCount)
        assertEquals(2824, song.bitRateKbps)
        assertEquals("flac", song.suffix)
        assertEquals(562_000L, song.durationMs)
        assertEquals("mf-tr-1", song.coverArtId)
        assertNull(song.neonForensics)
    }

    @Test
    fun parseAlbumSongsExtractsNeonForensicsQualityBadgeForAppleEac3() {
        val eac3Json = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "album": {
                  "id": "al-dookudu-eac3",
                  "name": "Dookudu (Original Motion Picture Soundtrack) [Apple · E-AC-3]",
                  "artist": "S.S. Thaman",
                  "song": [
                    {
                      "id": "4d34f285-0140-43b9-bbde-b8d55dbc99f4",
                      "title": "Dethadi Dethadi",
                      "album": "Dookudu (Original Motion Picture Soundtrack) [Apple · E-AC-3]",
                      "artist": "S.S. Thaman",
                      "contentType": "audio/mp4",
                      "suffix": "m4a",
                      "bitRate": 810,
                      "bitDepth": 16,
                      "samplingRate": 48000,
                      "channelCount": 2,
                      "path": "S.S. Thaman/Dookudu (Original Motion Picture Soundtrack) [Apple · E-AC-3]/1-01 Dethadi Dethadi.m4a",
                      "neonForensics": {
                        "qualityBadge": "🔊 E-AC-3 (2-Channel Surround)"
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val songs = OpenSubsonicJsonParser.parseAlbumSongs(eac3Json)
        assertEquals(1, songs.size)
        val song = songs.first()
        val forensics = song.neonForensics
        assertNotNull(forensics)
        assertTrue(forensics!!.hasAnyValue)
        assertEquals("🔊 E-AC-3 (2-Channel Surround)", forensics.qualityBadge)
        assertNull(forensics.masteringGrade)
        assertNull(forensics.drScore)
    }

    @Test
    fun parseAlbumSongsHandlesClassicSingleObjectSubsonicQuirk() {
        val singleObjJson = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "album": {
                  "id": "al-single",
                  "name": "Solo EP",
                  "artist": "Custom Artist",
                  "song": {
                    "id": "tr-solo",
                    "title": "Only Track",
                    "duration": 210,
                    "suffix": "wav"
                  }
                }
              }
            }
        """.trimIndent()

        val songs = OpenSubsonicJsonParser.parseAlbumSongs(singleObjJson)
        assertEquals(1, songs.size)
        assertEquals("Only Track", songs.first().title)
        assertEquals("Solo EP", songs.first().album)
        assertEquals("wav", songs.first().suffix)
    }

    @Test
    fun parseLyricsBySongIdPrefersSyncedLyricsOverPlainText() {
        val lyricsJson = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "lyricsList": {
                  "structuredLyrics": [
                    {
                      "synced": false,
                      "lang": "eng",
                      "line": [
                        { "value": "Plain line 1" }
                      ]
                    },
                    {
                      "synced": true,
                      "lang": "eng",
                      "offset": 100,
                      "line": [
                        { "start": 1200, "value": "First synced line" },
                        { "start": 4800, "value": "Second synced line" }
                      ]
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val payload = OpenSubsonicJsonParser.parseLyricsBySongId(lyricsJson)
        assertNotNull(payload)
        assertTrue(payload!!.synced)
        assertEquals(100L, payload.offsetMs)
        assertEquals(2, payload.lines.size)
        assertEquals(1200L, payload.lines[0].startMs)
        assertEquals("First synced line", payload.lines[0].text)
    }

    @Test
    fun parseEnvelopeThrowsFriendlyOpenSubsonicExceptionOnAuthError() {
        val errJson = """
            {
              "subsonic-response": {
                "status": "failed",
                "version": "1.16.1",
                "error": {
                  "code": 40,
                  "message": "Wrong username or password"
                }
              }
            }
        """.trimIndent()

        try {
            OpenSubsonicJsonParser.parseEnvelope(errJson)
            assertFalse("Expected OpenSubsonicException", true)
        } catch (ex: OpenSubsonicException) {
            assertEquals(40, ex.subsonicCode)
            assertTrue(ex.message.orEmpty().contains("Wrong username or password"))
        }
    }
}
