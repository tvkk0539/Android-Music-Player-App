package com.example.lyrics

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

sealed interface EmbeddedLyricsResult {
    data class TextTag(
        val rawText: String,
        val tagLabel: String
    ) : EmbeddedLyricsResult

    data class SyncedSylt(
        val lines: List<LyricsLine>,
        val hasSyllables: Boolean,
        val tagLabel: String
    ) : EmbeddedLyricsResult
}

/**
 * Pure-Kotlin, bounds-checked binary embedded lyrics extractor for 100% offline audio files.
 *
 * Supports:
 * - FLAC: Block Type 4 (Vorbis Comment) — `SYNCEDLYRICS`, `LYRICS`, `UNSYNCEDLYRICS`, `LYRICS-*`
 * - ID3v2.3 / ID3v2.4 (MP3, AIFF, ID3-wrapped FLAC): `SYLT` (binary ms-timed lyrics),
 *   `USLT` (unsynced / embedded LRC or TTML), and `TXXX` (`LYRICS` / `SYNCEDLYRICS` / `UNSYNCEDLYRICS`)
 * - MP4 / M4A / ALAC: `moov -> udta -> meta -> ilst -> ©lyr` and freeform `----` lyrics atoms
 */
object EmbeddedLyricsReader {

    private const val MAX_LYRICS_PAYLOAD_BYTES = 5 * 1024 * 1024 // 5 MB safety cap
    private const val MAX_VORBIS_BLOCK_BYTES = 8 * 1024 * 1024
    private const val MAX_ID3_TAG_BYTES = 32 * 1024 * 1024
    private const val MAX_MP4_SCAN_BYTES = 2L * 1024L * 1024L * 1024L // 2 GB stream walk cap (zero RAM skip)

    private val LRC_TAG_PATTERN = Regex("""\[\d{1,2}:\d{2}(?:[.:]\d{1,3})?]""")
    private val ELRC_TAG_PATTERN = Regex("""<\d{1,2}:\d{2}(?:[.:]\d{1,3})?>""")

    fun extractLyrics(inputStream: InputStream): EmbeddedLyricsResult? {
        return runCatching {
            val probe = ByteArray(12)
            val read = readFully(inputStream, probe, 0, probe.size)
            if (read < 8) return null

            when {
                // FLAC: "fLaC"
                isFlacMagic(probe, 0) -> {
                    extractFromFlac(PrefixedInputStream(probe, 4, read - 4, inputStream))
                }

                // ID3v2 tag (MP3, AIFF, or ID3-wrapped FLAC): "ID3"
                probe[0] == 'I'.code.toByte() &&
                    probe[1] == 'D'.code.toByte() &&
                    probe[2] == '3'.code.toByte() &&
                    read >= 10 -> {
                    extractFromId3v2OrWrappedFlac(probe, read, inputStream)
                }

                // MP4 / M4A / ALAC: box type "ftyp" at offset 4
                probe[4] == 'f'.code.toByte() &&
                    probe[5] == 't'.code.toByte() &&
                    probe[6] == 'y'.code.toByte() &&
                    probe[7] == 'p'.code.toByte() -> {
                    extractFromMp4(PrefixedInputStream(probe, 0, read, inputStream))
                }

                else -> null
            }
        }.getOrNull()
    }

    // -------------------------------------------------------------------------
    // FLAC (Vorbis Comment — Metadata Block Type 4)
    // -------------------------------------------------------------------------

