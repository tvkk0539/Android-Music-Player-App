package com.example.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * PureBit Transparent Linear ReplayGain AudioProcessor for Media3 DefaultAudioSink.
 *
 * Design invariants:
 * - Zero dynamic range compression or coloration (strictly linear sample scaling).
 * - Supports both positive (+dB) boost and negative (-dB) attenuation across 16-bit, 24-bit,
 *   32-bit integer, and 32-bit Float PCM formats.
 * - Zero-mutation bit-exact byte copy whenever unity gain (1.0f) is active (Off mode,
 *   untagged track, or Android 14+ Bit-Perfect USB Lock auto-bypass).
 * - Smooth per-frame gain ramping over ~5 ms when the user adjusts Preamp or switches modes live.
 */
@OptIn(UnstableApi::class)
class ReplayGainAudioProcessor : BaseAudioProcessor() {

    @Volatile
    private var targetGainMultiplier: Float = 1.0f

    private var currentGainMultiplier: Float = 1.0f

    fun setTargetGainMultiplier(multiplier: Float) {
        val sanitized = if (multiplier.isFinite()) multiplier.coerceIn(0.01f, 8.0f) else 1.0f
        targetGainMultiplier = sanitized
    }

    fun getTargetGainMultiplier(): Float = targetGainMultiplier

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        return when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_24BIT,
            C.ENCODING_PCM_32BIT,
            C.ENCODING_PCM_FLOAT -> inputAudioFormat
            else -> throw UnhandledAudioFormatException(inputAudioFormat)
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val target = targetGainMultiplier
        val bypass = isUnity(currentGainMultiplier) && isUnity(target)
        val out = replaceOutputBuffer(remaining)
        out.order(inputBuffer.order())

        if (bypass) {
            currentGainMultiplier = 1.0f
            out.put(inputBuffer)
            out.flip()
            return
        }

        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8_000)
        val bytesPerSample = bytesPerSampleForEncoding(inputAudioFormat.encoding)
        val bytesPerFrame = bytesPerSample * channels
        if (bytesPerFrame <= 0) {
            out.put(inputBuffer)
            out.flip()
            return
        }

        val frameCount = remaining / bytesPerFrame
        val rampFrames = (sampleRate * RAMP_DURATION_MS / 1000).coerceAtLeast(1)
        val maxStepPerFrame = abs(target - currentGainMultiplier) / rampFrames.toFloat()

        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> processPcm16(inputBuffer, out, frameCount, channels, target, maxStepPerFrame)
            C.ENCODING_PCM_24BIT -> processPcm24(inputBuffer, out, frameCount, channels, target, maxStepPerFrame)
            C.ENCODING_PCM_32BIT -> processPcm32(inputBuffer, out, frameCount, channels, target, maxStepPerFrame)
            C.ENCODING_PCM_FLOAT -> processPcmFloat(inputBuffer, out, frameCount, channels, target, maxStepPerFrame)
            else -> out.put(inputBuffer)
        }

        // Preserve any partial trailing bytes safely without dropping buffer alignment
        if (inputBuffer.hasRemaining()) {
            out.put(inputBuffer)
        }
        out.flip()
    }

    private fun processPcm16(
        input: ByteBuffer,
        output: ByteBuffer,
        frameCount: Int,
        channels: Int,
        target: Float,
        maxStepPerFrame: Float
    ) {
        for (frame in 0 until frameCount) {
            val gain = stepGain(target, maxStepPerFrame).toDouble()
            for (ch in 0 until channels) {
                val sample = input.short.toDouble()
                val scaled = (sample * gain).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                output.putShort(scaled.toShort())
            }
        }
    }

    private fun processPcm24(
        input: ByteBuffer,
        output: ByteBuffer,
        frameCount: Int,
        channels: Int,
        target: Float,
        maxStepPerFrame: Float
    ) {
        for (frame in 0 until frameCount) {
            val gain = stepGain(target, maxStepPerFrame).toDouble()
            for (ch in 0 until channels) {
                val b0 = input.get().toInt() and 0xFF
                val b1 = input.get().toInt() and 0xFF
                val b2 = input.get().toInt() // signed top byte preserves 24-bit sign
                val sample = b0 or (b1 shl 8) or (b2 shl 16)
                val scaled = (sample.toDouble() * gain)
                    .roundToInt()
                    .coerceIn(MIN_PCM_24, MAX_PCM_24)
                output.put((scaled and 0xFF).toByte())
                output.put(((scaled shr 8) and 0xFF).toByte())
                output.put(((scaled shr 16) and 0xFF).toByte())
            }
        }
    }

    private fun processPcm32(
        input: ByteBuffer,
        output: ByteBuffer,
        frameCount: Int,
        channels: Int,
        target: Float,
        maxStepPerFrame: Float
    ) {
        for (frame in 0 until frameCount) {
            val gain = stepGain(target, maxStepPerFrame).toDouble()
            for (ch in 0 until channels) {
                val sample = input.int.toDouble()
                val scaled = (sample * gain)
                    .roundToLong()
                    .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
                output.putInt(scaled.toInt())
            }
        }
    }

    private fun processPcmFloat(
        input: ByteBuffer,
        output: ByteBuffer,
        frameCount: Int,
        channels: Int,
        target: Float,
        maxStepPerFrame: Float
    ) {
        for (frame in 0 until frameCount) {
            val gain = stepGain(target, maxStepPerFrame)
            for (ch in 0 until channels) {
                val sample = input.float
                val scaled = (sample * gain).coerceIn(-1.0f, 1.0f)
                output.putFloat(scaled)
            }
        }
    }

    private fun stepGain(target: Float, maxStep: Float): Float {
        val cur = currentGainMultiplier
        val diff = target - cur
        if (abs(diff) <= maxStep || maxStep <= 0f) {
            currentGainMultiplier = target
            return target
        }
        val next = if (diff > 0f) cur + maxStep else cur - maxStep
        currentGainMultiplier = next
        return next
    }

    override fun onFlush() {
        currentGainMultiplier = targetGainMultiplier
    }

    override fun onReset() {
        currentGainMultiplier = targetGainMultiplier
    }

    private fun isUnity(value: Float): Boolean = abs(value - 1.0f) < UNITY_EPSILON

    private fun bytesPerSampleForEncoding(encoding: Int): Int = when (encoding) {
        C.ENCODING_PCM_16BIT -> 2
        C.ENCODING_PCM_24BIT -> 3
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
        else -> 0
    }

    companion object {
        private const val UNITY_EPSILON = 0.0005f
        private const val RAMP_DURATION_MS = 5
        private const val MIN_PCM_24 = -8_388_608
        private const val MAX_PCM_24 = 8_388_607
    }
}
