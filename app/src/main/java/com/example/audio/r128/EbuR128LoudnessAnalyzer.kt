package com.example.audio.r128

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.tan

enum class PcmSampleFormat(val bytesPerSample: Int) {
    PCM_16(2),
    PCM_24_PACKED(3),
    PCM_32(4),
    PCM_FLOAT(4)
}

/**
 * Compact, immutable EBU R128 / ITU-R BS.1770-4 measurement output for one offline track.
 *
 * Retain [gatingBlockPowers] (only those 400 ms sliding blocks exceeding the -70 LKFS absolute
 * gate) so true multi-track Album Gain can later be computed cleanly without cross-track
 * boundary artifacts and with negligible memory footprint (~4.8 KB per minute of audio).
 */
data class R128TrackMeasurement(
    val integratedLufs: Double,
    val trackGainDb: Double,
    val trackPeak: Double,
    val sampleRateHz: Int,
    val channels: Int,
    val totalFrames: Long,
    val gatingBlockPowers: DoubleArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is R128TrackMeasurement) return false
        return integratedLufs == other.integratedLufs &&
            trackGainDb == other.trackGainDb &&
            trackPeak == other.trackPeak &&
            sampleRateHz == other.sampleRateHz &&
            channels == other.channels &&
            totalFrames == other.totalFrames &&
            gatingBlockPowers.contentEquals(other.gatingBlockPowers)
    }

    override fun hashCode(): Int {
        var result = integratedLufs.hashCode()
        result = 31 * result + trackGainDb.hashCode()
        result = 31 * result + trackPeak.hashCode()
        result = 31 * result + sampleRateHz
        result = 31 * result + channels
        result = 31 * result + totalFrames.hashCode()
        result = 31 * result + gatingBlockPowers.contentHashCode()
        return result
    }
}

data class R128AlbumMeasurement(
    val albumIntegratedLufs: Double,
    val albumGainDb: Double,
    val albumPeak: Double,
    val trackCount: Int
)

/**
 * Pure-Kotlin ITU-R BS.1770-4 / EBU R128 loudness & peak analyzer mapped to ReplayGain 2.0 (-18 LUFS).
 *
 * Key audiophile guarantees:
 * - Zero resampling: K-weighting Stage 1 (acoustic shelf) and Stage 2 (RLB high-pass) biquad
 *   coefficients are derived analytically for each stream's exact sample rate (44.1 kHz .. 192 kHz+).
 * - Full 64-bit IEEE `Double` precision across all filter state, gating math, and block energies.
 * - Matches `libebur128` / `rsgain` Album Gain aggregation via combined 400 ms block gating.
 */
object EbuR128LoudnessAnalyzer {

    const val REPLAYGAIN_REFERENCE_LUFS = -18.0
    private const val LUFS_OFFSET = -0.691
    private const val ABSOLUTE_GATE_LKFS = -70.0
    private const val RELATIVE_GATE_LU = -10.0
    private const val MIN_GAIN_DB = -30.0
    private const val MAX_GAIN_DB = 24.0

    fun createSession(
        sampleRateHz: Int,
        channels: Int
    ): EbuR128TrackSession = EbuR128TrackSession(
        sampleRateHz = sampleRateHz,
        channels = channels
    )

    /**
     * Computes true multi-track Album Gain & Album Peak across all tracks in an album by pooling
     * every track's absolute-gated 400 ms block powers and applying the BS.1770 relative gate (-10 LU)
     * across the combined album distribution—mathematically matching `libebur128` global mode.
     */
    fun computeAlbumGain(tracks: List<R128TrackMeasurement>): R128AlbumMeasurement? {
        if (tracks.isEmpty()) return null
        val totalBlockCount = tracks.sumOf { it.gatingBlockPowers.size }
        if (totalBlockCount == 0) {
            val maxPeak = tracks.maxOf { it.trackPeak }
            return R128AlbumMeasurement(
                albumIntegratedLufs = ABSOLUTE_GATE_LKFS,
                albumGainDb = MAX_GAIN_DB,
                albumPeak = maxPeak,
                trackCount = tracks.size
            )
        }

        val combined = DoubleArray(totalBlockCount)
        var offset = 0
        for (track in tracks) {
            val blocks = track.gatingBlockPowers
            if (blocks.isNotEmpty()) {
                System.arraycopy(blocks, 0, combined, offset, blocks.size)
                offset += blocks.size
            }
        }

        val integratedLufs = integrateBlockPowers(combined) ?: return null
        val albumGainDb = lufsToReplayGainDb(integratedLufs)
        val albumPeak = tracks.maxOf { it.trackPeak }

        return R128AlbumMeasurement(
            albumIntegratedLufs = integratedLufs,
            albumGainDb = albumGainDb,
            albumPeak = albumPeak,
            trackCount = tracks.size
        )
    }

