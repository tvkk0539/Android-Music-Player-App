package com.example.audio.r128

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import com.example.data.local.DownloadStatus
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.pow

/**
 * Faster-than-real-time, read-only offline PCM decoder feeding [EbuR128LoudnessAnalyzer].
 *
 * Strictly offline-only: accepts persisted SAF `content://` tracks, local `file://` files,
 * and completed in-app offline downloads. Remote HTTP/HTTPS/RTSP streams are always rejected so
 * loudness inspection never triggers hidden network fetches or alters source audio files.
 */
object OfflineAudioPcmDecoder {

    private const val TAG = "OfflineAudioPcmDecoder"
    private const val STREAM_BUFFER_BYTES = 64 * 1024
    private const val CODEC_TIMEOUT_US = 10_000L
    private const val MAX_IDLE_POLLS = 600 // 600 * 10ms = 6s safety ceiling without progress
    private const val MAX_DECODE_WALL_MS = 5L * 60L * 1000L // 5 min hard safety cap per track
    private const val MIN_RIFF_CHUNK_SKIP_BYTES = 512L * 1024L * 1024L

    fun isEligibleOfflineTrack(item: TrackWithDownload): Boolean =
        resolveOfflineTargetUri(item) != null

    /**
     * Resolves an offline-accessible URI/path for loudness decoding, strictly prioritizing
     * verified completed in-app offline cache files over SAF local `content://` URIs.
     * Returns null for uncached remote/cloud streams.
     */
    fun resolveOfflineTargetUri(item: TrackWithDownload): String? {
        val completedFile = item.download
            ?.takeIf { it.status == DownloadStatus.COMPLETED && !it.localFilePath.isNullOrBlank() }
            ?.localFilePath
            ?.let(::File)
            ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
        if (completedFile != null) {
            return Uri.fromFile(completedFile).toString()
        }

        if (item.track.sourceType != TrackOrigin.LOCAL) return null
        val rawUri = item.track.streamUri.trim()
        if (rawUri.isEmpty()) return null

        if (rawUri.startsWith("/")) {
            val f = File(rawUri)
            return if (f.exists() && f.isFile && f.length() > 0L) Uri.fromFile(f).toString() else null
        }

        val scheme = runCatching { Uri.parse(rawUri).scheme?.lowercase(Locale.US) }.getOrNull()
        return when (scheme) {
            "content" -> rawUri
            "file" -> {
                val path = runCatching { Uri.parse(rawUri).path }.getOrNull() ?: return null
                val f = File(path)
                if (f.exists() && f.isFile && f.length() > 0L) rawUri else null
            }
            else -> null
        }
    }

    /**
     * Decodes an offline audio file/URI into EBU R128 loudness & sample-peak measurements on
     * [Dispatchers.IO]. Uses zero-overhead streaming PCM readers for WAV/AIFF and hardware/software
     * [MediaExtractor] + [MediaCodec] decoding for FLAC, ALAC, MP3, AAC, OGG, and OPUS.
     */
    suspend fun decodeAndAnalyze(
        context: Context,
        uriOrPath: String
    ): R128TrackMeasurement? = withContext(Dispatchers.IO) {
        val ctx = currentCoroutineContext()
        val cancelCheck: () -> Unit = { ctx.ensureActive() }
        cancelCheck()

        val headerMagic = runCatching {
            openOfflineInputStream(context, uriOrPath)?.use { stream ->
                val magic = ByteArray(12)
                val read = readUpTo(stream, magic, 12)
                if (read == 12) magic else null
            }
        }.getOrNull()

        if (headerMagic != null && isDirectPcmContainer(headerMagic)) {
            val directMeasurement = runCatching {
                openOfflineInputStream(context, uriOrPath)?.use { stream ->
                    analyzeOfflineStream(stream, cancelCheck)
                }
            }.getOrNull()
            if (directMeasurement != null) return@withContext directMeasurement
        }

        decodeViaMediaCodec(context, uriOrPath, cancelCheck)
    }

