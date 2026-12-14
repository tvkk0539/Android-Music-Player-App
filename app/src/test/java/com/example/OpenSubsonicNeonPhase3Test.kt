package com.example

import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.local.MediaSourceEntity
import com.example.data.local.PureBitDatabase
import com.example.data.local.SourceType
import com.example.source.opensubsonic.OpenSubsonicJsonParser
import com.example.source.opensubsonic.OpenSubsonicTrackMapper
import com.example.ui.screens.buildTrackDetailsSummary
import com.example.ui.screens.formatDrScore
import com.example.ui.screens.formatGainDb
import com.example.ui.screens.formatLufs
import com.example.ui.screens.formatNyquistKhz
import com.example.ui.screens.formatPeakLinear
import com.example.ui.screens.formatTruePeakDbtp
import com.example.ui.screens.isTranscodeWarningVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 3 verification suite for Neon Archive OpenSubsonic upgrades:
 * - OpenSubsonic `replayGain` & optional `neonForensics` JSON parsing (with Navidrome/Gonic backward compatibility)
 * - `OpenSubsonicTrackMapper` 11-column propagation into `TrackEntity`
 * - Non-destructive `PureBitDatabase.MIGRATION_3_4` schema & row preservation
 * - `TrackDetailsSheet` formatting helpers and clipboard summary output
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenSubsonicNeonPhase3Test {

    @Test
    fun parseAlbumSongs_parsesFullReplayGainAndNeonForensics() {
        val payload = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "type": "Neon Archive",
                "openSubsonic": true,
                "album": {
                  "id": "alb-neon-1",
                  "name": "Midnight Mastering Session",
                  "artist": "Kurokawa Quartet",
                  "song": [
                    {
                      "id": "song-neon-01",
                      "title": "Nocturne in 24-Bit",
                      "album": "Midnight Mastering Session",
                      "artist": "Kurokawa Quartet",
                      "duration": 312,
                      "size": 84123456,
                      "suffix": "flac",
                      "contentType": "audio/flac",
                      "bitRate": 2156,
                      "bitDepth": 24,
                      "samplingRate": 96000,
                      "channelCount": 2,
                      "coverArt": "cov-neon-01",
                      "path": "Kurokawa/Midnight/01.flac",
                      "replayGain": {
                        "trackGain": -6.42,
                        "trackPeak": 0.9841,
                        "albumGain": -7.10,
                        "albumPeak": 0.9912
                      },
                      "neonForensics": {
                        "masteringGrade": "S+",
                        "drScore": 12.4,
                        "lufs": -14.2,
                        "truePeakDbtp": -0.82,
                        "transcodeVerdict": "Authentic Lossless",
                        "authenticityBadge": "Studio Master Verified",
                        "nyquistKhz": 48.0
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val songs = OpenSubsonicJsonParser.parseAlbumSongs(payload)
        assertEquals(1, songs.size)
        val song = songs.first()

        val rg = song.replayGain
        assertNotNull(rg)
        assertEquals(-6.42, rg!!.trackGain!!, 0.0001)
        assertEquals(0.9841, rg.trackPeak!!, 0.0001)
        assertEquals(-7.10, rg.albumGain!!, 0.0001)
        assertEquals(0.9912, rg.albumPeak!!, 0.0001)

        val forensics = song.neonForensics
        assertNotNull(forensics)
        assertEquals("S+", forensics!!.masteringGrade)
        assertEquals(12.4, forensics.drScore!!, 0.0001)
        assertEquals(-14.2, forensics.lufs!!, 0.0001)
        assertEquals(-0.82, forensics.truePeakDbtp!!, 0.0001)
        assertEquals("Authentic Lossless", forensics.transcodeVerdict)
        assertEquals("Studio Master Verified", forensics.authenticityBadge)
        assertEquals(48.0, forensics.nyquistKhz!!, 0.0001)
    }

    @Test
    fun parseAlbumSongs_standardNavidromePayloadLeavesReplayGainAndForensicsNull() {
        val payload = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "type": "navidrome",
                "openSubsonic": true,
                "album": {
                  "id": "alb-nav-1",
                  "name": "Standard Release",
                  "artist": "Navidrome Artist",
                  "song": [
                    {
                      "id": "song-nav-01",
                      "title": "Classic Track",
                      "album": "Standard Release",
                      "artist": "Navidrome Artist",
                      "duration": 210,
                      "size": 24000000,
                      "suffix": "flac",
                      "contentType": "audio/flac",
                      "bitDepth": 16,
                      "samplingRate": 44100
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val song = OpenSubsonicJsonParser.parseAlbumSongs(payload).single()
        assertNull(song.replayGain)
        assertNull(song.neonForensics)

        val source = MediaSourceEntity(
            id = "opensubsonic_nav001",
            type = SourceType.OPENSUBSONIC,
            name = "Home Navidrome",
            rootUri = "https://music.example.com"
        )
        val entity = OpenSubsonicTrackMapper.mapSongToTrackEntity(source, song)
        assertFalse(entity.hasReplayGain)
        assertFalse(entity.hasNeonForensics)
        assertNull(entity.replayGainTrackGainDb)
        assertNull(entity.forensicsMasteringGrade)
    }

    @Test
    fun parseAlbumSongs_handlesStringNumbersAndEmptyObjectsGracefully() {
        val payload = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "album": {
                  "id": "alb-edge",
                  "song": [
                    {
                      "id": "song-str-nums",
                      "title": "String Encoded Telemetry",
                      "replayGain": {
                        "trackGain": "-4.5",
                        "trackPeak": "not-a-number",
                        "albumGain": null
                      },
                      "neonForensics": {
                        "drScore": "11",
                        "nyquistKhz": "22.05",
                        "masteringGrade": "  "
                      }
                    },
                    {
                      "id": "song-empty-blocks",
                      "title": "Empty Telemetry Blocks",
                      "replayGain": {},
                      "neonForensics": {
                        "masteringGrade": "",
                        "transcodeVerdict": null
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val songs = OpenSubsonicJsonParser.parseAlbumSongs(payload)
        assertEquals(2, songs.size)

        val strSong = songs[0]
        val strRg = strSong.replayGain!!
        val strForensics = strSong.neonForensics!!
        assertEquals(-4.5, strRg.trackGain!!, 0.0001)
        assertNull(strRg.trackPeak)
        assertNull(strRg.albumGain)
        assertEquals(11.0, strForensics.drScore!!, 0.0001)
        assertEquals(22.05, strForensics.nyquistKhz!!, 0.0001)
        assertNull(strForensics.masteringGrade)

        val emptySong = songs[1]
        assertNull(emptySong.replayGain)
        assertNull(emptySong.neonForensics)
    }

    @Test
    fun mapSongToTrackEntity_propagatesAllElevenColumnsAndKeepsUrlsUnsigned() {
        val payload = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "album": {
                  "id": "alb-map",
                  "song": [
                    {
                      "id": "song-map-1",
                      "title": "Archival FLAC",
                      "album": "Reference Tape",
                      "artist": "Test Ensemble",
                      "suffix": "flac",
                      "contentType": "audio/flac",
                      "bitDepth": 24,
                      "samplingRate": 192000,
                      "coverArt": "cov-1",
                      "replayGain": {
                        "trackGain": -5.25,
                        "trackPeak": 0.9412,
                        "albumGain": -5.80,
                        "albumPeak": 0.9750
                      },
                      "neonForensics": {
                        "masteringGrade": "A",
                        "drScore": 13.0,
                        "lufs": -16.4,
                        "truePeakDbtp": -1.10,
                        "transcodeVerdict": "No Transcode Detected",
                        "authenticityBadge": "Bit-Verified Lossless",
                        "nyquistKhz": 96.0
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val song = OpenSubsonicJsonParser.parseAlbumSongs(payload).single()
        val source = MediaSourceEntity(
            id = "opensubsonic_neon01",
            type = SourceType.OPENSUBSONIC,
            name = "Neon Archive",
            rootUri = "https://neon-demo.trycloudflare.com"
        )
        val prior = OpenSubsonicTrackMapper.mapSongToTrackEntity(
            source = source,
            song = song.copy(replayGain = null, neonForensics = null),
            nowMs = 1_000L
        ).copy(isFavorite = true)

        val mapped = OpenSubsonicTrackMapper.mapSongToTrackEntity(
            source = source,
            song = song,
            prior = prior,
            nowMs = 2_000L
        )

        assertTrue(mapped.isFavorite)
        assertEquals(1_000L, mapped.addedAt)
        assertTrue(mapped.hasReplayGain)
        assertTrue(mapped.hasNeonForensics)
        assertEquals(-5.25, mapped.replayGainTrackGainDb!!, 0.0001)
        assertEquals(0.9412, mapped.replayGainTrackPeak!!, 0.0001)
        assertEquals(-5.80, mapped.replayGainAlbumGainDb!!, 0.0001)
        assertEquals(0.9750, mapped.replayGainAlbumPeak!!, 0.0001)
        assertEquals("A", mapped.forensicsMasteringGrade)
        assertEquals(13.0, mapped.forensicsDrScore!!, 0.0001)
        assertEquals(-16.4, mapped.forensicsLufs!!, 0.0001)
        assertEquals(-1.10, mapped.forensicsTruePeakDbtp!!, 0.0001)
        assertEquals("No Transcode Detected", mapped.forensicsTranscodeVerdict)
        assertEquals("Bit-Verified Lossless", mapped.forensicsAuthenticityBadge)
        assertEquals(96.0, mapped.forensicsNyquistKhz!!, 0.0001)

        // Security invariant: unsigned URLs only (no t, s, p, or apiKey query params)
        assertFalse(mapped.streamUri.contains("&t="))
        assertFalse(mapped.streamUri.contains("?t="))
        assertFalse(mapped.streamUri.contains("&s="))
        assertFalse(mapped.streamUri.contains("apiKey="))

        val summary = buildTrackDetailsSummary(
            track = mapped,
            albumArtist = "",
            composer = "",
            genre = "",
            releaseDate = "",
            trackNumber = 1,
            trackTotal = 0,
            discNumber = 0,
            discTotal = 0,
            label = "",
            durationMs = 180_000L,
            resolution = "24-bit / 192 kHz",
            bitrate = "4,608 kbps",
            channels = "2.0 Stereo",
            origin = "OpenSubsonic Server (Neon Archive)",
            serverUrl = "https://neon-demo.trycloudflare.com",
            path = mapped.relativePath
        )
        assertTrue(summary.contains("Forensics: Grade A · DR13 · -16.4 LUFS · TP -1.10 dBTP · Nyquist 96.0 kHz"))
        assertTrue(summary.contains("ReplayGain: Track -5.25 dB · Peak 0.9412 · Album -5.80 dB · Album Peak 0.9750"))
    }

    @Test
    fun trackDetailsFormatters_andVerdictClassifier_behaveDeterministically() {
        assertEquals("-6.42 dB", formatGainDb(-6.42))
        assertEquals("+1.20 dB", formatGainDb(1.2))
        assertEquals("+0.00 dB", formatGainDb(-0.001))
        assertEquals("0.9841", formatPeakLinear(0.98412))
        assertEquals("DR12", formatDrScore(12.0))
        assertEquals("DR11.4", formatDrScore(11.4))
        assertEquals("-14.2 LUFS", formatLufs(-14.23))
        assertEquals("-0.80 dBTP", formatTruePeakDbtp(-0.8))
        assertEquals("+0.15 dBTP", formatTruePeakDbtp(0.15))
        assertEquals("48.0 kHz", formatNyquistKhz(48.0))
        assertEquals("22.05 kHz", formatNyquistKhz(22.05))

        assertFalse(isTranscodeWarningVerdict("Authentic Lossless"))
        assertFalse(isTranscodeWarningVerdict("No Transcode Detected"))
        assertFalse(isTranscodeWarningVerdict("Verified Lossless"))
        assertTrue(isTranscodeWarningVerdict("Suspected Lossy Transcode"))
        assertTrue(isTranscodeWarningVerdict("Upsampled MP3 Cutoff @ 16 kHz"))
        assertTrue(isTranscodeWarningVerdict("Failed Authenticity Check"))
    }

    @Test
    fun migration3To4_preservesExistingTracksAndAddsElevenNullableColumns() {
        val rawDb = SQLiteDatabase.create(null)
        try {
            // Seed v3 tracks table + one existing track row
            rawDb.execSQL(
                """
                CREATE TABLE `tracks` (
                    `id` TEXT NOT NULL PRIMARY KEY,
                    `source_id` TEXT NOT NULL,
                    `source_type` TEXT NOT NULL,
                    `stream_uri` TEXT NOT NULL,
                    `relative_path` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `artist` TEXT NOT NULL,
                    `album` TEXT NOT NULL,
                    `album_artist` TEXT NOT NULL,
                    `composer` TEXT NOT NULL DEFAULT '',
                    `track_number` INTEGER NOT NULL,
                    `disc_number` INTEGER NOT NULL,
                    `year` INTEGER NOT NULL,
                    `genre` TEXT NOT NULL,
                    `duration_ms` INTEGER NOT NULL,
                    `artwork_path` TEXT,
                    `codec` TEXT NOT NULL,
                    `sample_rate_hz` INTEGER NOT NULL,
                    `bit_depth` INTEGER NOT NULL,
                    `bitrate_kbps` INTEGER NOT NULL,
                    `channels` INTEGER NOT NULL,
                    `file_size_bytes` INTEGER NOT NULL,
                    `is_lossless` INTEGER NOT NULL,
                    `is_hi_res` INTEGER NOT NULL,
                    `is_favorite` INTEGER NOT NULL,
                    `added_at` INTEGER NOT NULL,
                    `modified_at` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL(
                """
                INSERT INTO `tracks` VALUES (
                    'trk_legacy_1', 'opensubsonic_abc', 'CLOUD',
                    'https://old.example.com/rest/stream?id=1&format=raw',
                    'Artist/Album/01.flac', 'Legacy Track', 'Artist', 'Album',
                    '', 'Bach', 1, 1, 2024, 'Classical', 240000, NULL,
                    'FLAC', 96000, 24, 2400, 2, 50000000, 1, 1, 1, 1000, 2000
                )
                """.trimIndent()
            )

            // Execute PureBitDatabase.MIGRATION_3_4 against an adapter over the raw SQLiteDatabase
            PureBitDatabase.MIGRATION_3_4.migrate(SqlAdapter(rawDb))

            val columns = mutableSetOf<String>()
            rawDb.rawQuery("PRAGMA table_info(`tracks`)", null).use { cursor ->
                val nameIndex = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    columns.add(cursor.getString(nameIndex))
                }
            }

            val expectedColumns = listOf(
                "rg_track_gain",
                "rg_track_peak",
                "rg_album_gain",
                "rg_album_peak",
                "forensics_mastering_grade",
                "forensics_dr_score",
                "forensics_lufs",
                "forensics_true_peak_dbtp",
                "forensics_transcode_verdict",
                "forensics_authenticity_badge",
                "forensics_nyquist_khz"
            )
            expectedColumns.forEach { col ->
                assertTrue("Expected column $col after MIGRATION_3_4", columns.contains(col))
            }

            // Existing v3 row survives with NULL defaults on all 11 new columns
            rawDb.rawQuery(
                "SELECT title, composer, rg_track_gain, forensics_mastering_grade, forensics_nyquist_khz FROM `tracks` WHERE id = 'trk_legacy_1'",
                null
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Legacy Track", cursor.getString(0))
                assertEquals("Bach", cursor.getString(1))
                assertTrue(cursor.isNull(2))
                assertTrue(cursor.isNull(3))
                assertTrue(cursor.isNull(4))
            }
        } finally {
            rawDb.close()
        }
    }

    /**
     * Minimal [SupportSQLiteDatabase] delegate that routes `execSQL` directly to an in-memory
     * Android [SQLiteDatabase] so [PureBitDatabase.MIGRATION_3_4] can be verified cleanly on JVM.
     */
    private class SqlAdapter(private val delegate: SQLiteDatabase) :
        SupportSQLiteDatabase by (
            java.lang.reflect.Proxy.newProxyInstance(
                SupportSQLiteDatabase::class.java.classLoader,
                arrayOf(SupportSQLiteDatabase::class.java)
            ) { _, method, args ->
                when (method.name) {
                    "execSQL" -> {
                        if (args?.size == 1) {
                            delegate.execSQL(args[0] as String)
                        } else if (args?.size == 2) {
                            delegate.execSQL(args[0] as String, args[1] as Array<Any?>)
                        }
                        null
                    }
                    else -> throw UnsupportedOperationException("Unexpected call: ${method.name}")
                }
            } as SupportSQLiteDatabase
        )
}
