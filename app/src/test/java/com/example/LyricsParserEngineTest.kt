package com.example

import androidx.compose.ui.graphics.Color
import com.example.lyrics.EmbeddedLyricsReader
import com.example.lyrics.EmbeddedLyricsResult
import com.example.lyrics.LyricsLine
import com.example.lyrics.LyricsLineAlignment
import com.example.lyrics.LyricsParserEngine
import com.example.lyrics.LyricsSourceType
import com.example.lyrics.LyricsSyllable
import com.example.lyrics.LyricsSyncMode
import com.example.ui.components.LyricsSyncEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LyricsParserEngineTest {

    @Test
    fun parseTtml_extractsSyllablesInterSpanSpacesDuetsAndBackgroundVocals() {
        val ttml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tt xmlns="http://www.w3.org/ns/ttml"
                xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
                xmlns:itunes="http://music.apple.com/lyric-ttml-internal"
                itunes:timing="Word">
              <body>
                <div>
                  <p begin="00:12.100" end="00:15.200" ttm:agent="v1">
                    <span begin="00:12.100" end="00:12.480">Ev</span><span begin="00:12.480" end="00:12.900">ery</span>
                    <span begin="00:12.950" end="00:13.600">breath</span>
                    <span ttm:role="x-bg" begin="00:13.700" end="00:15.000">
                      <span begin="00:13.700" end="00:14.300">(ooh</span>
                      <span begin="00:14.300" end="00:15.000">yeah)</span>
                    </span>
                  </p>
                  <p begin="16.0s" end="18.5s" ttm:agent="v2">
                    <span begin="16.0s" end="17.2s">Answer</span>
                    <span begin="17.2s" end="18.5s">back</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()

        val doc = LyricsParserEngine.parseAuto(
            rawText = ttml,
            sourceType = LyricsSourceType.SIDECAR_FILE,
            sourceDetail = "Track.ttml",
            fileExtensionHint = "ttml"
        )

        assertNotNull(doc)
        doc!!
        assertEquals(LyricsSyncMode.SYLLABLE_TTML, doc.syncMode)
        assertTrue(doc.isSynced)
        assertTrue(doc.isSyllableSynced)
        assertTrue(doc.hasMultiAgent)
        assertEquals(2, doc.lines.size)

        val line1 = doc.lines[0]
        assertEquals(12_100L, line1.startMs)
        assertEquals(15_200L, line1.endMs)
        assertEquals("Every breath", line1.fullText)
        assertEquals(LyricsLineAlignment.START, line1.alignment)
        assertEquals(3, line1.syllables.size)
        // Syllable 0 ("Ev") and 1 ("ery ") should have no space between Ev and ery, but space before breath
        assertEquals("Ev", line1.syllables[0].text)
        assertEquals("ery ", line1.syllables[1].text)
        assertEquals("breath", line1.syllables[2].text.trim())

        assertEquals(1, line1.backgroundVocals.size)
        assertEquals("(ooh yeah)", line1.backgroundVocals[0].fullText)
        assertEquals(2, line1.backgroundVocals[0].syllables.size)

        val line2 = doc.lines[1]
        assertEquals(16_000L, line2.startMs)
        assertEquals(18_500L, line2.endMs)
        assertEquals(LyricsLineAlignment.END, line2.alignment)
        assertEquals("Answer back", line2.fullText)
    }

    @Test
    fun parseEnhancedLrc_extractsWordTimestampsAndAppliesOffset() {
        val elrc = """
            [ti:Neon Skyline]
            [offset:500]
            [00:10.00]<00:10.00>Night <00:10.60>lights <00:11.20>glow<00:12.00>
            [00:13.00]<00:13.00>Fade <00:13.50>slow
        """.trimIndent()

        val doc = LyricsParserEngine.parseAuto(
            rawText = elrc,
            sourceType = LyricsSourceType.SIDECAR_FILE,
            sourceDetail = "Neon.lrc",
            fileExtensionHint = "lrc"
        )

        assertNotNull(doc)
        doc!!
        assertEquals(LyricsSyncMode.SYLLABLE_ELRC, doc.syncMode)
        assertEquals(2, doc.lines.size)

        val first = doc.lines[0]
        assertEquals(10_500L, first.startMs)
        assertEquals("Night lights glow", first.fullText)
        assertEquals(3, first.syllables.size)
        assertEquals(10_500L, first.syllables[0].startMs)
        assertEquals(11_100L, first.syllables[0].endMs)
        assertEquals(12_500L, first.syllables[2].endMs)
    }

    @Test
    fun parseStandardLrc_expandsMultiTimestampChorusAndSortsChronologically() {
        val lrc = """
            [00:25.00]Verse two arrives
            [00:10.50][00:40.25]Chorus repeats twice
            [00:05.00]Intro line
        """.trimIndent()

        val doc = LyricsParserEngine.parseAuto(
            rawText = lrc,
            sourceType = LyricsSourceType.EMBEDDED_TAG,
            sourceDetail = "FLAC LYRICS"
        )

        assertNotNull(doc)
        doc!!
        assertEquals(LyricsSyncMode.LINE_LRC, doc.syncMode)
        assertFalse(doc.isSyllableSynced)
        assertEquals(4, doc.lines.size)
        assertEquals(listOf(5_000L, 10_500L, 25_000L, 40_250L), doc.lines.map { it.startMs })
        assertEquals("Chorus repeats twice", doc.lines[1].fullText)
        assertEquals("Chorus repeats twice", doc.lines[3].fullText)
        assertEquals(25_000L, doc.lines[1].endMs)
    }

    @Test
    fun embeddedLyricsReader_extractsBestSyncedVorbisCommentFromFlac() {
        val plain = "Plain unsynced verse"
        val synced = "[00:04.20]Synced FLAC line"
        val flacBytes = buildSyntheticFlac(
            listOf(
                "ARTIST=PureBit Artist",
                "UNSYNCEDLYRICS=$plain",
                "SYNCEDLYRICS=$synced"
            )
        )

        val extracted = EmbeddedLyricsReader.extractLyrics(ByteArrayInputStream(flacBytes))
        assertTrue(extracted is EmbeddedLyricsResult.TextTag)
        val tag = extracted as EmbeddedLyricsResult.TextTag
        assertEquals("FLAC SYNCEDLYRICS", tag.tagLabel)
        assertEquals(synced, tag.rawText)

        val doc = LyricsParserEngine.parseAuto(tag.rawText, LyricsSourceType.EMBEDDED_TAG, tag.tagLabel)
        assertNotNull(doc)
        assertEquals(LyricsSyncMode.LINE_LRC, doc!!.syncMode)
        assertEquals(4_200L, doc.lines.first().startMs)
    }

    @Test
    fun embeddedLyricsReader_extractsCopyrightLyrFromMp4M4aEvenAfterMdat() {
        val lrcText = "[00:08.50]Lossless ALAC syllable test"
        val mp4Bytes = buildSyntheticM4aWithLyr(lrcText, includeLeadingMdat = true)

        val extracted = EmbeddedLyricsReader.extractLyrics(ByteArrayInputStream(mp4Bytes))
        assertTrue(extracted is EmbeddedLyricsResult.TextTag)
        val tag = extracted as EmbeddedLyricsResult.TextTag
        assertEquals("M4A ©lyr", tag.tagLabel)
        assertEquals(lrcText, tag.rawText)
    }

    @Test
    fun embeddedLyricsReader_extractsId3v23UsltAndPrefersBinarySyltOverPlainUslt() {
        val usltFrame = buildId3v23UsltFrame("Plain unsynced MP3 text")
        val syltFrame = buildId3v23SyltFrame(
            listOf(
                "First timed line" to 3_200L,
                "Second timed line" to 7_800L
            )
        )

        // USLT only
        val mp3UsltOnly = buildId3v23Container(listOf(usltFrame))
        val usltResult = EmbeddedLyricsReader.extractLyrics(ByteArrayInputStream(mp3UsltOnly))
        assertTrue(usltResult is EmbeddedLyricsResult.TextTag)
        assertEquals("Plain unsynced MP3 text", (usltResult as EmbeddedLyricsResult.TextTag).rawText)

        // Both plain USLT and synced SYLT -> SYLT wins!
        val mp3Both = buildId3v23Container(listOf(usltFrame, syltFrame))
        val syltResult = EmbeddedLyricsReader.extractLyrics(ByteArrayInputStream(mp3Both))
        assertTrue(syltResult is EmbeddedLyricsResult.SyncedSylt)
        val sylt = syltResult as EmbeddedLyricsResult.SyncedSylt
        assertEquals(2, sylt.lines.size)
        assertEquals("First timed line", sylt.lines[0].fullText)
        assertEquals(3_200L, sylt.lines[0].startMs)
        assertEquals(7_800L, sylt.lines[0].endMs)
        assertEquals("Second timed line", sylt.lines[1].fullText)
    }

    @Test
    fun lyricsSyncEngine_resolvesActiveLineInstrumentalGapsAndSyllableSweep() {
        val lines = listOf(
            LyricsLine(
                startMs = 6_000L,
                endMs = 9_000L,
                fullText = "Golden sound",
                syllables = listOf(
                    LyricsSyllable("Golden ", 6_000L, 7_500L),
                    LyricsSyllable("sound", 7_500L, 9_000L)
                )
            ),
            LyricsLine(
                startMs = 17_000L,
                endMs = 20_000L,
                fullText = "After the break"
            )
        )

        // Intro gap (> 4s before line 0)
        assertEquals(-1, LyricsSyncEngine.findActiveLineIndex(lines, 2_000L))
        assertNotNull(LyricsSyncEngine.computeInstrumentalBreakProgress(lines, 2_000L))
        assertEquals(0, LyricsSyncEngine.findScrollTargetIndex(lines, 2_000L))

        // Inside line 0
        assertEquals(0, LyricsSyncEngine.findActiveLineIndex(lines, 7_000L))
        assertEquals(null, LyricsSyncEngine.computeInstrumentalBreakProgress(lines, 7_000L))

        // Inside 8s inter-line instrumental break (9_000..17_000)
        assertEquals(-1, LyricsSyncEngine.findActiveLineIndex(lines, 13_000L))
        val breakProgress = LyricsSyncEngine.computeInstrumentalBreakProgress(lines, 13_000L)
        assertNotNull(breakProgress)
        assertEquals(0.5f, breakProgress!!, 0.05f)
        assertEquals(1, LyricsSyncEngine.findScrollTargetIndex(lines, 13_000L))

        // Syllable sweep builds exact full string without dropping characters
        val swept = LyricsSyncEngine.buildSyllableSweepText(
            syllables = lines[0].syllables,
            positionMs = 6_750L,
            sungColor = Color.White,
            accentColor = Color.Yellow,
            upcomingColor = Color.Gray
        )
        assertEquals("Golden sound", swept.text)
        assertTrue(swept.spanStyles.isNotEmpty())
    }

    // -------------------------------------------------------------------------
    // Synthetic Binary Test Fixtures
    // -------------------------------------------------------------------------

    private fun buildSyntheticFlac(comments: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))

        // Block 0: minimal STREAMINFO (34 bytes, not last)
        out.write(byteArrayOf(0x00, 0x00, 0x00, 34))
        out.write(ByteArray(34))

        // Block 4: VORBIS_COMMENT (isLast = true -> 0x84)
        val vc = ByteArrayOutputStream()
        val vendor = "PureBitTest".toByteArray(Charsets.UTF_8)
        vc.write(leInt(vendor.size))
        vc.write(vendor)
        vc.write(leInt(comments.size))
        for (c in comments) {
            val cb = c.toByteArray(Charsets.UTF_8)
            vc.write(leInt(cb.size))
            vc.write(cb)
        }
        val vcBytes = vc.toByteArray()
        out.write(
            byteArrayOf(
                0x84.toByte(),
                ((vcBytes.size ushr 16) and 0xFF).toByte(),
                ((vcBytes.size ushr 8) and 0xFF).toByte(),
                (vcBytes.size and 0xFF).toByte()
            )
        )
        out.write(vcBytes)
        return out.toByteArray()
    }

    private fun buildSyntheticM4aWithLyr(lyricsText: String, includeLeadingMdat: Boolean): ByteArray {
        fun box(typeBytes: ByteArray, payload: ByteArray): ByteArray {
            val total = 8 + payload.size
            val bb = ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN)
            bb.putInt(total)
            bb.put(typeBytes)
            bb.put(payload)
            return bb.array()
        }

        val ftyp = box("ftyp".toByteArray(Charsets.US_ASCII), "M4A ".toByteArray(Charsets.US_ASCII) + ByteArray(8))
        val mdat = if (includeLeadingMdat) box("mdat".toByteArray(Charsets.US_ASCII), ByteArray(256)) else ByteArray(0)

        // data box payload: 4-byte type (1 = UTF-8) + 4-byte locale (0) + UTF-8 bytes
        val textBytes = lyricsText.toByteArray(Charsets.UTF_8)
        val dataPayload = ByteBuffer.allocate(8 + textBytes.size).order(ByteOrder.BIG_ENDIAN)
            .putInt(1)
            .putInt(0)
            .put(textBytes)
            .array()
        val dataBox = box("data".toByteArray(Charsets.US_ASCII), dataPayload)
        val lyrBox = box(byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte()), dataBox)
        val ilstBox = box("ilst".toByteArray(Charsets.US_ASCII), lyrBox)
        val metaBox = box("meta".toByteArray(Charsets.US_ASCII), ByteArray(4) + ilstBox)
        val udtaBox = box("udta".toByteArray(Charsets.US_ASCII), metaBox)
        val moovBox = box("moov".toByteArray(Charsets.US_ASCII), udtaBox)

        return ftyp + mdat + moovBox
    }

    private fun buildId3v23Container(frames: List<ByteArray>): ByteArray {
        val body = ByteArrayOutputStream()
        frames.forEach { body.write(it) }
        val bodyBytes = body.toByteArray()
        val size = bodyBytes.size
        val header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(),
            3, 0, 0,
            ((size ushr 21) and 0x7F).toByte(),
            ((size ushr 14) and 0x7F).toByte(),
            ((size ushr 7) and 0x7F).toByte(),
            (size and 0x7F).toByte()
        )
        return header + bodyBytes
    }

    private fun buildId3v23UsltFrame(text: String): ByteArray {
        val payload = ByteArrayOutputStream()
        payload.write(3) // UTF-8
        payload.write("eng".toByteArray(Charsets.US_ASCII))
        payload.write(0) // empty descriptor null terminator
        payload.write(text.toByteArray(Charsets.UTF_8))
        return wrapId3v23Frame("USLT", payload.toByteArray())
    }

    private fun buildId3v23SyltFrame(entries: List<Pair<String, Long>>): ByteArray {
        val payload = ByteArrayOutputStream()
        payload.write(3) // UTF-8
        payload.write("eng".toByteArray(Charsets.US_ASCII))
        payload.write(2) // timestamp format = milliseconds
        payload.write(1) // content type = lyrics
        payload.write(0) // empty descriptor null terminator
        for ((line, ts) in entries) {
            payload.write(line.toByteArray(Charsets.UTF_8))
            payload.write(0)
            payload.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(ts.toInt()).array())
        }
        return wrapId3v23Frame("SYLT", payload.toByteArray())
    }

    private fun wrapId3v23Frame(frameId: String, payload: ByteArray): ByteArray {
        val header = ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN)
            .put(frameId.toByteArray(Charsets.US_ASCII))
            .putInt(payload.size)
            .putShort(0)
            .array()
        return header + payload
    }

    private fun leInt(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
}
