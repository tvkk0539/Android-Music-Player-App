package com.example.audio

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ChunkIndex
import com.example.diagnostics.CrashReportManager
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * High-speed ISO-BMFF (MP4 / M4A) fragment indexer for fragmented `.m4a` / `.mp4` files
 * that lack a `sidx` (Segment Index) atom (common in DASH, Apple Music, and streaming downloads).
 *
 * Media3's `FragmentedMp4Extractor` emits `SeekMap.Unseekable` when no `sidx` box is present,
 * causing the scrubber to snap back on every seek even though playback works end-to-end.
 *
 * This indexer jumps across top-level boxes via [FileChannel.position] (skipping all `mdat`
 * audio payloads completely), reads the audio `mdhd`/`trex` timescale from `moov` and each
 * tiny `moof` (`tfhd` + `tfdt` + `trun`) header in ~3–8ms, and builds an exact Media3 [ChunkIndex]
 * aligned to `moof` box byte boundaries.
 */
@OptIn(UnstableApi::class)
object Mp4FragmentIndexer {

    private const val TAG = "Mp4FragmentIndexer"
    private const val MAX_HEADER_BOX_BYTES = 4_000_000L
    private const val MAX_FRAGMENTS = 50_000

    private data class AudioTrackTiming(
        val trackId: Int,
        val timescale: Long,
        val defaultSampleDuration: Long
    )

    private data class FragmentEntry(
        val moofOffset: Long,
        val startTimeTicks: Long,
        val durationTicks: Long
    )

