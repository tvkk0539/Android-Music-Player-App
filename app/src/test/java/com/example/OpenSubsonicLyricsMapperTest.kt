package com.example

import com.example.data.prefs.AudioEngineSettings
import com.example.lyrics.LyricsDocument
import com.example.lyrics.LyricsLine
import com.example.lyrics.LyricsParserEngine
import com.example.lyrics.LyricsSourceType
import com.example.lyrics.LyricsSyncMode
import com.example.source.opensubsonic.OpenSubsonicLyricsMapper
import com.example.source.opensubsonic.OpenSubsonicLyricsPayload
import com.example.source.opensubsonic.OpenSubsonicStructuredLyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenSubsonicLyricsMapperTest {

    @Test
    fun structuredSyncedLyrics_mapsOffsetSortsAndComputesEndTimes() {
        val payload = OpenSubsonicLyricsPayload(
            synced = true,
            lang = "eng",
            offsetMs = 250L,
            lines = listOf(
                OpenSubsonicStructuredLyricLine(startMs = 12_500L, text = "Second verse line"),
                OpenSubsonicStructuredLyricLine(startMs = 4_000L, text = "First opening line"),
                OpenSubsonicStructuredLyricLine(startMs = 18_250L, text = "Final chorus line")
            )
        )

        val doc = OpenSubsonicLyricsMapper.mapToLyricsDocument(payload, sourceDetail = "Home Navidrome")
        assertNotNull(doc)
        doc!!
        assertEquals(LyricsSyncMode.LINE_LRC, doc.syncMode)
        assertEquals(LyricsSourceType.SERVER_CACHE, doc.sourceType)
        assertEquals("Home Navidrome (ENG)", doc.sourceDetail)
        assertEquals(3, doc.lines.size)

        // Sorted ascending with +250ms offset applied
        assertEquals("First opening line", doc.lines[0].fullText)
        assertEquals(4_250L, doc.lines[0].startMs)
        assertEquals(12_750L, doc.lines[0].endMs)

        assertEquals("Second verse line", doc.lines[1].fullText)
        assertEquals(12_750L, doc.lines[1].startMs)
        assertEquals(18_500L, doc.lines[1].endMs)

        assertEquals("Final chorus line", doc.lines[2].fullText)
        assertEquals(18_500L, doc.lines[2].startMs)
        assertEquals(24_500L, doc.lines[2].endMs)
    }

    @Test
    fun negativeOffset_clampsSafelyToZeroMs() {
        val payload = OpenSubsonicLyricsPayload(
            synced = true,
            offsetMs = -2_000L,
            lines = listOf(
                OpenSubsonicStructuredLyricLine(startMs = 500L, text = "Early intro"),
                OpenSubsonicStructuredLyricLine(startMs = 5_000L, text = "Main verse")
            )
        )

        val doc = OpenSubsonicLyricsMapper.mapToLyricsDocument(payload)
        assertNotNull(doc)
        assertEquals(0L, doc!!.lines[0].startMs)
        assertEquals(3_000L, doc.lines[1].startMs)
    }

    @Test
    fun structuredLyricsWithInlineSyllableTags_upgradesToEnhancedLrc() {
        val payload = OpenSubsonicLyricsPayload(
            synced = true,
            lines = listOf(
                OpenSubsonicStructuredLyricLine(
                    startMs = 10_000L,
                    text = "<00:10.000>Pure <00:10.500>Bit <00:11.000>Audio"
                ),
                OpenSubsonicStructuredLyricLine(
                    startMs = 14_000L,
                    text = "<00:14.000>Lossless <00:14.800>Sound"
                )
            )
        )

        val doc = OpenSubsonicLyricsMapper.mapToLyricsDocument(payload)
        assertNotNull(doc)
        assertEquals(LyricsSyncMode.SYLLABLE_ELRC, doc!!.syncMode)
        assertTrue(doc.isSyllableSynced)
        assertEquals(LyricsSourceType.SERVER_CACHE, doc.sourceType)
        assertTrue(doc.lines.first().hasSyllables)
    }

    @Test
    fun classicPlainLyricsAndEmbeddedLrcInClassicEndpoint_mapCorrectly() {
        val plainPayload = OpenSubsonicLyricsPayload(
            synced = false,
            displayArtist = "Miles Davis",
            displayTitle = "Blue in Green",
            lines = listOf(
                OpenSubsonicStructuredLyricLine(null, "Line one"),
                OpenSubsonicStructuredLyricLine(null, "Line two"),
                OpenSubsonicStructuredLyricLine(null, "Line three")
            )
        )
        val plainDoc = OpenSubsonicLyricsMapper.mapToLyricsDocument(plainPayload)
        assertNotNull(plainDoc)
        assertEquals(LyricsSyncMode.PLAIN_TEXT, plainDoc!!.syncMode)
        assertEquals(LyricsSourceType.SERVER_CACHE, plainDoc.sourceType)
        assertEquals(3, plainDoc.lines.size)

        // Classic endpoint returning raw LRC text should automatically upgrade to LINE_LRC
        val lrcClassicPayload = OpenSubsonicLyricsPayload(
            synced = false,
            lines = listOf(
                OpenSubsonicStructuredLyricLine(null, "[00:08.50]Midnight blue sky"),
                OpenSubsonicStructuredLyricLine(null, "[00:15.25]Echoes in the studio")
            )
        )
        val upgraded = OpenSubsonicLyricsMapper.mapToLyricsDocument(lrcClassicPayload)
        assertNotNull(upgraded)
        assertEquals(LyricsSyncMode.LINE_LRC, upgraded!!.syncMode)
        assertEquals(8_500L, upgraded.lines[0].startMs)
        assertEquals(15_250L, upgraded.lines[1].startMs)
    }

    @Test
    fun offlineCacheSerialization_roundTripsMillisecondTimestampsLosslessly() {
        val original = OpenSubsonicLyricsMapper.mapToLyricsDocument(
            OpenSubsonicLyricsPayload(
                synced = true,
                lines = listOf(
                    OpenSubsonicStructuredLyricLine(1_234L, "Opening breath"),
                    OpenSubsonicStructuredLyricLine(65_789L, "One minute five seconds")
                )
            )
        )!!

        val (ext, content) = OpenSubsonicLyricsMapper.serializeForOfflineCache(original)
        assertEquals("lrc", ext)
        assertTrue(content.contains("[00:01.234]Opening breath"))
        assertTrue(content.contains("[01:05.789]One minute five seconds"))

        val reloaded = LyricsParserEngine.parseAuto(
            rawText = content,
            sourceType = LyricsSourceType.SERVER_CACHE,
            sourceDetail = "OpenSubsonic Server (Cached)",
            fileExtensionHint = ext
        )
        assertNotNull(reloaded)
        assertEquals(LyricsSyncMode.LINE_LRC, reloaded!!.syncMode)
        assertEquals(2, reloaded.lines.size)
        assertEquals(1_234L, reloaded.lines[0].startMs)
        assertEquals("Opening breath", reloaded.lines[0].fullText)
        assertEquals(65_789L, reloaded.lines[1].startMs)
        assertEquals("One minute five seconds", reloaded.lines[1].fullText)
    }

    @Test
    fun strictOfflineFirstPriority_neverAllowsServerCacheToOverrideLocalOrEmbeddedLyrics() {
        val attached = dummyDoc(LyricsSourceType.ATTACHED_FILE, "Attached TTML")
        val sidecar = dummyDoc(LyricsSourceType.SIDECAR_FILE, "Folder Sidecar")
        val embedded = dummyDoc(LyricsSourceType.EMBEDDED_TAG, "Embedded FLAC")
        val server = dummyDoc(LyricsSourceType.SERVER_CACHE, "OpenSubsonic Server")

        // Attached always wins
        assertEquals(
            attached,
            OpenSubsonicLyricsMapper.resolveWithStrictPriority(attached, sidecar, embedded, server)
        )
        // Sidecar wins over embedded & server
        assertEquals(
            sidecar,
            OpenSubsonicLyricsMapper.resolveWithStrictPriority(null, sidecar, embedded, server)
        )
        // Embedded wins over server
        assertEquals(
            embedded,
            OpenSubsonicLyricsMapper.resolveWithStrictPriority(null, null, embedded, server)
        )
        // Server cache is used ONLY when all 3 offline tiers are absent
        assertEquals(
            server,
            OpenSubsonicLyricsMapper.resolveWithStrictPriority(null, null, null, server)
        )
        assertNull(
            OpenSubsonicLyricsMapper.resolveWithStrictPriority(null, null, null, null)
        )
    }

    @Test
    fun defaultAudioEngineSettings_keepsOpenSubsonicServerLyricsFallbackOff() {
        val defaults = AudioEngineSettings()
        assertFalse(defaults.openSubsonicServerLyricsFallback)
    }

    private fun dummyDoc(sourceType: LyricsSourceType, text: String): LyricsDocument =
        LyricsDocument(
            syncMode = LyricsSyncMode.LINE_LRC,
            sourceType = sourceType,
            sourceDetail = sourceType.label,
            lines = listOf(LyricsLine(startMs = 0L, endMs = 4_000L, fullText = text))
        )
}