    internal fun lufsToReplayGainDb(integratedLufs: Double): Double {
        if (!integratedLufs.isFinite()) return 0.0
        return (REPLAYGAIN_REFERENCE_LUFS - integratedLufs).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
    }

    internal fun integrateBlockPowers(absGatedPowers: DoubleArray): Double? {
        if (absGatedPowers.isEmpty()) return null
        var ungatedSum = 0.0
        for (power in absGatedPowers) {
            ungatedSum += power
        }
        val ungatedMean = ungatedSum / absGatedPowers.size
        if (ungatedMean <= 0.0 || !ungatedMean.isFinite()) return null

        val relativeThresholdLufs = (LUFS_OFFSET + 10.0 * log10(ungatedMean)) + RELATIVE_GATE_LU
        val relativeThresholdPower = 10.0.pow((relativeThresholdLufs - LUFS_OFFSET) / 10.0)

        var gatedSum = 0.0
        var gatedCount = 0
        for (power in absGatedPowers) {
            if (power > relativeThresholdPower) {
                gatedSum += power
                gatedCount++
            }
        }
        if (gatedCount == 0 || gatedSum <= 0.0) return null

        val finalMean = gatedSum / gatedCount
        return LUFS_OFFSET + 10.0 * log10(finalMean)
    }

    internal fun channelWeightFor(channelIndex: Int, totalChannels: Int): Double {
        return when {
            // Standard mono / stereo / 3.0
            totalChannels <= 3 -> 1.0
            // Quad / 4.0: L, R, Ls, Rs
            totalChannels == 4 -> if (channelIndex >= 2) 1.4125375446227544 else 1.0
            // 5.x / 7.x ITU layout: L(0), R(1), C(2), LFE(3 -> excluded), Ls(4), Rs(5), Back(6,7)
            else -> when (channelIndex) {
                0, 1, 2 -> 1.0
                3 -> 0.0 // LFE is omitted in BS.1770 loudness weighting
                else -> 1.4125375446227544
            }
        }
    }

    internal fun absoluteGatePowerThreshold(): Double =
        10.0.pow((ABSOLUTE_GATE_LKFS - LUFS_OFFSET) / 10.0)
}

/**
 * Sample-rate-adaptive ITU-R BS.1770-4 K-weighting two-stage biquad cascade.
 */
