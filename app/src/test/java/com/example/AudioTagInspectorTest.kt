package com.example

import com.example.audio.AudioTagInspector
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioTagInspectorTest {

    @Test
    fun parseFlacVorbisComments_extractsComposerDiscYearAndLabel() {
        val comments = listOf(
            "COMPOSER=Ludwig van Beethoven",
            "COMPOSER=Gustav Mahler",
            "DISCNUMBER=2/3",
            "TRACKNUMBER=04/12",
            "DATE=2023-10-14",
            "ALBUMARTIST=Berliner Philharmoniker",
            "GENRE=Classical",
            "LABEL=Deutsche Grammophon"
        )
        val flacBytes = buildSyntheticFlac(comments)

        val tags = AudioTagInspector.parseStreamTags(ByteArrayInputStream(flacBytes))

        assertEquals("Ludwig van Beethoven, Gustav Mahler", tags.composer)
        assertEquals(2, tags.discNumber)
        assertEquals(3, tags.discTotal)
        assertEquals(4, tags.trackNumber)
        assertEquals(12, tags.trackTotal)
        assertEquals(2023, tags.year)
        assertEquals("2023-10-14", tags.releaseDate)
        assertEquals("Berliner Philharmoniker", tags.albumArtist)
        assertEquals("Classical", tags.genre)
        assertEquals("Deutsche Grammophon", tags.label)
    }

    @Test
    fun parseId3v24Frames_extractsComposerDiscDateAndPublisher() {
        val frames = listOf(
            buildId3v24TextFrame("TCOM", "Hans Zimmer\u0000Benjamin Wallfisch"),
            buildId3v24TextFrame("TPOS", "1/2"),
            buildId3v24TextFrame("TRCK", "7/18"),
            buildId3v24TextFrame("TDRC", "2017-10-06T00:00:00Z"),
            buildId3v24TextFrame("TCON", "(24)Soundtrack"),
            buildId3v24TextFrame("TPUB", "Epic Records")
        )
        val id3Bytes = buildSyntheticId3v2(majorVersion = 4, frames = frames)

        val tags = AudioTagInspector.parseStreamTags(ByteArrayInputStream(id3Bytes))

        assertEquals("Hans Zimmer, Benjamin Wallfisch", tags.composer)
        assertEquals(1, tags.discNumber)
        assertEquals(2, tags.discTotal)
        assertEquals(7, tags.trackNumber)
        assertEquals(18, tags.trackTotal)
        assertEquals(2017, tags.year)
        assertEquals("2017-10-06", tags.releaseDate)
        assertEquals("Soundtrack", tags.genre)
        assertEquals("Epic Records", tags.label)
    }

    @Test
    fun parseMp4IlstAtoms_extractsComposerDiskTrackAndDate() {
        val ilstPayload = ByteArrayOutputStream().apply {
            write(buildMp4TextAtom(byteArrayOf(0xA9.toByte(), 'w'.code.toByte(), 'r'.code.toByte(), 't'.code.toByte()), "Joe Hisaishi"))
            write(buildMp4TextAtom(byteArrayOf(0xA9.toByte(), 'd'.code.toByte(), 'a'.code.toByte(), 'y'.code.toByte()), "2001-07-20"))
            write(buildMp4TextAtom("aART".toByteArray(Charsets.ISO_8859_1), "Studio Ghibli Orchestra"))
            write(buildMp4BinaryPairAtom("disk", 2, 2))
            write(buildMp4BinaryPairAtom("trkn", 5, 21))
        }.toByteArray()

        val mp4Bytes = buildSyntheticMp4WithIlst(ilstPayload)
        val tags = AudioTagInspector.parseStreamTags(ByteArrayInputStream(mp4Bytes))

        assertEquals("Joe Hisaishi", tags.composer)
        assertEquals(2, tags.discNumber)
        assertEquals(2, tags.discTotal)
        assertEquals(5, tags.trackNumber)
        assertEquals(21, tags.trackTotal)
        assertEquals(2001, tags.year)
        assertEquals("2001-07-20", tags.releaseDate)
        assertEquals("Studio Ghibli Orchestra", tags.albumArtist)
    }

    @Test
    fun parseYearAndDate_handlesCompactAndIsoDates() {
        val (year1, date1) = AudioTagInspector.parseYearAndDate("", "20240518")
        assertEquals(2024, year1)
        assertEquals("2024-05-18", date1)

        val (year2, date2) = AudioTagInspector.parseYearAndDate("1979", "")
        assertEquals(1979, year2)
        assertEquals("1979", date2)
    }

    @Test
    fun parseFlacVorbisComments_extractsReplayGainTags() {
        val comments = listOf(
            "REPLAYGAIN_TRACK_GAIN=-7.42 dB",
            "REPLAYGAIN_TRACK_PEAK=0.988214",
            "REPLAYGAIN_ALBUM_GAIN=-6.15 dB",
            "REPLAYGAIN_ALBUM_PEAK=0.999100"
        )
        val tags = AudioTagInspector.parseStreamTags(ByteArrayInputStream(buildSyntheticFlac(comments)))

        assertEquals(-7.42, tags.replayGainTrackGainDb!!, 0.0001)
        assertEquals(0.988214, tags.replayGainTrackPeak!!, 0.000001)
        assertEquals(-6.15, tags.replayGainAlbumGainDb!!, 0.0001)
        assertEquals(0.999100, tags.replayGainAlbumPeak!!, 0.000001)
    }

    @Test
    fun parseId3v24TxxxFrames_extractsReplayGainTagsAcrossUtf8AndUtf16() {
        val frames = listOf(
            buildId3v24TxxxUtf8Frame("replaygain_track_gain", "+2.35 dB"),
            buildId3v24TxxxUtf8Frame("replaygain_track_peak", "0.742100"),
            buildId3v24TxxxUtf16LeFrame("REPLAYGAIN_ALBUM_GAIN", "-4.80 dB"),
            buildId3v24TxxxUtf16LeFrame("REPLAYGAIN_ALBUM_PEAK", "0.951200")
        )
        val id3Bytes = buildSyntheticId3v2(majorVersion = 4, frames = frames)

        val tags = AudioTagInspector.parseStreamTags(ByteArrayInputStream(id3Bytes))

        assertEquals(2.35, tags.replayGainTrackGainDb!!, 0.0001)
        assertEquals(0.7421, tags.replayGainTrackPeak!!, 0.00001)
        assertEquals(-4.80, tags.replayGainAlbumGainDb!!, 0.0001)
        assertEquals(0.9512, tags.replayGainAlbumPeak!!, 0.00001)
    }

    @Test
    fun parseMp4FreeformAtoms_extractsReplayGainTags() {
        val ilstPayload = ByteArrayOutputStream().apply {
            write(buildMp4FreeformAtom("com.apple.iTunes", "replaygain_track_gain", "-5.12 dB"))
            write(buildMp4FreeformAtom("com.apple.iTunes", "replaygain_track_peak", "0.891250"))
            write(buildMp4FreeformAtom("com.apple.iTunes", "replaygain_album_gain", "-4.95 dB"))
            write(buildMp4FreeformAtom("com.apple.iTunes", "replaygain_album_peak", "0.944061"))
        }.toByteArray()

        val tags = AudioTagInspector.parseStreamTags(ByteArrayInputStream(buildSyntheticMp4WithIlst(ilstPayload)))

        assertEquals(-5.12, tags.replayGainTrackGainDb!!, 0.0001)
        assertEquals(0.891250, tags.replayGainTrackPeak!!, 0.000001)
        assertEquals(-4.95, tags.replayGainAlbumGainDb!!, 0.0001)
        assertEquals(0.944061, tags.replayGainAlbumPeak!!, 0.000001)
    }

    // -------------------------------------------------------------------------
    // Synthetic Container Builders for Deterministic Offline Testing
    // -------------------------------------------------------------------------

    private fun buildSyntheticFlac(comments: List<String>): ByteArray {
        val vorbis = ByteArrayOutputStream()
        val vendor = "PureBitTest".toByteArray(Charsets.UTF_8)
        vorbis.write(intLe(vendor.size))
        vorbis.write(vendor)
        vorbis.write(intLe(comments.size))
        for (c in comments) {
            val bytes = c.toByteArray(Charsets.UTF_8)
            vorbis.write(intLe(bytes.size))
            vorbis.write(bytes)
        }
        val payload = vorbis.toByteArray()

        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        // Last metadata block (0x80) | Block type 4 (Vorbis Comment)
        out.write(0x84)
        out.write((payload.size shr 16) and 0xFF)
        out.write((payload.size shr 8) and 0xFF)
        out.write(payload.size and 0xFF)
        out.write(payload)
        return out.toByteArray()
    }

    private fun buildId3v24TextFrame(frameId: String, value: String): ByteArray {
        val textBytes = value.toByteArray(Charsets.UTF_8)
        val payloadSize = 1 + textBytes.size
        val out = ByteArrayOutputStream()
        out.write(frameId.toByteArray(Charsets.US_ASCII))
        out.write(syncSafeBytes(payloadSize))
        out.write(0)
        out.write(0)
        out.write(3) // UTF-8 encoding
        out.write(textBytes)
        return out.toByteArray()
    }

    private fun buildSyntheticId3v2(majorVersion: Int, frames: List<ByteArray>): ByteArray {
        val body = ByteArrayOutputStream()
        frames.forEach { body.write(it) }
        val bodyBytes = body.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("ID3".toByteArray(Charsets.US_ASCII))
        out.write(majorVersion)
        out.write(0)
        out.write(0)
        out.write(syncSafeBytes(bodyBytes.size))
        out.write(bodyBytes)
        return out.toByteArray()
    }

    private fun buildMp4TextAtom(atomType: ByteArray, value: String): ByteArray {
        val utf8 = value.toByteArray(Charsets.UTF_8)
        val dataAtom = wrapMp4Atom("data".toByteArray(Charsets.ISO_8859_1), ByteArray(8) + utf8)
        return wrapMp4Atom(atomType, dataAtom)
    }

    private fun buildId3v24TxxxUtf8Frame(description: String, value: String): ByteArray {
        val descBytes = description.toByteArray(Charsets.UTF_8)
        val valBytes = value.toByteArray(Charsets.UTF_8)
        val payloadSize = 1 + descBytes.size + 1 + valBytes.size
        val out = ByteArrayOutputStream()
        out.write("TXXX".toByteArray(Charsets.US_ASCII))
        out.write(syncSafeBytes(payloadSize))
        out.write(0)
        out.write(0)
        out.write(3) // UTF-8
        out.write(descBytes)
        out.write(0)
        out.write(valBytes)
        return out.toByteArray()
    }

    private fun buildId3v24TxxxUtf16LeFrame(description: String, value: String): ByteArray {
        val bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val descBytes = bom + description.toByteArray(Charsets.UTF_16LE)
        val valBytes = bom + value.toByteArray(Charsets.UTF_16LE)
        val payloadSize = 1 + descBytes.size + 2 + valBytes.size
        val out = ByteArrayOutputStream()
        out.write("TXXX".toByteArray(Charsets.US_ASCII))
        out.write(syncSafeBytes(payloadSize))
        out.write(0)
        out.write(0)
        out.write(1) // UTF-16 with BOM
        out.write(descBytes)
        out.write(0)
        out.write(0)
        out.write(valBytes)
        return out.toByteArray()
    }

    private fun buildMp4FreeformAtom(mean: String, name: String, value: String): ByteArray {
        val meanAtom = wrapMp4Atom("mean".toByteArray(Charsets.ISO_8859_1), ByteArray(4) + mean.toByteArray(Charsets.UTF_8))
        val nameAtom = wrapMp4Atom("name".toByteArray(Charsets.ISO_8859_1), ByteArray(4) + name.toByteArray(Charsets.UTF_8))
        val dataAtom = wrapMp4Atom("data".toByteArray(Charsets.ISO_8859_1), ByteArray(8) + value.toByteArray(Charsets.UTF_8))
        return wrapMp4Atom("----".toByteArray(Charsets.ISO_8859_1), meanAtom + nameAtom + dataAtom)
    }

    private fun buildMp4BinaryPairAtom(atomType: String, number: Int, total: Int): ByteArray {
        val bb = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
        bb.putShort(0)
        bb.putShort(number.toShort())
        bb.putShort(total.toShort())
        bb.putShort(0)
        val dataAtom = wrapMp4Atom("data".toByteArray(Charsets.ISO_8859_1), ByteArray(8) + bb.array())
        return wrapMp4Atom(atomType.toByteArray(Charsets.ISO_8859_1), dataAtom)
    }

    private fun buildSyntheticMp4WithIlst(ilstPayload: ByteArray): ByteArray {
        val ftyp = wrapMp4Atom("ftyp".toByteArray(Charsets.ISO_8859_1), "M4A ".toByteArray(Charsets.ISO_8859_1))
        val ilst = wrapMp4Atom("ilst".toByteArray(Charsets.ISO_8859_1), ilstPayload)
        val meta = wrapMp4Atom("meta".toByteArray(Charsets.ISO_8859_1), ByteArray(4) + ilst)
        val udta = wrapMp4Atom("udta".toByteArray(Charsets.ISO_8859_1), meta)
        val moov = wrapMp4Atom("moov".toByteArray(Charsets.ISO_8859_1), udta)
        return ftyp + moov
    }

    private fun wrapMp4Atom(type: ByteArray, payload: ByteArray): ByteArray {
        val totalSize = 8 + payload.size
        val bb = ByteBuffer.allocate(totalSize).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(totalSize)
        bb.put(type, 0, 4)
        bb.put(payload)
        return bb.array()
    }

    private fun intLe(value: Int): ByteArray {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
    }

    private fun syncSafeBytes(value: Int): ByteArray {
        return byteArrayOf(
            ((value shr 21) and 0x7F).toByte(),
            ((value shr 14) and 0x7F).toByte(),
            ((value shr 7) and 0x7F).toByte(),
            (value and 0x7F).toByte()
        )
    }
}
