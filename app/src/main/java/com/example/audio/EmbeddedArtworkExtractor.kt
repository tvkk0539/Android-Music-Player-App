package com.example.audio

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin binary artwork extractor for FLAC (METADATA_BLOCK_PICTURE),
 * ID3v2 MP3/AIFF (APIC), and MP4/M4A/ALAC (covr) streams.
 *
 * Avoids MediaMetadataRetriever.embeddedPicture(), which logs native JNI errors
 * ("E/MediaMetadataRetrieverJNI: getEmbeddedPicture: Call to getEmbeddedPicture failed.")
 * whenever a file lacks embedded art or uses a format Stagefright doesn't parse.
 */
object EmbeddedArtworkExtractor {

    private const val MAX_ARTWORK_BYTES = 12 * 1024 * 1024 // 12 MB safety cap

    fun extractArtworkBytes(inputStream: InputStream): ByteArray? {
        return runCatching {
            val probe = ByteArray(12)
            val read = readFully(inputStream, probe, 0, probe.size)
            if (read < 8) return null

            when {
                // FLAC: "fLaC"
                probe[0] == 'f'.code.toByte() &&
                    probe[1] == 'L'.code.toByte() &&
                    probe[2] == 'a'.code.toByte() &&
                    probe[3] == 'C'.code.toByte() -> {
                    extractFromFlac(probe, read, inputStream)
                }

                // ID3v2 tag (MP3, some FLAC/WAV wrappers): "ID3"
                probe[0] == 'I'.code.toByte() &&
                    probe[1] == 'D'.code.toByte() &&
                    probe[2] == '3'.code.toByte() &&
                    read >= 10 -> {
                    extractFromId3v2(probe, read, inputStream)
                }

                // MP4 / M4A / ALAC: box type "ftyp" at offset 4
                probe[4] == 'f'.code.toByte() &&
                    probe[5] == 't'.code.toByte() &&
                    probe[6] == 'y'.code.toByte() &&
                    probe[7] == 'p'.code.toByte() -> {
                    extractFromMp4(probe, read, inputStream)
                }

                else -> null
            }
        }.getOrNull()
    }

    private fun extractFromFlac(probe: ByteArray, probeLen: Int, stream: InputStream): ByteArray? {
        // First 4 bytes are "fLaC"; remaining bytes in probe belong to first block header/body
        val buffered = PrefixedInputStream(probe, 4, probeLen - 4, stream)
        val blockHeader = ByteArray(4)

        while (readFully(buffered, blockHeader, 0, 4) == 4) {
            val isLast = (blockHeader[0].toInt() and 0x80) != 0
            val blockType = blockHeader[0].toInt() and 0x7F
            val blockSize = ((blockHeader[1].toInt() and 0xFF) shl 16) or
                ((blockHeader[2].toInt() and 0xFF) shl 8) or
                (blockHeader[3].toInt() and 0xFF)

            if (blockSize < 0 || blockSize > MAX_ARTWORK_BYTES + 4096) return null

            if (blockType == 6) { // METADATA_BLOCK_PICTURE
                val payload = ByteArray(blockSize)
                if (readFully(buffered, payload, 0, blockSize) != blockSize) return null
                parseFlacPictureBlock(payload)?.let { return it }
            } else {
                if (!skipExact(buffered, blockSize.toLong())) return null
            }

            if (isLast) break
        }
        return null
    }

    private fun parseFlacPictureBlock(data: ByteArray): ByteArray? {
        if (data.size < 32) return null
        val bb = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        bb.int // picture type (3 = front cover, etc.)
        val mimeLen = bb.int
        if (mimeLen < 0 || bb.remaining() < mimeLen + 4) return null
        bb.position(bb.position() + mimeLen)
        val descLen = bb.int
        if (descLen < 0 || bb.remaining() < descLen + 20) return null
        bb.position(bb.position() + descLen)
        bb.int // width
        bb.int // height
        bb.int // color depth
        bb.int // indexed colors
        val picLen = bb.int
        if (picLen <= 0 || picLen > MAX_ARTWORK_BYTES || bb.remaining() < picLen) return null
        val bytes = ByteArray(picLen)
        bb.get(bytes)
        return bytes.takeIf { looksLikeImage(it) }
    }