    private fun extractFromFlac(stream: InputStream): EmbeddedLyricsResult? {
        val blockHeader = ByteArray(4)
        var bestCandidate: RankedCandidate? = null

        while (readFully(stream, blockHeader, 0, 4) == 4) {
            val isLast = (blockHeader[0].toInt() and 0x80) != 0
            val blockType = blockHeader[0].toInt() and 0x7F
            val blockSize = ((blockHeader[1].toInt() and 0xFF) shl 16) or
                ((blockHeader[2].toInt() and 0xFF) shl 8) or
                (blockHeader[3].toInt() and 0xFF)

            if (blockSize < 0) return bestCandidate?.result

            if (blockType == 4 && blockSize in 8..MAX_VORBIS_BLOCK_BYTES) {
                val payload = ByteArray(blockSize)
                if (readFully(stream, payload, 0, blockSize) != blockSize) break
                val found = parseVorbisCommentLyrics(payload)
                if (found != null && (bestCandidate == null || found.score > bestCandidate.score)) {
                    bestCandidate = found
                }
            } else {
                if (!skipExact(stream, blockSize.toLong())) break
            }

            if (isLast) break
        }
        return bestCandidate?.result
    }

    private fun parseVorbisCommentLyrics(data: ByteArray): RankedCandidate? {
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        if (bb.remaining() < 8) return null

        val vendorLen = bb.int
        if (vendorLen < 0 || vendorLen > bb.remaining()) return null
        bb.position(bb.position() + vendorLen)

        if (bb.remaining() < 4) return null
        val commentCount = bb.int
        if (commentCount <= 0 || commentCount > 65_536) return null

        var best: RankedCandidate? = null
        for (i in 0 until commentCount) {
            if (bb.remaining() < 4) break
            val len = bb.int
            if (len < 0 || len > bb.remaining()) break
            if (len > MAX_LYRICS_PAYLOAD_BYTES) {
                bb.position(bb.position() + len)
                continue
            }
            val bytes = ByteArray(len)
            bb.get(bytes)

            val eqIdx = bytes.indexOf('='.code.toByte())
            if (eqIdx <= 0) continue

            val key = String(bytes, 0, eqIdx, Charsets.US_ASCII).trim().uppercase()
            if (!isLyricsTagKey(key)) continue

            val value = String(bytes, eqIdx + 1, bytes.size - eqIdx - 1, Charsets.UTF_8)
                .removePrefix("\uFEFF")
                .trim()
            if (value.isBlank()) continue

            val keyBonus = when {
                key == "SYNCEDLYRICS" || key.startsWith("SYNCEDLYRICS") -> 3
                key == "LYRICS" || key.startsWith("LYRICS") -> 2
                else -> 1
            }
            val candidate = RankedCandidate(
                score = scoreRawLyricsText(value) * 10 + keyBonus,
                result = EmbeddedLyricsResult.TextTag(value, "FLAC $key")
            )
            if (best == null || candidate.score > best.score) {
                best = candidate
            }
        }
        return best
    }

    // -------------------------------------------------------------------------
    // ID3v2.3 / ID3v2.4 (MP3 / AIFF / ID3-wrapped FLAC)
    // -------------------------------------------------------------------------

