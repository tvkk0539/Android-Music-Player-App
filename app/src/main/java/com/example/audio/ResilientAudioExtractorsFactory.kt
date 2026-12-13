package com.example.audio

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.flac.FlacExtractor
import com.example.diagnostics.CrashReportManager

/**
 * Audiophile ExtractorsFactory that guarantees reliable seeking even on imperfect files:
 *
 * 1. Enables constant-bitrate seeking + always-enabled fallback on DefaultExtractorsFactory,
 *    making MP3 files lacking Xing/Info/VBRI headers (CBR & headerless VBR), ADTS AAC, and AMR
 *    immediately seekable to any timestamp.
 * 2. Wraps Media3's FlacExtractor in [ResilientSeekableFlacExtractor] so FLAC files whose
 *    STREAMINFO has totalSamples == 0 and no SEEKTABLE still allow smooth seeking via linear
 *    byte interpolation + FLAC's native CRC-8 frame sync resynchronization.
 */
@OptIn(UnstableApi::class)
class ResilientAudioExtractorsFactory : ExtractorsFactory {

    private val delegateFactory = DefaultExtractorsFactory()
        .setConstantBitrateSeekingEnabled(true)
        .setConstantBitrateSeekingAlwaysEnabled(true)

    override fun createExtractors(): Array<Extractor> =
        wrapFlacExtractors(delegateFactory.createExtractors())

    override fun createExtractors(
        uri: Uri,
        responseHeaders: MutableMap<String, MutableList<String>>
    ): Array<Extractor> = wrapFlacExtractors(delegateFactory.createExtractors(uri, responseHeaders))

    private fun wrapFlacExtractors(extractors: Array<Extractor>): Array<Extractor> {
        return Array(extractors.size) { index ->
            val extractor = extractors[index]
            if (extractor is FlacExtractor) {
                ResilientSeekableFlacExtractor(extractor)
            } else {
                extractor
            }
        }
    }
}

/**
 * Transparently delegates to Media3's [FlacExtractor].
 *
 * When a normal FLAC file provides a SEEKTABLE or valid totalSamples > 0, the original
 * seekable SeekMap is forwarded untouched with zero overhead.
 *
 * When a stream-ripped or malformed FLAC file has totalSamples == 0 and no SEEKTABLE,
 * Media3 emits [SeekMap.Unseekable]. If the underlying file length is known, this wrapper
 * substitutes a [LinearByteSeekMap] so user seeks jump directly to the proportional byte
 * offset and let [FlacExtractor] resynchronize cleanly on the next CRC-8 verified FLAC frame.
 */
