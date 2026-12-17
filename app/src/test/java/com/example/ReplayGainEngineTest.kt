package com.example

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import com.example.audio.BitPerfectStatus
import com.example.audio.ReplayGainAudioProcessor
import com.example.audio.ReplayGainResolver
import com.example.audio.ReplayGainTagSource
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.prefs.ReplayGainMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

@OptIn(UnstableApi::class)
class ReplayGainEngineTest {

    private fun sampleTrack(
        id: String = "t1",
        album: String = "In Rainbows",
        albumArtist: String = "Radiohead",
        artist: String = "Radiohead",
        trackGain: Double? = -6.0,
        trackPeak: Double? = 0.95,
        albumGain: Double? = -4.0,
        albumPeak: Double? = 0.98
    ) = TrackEntity(
        id = id,
        sourceId = "src1",
        sourceType = TrackOrigin.LOCAL,
        streamUri = "content://track/$id",
        title = "Track $id",
        artist = artist,
        album = album,
        albumArtist = albumArtist,
        replayGainTrackGainDb = trackGain,
        replayGainTrackPeak = trackPeak,
        replayGainAlbumGainDb = albumGain,
        replayGainAlbumPeak = albumPeak
    )

    // -------------------------------------------------------------------------
    // ReplayGainResolver Decision & Auto-Smart Tests
    // -------------------------------------------------------------------------

    @Test
    fun resolve_offMode_forcesUnityAndInactive() {
        val track = sampleTrack(trackGain = -9.5, albumGain = -8.0)
        val decision = ReplayGainResolver.resolve(
            track = track,
            queue = listOf(track),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.OFF,
            preampDb = 3.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT
        )
        assertFalse(decision.isApplied)
        assertFalse(decision.isBypassedForBitPerfect)
        assertEquals(1.0f, decision.linearMultiplier, 0.0001f)
        assertEquals(0.0, decision.appliedGainDb, 0.0001)
    }

    @Test
    fun resolve_bitPerfectUsbLock_forcesAutoBypass() {
        val track = sampleTrack(trackGain = -7.2, albumGain = -6.4)
        val decision = ReplayGainResolver.resolve(
            track = track,
            queue = listOf(track),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.TRACK,
            preampDb = 0.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.BIT_PERFECT_LOCKED
        )
        assertFalse(decision.isApplied)
        assertTrue(decision.isBypassedForBitPerfect)
        assertEquals(1.0f, decision.linearMultiplier, 0.0001f)
        assertTrue(decision.signalStageLabel.contains("Bit-Perfect USB Lock"))
    }

    @Test
    fun resolve_autoSmart_usesAlbumGainForContiguousAlbumQueueAndTrackGainWhenShuffled() {
        val t1 = sampleTrack(id = "t1", trackGain = -8.0, albumGain = -4.5)
        val t2 = sampleTrack(id = "t2", trackGain = -2.0, albumGain = -4.5)
        val t3 = sampleTrack(id = "t3", album = "Other Album", albumArtist = "Miles Davis", trackGain = -5.5, albumGain = -5.0)

        // Sequential album queue -> Album Gain
        val albumDecision = ReplayGainResolver.resolve(
            track = t1,
            queue = listOf(t1, t2),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.AUTO_SMART,
            preampDb = 0.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT
        )
        assertEquals(ReplayGainTagSource.ALBUM, albumDecision.tagSource)
        assertEquals(-4.5, albumDecision.appliedGainDb, 0.01)

        // Shuffled queue -> Track Gain
        val shuffledDecision = ReplayGainResolver.resolve(
            track = t1,
            queue = listOf(t1, t2),
            currentIndex = 0,
            shuffleEnabled = true,
            mode = ReplayGainMode.AUTO_SMART,
            preampDb = 0.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT
        )
        assertEquals(ReplayGainTagSource.TRACK, shuffledDecision.tagSource)
        assertEquals(-8.0, shuffledDecision.appliedGainDb, 0.01)

        // Mixed playlist queue -> Track Gain
        val mixedDecision = ReplayGainResolver.resolve(
            track = t1,
            queue = listOf(t1, t3),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.AUTO_SMART,
            preampDb = 0.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT
        )
        assertEquals(ReplayGainTagSource.TRACK, mixedDecision.tagSource)
        assertEquals(-8.0, mixedDecision.appliedGainDb, 0.01)
    }

