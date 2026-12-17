package com.example

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.audio.r128.EbuR128LoudnessAnalyzer
import com.example.audio.r128.OfflineAudioPcmDecoder
import com.example.audio.r128.PcmSampleFormat
import com.example.audio.r128.R128TrackMeasurement
import com.example.data.local.DownloadEntity
import com.example.data.local.DownloadStatus
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EbuR128LoudnessAndDecoderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun stereoAndMono997HzSine_matchesBs1770CalibrationAndReplayGainTarget() {
        val fullScaleStereo = measureSine(
            sampleRateHz = 48_000,
            channels = 2,
            freqHz = 997.0,
            amplitude = 1.0,
            durationSec = 2.0
        )
        assertEquals(0.0, fullScaleStereo.integratedLufs, 0.05)
        assertEquals(-18.0, fullScaleStereo.trackGainDb, 0.05)
        assertEquals(1.0, fullScaleStereo.trackPeak, 0.01)

        val refAmplitude = 10.0.pow(-18.0 / 20.0)
        val referenceStereo = measureSine(
            sampleRateHz = 48_000,
            channels = 2,
            freqHz = 997.0,
            amplitude = refAmplitude,
            durationSec = 2.0
        )
        assertEquals(-18.0, referenceStereo.integratedLufs, 0.05)
        assertEquals(0.0, referenceStereo.trackGainDb, 0.05)
        assertEquals(refAmplitude, referenceStereo.trackPeak, 0.005)

        val fullScaleMono = measureSine(
            sampleRateHz = 48_000,
            channels = 1,
            freqHz = 997.0,
            amplitude = 1.0,
            durationSec = 2.0
        )
        assertEquals(-3.01, fullScaleMono.integratedLufs, 0.05)
        assertEquals(-14.99, fullScaleMono.trackGainDb, 0.05)
    }

    @Test
    fun sampleRateInvariance_staysWithinOneTenthDecibelFrom44100To192000Hz() {
        val targetAmplitude = 10.0.pow(-18.0 / 20.0)
        val rates = listOf(44_100, 48_000, 96_000, 192_000)
        val readings = rates.map { rate ->
            measureSine(
                sampleRateHz = rate,
                channels = 2,
                freqHz = 997.0,
                amplitude = targetAmplitude,
                durationSec = 2.0
            ).integratedLufs
        }

        readings.forEach { lufs ->
            assertEquals(-18.0, lufs, 0.08)
        }
        val spread = (readings.maxOrNull() ?: 0.0) - (readings.minOrNull() ?: 0.0)
        assertTrue("Sample-rate spread should stay < 0.08 LU (was $spread)", spread < 0.08)
    }

    @Test
    fun gatingSilenceAndRelativeGate_excludesDigitalZeroAndQuietRoomNoiseTail() {
        val silenceSession = EbuR128LoudnessAnalyzer.createSession(48_000, 2)
        val silenceBuffer = DoubleArray(48_000 * 2) // 1.0s digital silence
        silenceSession.feedInterleavedDoubles(silenceBuffer, 48_000)
        val silenceResult = silenceSession.finish()
        assertNotNull(silenceResult)
        assertEquals(-70.0, silenceResult!!.integratedLufs, 0.01)
        assertEquals(0.0, silenceResult.trackGainDb, 0.01)
        assertEquals(0.0, silenceResult.trackPeak, 0.0)
        assertEquals(0, silenceResult.gatingBlockPowers.size)

        // Loud segment (2.0s @ ~ -12 LUFS) followed by quiet tail (6.0s @ ~ -40 LUFS)
        val loudAmp = 10.0.pow(-12.0 / 20.0)
        val quietAmp = 10.0.pow(-40.0 / 20.0)
        val referenceLoudOnly = measureSine(48_000, 2, 997.0, loudAmp, 2.0)

        val gatedSession = EbuR128LoudnessAnalyzer.createSession(48_000, 2)
        val loudFrames = generateInterleavedSine(48_000, 2, 997.0, loudAmp, 2.0)
        val quietFrames = generateInterleavedSine(48_000, 2, 997.0, quietAmp, 6.0)
        gatedSession.feedInterleavedDoubles(loudFrames, 48_000 * 2)
        gatedSession.feedInterleavedDoubles(quietFrames, 48_000 * 6)
        val gatedResult = gatedSession.finish()!!

        // Relative -10 LU gate must exclude the -40 LUFS tail completely, staying far closer to -12 LUFS
        // than ungated RMS (~-18.0 LUFS) and remaining invariant when the quiet tail is extended from 6s to 12s.
        assertEquals(referenceLoudOnly.integratedLufs, gatedResult.integratedLufs, 0.45)

        val longerTailSession = EbuR128LoudnessAnalyzer.createSession(48_000, 2)
        val longerQuietFrames = generateInterleavedSine(48_000, 2, 997.0, quietAmp, 12.0)
        longerTailSession.feedInterleavedDoubles(loudFrames, 48_000 * 2)
        longerTailSession.feedInterleavedDoubles(longerQuietFrames, 48_000 * 12)
        val longerTailResult = longerTailSession.finish()!!

        assertEquals(gatedResult.integratedLufs, longerTailResult.integratedLufs, 0.02)
        assertEquals(gatedResult.trackGainDb, longerTailResult.trackGainDb, 0.02)
    }

    @Test
    fun multichannelWeighting_excludesLfeAndBoostsSurroundsByOnePointFiveDb() {
        val sampleRate = 48_000
        val frames = sampleRate * 2
        val amp = 10.0.pow(-18.0 / 20.0)

        // 5.1 layout: LFE on channel 3 should produce zero weighted loudness
        val lfeOnly = DoubleArray(frames * 6)
        for (i in 0 until frames) {
            lfeOnly[i * 6 + 3] = amp * sin(2.0 * PI * 60.0 * i / sampleRate)
        }
        val lfeSession = EbuR128LoudnessAnalyzer.createSession(sampleRate, 6)
        lfeSession.feedInterleavedDoubles(lfeOnly, frames)
        val lfeRes = lfeSession.finish()!!
        assertEquals(0, lfeRes.gatingBlockPowers.size)
        assertEquals(0.0, lfeRes.trackGainDb, 0.01)

        // Front Left (ch 0) vs Surround Left (ch 4) in 5.1 -> Surround weighted +1.5 dB
        val frontLeft = DoubleArray(frames * 6)
        val surroundLeft = DoubleArray(frames * 6)
        for (i in 0 until frames) {
            val s = amp * sin(2.0 * PI * 997.0 * i / sampleRate)
            frontLeft[i * 6 + 0] = s
            surroundLeft[i * 6 + 4] = s
        }
        val frontSession = EbuR128LoudnessAnalyzer.createSession(sampleRate, 6).apply {
            feedInterleavedDoubles(frontLeft, frames)
        }.finish()!!
        val surroundSession = EbuR128LoudnessAnalyzer.createSession(sampleRate, 6).apply {
            feedInterleavedDoubles(surroundLeft, frames)
        }.finish()!!

        assertEquals(1.50, surroundSession.integratedLufs - frontSession.integratedLufs, 0.05)
    }

    @Test
    fun computeAlbumGain_usesPooledBlockGatingRatherThanNaiveTrackAverage() {
        val loudTrack = measureSine(
            sampleRateHz = 48_000,
            channels = 2,
            freqHz = 997.0,
            amplitude = 10.0.pow(-10.0 / 20.0),
            durationSec = 6.0
        )
        val quietInterlude = measureSine(
            sampleRateHz = 48_000,
            channels = 2,
            freqHz = 997.0,
            amplitude = 10.0.pow(-30.0 / 20.0),
            durationSec = 1.2
        )

        val album = EbuR128LoudnessAnalyzer.computeAlbumGain(listOf(loudTrack, quietInterlude))
        assertNotNull(album)
        album!!

        val naiveAverageGain = (loudTrack.trackGainDb + quietInterlude.trackGainDb) / 2.0
        assertTrue(
            "Pooled album gain ($album.albumGainDb) should differ significantly from naive average ($naiveAverageGain)",
            abs(album.albumGainDb - naiveAverageGain) > 4.0
        )
        // Pooled -10 LU relative gate drops the -30 LUFS interlude blocks, keeping album loudness near -10 LUFS
        assertEquals(loudTrack.integratedLufs, album.albumIntegratedLufs, 0.15)
        assertEquals(loudTrack.trackGainDb, album.albumGainDb, 0.15)
        assertEquals(loudTrack.trackPeak, album.albumPeak, 1e-6)
        assertEquals(2, album.trackCount)
    }

    @Test
    fun offlineDecoder_parsesWave16And24AndBigEndianAiffViaDecodeAndAnalyze() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val targetAmplitude = 10.0.pow(-18.0 / 20.0)

        // 1. 16-bit stereo WAV on disk (decodeAndAnalyze via file:// URI)
        val wav16Bytes = buildWaveBytes(
            sampleRateHz = 44_100,
            channels = 2,
            bitsPerSample = 16,
            freqHz = 997.0,
            amplitude = targetAmplitude,
            durationSec = 2.0
        )
        val wav16File = tempFolder.newFile("sine_44k_16bit.wav").apply { writeBytes(wav16Bytes) }
        val wav16Res = OfflineAudioPcmDecoder.decodeAndAnalyze(
            context = context,
            uriOrPath = Uri.fromFile(wav16File).toString()
        )
        assertNotNull(wav16Res)
        assertEquals(-18.0, wav16Res!!.integratedLufs, 0.08)
        assertEquals(0.0, wav16Res.trackGainDb, 0.08)
        assertEquals(44_100, wav16Res.sampleRateHz)

        // 2. 24-bit packed stereo WAV via streaming reader
        val wav24Bytes = buildWaveBytes(
            sampleRateHz = 96_000,
            channels = 2,
            bitsPerSample = 24,
            freqHz = 997.0,
            amplitude = targetAmplitude,
            durationSec = 1.5
        )
        val wav24Res = OfflineAudioPcmDecoder.analyzeOfflineStream(ByteArrayInputStream(wav24Bytes))
        assertNotNull(wav24Res)
        assertEquals(-18.0, wav24Res!!.integratedLufs, 0.08)
        assertEquals(96_000, wav24Res.sampleRateHz)

        // 3. 16-bit big-endian AIFF on disk with 80-bit extended 48000 Hz sample rate header
        val aiffBytes = buildAiff16BeBytes(
            sampleRateHz = 48_000,
            channels = 2,
            freqHz = 997.0,
            amplitude = targetAmplitude,
            durationSec = 2.0
        )
        val aiffFile = tempFolder.newFile("sine_48k_be.aiff").apply { writeBytes(aiffBytes) }
        val aiffRes = OfflineAudioPcmDecoder.decodeAndAnalyze(
            context = context,
            uriOrPath = Uri.fromFile(aiffFile).toString()
        )
        assertNotNull(aiffRes)
        assertEquals(48_000, aiffRes!!.sampleRateHz)
        assertEquals(-18.0, aiffRes.integratedLufs, 0.08)
        assertEquals(0.0, aiffRes.trackGainDb, 0.08)
    }

    @Test
    fun offlineEligibilityGuard_allowsLocalAndCompletedDownloadsAndRejectsUncachedCloudStreams() {
        val localFile = tempFolder.newFile("local_track.flac").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val offlineDownload = tempFolder.newFile("cached_cloud.flac").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }

        val safTrack = TrackWithDownload(
            track = dummyTrack("t1", TrackOrigin.LOCAL, "content://com.android.externalstorage/track/1"),
            download = null
        )
        assertTrue(OfflineAudioPcmDecoder.isEligibleOfflineTrack(safTrack))
        assertEquals(
            "content://com.android.externalstorage/track/1",
            OfflineAudioPcmDecoder.resolveOfflineTargetUri(safTrack)
        )

        val localFileTrack = TrackWithDownload(
            track = dummyTrack("t2", TrackOrigin.LOCAL, Uri.fromFile(localFile).toString()),
            download = null
        )
        assertTrue(OfflineAudioPcmDecoder.isEligibleOfflineTrack(localFileTrack))

        val uncachedCloudTrack = TrackWithDownload(
            track = dummyTrack("t3", TrackOrigin.CLOUD, "https://archive.example.org/rest/stream?id=99&f=raw"),
            download = null
        )
        assertFalse(OfflineAudioPcmDecoder.isEligibleOfflineTrack(uncachedCloudTrack))
        assertNull(OfflineAudioPcmDecoder.resolveOfflineTargetUri(uncachedCloudTrack))

        val incompleteCloudDownload = TrackWithDownload(
            track = dummyTrack("t4", TrackOrigin.CLOUD, "https://archive.example.org/rest/stream?id=100"),
            download = DownloadEntity(
                trackId = "t4",
                localFilePath = offlineDownload.absolutePath,
                status = DownloadStatus.DOWNLOADING
            )
        )
        assertFalse(OfflineAudioPcmDecoder.isEligibleOfflineTrack(incompleteCloudDownload))

        val completedCloudDownload = TrackWithDownload(
            track = dummyTrack("t5", TrackOrigin.CLOUD, "https://archive.example.org/rest/stream?id=101"),
            download = DownloadEntity(
                trackId = "t5",
                localFilePath = offlineDownload.absolutePath,
                status = DownloadStatus.COMPLETED
            )
        )
        assertTrue(OfflineAudioPcmDecoder.isEligibleOfflineTrack(completedCloudDownload))
        assertEquals(
            Uri.fromFile(offlineDownload).toString(),
            OfflineAudioPcmDecoder.resolveOfflineTargetUri(completedCloudDownload)
        )
    }

    private fun measureSine(
        sampleRateHz: Int,
        channels: Int,
        freqHz: Double,
        amplitude: Double,
        durationSec: Double
    ): R128TrackMeasurement {
        val frames = (sampleRateHz * durationSec).toInt()
        val samples = generateInterleavedSine(sampleRateHz, channels, freqHz, amplitude, durationSec)
        val session = EbuR128LoudnessAnalyzer.createSession(sampleRateHz, channels)
        session.feedInterleavedDoubles(samples, frames)
        return session.finish()!!
    }

    private fun generateInterleavedSine(
        sampleRateHz: Int,
        channels: Int,
        freqHz: Double,
        amplitude: Double,
        durationSec: Double
    ): DoubleArray {
        val frames = (sampleRateHz * durationSec).toInt()
        val out = DoubleArray(frames * channels)
        for (i in 0 until frames) {
            val sample = amplitude * sin(2.0 * PI * freqHz * i / sampleRateHz)
            for (ch in 0 until channels) {
                out[i * channels + ch] = sample
            }
        }
        return out
    }

    private fun buildWaveBytes(
        sampleRateHz: Int,
        channels: Int,
        bitsPerSample: Int,
        freqHz: Double,
        amplitude: Double,
        durationSec: Double
    ): ByteArray {
        val frames = (sampleRateHz * durationSec).toInt()
        val bytesPerSample = bitsPerSample / 8
        val dataSize = frames * channels * bytesPerSample
        val out = ByteArrayOutputStream(44 + dataSize)

        fun writeLeInt(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }

        fun writeLeShort(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeLeInt(36 + dataSize)
        out.write("WAVE".toByteArray(Charsets.US_ASCII))

        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        writeLeInt(16)
        writeLeShort(1) // PCM
        writeLeShort(channels)
        writeLeInt(sampleRateHz)
        writeLeInt(sampleRateHz * channels * bytesPerSample)
        writeLeShort(channels * bytesPerSample)
        writeLeShort(bitsPerSample)

        out.write("data".toByteArray(Charsets.US_ASCII))
        writeLeInt(dataSize)

        for (i in 0 until frames) {
            val s = amplitude * sin(2.0 * PI * freqHz * i / sampleRateHz)
            for (ch in 0 until channels) {
                when (bitsPerSample) {
                    16 -> {
                        val pcm = (s * 32767.0).roundToInt().coerceIn(-32768, 32767)
                        writeLeShort(pcm)
                    }
                    24 -> {
                        val pcm = (s * 8388607.0).roundToInt().coerceIn(-8388608, 8388607)
                        out.write(pcm and 0xFF)
                        out.write((pcm ushr 8) and 0xFF)
                        out.write((pcm ushr 16) and 0xFF)
                    }
                }
            }
        }
        return out.toByteArray()
    }

    private fun buildAiff16BeBytes(
        sampleRateHz: Int,
        channels: Int,
        freqHz: Double,
        amplitude: Double,
        durationSec: Double
    ): ByteArray {
        val frames = (sampleRateHz * durationSec).toInt()
        val dataSize = frames * channels * 2
        val ssndSize = 8 + dataSize
        val formPayloadSize = 4 + (8 + 18) + (8 + ssndSize)
        val out = ByteArrayOutputStream(8 + formPayloadSize)

        fun writeBeInt(v: Int) {
            out.write((v ushr 24) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write(v and 0xFF)
        }

        fun writeBeShort(v: Int) {
            out.write((v ushr 8) and 0xFF)
            out.write(v and 0xFF)
        }

        out.write("FORM".toByteArray(Charsets.US_ASCII))
        writeBeInt(formPayloadSize)
        out.write("AIFF".toByteArray(Charsets.US_ASCII))

        // COMM chunk
        out.write("COMM".toByteArray(Charsets.US_ASCII))
        writeBeInt(18)
        writeBeShort(channels)
        writeBeInt(frames)
        writeBeShort(16)
        out.write(encodeExtended80SampleRate(sampleRateHz))

        // SSND chunk
        out.write("SSND".toByteArray(Charsets.US_ASCII))
        writeBeInt(ssndSize)
        writeBeInt(0) // offset
        writeBeInt(0) // blockSize
        for (i in 0 until frames) {
            val s = amplitude * sin(2.0 * PI * freqHz * i / sampleRateHz)
            val pcm = (s * 32767.0).roundToInt().coerceIn(-32768, 32767)
            for (ch in 0 until channels) {
                writeBeShort(pcm)
            }
        }
        return out.toByteArray()
    }

    private fun encodeExtended80SampleRate(sampleRateHz: Int): ByteArray {
        val out = ByteArray(10)
        // Integer positive sampleRate -> find highest set bit to compute normalized 80-bit float
        val bitPos = 31 - Integer.numberOfLeadingZeros(sampleRateHz)
        val exp = 16383 + bitPos
        val mantissa = sampleRateHz.toLong() shl (63 - bitPos)
        out[0] = ((exp ushr 8) and 0x7F).toByte()
        out[1] = (exp and 0xFF).toByte()
        val bb = ByteBuffer.wrap(out, 2, 8).order(ByteOrder.BIG_ENDIAN)
        bb.putLong(mantissa)
        return out
    }

    private fun dummyTrack(id: String, sourceType: String, streamUri: String): TrackEntity =
        TrackEntity(
            id = id,
            sourceId = "src",
            sourceType = sourceType,
            streamUri = streamUri,
            title = "Track $id",
            artist = "Artist",
            album = "Album"
        )
}