    private fun extractFromId3v2OrWrappedFlac(
        probe: ByteArray,
        probeLen: Int,
        stream: InputStream
    ): EmbeddedLyricsResult? {
        val majorVersion = probe[3].toInt() and 0xFF
        val flags = probe[5].toInt() and 0xFF
        val tagSize = syncSafeInt(probe[6], probe[7], probe[8], probe[9])
        if (majorVersion !in 3..4 || tagSize <= 0 || tagSize > MAX_ID3_TAG_BYTES) return null

        val buffered = PrefixedInputStream(probe, 10, probeLen - 10, stream)
        var remaining = tagSize

        // Skip optional ID3v2 extended header if flag bit 6 (0x40) is set
        if ((flags and 0x40) != 0 && remaining >= 4) {
            val extHeader = ByteArray(4)
            if (readFully(buffered, extHeader, 0, 4) != 4) return null
            remaining -= 4
            val extSize = if (majorVersion == 4) {
                (syncSafeInt(extHeader[0], extHeader[1], extHeader[2], extHeader[3]) - 4).coerceAtLeast(0)
            } else {
                ByteBuffer.wrap(extHeader).order(ByteOrder.BIG_ENDIAN).int.coerceAtLeast(0)
            }
            if (extSize > remaining || !skipExact(buffered, extSize.toLong())) return null
            remaining -= extSize
        }

        val frameHeader = ByteArray(10)
        var best: RankedCandidate? = null

        while (remaining >= 10) {
            if (readFully(buffered, frameHeader, 0, 10) != 10) {
                remaining = 0
                break
            }
            remaining -= 10

            // Padding reached
            if (frameHeader[0].toInt() == 0 && frameHeader[1].toInt() == 0) break

            val frameId = String(frameHeader, 0, 4, Charsets.US_ASCII)
            val rawFrameSize = if (majorVersion == 4) {
                syncSafeInt(frameHeader[4], frameHeader[5], frameHeader[6], frameHeader[7])
            } else {
                ByteBuffer.wrap(frameHeader, 4, 4).order(ByteOrder.BIG_ENDIAN).int
            }
            val frameFlagsLow = frameHeader[9].toInt() and 0xFF

            if (rawFrameSize <= 0 || rawFrameSize > remaining) break

            val isTargetFrame = frameId == "USLT" || frameId == "SYLT" || frameId == "TXXX"
            if (isTargetFrame && rawFrameSize <= MAX_LYRICS_PAYLOAD_BYTES) {
                val frameData = ByteArray(rawFrameSize)
                if (readFully(buffered, frameData, 0, rawFrameSize) != rawFrameSize) {
                    remaining = 0
                    break
                }
                val payload = stripId3v24FrameFormatBytes(frameData, majorVersion, frameFlagsLow)
                val candidate = when (frameId) {
                    "SYLT" -> parseId3SyltFrame(payload)
                    "USLT" -> parseId3UsltFrame(payload)
                    "TXXX" -> parseId3TxxxFrame(payload)
                    else -> null
                }
                if (candidate != null && (best == null || candidate.score > best.score)) {
                    best = candidate
                }
            } else {
                if (!skipExact(buffered, rawFrameSize.toLong())) {
                    remaining = 0
                    break
                }
            }
            remaining -= rawFrameSize
        }

        if (best != null) return best.result

        // If nothing in ID3v2, skip any remaining padding and check for an ID3-wrapped FLAC stream
        if (remaining > 0 && !skipExact(buffered, remaining.toLong())) return null
        val postId3 = ByteArray(4)
        if (readFully(buffered, postId3, 0, 4) == 4 && isFlacMagic(postId3, 0)) {
            return extractFromFlac(buffered)
        }
        return null
    }

    private fun stripId3v24FrameFormatBytes(
        frameData: ByteArray,
        majorVersion: Int,
        frameFlagsLow: Int
    ): ByteArray {
        var data = frameData
        if (majorVersion == 4) {
            // Bit 1 (0x02): frame-level unsynchronisation
            if ((frameFlagsLow and 0x02) != 0) {
                data = deunsynchronise(data)
            }
            // Bit 0 (0x01): 4-byte syncsafe data length indicator prepended
            if ((frameFlagsLow and 0x01) != 0 && data.size > 4) {
                data = data.copyOfRange(4, data.size)
            }
        }
        return data
    }