    /**
     * Pure-Kotlin direct streaming PCM reader for uncompressed WAV (RIFF/WAVE) and AIFF/AIFC
     * (FORM/AIFF, FORM/AIFC) streams. Exposed publicly for deterministic JVM/Robolectric tests
     * and invoked internally by [decodeAndAnalyze].
     */
    fun analyzeOfflineStream(
        inputStream: InputStream,
        cancellationCheck: () -> Unit = {}
    ): R128TrackMeasurement? {
        val buffered = BufferedInputStream(inputStream, STREAM_BUFFER_BYTES)
        val header = ByteArray(12)
        if (!readFully(buffered, header, 12)) return null

        val chunkId = header.ascii(0, 4)
        val formType = header.ascii(8, 4)
        return when {
            chunkId == "RIFF" && formType == "WAVE" -> parseAndAnalyzeWave(buffered, cancellationCheck)
            chunkId == "FORM" && (formType == "AIFF" || formType == "AIFC") ->
                parseAndAnalyzeAiff(buffered, isAifc = formType == "AIFC", cancellationCheck)
            else -> null
        }
    }

    private fun parseAndAnalyzeWave(
        stream: BufferedInputStream,
        cancellationCheck: () -> Unit
    ): R128TrackMeasurement? {
        var sampleRateHz = 0
        var channels = 0
        var bitsPerSample = 0
        var audioFormat = 0
        var pcmFormat: PcmSampleFormat? = null
        val chunkHeader = ByteArray(8)

        while (readFully(stream, chunkHeader, 8)) {
            cancellationCheck()
            val id = chunkHeader.ascii(0, 4)
            val chunkSize = uInt32Le(chunkHeader, 4)
            if (chunkSize < 0L || chunkSize > MIN_RIFF_CHUNK_SKIP_BYTES * 8L) return null

            when (id) {
                "fmt " -> {
                    if (chunkSize < 16L || chunkSize > 4096L) return null
                    val fmtBytes = ByteArray(chunkSize.toInt())
                    if (!readFully(stream, fmtBytes, fmtBytes.size)) return null
                    if (chunkSize % 2L == 1L) skipExact(stream, 1L)

                    val bb = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
                    val baseFormat = bb.short.toInt() and 0xFFFF
                    channels = bb.short.toInt() and 0xFFFF
                    sampleRateHz = bb.int
                    bb.int // byteRate
                    bb.short // blockAlign
                    bitsPerSample = bb.short.toInt() and 0xFFFF

                    audioFormat = if (baseFormat == 0xFFFE && fmtBytes.size >= 40) {
                        // WAVE_FORMAT_EXTENSIBLE SubFormat GUID starts at offset 24
                        (fmtBytes[24].toInt() and 0xFF) or ((fmtBytes[25].toInt() and 0xFF) shl 8)
                    } else {
                        baseFormat
                    }

                    pcmFormat = when {
                        audioFormat == 1 && bitsPerSample == 16 -> PcmSampleFormat.PCM_16
                        audioFormat == 1 && bitsPerSample == 24 -> PcmSampleFormat.PCM_24_PACKED
                        audioFormat == 1 && bitsPerSample == 32 -> PcmSampleFormat.PCM_32
                        audioFormat == 3 && bitsPerSample == 32 -> PcmSampleFormat.PCM_FLOAT
                        else -> null
                    }
                    if (pcmFormat == null && audioFormat !in setOf(1, 3)) {
                        // Compressed WAV (e.g. ADPCM) -> delegate to MediaCodec fallback
                        return null
                    }
                }
                "data" -> {
                    val format = pcmFormat ?: return null
                    if (sampleRateHz <= 0 || channels <= 0) return null
                    val session = EbuR128LoudnessAnalyzer.createSession(sampleRateHz, channels)
                    streamPcmPayload(
                        stream = stream,
                        payloadBytes = chunkSize,
                        session = session,
                        format = format,
                        byteOrder = ByteOrder.LITTLE_ENDIAN,
                        channels = channels,
                        cancellationCheck = cancellationCheck
                    )
                    return session.finish()
                }
                else -> {
                    val skipBytes = chunkSize + (chunkSize and 1L)
                    if (!skipExact(stream, skipBytes)) return null
                }
            }
        }
        return null
    }