    @Test
    fun resolve_peakLimitingPreventsDigitalClippingWithPositiveGainAndPreamp() {
        // Track has +4.0 dB gain + 3.0 dB preamp = +7.0 dB (~2.238x),
        // but peak is 0.80 so max safe linear gain is 0.9999 / 0.80 = 1.249875 (~+1.937 dB)
        val quietDynamicTrack = sampleTrack(
            trackGain = 4.0,
            trackPeak = 0.80,
            albumGain = null,
            albumPeak = null
        )

        val limited = ReplayGainResolver.resolve(
            track = quietDynamicTrack,
            queue = listOf(quietDynamicTrack),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.TRACK,
            preampDb = 3.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT
        )
        assertTrue(limited.isApplied)
        assertTrue(limited.wasPeakLimited)
        assertTrue(limited.linearMultiplier * 0.80f <= 1.0f)
        assertEquals(1.2498f, limited.linearMultiplier, 0.002f)

        val unlimited = ReplayGainResolver.resolve(
            track = quietDynamicTrack,
            queue = listOf(quietDynamicTrack),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.TRACK,
            preampDb = 3.0f,
            preventClipping = false,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT
        )
        assertFalse(unlimited.wasPeakLimited)
        assertEquals(10.0.pow(7.0 / 20.0).toFloat(), unlimited.linearMultiplier, 0.002f)
    }

    // -------------------------------------------------------------------------
    // ReplayGainAudioProcessor PCM Math & Bypass Tests
    // -------------------------------------------------------------------------

    @Test
    fun audioProcessor_unityBypass_preservesPcmBytesBitForBit() {
        val processor = ReplayGainAudioProcessor()
        processor.setTargetGainMultiplier(1.0f)
        processor.configure(AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))
        processor.flush()

        val rawSamples = shortArrayOf(-12_345, 24_680, 1, -1, 32_767, -32_768)
        val input = ByteBuffer.allocateDirect(rawSamples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        rawSamples.forEach { input.putShort(it) }
        input.flip()

        val expectedBytes = ByteArray(input.remaining())
        input.duplicate().get(expectedBytes)

        processor.queueInput(input)
        val output = processor.output
        val actualBytes = ByteArray(output.remaining())
        output.get(actualBytes)

        assertArrayEquals(expectedBytes, actualBytes)
    }

    @Test
    fun audioProcessor_attenuationAndBoostClamping_workAcross16BitAndFloatPcm() {
        val processor = ReplayGainAudioProcessor()
        // Pre-seat multiplier via flush so ramp begins at target immediately
        processor.setTargetGainMultiplier(0.5f)
        processor.configure(AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        processor.flush()

        val input16 = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN)
        input16.putShort(20_000)
        input16.putShort(-10_000)
        input16.flip()

        processor.queueInput(input16)
        val out16 = processor.output
        assertEquals(10_000, out16.short.toInt())
        assertEquals(-5_000, out16.short.toInt())

        // Test Float PCM positive gain with hard [-1.0, 1.0] safety clamp
        processor.setTargetGainMultiplier(2.0f)
        processor.configure(AudioFormat(96_000, 2, C.ENCODING_PCM_FLOAT))
        processor.flush()

        val inputFloat = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN)
        inputFloat.putFloat(0.30f)
        inputFloat.putFloat(0.80f) // 0.80 * 2.0 = 1.60 -> safely clamped to 1.0f
        inputFloat.flip()

        processor.queueInput(inputFloat)
        val outFloat = processor.output
        assertEquals(0.60f, outFloat.float, 0.0001f)
        assertEquals(1.0f, outFloat.float, 0.0001f)
    }

    @Test
    fun audioProcessor_24BitPackedPcm_preservesSignAndScalesAccurately() {
        val processor = ReplayGainAudioProcessor()
        processor.setTargetGainMultiplier(0.5f)
        processor.configure(AudioFormat(96_000, 2, C.ENCODING_PCM_24BIT))
        processor.flush()

        val posSample = 4_000_000
        val negSample = -2_000_000
        val input24 = ByteBuffer.allocateDirect(6).order(ByteOrder.LITTLE_ENDIAN)
        put24Bit(input24, posSample)
        put24Bit(input24, negSample)
        input24.flip()

        processor.queueInput(input24)
        val out24 = processor.output
        assertEquals(2_000_000, read24Bit(out24))
        assertEquals(-1_000_000, read24Bit(out24))
    }

    private fun put24Bit(buf: ByteBuffer, sample: Int) {
        buf.put((sample and 0xFF).toByte())
        buf.put(((sample shr 8) and 0xFF).toByte())
        buf.put(((sample shr 16) and 0xFF).toByte())
    }

    private fun read24Bit(buf: ByteBuffer): Int {
        val b0 = buf.get().toInt() and 0xFF
        val b1 = buf.get().toInt() and 0xFF
        val b2 = buf.get().toInt()
        return b0 or (b1 shl 8) or (b2 shl 16)
    }
}