    private fun deunsynchronise(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size)
        var i = 0
        while (i < data.size) {
            out.write(data[i].toInt() and 0xFF)
            if (data[i] == 0xFF.toByte() && i + 1 < data.size && data[i + 1] == 0x00.toByte()) {
                i += 2
            } else {
                i++
            }
        }
        return out.toByteArray()
    }

    private fun parseId3UsltFrame(data: ByteArray): RankedCandidate? {
        if (data.size < 6) return null
        val encoding = data[0].toInt() and 0xFF
        // Bytes 1..3 are ISO-639-2 language code; descriptor starts at index 4
        val (_, textStart) = readNullTerminatedId3String(data, 4, encoding) ?: return null
        if (textStart >= data.size) return null

        val lyrics = decodeId3String(data, textStart, data.size - textStart, encoding)
            .removePrefix("\uFEFF")
            .trim()
        if (lyrics.isBlank()) return null

        return RankedCandidate(
            score = scoreRawLyricsText(lyrics) * 10 + 2,
            result = EmbeddedLyricsResult.TextTag(lyrics, "ID3v2 USLT")
        )
    }

    private fun parseId3TxxxFrame(data: ByteArray): RankedCandidate? {
        if (data.size < 4) return null
        val encoding = data[0].toInt() and 0xFF
        val (desc, valueStart) = readNullTerminatedId3String(data, 1, encoding) ?: return null
        val key = desc.trim().uppercase()
        if (!isLyricsTagKey(key) || valueStart >= data.size) return null

        val value = decodeId3String(data, valueStart, data.size - valueStart, encoding)
            .removePrefix("\uFEFF")
            .trim()
        if (value.isBlank()) return null

        val keyBonus = if (key.startsWith("SYNCED")) 3 else 1
        return RankedCandidate(
            score = scoreRawLyricsText(value) * 10 + keyBonus,
            result = EmbeddedLyricsResult.TextTag(value, "ID3v2 TXXX:$key")
        )
    }

    private fun parseId3SyltFrame(data: ByteArray): RankedCandidate? {
        if (data.size < 10) return null
        val encoding = data[0].toInt() and 0xFF
        // Bytes 1..3: language code
        val timestampFormat = data[4].toInt() and 0xFF
        val contentType = data[5].toInt() and 0xFF
        // Only millisecond timestamps (format == 2) can be accurately synced to Media3 position
        if (timestampFormat != 2) return null
        // Accept Other (0), Lyrics (1), Text Transcription (2)
        if (contentType !in 0..2) return null

        val (_, entriesStart) = readNullTerminatedId3String(data, 6, encoding) ?: return null
        if (entriesStart >= data.size) return null

        val rawEntries = mutableListOf<Pair<String, Long>>()
        var idx = entriesStart
        while (idx < data.size) {
            val (segment, afterNull) = readNullTerminatedId3String(data, idx, encoding) ?: break
            if (afterNull + 4 > data.size) break
            val tsMs = ByteBuffer.wrap(data, afterNull, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
            rawEntries.add(segment to tsMs)
            idx = afterNull + 4
        }

        if (rawEntries.isEmpty()) return null

        // Determine if SYLT entries represent line-level sync or syllable-chunk sync
        val hasExplicitNewlineSplits = rawEntries.any { it.first.contains('\n') || it.first.contains('\r') }
        val multipleSegmentsPerLine = hasExplicitNewlineSplits && rawEntries.count {
            !it.first.startsWith("\n") && !it.first.startsWith("\r")
        } > rawEntries.count { it.first.contains('\n') || it.first.contains('\r') }

        val builtLines = if (multipleSegmentsPerLine) {
            buildSyllableSyltLines(rawEntries)
        } else {
            rawEntries.mapNotNull { (text, ts) ->
                val cleaned = text.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ').trim()
                if (cleaned.isEmpty()) null else LyricsLine(startMs = ts, endMs = -1L, fullText = cleaned)
            }
        }

        if (builtLines.isEmpty()) return null
        val finalized = LyricsParserEngine.finalizeLineEndTimes(builtLines.sortedBy { it.startMs })
        val hasSyllables = finalized.any { it.hasSyllables }

        // Score: syllable SYLT = 35 (matches ELRC tier), line SYLT = 25 (beats plain USLT=12, yields to TTML=42)
        val score = if (hasSyllables) 35 else 25
        return RankedCandidate(
            score = score,
            result = EmbeddedLyricsResult.SyncedSylt(
                lines = finalized,
                hasSyllables = hasSyllables,
                tagLabel = "ID3v2 SYLT"
            )
        )
    }

    private fun buildSyllableSyltLines(entries: List<Pair<String, Long>>): List<LyricsLine> {
        val result = mutableListOf<LyricsLine>()
        val currentSyllables = mutableListOf<LyricsSyllable>()
        val currentText = StringBuilder()

        fun flushCurrentLine() {
            val cleaned = currentText.toString().replace(Regex("""\s{2,}"""), " ").trim()
            if (cleaned.isNotEmpty() && currentSyllables.isNotEmpty()) {
                result.add(
                    LyricsLine(
                        startMs = currentSyllables.first().startMs,
                        endMs = -1L,
                        fullText = cleaned,
                        syllables = currentSyllables.toList()
                    )
                )
            }
            currentSyllables.clear()
            currentText.clear()
        }

        for ((rawText, tsMs) in entries) {
            val startsNewLine = rawText.startsWith("\n") || rawText.startsWith("\r")
            val endsLine = rawText.endsWith("\n") || rawText.endsWith("\r")
            if (startsNewLine && currentSyllables.isNotEmpty()) {
                flushCurrentLine()
            }
            val cleaned = rawText.replace("\r", "").replace("\n", "")
            if (cleaned.isNotEmpty()) {
                currentText.append(cleaned)
                currentSyllables.add(LyricsSyllable(text = cleaned, startMs = tsMs, endMs = -1L))
            }
            if (endsLine && currentSyllables.isNotEmpty()) {
                flushCurrentLine()
            }
        }
        flushCurrentLine()
        return result
    }

    // -------------------------------------------------------------------------
    // MP4 / M4A / ALAC (ISO BMFF Atom Walk)
    // -------------------------------------------------------------------------

    private fun extractFromMp4(stream: InputStream): EmbeddedLyricsResult? {
        return scanMp4Containers(
            stream = stream,
            limitBytes = MAX_MP4_SCAN_BYTES,
            depth = 0,
            insideLyricsAtom = false
        )?.result
    }

    private fun scanMp4Containers(
        stream: InputStream,
        limitBytes: Long,
        depth: Int,
        insideLyricsAtom: Boolean
    ): RankedCandidate? {
        if (depth > 8) return null
        var consumed = 0L
        val header = ByteArray(8)
        var best: RankedCandidate? = null

        while (consumed + 8L <= limitBytes) {
            if (readFully(stream, header, 0, 8) != 8) break

            val rawSize32 = ByteBuffer.wrap(header, 0, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
            var headerSize = 8L
            val boxSize: Long = when (rawSize32) {
                0L -> limitBytes - consumed
                1L -> {
                    if (consumed + 16L > limitBytes) break
                    val ext = ByteArray(8)
                    if (readFully(stream, ext, 0, 8) != 8) break
                    headerSize = 16L
                    ByteBuffer.wrap(ext).order(ByteOrder.BIG_ENDIAN).long
                }
                else -> rawSize32
            }

            if (boxSize < headerSize) break
            val payloadSize = boxSize - headerSize
            if (payloadSize > limitBytes - consumed - headerSize) break
            consumed += boxSize

            val b0 = header[4].toInt() and 0xFF
            val b1 = header[5].toInt() and 0xFF
            val b2 = header[6].toInt() and 0xFF
            val b3 = header[7].toInt() and 0xFF
            val isCopyrightLyr = (b0 == 0xA9 && b1 == 'l'.code && b2 == 'y'.code && b3 == 'r'.code)
            val boxType = String(header, 4, 4, Charsets.US_ASCII)

            when {
                boxType == "moov" || boxType == "udta" || boxType == "ilst" -> {
                    val found = scanMp4Containers(stream, payloadSize, depth + 1, insideLyricsAtom = false)
                    if (found != null && (best == null || found.score > best.score)) best = found
                }

                boxType == "meta" -> {
                    // FullBox: 4-byte version/flags precedes child atoms
                    if (payloadSize > 4L) {
                        if (!skipExact(stream, 4L)) break
                        val found = scanMp4Containers(stream, payloadSize - 4L, depth + 1, insideLyricsAtom = false)
                        if (found != null && (best == null || found.score > best.score)) best = found
                    } else {
                        if (!skipExact(stream, payloadSize)) break
                    }
                }

                isCopyrightLyr -> {
                    val found = scanMp4Containers(stream, payloadSize, depth + 1, insideLyricsAtom = true)
                    if (found != null && (best == null || found.score > best.score)) best = found
                }

                boxType == "----" && payloadSize in 16L..MAX_LYRICS_PAYLOAD_BYTES.toLong() -> {
                    val atomBytes = ByteArray(payloadSize.toInt())
                    if (readFully(stream, atomBytes, 0, atomBytes.size) != atomBytes.size) break
                    val found = parseMp4FreeformLyricsAtom(atomBytes)
                    if (found != null && (best == null || found.score > best.score)) best = found
                }

                boxType == "data" && insideLyricsAtom && payloadSize in 9L..MAX_LYRICS_PAYLOAD_BYTES.toLong() -> {
                    val dataBytes = ByteArray(payloadSize.toInt())
                    if (readFully(stream, dataBytes, 0, dataBytes.size) != dataBytes.size) break
                    val text = decodeMp4DataPayload(dataBytes)
                    if (!text.isNullOrBlank()) {
                        val cand = RankedCandidate(
                            score = scoreRawLyricsText(text) * 10 + 3,
                            result = EmbeddedLyricsResult.TextTag(text, "M4A ©lyr")
                        )
                        if (best == null || cand.score > best.score) best = cand
                    }
                }

                else -> {
                    if (!skipExact(stream, payloadSize)) break
                }
            }
        }
        return best
    }

    private fun parseMp4FreeformLyricsAtom(atomBytes: ByteArray): RankedCandidate? {
        var offset = 0
        var nameValue = ""
        var dataText: String? = null

        while (offset + 8 <= atomBytes.size) {
            val size = ByteBuffer.wrap(atomBytes, offset, 4).order(ByteOrder.BIG_ENDIAN).int
            if (size < 8 || offset + size > atomBytes.size) break
            val type = String(atomBytes, offset + 4, 4, Charsets.US_ASCII)
            val payloadStart = offset + 8
            val payloadLen = size - 8

            when (type) {
                "name" -> {
                    if (payloadLen > 4) {
                        nameValue = String(atomBytes, payloadStart + 4, payloadLen - 4, Charsets.UTF_8).trim()
                    }
                }
                "data" -> {
                    val sub = atomBytes.copyOfRange(payloadStart, payloadStart + payloadLen)
                    dataText = decodeMp4DataPayload(sub)
                }
            }
            offset += size
        }

        val upperName = nameValue.uppercase()
        if (dataText.isNullOrBlank() || !isLyricsTagKey(upperName)) return null
        return RankedCandidate(
            score = scoreRawLyricsText(dataText) * 10 + 2,
            result = EmbeddedLyricsResult.TextTag(dataText, "M4A $upperName")
        )
    }

    private fun decodeMp4DataPayload(dataBoxPayload: ByteArray): String? {
        if (dataBoxPayload.size <= 8) return null
        val typeIndicator = ByteBuffer.wrap(dataBoxPayload, 0, 4).order(ByteOrder.BIG_ENDIAN).int
        val charset = when (typeIndicator) {
            2 -> Charsets.UTF_16BE
            else -> Charsets.UTF_8
        }
        return String(dataBoxPayload, 8, dataBoxPayload.size - 8, charset)
            .removePrefix("\uFEFF")
            .trim()
            .takeIf { it.isNotBlank() }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private data class RankedCandidate(
        val score: Int,
        val result: EmbeddedLyricsResult
    )

    private fun isLyricsTagKey(upperKey: String): Boolean {
        return upperKey == "LYRICS" ||
            upperKey == "SYNCEDLYRICS" ||
            upperKey == "UNSYNCEDLYRICS" ||
            upperKey == "UNSYNCED LYRICS" ||
            upperKey == "SYNCED LYRICS" ||
            upperKey == "USLT" ||
            upperKey == "SYLT" ||
            upperKey.startsWith("LYRICS-") ||
            upperKey.startsWith("LYRICS:") ||
            upperKey.startsWith("SYNCEDLYRICS-") ||
            upperKey.startsWith("UNSYNCEDLYRICS-")
    }

    /**
     * Ranks raw tag text by richness so synced TTML/ELRC/LRC always wins over plain unsynced text
     * when a file carries both `UNSYNCEDLYRICS` and `SYNCEDLYRICS`.
     */
    private fun scoreRawLyricsText(text: String): Int {
        return when {
            text.contains("<tt", ignoreCase = true) && text.contains("<p", ignoreCase = true) -> 4
            LRC_TAG_PATTERN.containsMatchIn(text) && ELRC_TAG_PATTERN.containsMatchIn(text) -> 3
            LRC_TAG_PATTERN.containsMatchIn(text) -> 2
            else -> 1
        }
    }

    private fun isFlacMagic(buf: ByteArray, offset: Int): Boolean {
        return offset + 4 <= buf.size &&
            buf[offset] == 'f'.code.toByte() &&
            buf[offset + 1] == 'L'.code.toByte() &&
            buf[offset + 2] == 'a'.code.toByte() &&
            buf[offset + 3] == 'C'.code.toByte()
    }

    private fun readNullTerminatedId3String(
        data: ByteArray,
        startOffset: Int,
        encoding: Int
    ): Pair<String, Int>? {
        if (startOffset >= data.size) return null
        return if (encoding == 1 || encoding == 2) {
            var i = startOffset
            while (i + 1 < data.size && !(data[i] == 0.toByte() && data[i + 1] == 0.toByte())) {
                i += 2
            }
            if (i + 1 >= data.size) return null
            val text = decodeId3String(data, startOffset, i - startOffset, encoding)
            text to (i + 2)
        } else {
            var i = startOffset
            while (i < data.size && data[i] != 0.toByte()) {
                i++
            }
            if (i >= data.size) return null
            val text = decodeId3String(data, startOffset, i - startOffset, encoding)
            text to (i + 1)
        }
    }

    private fun decodeId3String(data: ByteArray, offset: Int, length: Int, encoding: Int): String {
        if (length <= 0) return ""
        return when (encoding) {
            0 -> String(data, offset, length, Charsets.ISO_8859_1)
            1 -> {
                // UTF-16 with BOM
                if (length >= 2 && data[offset] == 0xFF.toByte() && data[offset + 1] == 0xFE.toByte()) {
                    String(data, offset + 2, length - 2, Charsets.UTF_16LE)
                } else if (length >= 2 && data[offset] == 0xFE.toByte() && data[offset + 1] == 0xFF.toByte()) {
                    String(data, offset + 2, length - 2, Charsets.UTF_16BE)
                } else {
                    String(data, offset, length, Charset.forName("UTF-16"))
                }
            }
            2 -> String(data, offset, length, Charsets.UTF_16BE)
            else -> String(data, offset, length, Charsets.UTF_8)
        }
    }

    private fun syncSafeInt(b0: Byte, b1: Byte, b2: Byte, b3: Byte): Int {
        return ((b0.toInt() and 0x7F) shl 21) or
            ((b1.toInt() and 0x7F) shl 14) or
            ((b2.toInt() and 0x7F) shl 7) or
            (b3.toInt() and 0x7F)
    }

    private fun readFully(stream: InputStream, dest: ByteArray, offset: Int, length: Int): Int {
        var total = 0
        while (total < length) {
            val n = stream.read(dest, offset + total, length - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun skipExact(stream: InputStream, bytesToSkip: Long): Boolean {
        var remaining = bytesToSkip
        val scratch = ByteArray(8192)
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val n = stream.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
                if (n <= 0) return false
                remaining -= n
            }
        }
        return true
    }

    private class PrefixedInputStream(
        private val prefix: ByteArray,
        private var pos: Int,
        private var remaining: Int,
        private val delegate: InputStream
    ) : InputStream() {
        override fun read(): Int {
            if (remaining > 0) {
                remaining--
                return prefix[pos++].toInt() and 0xFF
            }
            return delegate.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (remaining > 0) {
                val toCopy = minOf(len, remaining)
                System.arraycopy(prefix, pos, b, off, toCopy)
                pos += toCopy
                remaining -= toCopy
                return toCopy
            }
            return delegate.read(b, off, len)
        }
    }
}