    private fun parseAndAnalyzeAiff(
        stream: BufferedInputStream,
        isAifc: Boolean,
        cancellationCheck: () -> Unit
    ): R128TrackMeasurement? {
        var sampleRateHz = 0
        var channels = 0
        var bitsPerSample = 0
        var pcmFormat: PcmSampleFormat? = null
        var byteOrder = ByteOrder.BIG_ENDIAN
        val chunkHeader = ByteArray(8)

        while (readFully(stream, chunkHeader, 8)) {
            cancellationCheck()
            val id = chunkHeader.ascii(0, 4)
            val chunkSize = uInt32Be(chunkHeader, 4)
            if (chunkSize < 0L || chunkSize > MIN_RIFF_CHUNK_SKIP_BYTES * 8L) return null

            when (id) {
                "COMM" -> {
                    if (chunkSize < 18L || chunkSize > 4096L) return null
                    val commBytes = ByteArray(chunkSize.toInt())
                    if (!readFully(stream, commBytes, commBytes.size)) return null
                    if (chunkSize % 2L == 1L) skipExact(stream, 1L)

                    val bb = ByteBuffer.wrap(commBytes).order(ByteOrder.BIG_ENDIAN)
                    channels = bb.short.toInt() and 0xFFFF
                    bb.int // numSampleFrames
                    bitsPerSample = bb.short.toInt() and 0xFFFF
                    sampleRateHz = parseExtended80SampleRate(commBytes, 8)

                    val compressionType = if (isAifc && commBytes.size >= 22) {
                        commBytes.ascii(18, 4)
                    } else {
                        "NONE"
                    }

                    byteOrder = if (compressionType == "sowt") {
                        ByteOrder.LITTLE_ENDIAN
                    } else {
                        ByteOrder.BIG_ENDIAN
                    }

                    pcmFormat = when {
                        (compressionType == "NONE" || compressionType == "sowt" || compressionType == "twos") && bitsPerSample == 16 ->
                            PcmSampleFormat.PCM_16
                        (compressionType == "NONE" || compressionType == "sowt" || compressionType == "twos") && bitsPerSample == 24 ->
                            PcmSampleFormat.PCM_24_PACKED
                        (compressionType == "NONE" || compressionType == "sowt" || compressionType == "twos") && bitsPerSample == 32 ->
                            PcmSampleFormat.PCM_32
                        (compressionType == "fl32" || compressionType == "FL32") && bitsPerSample == 32 ->
                            PcmSampleFormat.PCM_FLOAT
                        else -> null
                    }
                    if (pcmFormat == null) return null
                }
                "SSND" -> {
                    val format = pcmFormat ?: return null
                    if (chunkSize < 8L || sampleRateHz <= 0 || channels <= 0) return null
                    // SSND starts with 8-byte (offset + blockSize) header
                    val ssndMeta = ByteArray(8)
                    if (!readFully(stream, ssndMeta, 8)) return null
                    val dataOffset = uInt32Be(ssndMeta, 0)
                    if (dataOffset > 0L && dataOffset < chunkSize - 8L) {
                        if (!skipExact(stream, dataOffset)) return null
                    }
                    val payloadBytes = (chunkSize - 8L - dataOffset).coerceAtLeast(0L)
                    val session = EbuR128LoudnessAnalyzer.createSession(sampleRateHz, channels)
                    streamPcmPayload(
                        stream = stream,
                        payloadBytes = payloadBytes,
                        session = session,
                        format = format,
                        byteOrder = byteOrder,
                        channels = channels,
                        cancellationCheck = cancellationCheck
                    )
                    return session.finish()
                }
                else -> {
                    val skipBytes = chunkSize + (chunkSize and 1L)
                    if (!skipExact(stream, skipBytes)) return null
                }
            }
        }
        return null
    }

