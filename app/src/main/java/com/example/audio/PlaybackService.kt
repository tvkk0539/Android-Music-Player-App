package com.example.audio

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.MainActivity
import com.example.PureBitApplication
import com.example.diagnostics.CrashReportManager
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var exoPlayer: ExoPlayer? = null
    private val serviceExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e("PlaybackService", "Background playback service coroutine error", throwable)
        CrashReportManager.recordNonFatal("PlaybackService", "Background audio coroutine error", throwable)
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + serviceExceptionHandler)

    override fun onCreate() {
        super.onCreate()
        val app = application as PureBitApplication
        val settings = runBlocking { app.repository.settingsFlow.first() }

        val okHttpFactory = OkHttpDataSource.Factory(app.okHttpClient)
            .setUserAgent("PureBit-Audiophile/1.0")
        val dataSourceFactory = DefaultDataSource.Factory(this, okHttpFactory)

        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(settings.floatPcmEnabled)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(app.replayGainAudioProcessor))
                    .build()
            }
        }
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setEnableDecoderFallback(true)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                settings.bufferProfile.minBufferMs,
                settings.bufferProfile.maxBufferMs,
                2_000,
                4_000
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val extractorsFactory = ResilientAudioExtractorsFactory(this)
        val player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory))
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?
            ) {
                // Capture all ExoPlayer state synchronously on the main thread before switching to Dispatchers.IO
                val trackId = player.currentMediaItem?.mediaId
                val playerDurationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
                val sampleRate = format.sampleRate.takeIf { it > 0 } ?: 0
                val channels = format.channelCount.takeIf { it > 0 } ?: 2
                val pcmEncoding = mapExoEncodingToAndroid(format.pcmEncoding)
                val bitDepth = bitDepthForExoEncoding(format.pcmEncoding)
                val codecName = normalizeMimeToCodec(format.sampleMimeType)
                val bitrateKbps = if (format.bitrate > 0) format.bitrate / 1000 else 0
                CrashReportManager.recordBreadcrumb(
                    "AUDIO",
                    "Format $codecName ${bitDepth}bit/${sampleRate}Hz ${channels}ch"
                )

                serviceScope.launch {
                    runCatching {
                        val latestSettings = app.repository.settingsFlow.first()
                        val existingWithDownload = if (!trackId.isNullOrBlank()) {
                            app.repository.getTrackWithDownload(trackId)
                        } else {
                            null
                        }
                        val existing = existingWithDownload?.track
                        val displayCodec = if (existing != null && existing.codec != "AUDIO" && codecName == "WAV") {
                            existing.codec.uppercase()
                        } else {
                            codecName
                        }
                        val effectiveBitDepthForLabel = if (bitDepth > 0) bitDepth else (existing?.bitDepth ?: 0)
                        val sourceLabel = buildString {
                            append(displayCodec)
                            if (effectiveBitDepthForLabel > 0) append(" · ${effectiveBitDepthForLabel}-bit")
                            if (sampleRate > 0) append(" · ${formatKhz(sampleRate)}")
                        }
                        app.usbDacAudioController.updateSourceAndDecoderTelemetry(
                            sourceLabel = sourceLabel,
                            sampleRateHz = sampleRate,
                            bitDepth = effectiveBitDepthForLabel,
                            channels = channels,
                            pcmEncoding = pcmEncoding,
                            bitPerfectPreference = latestSettings.bitPerfectUsbEnabled
                        )

                        // Enrich cloud or previously unprobed tracks in Room with exact decoded audio specs,
                        // and self-heal any previously misclassified Dolby E-AC-3/AC-3 rows.
                        val isDolbyLossy = isDolbyLossyCodec(displayCodec)
                        val needsTechnicalUpdate = existing != null && (
                            (sampleRate > 0 && (existing.sampleRateHz == 0 || existing.bitDepth == 0)) ||
                                (isDolbyLossy && (existing.isLossless || existing.isHiRes || !existing.codec.equals(displayCodec, ignoreCase = true)))
                            )
                        if (!trackId.isNullOrBlank() && existing != null && needsTechnicalUpdate) {
                            val isLossless = resolveLosslessFlag(existing.isLossless, displayCodec)
                            val effectiveSampleRate = if (sampleRate > 0) sampleRate else existing.sampleRateHz
                            val effectiveBitDepth = if (existing.bitDepth > 0) existing.bitDepth else bitDepth
                            val isHiRes = isLossless && (effectiveBitDepth >= 24 || effectiveSampleRate > 48_000)
                            val resolvedCodec = when {
                                existing.codec == "AUDIO" || isDolbyLossy -> displayCodec
                                else -> existing.codec
                            }
                            app.repository.updateTrackTechnicalSpecs(
                                trackId = trackId,
                                codec = resolvedCodec,
                                sampleRateHz = effectiveSampleRate,
                                bitDepth = effectiveBitDepth,
                                bitrateKbps = if (existing.bitrateKbps > 0) existing.bitrateKbps else bitrateKbps,
                                channels = channels,
                                durationMs = playerDurationMs.takeIf { it > 0L } ?: existing.durationMs,
                                isLossless = isLossless,
                                isHiRes = isHiRes
                            )
                        }

                        // Opportunistically backfill embedded file ReplayGain tags into isolated `embedded_rg_*`
                        // whenever an offline-ready local or downloaded file has not yet had embedded tags extracted.
                        if (!trackId.isNullOrBlank() &&
                            existingWithDownload != null &&
                            existing != null &&
                            !existing.hasEmbeddedReplayGain &&
                            existingWithDownload.isOfflineReady
                        ) {
                            val tags = AudioTagInspector.inspectTrack(applicationContext, existingWithDownload)
                            if (tags.hasReplayGain) {
                                app.repository.updateEmbeddedReplayGainTags(
                                    trackId = trackId,
                                    trackGainDb = tags.replayGainTrackGainDb,
                                    trackPeak = tags.replayGainTrackPeak,
                                    albumGainDb = tags.replayGainAlbumGainDb,
                                    albumPeak = tags.replayGainAlbumPeak
                                )
                            }
                        }
                    }.onFailure { error ->
                        Log.w("PlaybackService", "Failed to update audio telemetry or track specs", error)
                        CrashReportManager.recordNonFatal("PlaybackService", "Audio telemetry/Room update failed", error)
                    }
                }
            }
        })

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        exoPlayer = player
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(openAppIntent)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        exoPlayer = null
        super.onDestroy()
    }

    private fun mapExoEncodingToAndroid(exoEncoding: Int): Int = when (exoEncoding) {
        C.ENCODING_PCM_FLOAT -> AudioFormat.ENCODING_PCM_FLOAT
        C.ENCODING_PCM_32BIT -> AudioFormat.ENCODING_PCM_32BIT
        C.ENCODING_PCM_24BIT -> AudioFormat.ENCODING_PCM_24BIT_PACKED
        C.ENCODING_PCM_16BIT -> AudioFormat.ENCODING_PCM_16BIT
        else -> AudioFormat.ENCODING_PCM_16BIT
    }

    private fun bitDepthForExoEncoding(exoEncoding: Int): Int = when (exoEncoding) {
        C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_32BIT -> 32
        C.ENCODING_PCM_24BIT -> 24
        C.ENCODING_PCM_16BIT -> 16
        else -> 0
    }

    private fun formatKhz(sampleRateHz: Int): String =
        if (sampleRateHz % 1000 == 0) "${sampleRateHz / 1000} kHz"
        else String.format("%.1f kHz", sampleRateHz / 1000.0)

    companion object {
        private val LOSSLESS_CODECS = setOf(
            "FLAC", "WAV", "ALAC", "PCM", "AIFF", "WAVPACK", "APE", "DSD"
        )
        private val DOLBY_LOSSY_CODECS = setOf(
            "E-AC-3", "EAC3", "AC-3", "AC3"
        )
        private val EXPLICIT_LOSSY_CODECS = DOLBY_LOSSY_CODECS + setOf(
            "AAC", "MP3", "OPUS", "VORBIS"
        )

        internal fun normalizeMimeToCodec(mime: String?): String = when {
            mime == null -> "AUDIO"
            mime.contains("eac3", ignoreCase = true) || mime.contains("ec-3", ignoreCase = true) -> "E-AC-3"
            mime.contains("ac3", ignoreCase = true) -> "AC-3"
            mime.contains("flac", ignoreCase = true) -> "FLAC"
            mime.contains("alac", ignoreCase = true) -> "ALAC"
            mime.contains("raw", ignoreCase = true) || mime.contains("wav", ignoreCase = true) -> "WAV"
            mime.contains("opus", ignoreCase = true) -> "OPUS"
            mime.contains("vorbis", ignoreCase = true) -> "VORBIS"
            mime.contains("mpeg", ignoreCase = true) -> "MP3"
            mime.contains("mp4a", ignoreCase = true) || mime.contains("aac", ignoreCase = true) -> "AAC"
            else -> mime.substringAfter('/').uppercase()
        }

        internal fun isDolbyLossyCodec(codec: String): Boolean =
            codec.trim().uppercase() in DOLBY_LOSSY_CODECS

        internal fun resolveLosslessFlag(existingIsLossless: Boolean, displayCodec: String): Boolean {
            val normalized = displayCodec.trim().uppercase()
            if (normalized in EXPLICIT_LOSSY_CODECS) return false
            return existingIsLossless || normalized in LOSSLESS_CODECS
        }
    }
}