@OptIn(UnstableApi::class)
private class ResilientSeekableFlacExtractor(
    private val delegate: FlacExtractor
) : Extractor {

    private var lastInputLength: Long = C.LENGTH_UNSET.toLong()
    private var lastInputPosition: Long = 0L
    private var observedFormat: Format? = null

    override fun sniff(input: ExtractorInput): Boolean = delegate.sniff(input)

    override fun init(output: ExtractorOutput) {
        val interceptingOutput = object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput {
                val realTrack = output.track(id, type)
                return object : TrackOutput {
                    override fun format(format: Format) {
                        observedFormat = format
                        realTrack.format(format)
                    }

                    override fun sampleData(
                        input: DataReader,
                        length: Int,
                        allowEndOfInput: Boolean,
                        sampleDataPart: Int
                    ): Int = realTrack.sampleData(input, length, allowEndOfInput, sampleDataPart)

                    override fun sampleData(
                        data: ParsableByteArray,
                        length: Int,
                        sampleDataPart: Int
                    ) {
                        realTrack.sampleData(data, length, sampleDataPart)
                    }

                    override fun sampleMetadata(
                        timeUs: Long,
                        flags: Int,
                        size: Int,
                        offset: Int,
                        cryptoData: TrackOutput.CryptoData?
                    ) {
                        realTrack.sampleMetadata(timeUs, flags, size, offset, cryptoData)
                    }
                }
            }

            override fun endTracks() = output.endTracks()

            override fun seekMap(seekMap: SeekMap) {
                if (seekMap.isSeekable) {
                    output.seekMap(seekMap)
                    return
                }

                val totalLen = lastInputLength
                val firstFramePos = lastInputPosition.coerceAtLeast(0L)
                if (totalLen != C.LENGTH_UNSET.toLong() && totalLen > firstFramePos + 1024L) {
                    val estimatedDurationUs = estimateFlacDurationUs(
                        seekMapDurationUs = seekMap.durationUs,
                        audioBytes = totalLen - firstFramePos,
                        format = observedFormat
                    )
                    if (estimatedDurationUs > 0L) {
                        CrashReportManager.recordBreadcrumb(
                            "EXTRACTOR",
                            "Fallback seekable FLAC map enabled (audioBytes=${totalLen - firstFramePos}, estDurMs=${estimatedDurationUs / 1000L})"
                        )
                        output.seekMap(
                            LinearByteSeekMap(
                                durationUs = estimatedDurationUs,
                                firstFramePosition = firstFramePos,
                                inputLength = totalLen
                            )
                        )
                        return
                    }
                }
                output.seekMap(seekMap)
            }
        }
        delegate.init(interceptingOutput)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (input.length != C.LENGTH_UNSET.toLong()) {
            lastInputLength = input.length
        }
        lastInputPosition = input.position
        return delegate.read(input, seekPosition)
    }

    override fun seek(position: Long, timeUs: Long) {
        delegate.seek(position, timeUs)
    }

    override fun release() {
        delegate.release()
    }

    private fun estimateFlacDurationUs(
        seekMapDurationUs: Long,
        audioBytes: Long,
        format: Format?
    ): Long {
        if (seekMapDurationUs != C.TIME_UNSET && seekMapDurationUs > 0L) {
            return seekMapDurationUs
        }
        val explicitBitrate = format?.bitrate?.takeIf { it > 0 }
            ?: format?.averageBitrate?.takeIf { it > 0 }
        if (explicitBitrate != null) {
            return (audioBytes * 8_000_000L) / explicitBitrate.toLong()
        }

        val sampleRate = format?.sampleRate?.takeIf { it > 0 } ?: 44_100
        val channels = format?.channelCount?.takeIf { it > 0 } ?: 2
        val bitsPerSample = when (format?.pcmEncoding) {
            C.ENCODING_PCM_24BIT -> 24
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 32
            else -> 16
        }
        // Typical lossless FLAC averages ~60% of uncompressed PCM bitrate
        val uncompressedBps = sampleRate.toLong() * channels.toLong() * bitsPerSample.toLong()
        val estimatedFlacBps = (uncompressedBps * 0.60).toLong().coerceAtLeast(128_000L)
        return (audioBytes * 8_000_000L) / estimatedFlacBps
    }
}

@OptIn(UnstableApi::class)
private class LinearByteSeekMap(
    private val durationUs: Long,
    private val firstFramePosition: Long,
    private val inputLength: Long
) : SeekMap {

    override fun isSeekable(): Boolean = durationUs > 0L && inputLength > firstFramePosition

    override fun getDurationUs(): Long = durationUs

    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        if (!isSeekable) {
            return SeekMap.SeekPoints(SeekPoint(0L, firstFramePosition))
        }
        val clampedTimeUs = timeUs.coerceIn(0L, durationUs)
        val audioBytes = (inputLength - firstFramePosition).coerceAtLeast(1L)
        val ratio = clampedTimeUs.toDouble() / durationUs.toDouble()
        val targetPos = (firstFramePosition + (ratio * audioBytes.toDouble()).toLong())
            .coerceIn(firstFramePosition, (inputLength - 1L).coerceAtLeast(firstFramePosition))
        return SeekMap.SeekPoints(SeekPoint(clampedTimeUs, targetPos))
    }
}