    private fun streamPcmPayload(
        stream: BufferedInputStream,
        payloadBytes: Long,
        session: EbuR128TrackSession,
        format: PcmSampleFormat,
        byteOrder: ByteOrder,
        channels: Int,
        cancellationCheck: () -> Unit
    ) {
        val bytesPerFrame = (format.bytesPerSample * channels).coerceAtLeast(1)
        val alignedBufferSize = ((STREAM_BUFFER_BYTES / bytesPerFrame).coerceAtLeast(1)) * bytesPerFrame
        val buffer = ByteArray(alignedBufferSize)
        var remaining = payloadBytes
        var carryBytes = 0

        while (remaining > 0L) {
            cancellationCheck()
            val maxToRead = minOf(remaining, (buffer.size - carryBytes).toLong()).toInt()
            val read = stream.read(buffer, carryBytes, maxToRead)
            if (read <= 0) break

            remaining -= read
            val totalAvailable = carryBytes + read
            val validAlignedBytes = (totalAvailable / bytesPerFrame) * bytesPerFrame
            if (validAlignedBytes > 0) {
                val bb = ByteBuffer.wrap(buffer, 0, validAlignedBytes).order(byteOrder)
                session.feedPcmBytes(bb, format, byteOrder)
            }
            carryBytes = totalAvailable - validAlignedBytes
            if (carryBytes > 0) {
                System.arraycopy(buffer, validAlignedBytes, buffer, 0, carryBytes)
            }
        }
    }

    private fun decodeViaMediaCodec(
        context: Context,
        uriOrPath: String,
        cancellationCheck: () -> Unit
    ): R128TrackMeasurement? {
        val extractor = MediaExtractor()
        var pfd: ParcelFileDescriptor? = null
        var codec: MediaCodec? = null

        return try {
            pfd = bindExtractorSource(context, extractor, uriOrPath)
            val audioTrackIndex = findFirstAudioTrackIndex(extractor)
            if (audioTrackIndex < 0) return null

            extractor.selectTrack(audioTrackIndex)
            val inputFormat = extractor.getTrackFormat(audioTrackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return null
            if (!mime.startsWith("audio/")) return null

            var activeSampleRate = inputFormat.getIntOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44_100)
            var activeChannels = inputFormat.getIntOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2)
            var activePcmFormat = PcmSampleFormat.PCM_16

            codec = MediaCodec.createDecoderByType(mime)
            configureDecoderSafely(codec, inputFormat)
            codec.start()

            var session: EbuR128TrackSession? = null
            var inputDone = false
            var outputDone = false
            var idlePolls = 0
            val startWallMs = System.currentTimeMillis()
            val bufferInfo = MediaCodec.BufferInfo()

            while (!outputDone) {
                cancellationCheck()
                if (System.currentTimeMillis() - startWallMs > MAX_DECODE_WALL_MS) {
                    Log.w(TAG, "Decode safety wall-clock limit exceeded for $uriOrPath")
                    return null
                }

                var progressed = false
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inIndex >= 0) {
                        progressed = true
                        val inBuffer = codec.getInputBuffer(inIndex)
                        if (inBuffer != null) {
                            inBuffer.clear()
                            val sampleSize = extractor.readSampleData(inBuffer, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inIndex,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime.coerceAtLeast(0L)
                                codec.queueInputBuffer(inIndex, 0, sampleSize, pts, 0)
                                extractor.advance()
                            }
                        } else {
                            codec.queueInputBuffer(inIndex, 0, 0, 0L, 0)
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        progressed = true
                        val outFormat = codec.outputFormat
                        val newRate = outFormat.getIntOrDefault(MediaFormat.KEY_SAMPLE_RATE, activeSampleRate)
                        val newChannels = outFormat.getIntOrDefault(MediaFormat.KEY_CHANNEL_COUNT, activeChannels)
                        activePcmFormat = resolvePcmSampleFormat(outFormat)
                        if (session == null || newRate != activeSampleRate || newChannels != activeChannels) {
                            activeSampleRate = newRate
                            activeChannels = newChannels
                            if (session == null) {
                                session = EbuR128LoudnessAnalyzer.createSession(activeSampleRate, activeChannels)
                            }
                        }
                    }
                    outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    outIndex >= 0 -> {
                        progressed = true
                        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && bufferInfo.size > 0) {
                            val activeSession = session ?: EbuR128LoudnessAnalyzer
                                .createSession(activeSampleRate, activeChannels)
                                .also { session = it }
                            val outBuffer = codec.getOutputBuffer(outIndex)
                            if (outBuffer != null) {
                                val dup = outBuffer.duplicate()
                                dup.position(bufferInfo.offset.coerceAtLeast(0))
                                dup.limit((bufferInfo.offset + bufferInfo.size).coerceAtMost(dup.capacity()))
                                activeSession.feedPcmBytes(dup, activePcmFormat, ByteOrder.LITTLE_ENDIAN)
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputDone = true
                        }
                    }
                }

                if (progressed) {
                    idlePolls = 0
                } else {
                    idlePolls++
                    if (idlePolls > MAX_IDLE_POLLS) {
                        Log.w(TAG, "Decode stalled after $MAX_IDLE_POLLS idle polls for $uriOrPath")
                        return null
                    }
                }
            }