    fun buildChunkIndex(context: Context, uri: Uri): ChunkIndex? {
        return when (uri.scheme?.lowercase()) {
            "file" -> {
                val path = uri.path ?: return null
                val file = File(path)
                if (!file.exists() || !file.isFile) return null
                runCatching {
                    FileInputStream(file).use { fis ->
                        scanChannel(fis.channel)
                    }
                }.onFailure {
                    Log.w(TAG, "FileChannel fragment index scan failed for file URI", it)
                }.getOrNull()
            }

            "content" -> {
                runCatching {
                    context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                        FileInputStream(pfd.fileDescriptor).use { fis ->
                            scanChannel(fis.channel)
                        }
                    }
                }.onFailure {
                    Log.w(TAG, "FileChannel fragment index scan failed for content URI", it)
                }.getOrNull()
            }

            else -> null
        }
    }

    private fun scanChannel(channel: FileChannel): ChunkIndex? {
        val fileLength = channel.size()
        if (fileLength < 64L) return null

        var audioTiming = AudioTrackTiming(trackId = -1, timescale = 0L, defaultSampleDuration = 0L)
        val fragments = ArrayList<FragmentEntry>(128)
        var runningTicks = 0L

        val headerBuf = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
        var pos = 0L

        while (pos + 8L <= fileLength && fragments.size < MAX_FRAGMENTS) {
            channel.position(pos)
            headerBuf.clear()
            headerBuf.limit(8)
            if (readFully(channel, headerBuf) < 8) break
            headerBuf.flip()

            val size32 = headerBuf.int.toLong() and 0xFFFFFFFFL
            val typeInt = headerBuf.int

            var headerSize = 8L
            val boxSize: Long = when (size32) {
                0L -> fileLength - pos
                1L -> {
                    if (pos + 16L > fileLength) break
                    headerBuf.clear()
                    headerBuf.limit(8)
                    if (readFully(channel, headerBuf) < 8) break
                    headerBuf.flip()
                    headerSize = 16L
                    headerBuf.long
                }
                else -> size32
            }

            if (boxSize < headerSize || pos + boxSize > fileLength) break
            val payloadSize = boxSize - headerSize

            when (typeInt) {
                TYPE_MOOV -> {
                    if (payloadSize in 8L..MAX_HEADER_BOX_BYTES) {
                        val payload = readBytes(channel, pos + headerSize, payloadSize.toInt())
                        if (payload != null) {
                            audioTiming = parseMoovAudioTiming(payload, audioTiming)
                        }
                    }
                }

                TYPE_MOOF -> {
                    if (payloadSize in 8L..MAX_HEADER_BOX_BYTES) {
                        val payload = readBytes(channel, pos + headerSize, payloadSize.toInt())
                        if (payload != null) {
                            val parsed = parseMoofFragment(
                                payload = payload,
                                targetTrackId = audioTiming.trackId,
                                trexDefaultDuration = audioTiming.defaultSampleDuration,
                                fallbackStartTicks = runningTicks
                            )
                            if (parsed != null) {
                                fragments.add(
                                    FragmentEntry(
                                        moofOffset = pos,
                                        startTimeTicks = parsed.first,
                                        durationTicks = parsed.second
                                    )
                                )
                                runningTicks = parsed.first + parsed.second
                            }
                        }
                    }
                }
            }

            pos += boxSize
        }

        val timescale = audioTiming.timescale
        if (timescale <= 0L || fragments.size < 2) {
            return null
        }

        val count = fragments.size
        val sizes = IntArray(count)
        val offsets = LongArray(count)
        val durationsUs = LongArray(count)
        val timesUs = LongArray(count)

        for (i in 0 until count) {
            val current = fragments[i]
            val nextOffset = if (i + 1 < count) fragments[i + 1].moofOffset else fileLength
            val spanBytes = (nextOffset - current.moofOffset).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
            val startUs = ticksToUs(current.startTimeTicks, timescale)

            val durUs = if (i + 1 < count) {
                val nextStartUs = ticksToUs(fragments[i + 1].startTimeTicks, timescale)
                val delta = nextStartUs - startUs
                if (delta > 0L) delta else ticksToUs(current.durationTicks.coerceAtLeast(1L), timescale)
            } else {
                val explicitDur = ticksToUs(current.durationTicks, timescale)
                if (explicitDur > 0L) {
                    explicitDur
                } else if (i > 0) {
                    durationsUs[i - 1]
                } else {
                    1_000_000L
                }
            }

            sizes[i] = spanBytes
            offsets[i] = current.moofOffset
            timesUs[i] = startUs
            durationsUs[i] = durUs.coerceAtLeast(1L)
        }

        val totalDurMs = (timesUs.last() + durationsUs.last()) / 1000L
        CrashReportManager.recordBreadcrumb(
            "MP4_INDEX",
            "Indexed $count fMP4 fragments (timescale=$timescale, dur=${totalDurMs}ms)"
        )
        return ChunkIndex(sizes, offsets, durationsUs, timesUs)
    }

    private fun parseMoovAudioTiming(
        moovPayload: ByteArray,
        fallback: AudioTrackTiming
    ): AudioTrackTiming {
        var bestAudioTrackId = fallback.trackId
        var bestTimescale = fallback.timescale
        val trexDefaults = mutableMapOf<Int, Long>()

        iterateChildBoxes(moovPayload, 0, moovPayload.size) { type, start, end ->
            when (type) {
                TYPE_TRAK -> {
                    val info = parseTrak(moovPayload, start, end)
                    if (info != null) {
                        val (trackId, timescale, isAudio) = info
                        if (isAudio || bestTimescale <= 0L) {
                            bestAudioTrackId = trackId
                            bestTimescale = timescale
                        }
                    }
                }

                TYPE_MVEX -> {
                    iterateChildBoxes(moovPayload, start, end) { mvexType, mStart, mEnd ->
                        if (mvexType == TYPE_TREX && mEnd - mStart >= 16) {
                            val trackId = readIntBe(moovPayload, mStart + 4)
                            val defDur = readUInt32Be(moovPayload, mStart + 12)
                            trexDefaults[trackId] = defDur
                        }
                    }
                }
            }
        }

        val defaultDur = trexDefaults[bestAudioTrackId]
            ?: trexDefaults.values.firstOrNull()
            ?: fallback.defaultSampleDuration

        return AudioTrackTiming(
            trackId = bestAudioTrackId,
            timescale = bestTimescale,
            defaultSampleDuration = defaultDur
        )
    }

    private fun parseTrak(buf: ByteArray, start: Int, end: Int): Triple<Int, Long, Boolean>? {
        var trackId = -1
        var timescale = 0L
        var isAudio = false

        iterateChildBoxes(buf, start, end) { type, cStart, cEnd ->
            when (type) {
                TYPE_TKHD -> {
                    if (cEnd - cStart >= 16) {
                        val version = buf[cStart].toInt() and 0xFF
                        val idOffset = if (version == 1) cStart + 20 else cStart + 12
                        if (idOffset + 4 <= cEnd) {
                            trackId = readIntBe(buf, idOffset)
                        }
                    }
                }

                TYPE_MDIA -> {
                    iterateChildBoxes(buf, cStart, cEnd) { mType, mStart, mEnd ->
                        when (mType) {
                            TYPE_MDHD -> {
                                if (mEnd - mStart >= 20) {
                                    val version = buf[mStart].toInt() and 0xFF
                                    val tsOffset = if (version == 1) mStart + 20 else mStart + 12
                                    if (tsOffset + 4 <= mEnd) {
                                        timescale = readUInt32Be(buf, tsOffset)
                                    }
                                }
                            }

                            TYPE_HDLR -> {
                                if (mEnd - mStart >= 12) {
                                    val handler = readIntBe(buf, mStart + 8)
                                    if (handler == HANDLER_SOUN) {
                                        isAudio = true
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        return if (timescale > 0L) Triple(trackId, timescale, isAudio) else null
    }

    /**
     * Parses a `moof` box payload and returns `(startTimeTicks, durationTicks)` for the target audio track.
     */
    private fun parseMoofFragment(
        payload: ByteArray,
        targetTrackId: Int,
        trexDefaultDuration: Long,
        fallbackStartTicks: Long
    ): Pair<Long, Long>? {
        var matchedResult: Pair<Long, Long>? = null
        var firstResult: Pair<Long, Long>? = null

        iterateChildBoxes(payload, 0, payload.size) { type, tStart, tEnd ->
            if (type != TYPE_TRAF) return@iterateChildBoxes

            var trafTrackId = -1
            var tfhdDefaultDuration = trexDefaultDuration
            var baseDecodeTime: Long? = null
            var totalTrunDuration = 0L

            iterateChildBoxes(payload, tStart, tEnd) { childType, cStart, cEnd ->
                when (childType) {
                    TYPE_TFHD -> {
                        if (cEnd - cStart >= 8) {
                            val flags = readUInt24Be(payload, cStart + 1)
                            trafTrackId = readIntBe(payload, cStart + 4)
                            var cursor = cStart + 8
                            if ((flags and 0x000001) != 0) cursor += 8 // base-data-offset
                            if ((flags and 0x000002) != 0) cursor += 4 // sample-description-index
                            if ((flags and 0x000008) != 0 && cursor + 4 <= cEnd) {
                                tfhdDefaultDuration = readUInt32Be(payload, cursor)
                            }
                        }
                    }

                    TYPE_TFDT -> {
                        if (cEnd - cStart >= 8) {
                            val version = payload[cStart].toInt() and 0xFF
                            baseDecodeTime = if (version == 1 && cEnd - cStart >= 12) {
                                readLongBe(payload, cStart + 4)
                            } else {
                                readUInt32Be(payload, cStart + 4)
                            }
                        }
                    }

                    TYPE_TRUN -> {
                        if (cEnd - cStart >= 8) {
                            val flags = readUInt24Be(payload, cStart + 1)
                            val sampleCount = readUInt32Be(payload, cStart + 4)
                            var cursor = cStart + 8
                            if ((flags and 0x000001) != 0) cursor += 4 // data-offset
                            if ((flags and 0x000004) != 0) cursor += 4 // first-sample-flags

                            val hasDuration = (flags and 0x000100) != 0
                            val hasSize = (flags and 0x000200) != 0
                            val hasFlags = (flags and 0x000400) != 0
                            val hasCto = (flags and 0x000800) != 0
                            val entrySize = (if (hasDuration) 4 else 0) +
                                (if (hasSize) 4 else 0) +
                                (if (hasFlags) 4 else 0) +
                                (if (hasCto) 4 else 0)

                            if (hasDuration && entrySize > 0) {
                                var count = 0L
                                while (count < sampleCount && cursor + 4 <= cEnd) {
                                    totalTrunDuration += readUInt32Be(payload, cursor)
                                    cursor += entrySize
                                    count++
                                }
                            } else if (tfhdDefaultDuration > 0L) {
                                totalTrunDuration += sampleCount * tfhdDefaultDuration
                            }
                        }
                    }
                }
            }

            val startTicks = baseDecodeTime ?: fallbackStartTicks
            val pair = startTicks to totalTrunDuration
            if (firstResult == null) firstResult = pair
            if (targetTrackId <= 0 || trafTrackId == targetTrackId) {
                matchedResult = pair
            }
        }

        return matchedResult ?: firstResult
    }

    private inline fun iterateChildBoxes(
        buf: ByteArray,
        start: Int,
        end: Int,
        onBox: (typeInt: Int, payloadStart: Int, boxEnd: Int) -> Unit
    ) {
        var pos = start
        while (pos + 8 <= end) {
            val size32 = readUInt32Be(buf, pos)
            val typeInt = readIntBe(buf, pos + 4)
            var headerSize = 8
            val boxSize: Long = when (size32) {
                0L -> (end - pos).toLong()
                1L -> {
                    if (pos + 16 > end) return
                    headerSize = 16
                    readLongBe(buf, pos + 8)
                }
                else -> size32
            }
            if (boxSize < headerSize || pos + boxSize > end) return
            val boxEnd = (pos + boxSize).toInt()
            onBox(typeInt, pos + headerSize, boxEnd)
            pos = boxEnd
        }
    }

    private fun readBytes(channel: FileChannel, offset: Long, length: Int): ByteArray? {
        if (length <= 0) return null
        channel.position(offset)
        val bb = ByteBuffer.allocate(length)
        if (readFully(channel, bb) < length) return null
        return bb.array()
    }

    private fun readFully(channel: FileChannel, dest: ByteBuffer): Int {
        var total = 0
        while (dest.hasRemaining()) {
            val n = channel.read(dest)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun ticksToUs(ticks: Long, timescale: Long): Long {
        if (ticks <= 0L || timescale <= 0L) return 0L
        val seconds = ticks / timescale
        val rem = ticks % timescale
        return seconds * 1_000_000L + (rem * 1_000_000L) / timescale
    }

    private fun readUInt24Be(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 16) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            (buf[offset + 2].toInt() and 0xFF)

    private fun readIntBe(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 24) or
            ((buf[offset + 1].toInt() and 0xFF) shl 16) or
            ((buf[offset + 2].toInt() and 0xFF) shl 8) or
            (buf[offset + 3].toInt() and 0xFF)

    private fun readUInt32Be(buf: ByteArray, offset: Int): Long =
        readIntBe(buf, offset).toLong() and 0xFFFFFFFFL

    private fun readLongBe(buf: ByteArray, offset: Int): Long =
        ((buf[offset].toLong() and 0xFF) shl 56) or
            ((buf[offset + 1].toLong() and 0xFF) shl 48) or
            ((buf[offset + 2].toLong() and 0xFF) shl 40) or
            ((buf[offset + 3].toLong() and 0xFF) shl 32) or
            ((buf[offset + 4].toLong() and 0xFF) shl 24) or
            ((buf[offset + 5].toLong() and 0xFF) shl 16) or
            ((buf[offset + 6].toLong() and 0xFF) shl 8) or
            (buf[offset + 7].toLong() and 0xFF)

    private fun fourCc(s: String): Int =
        ((s[0].code and 0xFF) shl 24) or
            ((s[1].code and 0xFF) shl 16) or
            ((s[2].code and 0xFF) shl 8) or
            (s[3].code and 0xFF)

    private val TYPE_MOOV = fourCc("moov")
    private val TYPE_MOOF = fourCc("moof")
    private val TYPE_TRAK = fourCc("trak")
    private val TYPE_TKHD = fourCc("tkhd")
    private val TYPE_MDIA = fourCc("mdia")
    private val TYPE_MDHD = fourCc("mdhd")
    private val TYPE_HDLR = fourCc("hdlr")
    private val TYPE_MVEX = fourCc("mvex")
    private val TYPE_TREX = fourCc("trex")
    private val TYPE_TRAF = fourCc("traf")
    private val TYPE_TFHD = fourCc("tfhd")
    private val TYPE_TFDT = fourCc("tfdt")
    private val TYPE_TRUN = fourCc("trun")
    private val HANDLER_SOUN = fourCc("soun")
}