internal class KWeightingBiquadBank(
    sampleRateHz: Int,
    private val channels: Int
) {
    // Stage 1: Acoustic head shelf filter coefficients
    private val s1b0: Double
    private val s1b1: Double
    private val s1b2: Double
    private val s1a1: Double
    private val s1a2: Double

    // Stage 2: Revised Low-Frequency B-Curve (RLB) high-pass filter coefficients
    private val s2b0: Double
    private val s2b1: Double
    private val s2b2: Double
    private val s2a1: Double
    private val s2a2: Double

    // Per-channel Direct Form II Transposed delay elements
    private val s1z1 = DoubleArray(channels)
    private val s1z2 = DoubleArray(channels)
    private val s2z1 = DoubleArray(channels)
    private val s2z2 = DoubleArray(channels)

    init {
        val fs = sampleRateHz.coerceIn(8_000, 768_000).toDouble()

        // Stage 1 analog prototype (BS.1770-4)
        val f0Shelf = 1681.974450955533
        val gainDbShelf = 3.999843853973347
        val qShelf = 0.7071752369554196
        val k1 = tan(PI * f0Shelf / fs)
        val vh = 10.0.pow(gainDbShelf / 20.0)
        val vb = vh.pow(0.4996667741545416)
        val a0Shelf = 1.0 + k1 / qShelf + k1 * k1
        s1b0 = (vh + vb * k1 / qShelf + k1 * k1) / a0Shelf
        s1b1 = 2.0 * (k1 * k1 - vh) / a0Shelf
        s1b2 = (vh - vb * k1 / qShelf + k1 * k1) / a0Shelf
        s1a1 = 2.0 * (k1 * k1 - 1.0) / a0Shelf
        s1a2 = (1.0 - k1 / qShelf + k1 * k1) / a0Shelf

        // Stage 2 analog prototype (BS.1770-4 RLB HPF)
        val f0Hpf = 38.13547087602444
        val qHpf = 0.5003270373238773
        val k2 = tan(PI * f0Hpf / fs)
        val a0Hpf = 1.0 + k2 / qHpf + k2 * k2
        s2b0 = 1.0 / a0Hpf
        s2b1 = -2.0 / a0Hpf
        s2b2 = 1.0 / a0Hpf
        s2a1 = 2.0 * (k2 * k2 - 1.0) / a0Hpf
        s2a2 = (1.0 - k2 / qHpf + k2 * k2) / a0Hpf
    }

    fun filterSample(channelIndex: Int, input: Double): Double {
        // Stage 1: Direct Form II Transposed
        val y1 = s1b0 * input + s1z1[channelIndex]
        s1z1[channelIndex] = s1b1 * input - s1a1 * y1 + s1z2[channelIndex]
        s1z2[channelIndex] = s1b2 * input - s1a2 * y1

        // Stage 2: Direct Form II Transposed
        val y2 = s2b0 * y1 + s2z1[channelIndex]
        s2z1[channelIndex] = s2b1 * y1 - s2a1 * y2 + s2z2[channelIndex]
        s2z2[channelIndex] = s2b2 * y1 - s2a2 * y2
        return y2
    }
}