            session?.finish()
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.w(TAG, "MediaCodec decode failed for $uriOrPath", t)
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            runCatching { pfd?.close() }
        }
    }

    private fun configureDecoderSafely(codec: MediaCodec, inputFormat: MediaFormat) {
        // Request floating-point PCM when supported so 24/32-bit Hi-Res lossless streams preserve
        // peak headroom, falling back gracefully to default codec output on OEM devices that reject it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val floatHintFormat = MediaFormat().apply {
                val keys = inputFormat.keys
                for (key in keys) {
                    copyMediaFormatKey(inputFormat, this, key)
                }
                setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
            }
            val floatConfigured = runCatching {
                codec.configure(floatHintFormat, null, null, 0)
            }.isSuccess
            if (floatConfigured) return
            runCatching { codec.reset() }
        }
        codec.configure(inputFormat, null, null, 0)
    }

    private fun copyMediaFormatKey(src: MediaFormat, dst: MediaFormat, key: String) {
        when (src.getValueTypeForKey(key)) {
            MediaFormat.TYPE_INTEGER -> dst.setInteger(key, src.getInteger(key))
            MediaFormat.TYPE_LONG -> dst.setLong(key, src.getLong(key))
            MediaFormat.TYPE_FLOAT -> dst.setFloat(key, src.getFloat(key))
            MediaFormat.TYPE_STRING -> src.getString(key)?.let { dst.setString(key, it) }
            MediaFormat.TYPE_BYTE_BUFFER -> src.getByteBuffer(key)?.let { dst.setByteBuffer(key, it.duplicate()) }
        }
    }

    private fun resolvePcmSampleFormat(format: MediaFormat): PcmSampleFormat {
        val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
            AudioFormat.ENCODING_PCM_16BIT
        }
        return when {
            encoding == AudioFormat.ENCODING_PCM_FLOAT -> PcmSampleFormat.PCM_FLOAT
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED -> PcmSampleFormat.PCM_24_PACKED
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                encoding == AudioFormat.ENCODING_PCM_32BIT -> PcmSampleFormat.PCM_32
            else -> PcmSampleFormat.PCM_16
        }
    }

    private fun bindExtractorSource(
        context: Context,
        extractor: MediaExtractor,
        uriOrPath: String
    ): ParcelFileDescriptor? {
        if (uriOrPath.startsWith("/")) {
            extractor.setDataSource(uriOrPath)
            return null
        }
        val uri = Uri.parse(uriOrPath)
        return when (uri.scheme?.lowercase(Locale.US)) {
            "file" -> {
                val path = uri.path ?: throw IllegalArgumentException("Missing file path: $uriOrPath")
                extractor.setDataSource(path)
                null
            }
            "content" -> {
                val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                if (pfd != null) {
                    extractor.setDataSource(pfd.fileDescriptor)
                    pfd
                } else {
                    extractor.setDataSource(context, uri, null)
                    null
                }
            }
            else -> throw IllegalArgumentException("Unsupported offline URI scheme: $uriOrPath")
        }
    }

    private fun openOfflineInputStream(context: Context, uriOrPath: String): InputStream? {
        if (uriOrPath.startsWith("/")) {
            val f = File(uriOrPath)
            return if (f.exists() && f.isFile) FileInputStream(f) else null
        }
        val uri = Uri.parse(uriOrPath)
        return when (uri.scheme?.lowercase(Locale.US)) {
            "file" -> uri.path?.let { path ->
                val f = File(path)
                if (f.exists() && f.isFile) FileInputStream(f) else null
            }
            "content" -> context.contentResolver.openInputStream(uri)
            else -> null
        }
    }

    private fun findFirstAudioTrackIndex(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) return i
        }
        return -1
    }

    private fun isDirectPcmContainer(header12: ByteArray): Boolean {
        val chunkId = header12.ascii(0, 4)
        val formType = header12.ascii(8, 4)
        return (chunkId == "RIFF" && formType == "WAVE") ||
            (chunkId == "FORM" && (formType == "AIFF" || formType == "AIFC"))
    }

    private fun MediaFormat.getIntOrDefault(key: String, defaultValue: Int): Int =
        if (containsKey(key)) getInteger(key) else defaultValue

    private fun ByteArray.ascii(offset: Int, length: Int): String =
        String(this, offset, length, Charsets.US_ASCII)

    private fun uInt32Le(b: ByteArray, off: Int): Long =
        (b[off].toLong() and 0xFF) or
            ((b[off + 1].toLong() and 0xFF) shl 8) or
            ((b[off + 2].toLong() and 0xFF) shl 16) or
            ((b[off + 3].toLong() and 0xFF) shl 24)

    private fun uInt32Be(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xFF) shl 24) or
            ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or
            (b[off + 3].toLong() and 0xFF)

    /**
     * Decodes an IEEE 754 80-bit extended floating-point sample rate used in AIFF `COMM` chunks.
     */
    internal fun parseExtended80SampleRate(buf: ByteArray, offset: Int): Int {
        val signAndExp = ((buf[offset].toInt() and 0xFF) shl 8) or (buf[offset + 1].toInt() and 0xFF)
        val exp = signAndExp and 0x7FFF
        var mantissa = 0L
        for (i in 2 until 10) {
            mantissa = (mantissa shl 8) or (buf[offset + i].toLong() and 0xFF)
        }
        if (exp == 0 && mantissa == 0L) return 0
        if (exp == 0x7FFF) return 0
        // Interpret 64-bit unsigned mantissa as double scaled by 2^(exp - 16383 - 63)
        val high = ((mantissa ushr 1).toDouble() * 2.0) + (mantissa and 1L).toDouble()
        val value = high * 2.0.pow((exp - 16383 - 63).toDouble())
        return if (value.isFinite() && value > 0.0) value.toInt() else 0
    }

    private fun readUpTo(stream: InputStream, dst: ByteArray, target: Int): Int {
        var total = 0
        while (total < target) {
            val r = stream.read(dst, total, target - total)
            if (r <= 0) break
            total += r
        }
        return total
    }

    private fun readFully(stream: InputStream, dst: ByteArray, len: Int): Boolean {
        return try {
            var total = 0
            while (total < len) {
                val r = stream.read(dst, total, len - total)
                if (r < 0) return false
                total += r
            }
            true
        } catch (_: EOFException) {
            false
        }
    }

    private fun skipExact(stream: InputStream, bytesToSkip: Long): Boolean {
        var remaining = bytesToSkip
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (stream.read() < 0) return false
                remaining--
            }
        }
        return true
    }
}
