package com.example.audio

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class ParsedAudioHeader(
    val codec: String,
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
    val channels: Int = 2,
    val durationMs: Long = 0L,
    val bitrateKbps: Int = 0,
    val isLossless: Boolean = false
) {
    val isHiRes: Boolean
        get() = isLossless && (bitDepth >= 24 || sampleRateHz > 48_000)
}

object AudioHeaderParser {

    val SUPPORTED_EXTENSIONS = setOf(
        "flac", "wav", "wave", "aiff", "aif", "alac", "m4a", "mp3", "ogg", "opus", "wv", "dsf"
    )

    fun isAudioFileName(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext in SUPPORTED_EXTENSIONS
    }

    fun inferCodecFromExtension(fileName: String): Pair<String, Boolean> {
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "flac" -> "FLAC" to true
            "wav", "wave" -> "WAV" to true
            "aiff", "aif" -> "AIFF" to true
            "alac" -> "ALAC" to true
            "wv" -> "WAVPACK" to true
            "dsf" -> "DSD" to true
            "m4a" -> "M4A" to false
            "opus" -> "OPUS" to false
            "ogg" -> "VORBIS" to false
            "mp3" -> "MP3" to false
            else -> "AUDIO" to false
        }
    }

    /**
     * Parses raw binary headers for FLAC (STREAMINFO, including ID3v2-prefixed FLACs) and
     * WAV (RIFF fmt/data, including extended broadcast/studio chunks) to extract genuine
     * sample rate, bit depth, channels, and exact duration.
     */
    fun parseStreamHeader(
        inputStream: InputStream,
        fileName: String,
        fileSizeBytes: Long
    ): ParsedAudioHeader {
        val (inferredCodec, inferredLossless) = inferCodecFromExtension(fileName)
        var headerBuf = ByteArray(4096)
        var read = runCatching { readFullyUpTo(inputStream, headerBuf) }.getOrDefault(0)
        if (read < 12) {
            return ParsedAudioHeader(codec = inferredCodec, isLossless = inferredLossless)
        }

        // Handle ID3v2 tags prepended before FLAC or WAV audio streams
        if (headerBuf[0] == 'I'.code.toByte() &&
            headerBuf[1] == 'D'.code.toByte() &&
            headerBuf[2] == '3'.code.toByte() &&
            read >= 10
        ) {
            val flags = headerBuf[5].toInt() and 0xFF
            val id3PayloadSize = ((headerBuf[6].toInt() and 0x7F) shl 21) or
                ((headerBuf[7].toInt() and 0x7F) shl 14) or
                ((headerBuf[8].toInt() and 0x7F) shl 7) or
                (headerBuf[9].toInt() and 0x7F)
            val footerSize = if ((flags and 0x10) != 0) 10 else 0
            val totalId3Size = 10L + id3PayloadSize.toLong() + footerSize.toLong()
            if (totalId3Size in 10L..32_000_000L) {
                val afterId3 = ByteArray(128)
                val postRead = if (totalId3Size < read) {
                    val start = totalId3Size.toInt()
                    val available = (read - start).coerceAtMost(afterId3.size)
                    System.arraycopy(headerBuf, start, afterId3, 0, available)
                    if (available < afterId3.size) {
                        available + runCatching {
                            readFullyUpToOffset(inputStream, afterId3, available)
                        }.getOrDefault(0)
                    } else {
                        available
                    }
                } else {
                    val toSkip = totalId3Size - read
                    val skipped = runCatching { skipExactly(inputStream, toSkip) }.getOrDefault(false)
                    if (skipped) runCatching { readFullyUpTo(inputStream, afterId3) }.getOrDefault(0) else 0
                }
                if (postRead >= 12) {
                    headerBuf = afterId3
                    read = postRead
                }
            }
        }

        // Check FLAC magic "fLaC"
        if (headerBuf[0] == 'f'.code.toByte() &&
            headerBuf[1] == 'L'.code.toByte() &&
            headerBuf[2] == 'a'.code.toByte() &&
            headerBuf[3] == 'C'.code.toByte() &&
            read >= 42
        ) {
            return parseFlacStreamInfo(headerBuf, fileSizeBytes)
        }

        // Check RIFF WAVE magic
        if (headerBuf[0] == 'R'.code.toByte() &&
            headerBuf[1] == 'I'.code.toByte() &&
            headerBuf[2] == 'F'.code.toByte() &&
            headerBuf[3] == 'F'.code.toByte() &&
            headerBuf[8] == 'W'.code.toByte() &&
            headerBuf[9] == 'A'.code.toByte() &&
            headerBuf[10] == 'V'.code.toByte() &&
            headerBuf[11] == 'E'.code.toByte()
        ) {
            return parseWavHeader(headerBuf, read, fileSizeBytes)
        }

        // Check AIFF / FORM magic
        if (headerBuf[0] == 'F'.code.toByte() &&
            headerBuf[1] == 'O'.code.toByte() &&
            headerBuf[2] == 'R'.code.toByte() &&
            headerBuf[3] == 'M'.code.toByte()
        ) {
            return ParsedAudioHeader(codec = "AIFF", isLossless = true)
        }

        return ParsedAudioHeader(codec = inferredCodec, isLossless = inferredLossless)
    }

    private fun parseFlacStreamInfo(buf: ByteArray, fileSizeBytes: Long): ParsedAudioHeader {
        // Metadata block header starts at offset 4:
        // byte 4: last-metadata-block flag (1 bit) + block type (7 bits). Type 0 = STREAMINFO.
        val blockType = buf[4].toInt() and 0x7F
        if (blockType != 0) {
            return ParsedAudioHeader(codec = "FLAC", isLossless = true)
        }
        // STREAMINFO payload starts at offset 8 (34 bytes total):
        // Bytes 8..9: minBlockSize
        // Bytes 10..11: maxBlockSize
        // Bytes 12..14: minFrameSize
        // Bytes 15..17: maxFrameSize
        // Bytes 18..25 (64 bits):
        //   20 bits: sampleRate
        //   3 bits:  channels - 1
        //   5 bits:  bitsPerSample - 1
        //   36 bits: totalSamples
        val b18 = buf[18].toLong() and 0xFF
        val b19 = buf[19].toLong() and 0xFF
        val b20 = buf[20].toLong() and 0xFF
        val b21 = buf[21].toLong() and 0xFF
        val b22 = buf[22].toLong() and 0xFF
        val b23 = buf[23].toLong() and 0xFF
        val b24 = buf[24].toLong() and 0xFF
        val b25 = buf[25].toLong() and 0xFF

        val sampleRate = ((b18 shl 12) or (b19 shl 4) or (b20 shr 4)).toInt()
        val channels = (((b20 shr 1) and 0x07) + 1).toInt()
        val bitDepth = ((((b20 and 0x01) shl 4) or (b21 shr 4)) + 1).toInt()
        val totalSamples = ((b21 and 0x0F) shl 32) or
            (b22 shl 24) or (b23 shl 16) or (b24 shl 8) or b25

        val durationMs = if (sampleRate > 0 && totalSamples > 0) {
            (totalSamples * 1000L) / sampleRate
        } else {
            0L
        }
        val bitrateKbps = if (durationMs > 0 && fileSizeBytes > 0) {
            ((fileSizeBytes * 8L) / durationMs).toInt()
        } else {
            0
        }

        return ParsedAudioHeader(
            codec = "FLAC",
            sampleRateHz = sampleRate,
            bitDepth = bitDepth,
            channels = channels,
            durationMs = durationMs,
            bitrateKbps = bitrateKbps,
            isLossless = true
        )
    }

    private fun parseWavHeader(buf: ByteArray, length: Int, fileSizeBytes: Long): ParsedAudioHeader {
        var offset = 12
        var channels = 2
        var sampleRate = 0
        var bitDepth = 0
        var byteRate = 0
        var dataSize = 0L

        while (offset + 8 <= length) {
            val chunkId = String(buf, offset, 4, Charsets.US_ASCII)
            val chunkSize = ByteBuffer.wrap(buf, offset + 4, 4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .int
                .toLong() and 0xFFFFFFFFL
            val chunkDataStart = offset + 8
            if (chunkId == "fmt " && chunkDataStart + 16 <= length) {
                val bb = ByteBuffer.wrap(buf, chunkDataStart, 16).order(ByteOrder.LITTLE_ENDIAN)
                bb.short // audioFormat
                channels = bb.short.toInt() and 0xFFFF
                sampleRate = bb.int
                byteRate = bb.int
                bb.short // blockAlign
                bitDepth = bb.short.toInt() and 0xFFFF
            } else if (chunkId == "data") {
                dataSize = chunkSize
                break
            }
            if (chunkSize <= 0L || chunkDataStart + chunkSize > length) break
            offset = (chunkDataStart + chunkSize).toInt()
            if (offset % 2 != 0) offset++
        }

        val effectiveDataSize = if (dataSize > 0) dataSize else (fileSizeBytes - 44).coerceAtLeast(0L)
        val durationMs = if (byteRate > 0 && effectiveDataSize > 0) {
            (effectiveDataSize * 1000L) / byteRate
        } else {
            0L
        }
        val bitrateKbps = if (byteRate > 0) (byteRate * 8) / 1000 else 0

        return ParsedAudioHeader(
            codec = "WAV",
            sampleRateHz = sampleRate,
            bitDepth = bitDepth,
            channels = channels,
            durationMs = durationMs,
            bitrateKbps = bitrateKbps,
            isLossless = true
        )
    }

    private fun readFullyUpTo(input: InputStream, dest: ByteArray): Int =
        readFullyUpToOffset(input, dest, 0)

    private fun readFullyUpToOffset(input: InputStream, dest: ByteArray, startOffset: Int): Int {
        var total = 0
        while (startOffset + total < dest.size) {
            val n = input.read(dest, startOffset + total, dest.size - (startOffset + total))
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun skipExactly(input: InputStream, bytesToSkip: Long): Boolean {
        var remaining = bytesToSkip
        val scratch = ByteArray(4096)
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val read = input.read(scratch, 0, remaining.coerceAtMost(scratch.size.toLong()).toInt())
                if (read <= 0) return false
                remaining -= read
            }
        }
        return true
    }
}