    private fun extractFromId3v2(probe: ByteArray, probeLen: Int, stream: InputStream): ByteArray? {
        val majorVersion = probe[3].toInt() and 0xFF
        if (majorVersion !in 3..4) return null

        val tagSize = syncSafeInt(probe[6], probe[7], probe[8], probe[9])
        if (tagSize <= 0 || tagSize > MAX_ARTWORK_BYTES + 1024 * 1024) return null

        val buffered = PrefixedInputStream(probe, 10, probeLen - 10, stream)
        var remaining = tagSize
        val frameHeader = ByteArray(10)

        while (remaining >= 10) {
            if (readFully(buffered, frameHeader, 0, 10) != 10) break
            remaining -= 10

            // Padding reached
            if (frameHeader[0].toInt() == 0 && frameHeader[1].toInt() == 0) break

            val frameId = String(frameHeader, 0, 4, Charsets.US_ASCII)
            val frameSize = if (majorVersion == 4) {
                syncSafeInt(frameHeader[4], frameHeader[5], frameHeader[6], frameHeader[7])
            } else {
                ByteBuffer.wrap(frameHeader, 4, 4).order(ByteOrder.BIG_ENDIAN).int
            }

            if (frameSize <= 0 || frameSize > remaining || frameSize > MAX_ARTWORK_BYTES + 4096) break

            if (frameId == "APIC") {
                val frameData = ByteArray(frameSize)
                if (readFully(buffered, frameData, 0, frameSize) != frameSize) return null
                parseId3ApicFrame(frameData)?.let { return it }
            } else {
                if (!skipExact(buffered, frameSize.toLong())) break
            }
            remaining -= frameSize
        }
        return null
    }

    private fun parseId3ApicFrame(data: ByteArray): ByteArray? {
        if (data.size < 16) return null
        val encoding = data[0].toInt() and 0xFF
        var idx = 1
        // Skip null-terminated MIME string
        while (idx < data.size && data[idx] != 0.toByte()) idx++
        idx++ // skip null terminator
        if (idx >= data.size) return null
        idx++ // skip picture type byte
        if (idx >= data.size) return null

        // Skip null-terminated description (UTF-16 uses double-null terminator)
        if (encoding == 1 || encoding == 2) {
            while (idx + 1 < data.size && !(data[idx] == 0.toByte() && data[idx + 1] == 0.toByte())) {
                idx += 2
            }
            idx += 2
        } else {
            while (idx < data.size && data[idx] != 0.toByte()) idx++
            idx++
        }

        if (idx >= data.size) return null
        val picBytes = data.copyOfRange(idx, data.size)
        return picBytes.takeIf { looksLikeImage(it) }
    }

    private fun extractFromMp4(probe: ByteArray, probeLen: Int, stream: InputStream): ByteArray? {
        // Scan top-level and metadata container atoms up to a safe header window
        val buffered = PrefixedInputStream(probe, 0, probeLen, stream)
        return scanMp4Containers(buffered, limitBytes = 16L * 1024L * 1024L, depth = 0)
    }

    private fun scanMp4Containers(stream: InputStream, limitBytes: Long, depth: Int): ByteArray? {
        if (depth > 6) return null
        var consumed = 0L
        val header = ByteArray(8)

        while (consumed + 8 <= limitBytes) {
            if (readFully(stream, header, 0, 8) != 8) return null
            val rawSize = ByteBuffer.wrap(header, 0, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
            val boxType = String(header, 4, 4, Charsets.US_ASCII)
            if (rawSize < 8L) return null

            val payloadSize = rawSize - 8L
            consumed += rawSize

            when (boxType) {
                "moov", "udta", "ilst", "covr" -> {
                    scanMp4Containers(stream, payloadSize, depth + 1)?.let { return it }
                }
                "meta" -> {
                    // FullBox: 4-byte version/flags before child boxes
                    if (payloadSize > 4L) {
                        if (!skipExact(stream, 4L)) return null
                        scanMp4Containers(stream, payloadSize - 4L, depth + 1)?.let { return it }
                    }
                }
                "data" -> {
                    // Inside covr: 8-byte header (type + locale) followed by JPEG/PNG image bytes
                    if (payloadSize in 16L..MAX_ARTWORK_BYTES.toLong()) {
                        val dataBytes = ByteArray(payloadSize.toInt())
                        if (readFully(stream, dataBytes, 0, dataBytes.size) == dataBytes.size) {
                            val img = dataBytes.copyOfRange(8, dataBytes.size)
                            if (looksLikeImage(img)) return img
                        }
                    } else {
                        if (!skipExact(stream, payloadSize)) return null
                    }
                }
                else -> {
                    if (!skipExact(stream, payloadSize)) return null
                }
            }
        }
        return null
    }

    private fun looksLikeImage(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        val isJpeg = bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
        val isPng = bytes[0] == 0x89.toByte() &&
            bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'N'.code.toByte() &&
            bytes[3] == 'G'.code.toByte()
        val isWebp = bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte()
        return isJpeg || isPng || isWebp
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
        val scratch = ByteArray(4096)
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