class EbuR128TrackSession(
    val sampleRateHz: Int,
    val channels: Int
) {
    private val validChannels = channels.coerceIn(1, 8)
    private val validSampleRate = sampleRateHz.coerceIn(8_000, 768_000)
    private val filterBank = KWeightingBiquadBank(validSampleRate, validChannels)
    private val channelWeights = DoubleArray(validChannels) { ch ->
        EbuR128LoudnessAnalyzer.channelWeightFor(ch, validChannels)
    }

    // 100 ms sub-window step size -> 4 sub-windows = 400 ms sliding gating block
    private val subWindowFrames = (validSampleRate / 10).coerceAtLeast(1)
    private val blockRing = DoubleArray(4)
    private var ringFill = 0
    private var ringCursor = 0

    private var currentSubWindowEnergy = 0.0
    private var currentSubWindowFrameCount = 0

    private var totalFramesProcessed = 0L
    private var samplePeak = 0.0

    private val absGatePower = EbuR128LoudnessAnalyzer.absoluteGatePowerThreshold()
    private val acceptedBlockPowers = ArrayList<Double>(2048)

    fun feedInterleavedDoubles(samples: DoubleArray, frameCount: Int) {
        if (frameCount <= 0) return
        val maxSamples = (frameCount * validChannels).coerceAtMost(samples.size)
        var idx = 0
        while (idx + validChannels <= maxSamples) {
            var weightedSquareSum = 0.0
            for (ch in 0 until validChannels) {
                val raw = samples[idx + ch]
                val clean = if (raw.isFinite()) raw else 0.0
                val absSample = abs(clean)
                if (absSample > samplePeak) samplePeak = absSample

                val filtered = filterBank.filterSample(ch, clean)
                val weight = channelWeights[ch]
                if (weight > 0.0) {
                    weightedSquareSum += weight * filtered * filtered
                }
            }
            recordFrameEnergy(weightedSquareSum)
            idx += validChannels
        }
    }

    fun feedPcmBytes(
        buffer: ByteBuffer,
        format: PcmSampleFormat,
        byteOrder: ByteOrder = ByteOrder.LITTLE_ENDIAN
    ) {
        val bytesPerFrame = format.bytesPerSample * validChannels
        if (bytesPerFrame <= 0) return
        val remaining = buffer.remaining()
        val fullFrames = remaining / bytesPerFrame
        if (fullFrames <= 0) return

        val duplicate = buffer.duplicate().order(byteOrder)
        for (frame in 0 until fullFrames) {
            var weightedSquareSum = 0.0
            for (ch in 0 until validChannels) {
                val normalized = when (format) {
                    PcmSampleFormat.PCM_16 -> {
                        duplicate.short.toDouble() / 32768.0
                    }
                    PcmSampleFormat.PCM_24_PACKED -> {
                        val b0 = duplicate.get().toInt() and 0xFF
                        val b1 = duplicate.get().toInt() and 0xFF
                        val b2 = duplicate.get().toInt() and 0xFF
                        val signed24 = if (byteOrder == ByteOrder.LITTLE_ENDIAN) {
                            val raw = b0 or (b1 shl 8) or (b2 shl 16)
                            if (raw and 0x800000 != 0) raw or -0x1000000 else raw
                        } else {
                            val raw = (b0 shl 16) or (b1 shl 8) or b2
                            if (raw and 0x800000 != 0) raw or -0x1000000 else raw
                        }
                        signed24.toDouble() / 8388608.0
                    }
                    PcmSampleFormat.PCM_32 -> {
                        duplicate.int.toDouble() / 2147483648.0
                    }
                    PcmSampleFormat.PCM_FLOAT -> {
                        val f = duplicate.float.toDouble()
                        if (f.isFinite()) f else 0.0
                    }
                }
                val absSample = abs(normalized)
                if (absSample > samplePeak) samplePeak = absSample

                val filtered = filterBank.filterSample(ch, normalized)
                val weight = channelWeights[ch]
                if (weight > 0.0) {
                    weightedSquareSum += weight * filtered * filtered
                }
            }
            recordFrameEnergy(weightedSquareSum)
        }
    }

    private fun recordFrameEnergy(frameWeightedEnergy: Double) {
        totalFramesProcessed++
        currentSubWindowEnergy += frameWeightedEnergy
        currentSubWindowFrameCount++

        if (currentSubWindowFrameCount >= subWindowFrames) {
            val subWindowMean = currentSubWindowEnergy / currentSubWindowFrameCount.toDouble()
            commitSubWindowMean(subWindowMean)
            currentSubWindowEnergy = 0.0
            currentSubWindowFrameCount = 0
        }
    }

    private fun commitSubWindowMean(subWindowMean: Double) {
        blockRing[ringCursor] = subWindowMean
        ringCursor = (ringCursor + 1) and 3
        if (ringFill < 4) ringFill++

        if (ringFill == 4) {
            val blockPower = (blockRing[0] + blockRing[1] + blockRing[2] + blockRing[3]) * 0.25
            if (blockPower > absGatePower && blockPower.isFinite()) {
                acceptedBlockPowers.add(blockPower)
            }
        }
    }

    fun finish(): R128TrackMeasurement? {
        if (totalFramesProcessed <= 0L) return null

        // Handle ultra-short tracks (< 400 ms) gracefully without dropping valid signal
        if (acceptedBlockPowers.isEmpty() && totalFramesProcessed < subWindowFrames * 4L) {
            if (currentSubWindowFrameCount > 0) {
                val tailMean = currentSubWindowEnergy / currentSubWindowFrameCount.toDouble()
                if (tailMean > absGatePower && tailMean.isFinite()) {
                    acceptedBlockPowers.add(tailMean)
                }
            }
            if (acceptedBlockPowers.isEmpty() && ringFill > 0) {
                var sum = 0.0
                for (i in 0 until ringFill) sum += blockRing[i]
                val avg = sum / ringFill.toDouble()
                if (avg > absGatePower && avg.isFinite()) {
                    acceptedBlockPowers.add(avg)
                }
            }
        }

        val cleanPeak = max(samplePeak, 0.0).let { if (it.isFinite()) it else 0.0 }
        val blocks = acceptedBlockPowers.toDoubleArray()
        val integratedLufs = EbuR128LoudnessAnalyzer.integrateBlockPowers(blocks)
            ?: return R128TrackMeasurement(
                integratedLufs = -70.0,
                trackGainDb = 0.0,
                trackPeak = cleanPeak,
                sampleRateHz = validSampleRate,
                channels = validChannels,
                totalFrames = totalFramesProcessed,
                gatingBlockPowers = DoubleArray(0)
            )

        return R128TrackMeasurement(
            integratedLufs = integratedLufs,
            trackGainDb = EbuR128LoudnessAnalyzer.lufsToReplayGainDb(integratedLufs),
            trackPeak = cleanPeak,
            sampleRateHz = validSampleRate,
            channels = validChannels,
            totalFrames = totalFramesProcessed,
            gatingBlockPowers = blocks
        )
    }
}
