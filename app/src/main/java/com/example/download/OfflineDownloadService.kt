package com.example.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.PureBitApplication
import com.example.R
import com.example.audio.AudioHeaderParser
import com.example.data.local.DownloadEntity
import com.example.data.local.DownloadStatus
import com.example.data.local.TrackEntity
import com.example.data.repo.PureBitRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

class DownloadManagerController(
    private val context: Context,
    private val repository: PureBitRepository
) {
    val offlineAudioDir: File by lazy {
        val base = context.getExternalFilesDir("offline_audio") ?: File(context.filesDir, "offline_audio")
        base.apply {
            mkdirs()
            val nomedia = File(this, ".nomedia")
            if (!nomedia.exists()) runCatching { nomedia.createNewFile() }
        }
    }

    suspend fun enqueueDownload(track: TrackEntity) {
        val existing = repository.getDownload(track.id)
        if (existing?.status == DownloadStatus.COMPLETED &&
            !existing.localFilePath.isNullOrBlank() &&
            File(existing.localFilePath).exists()
        ) {
            return
        }

        val targetFile = targetFileForTrack(track)
        val partFile = File("${targetFile.absolutePath}.part")
        val existingBytes = if (partFile.exists()) partFile.length() else 0L

        repository.upsertDownload(
            DownloadEntity(
                trackId = track.id,
                localFilePath = targetFile.absolutePath,
                status = DownloadStatus.QUEUED,
                bytesDownloaded = existingBytes,
                totalBytes = track.fileSizeBytes,
                errorMessage = null
            )
        )
        startDownloadService(OfflineDownloadService.ACTION_PROCESS_QUEUE, track.id)
    }

    suspend fun pauseDownload(trackId: String) {
        val existing = repository.getDownload(trackId) ?: return
        repository.updateDownloadProgress(
            trackId = trackId,
            status = DownloadStatus.PAUSED,
            bytesDownloaded = existing.bytesDownloaded,
            totalBytes = existing.totalBytes
        )
        startDownloadService(OfflineDownloadService.ACTION_PAUSE, trackId)
    }

    suspend fun resumeDownload(trackId: String) {
        val existing = repository.getDownload(trackId) ?: return
        repository.updateDownloadProgress(
            trackId = trackId,
            status = DownloadStatus.QUEUED,
            bytesDownloaded = existing.bytesDownloaded,
            totalBytes = existing.totalBytes,
            errorMessage = null
        )
        startDownloadService(OfflineDownloadService.ACTION_PROCESS_QUEUE, trackId)
    }

    suspend fun cancelOrDeleteDownload(trackId: String) {
        startDownloadService(OfflineDownloadService.ACTION_CANCEL, trackId)
        repository.deleteDownloadRecordAndFile(trackId)
    }

    suspend fun clearAllCompleted() {
        repository.clearAllCompletedDownloads(offlineAudioDir)
    }

    fun calculateTotalOfflineBytes(): Long {
        return offlineAudioDir.listFiles()
            ?.filter { it.isFile && it.name != ".nomedia" }
            ?.sumOf { it.length() } ?: 0L
    }

    fun targetFileForTrack(track: TrackEntity): File {
        val ext = track.relativePath.substringAfterLast('.', "").lowercase()
            .takeIf { it.length in 2..5 && it.all { ch -> ch.isLetterOrDigit() } }
            ?: track.codec.lowercase().takeIf { it in setOf("flac", "wav", "alac", "mp3", "opus", "m4a", "ogg") }
            ?: "audio"
        return File(offlineAudioDir, "${track.id}.$ext")
    }

    private fun startDownloadService(action: String, trackId: String) {
        val intent = Intent(context, OfflineDownloadService::class.java).apply {
            this.action = action
            putExtra(OfflineDownloadService.EXTRA_TRACK_ID, trackId)
        }
        runCatching {
            ContextCompat.startForegroundService(context, intent)
        }.onFailure {
            Log.w("DownloadController", "Unable to start download service directly: ${it.message}")
            runCatching { context.startService(intent) }
        }
    }
}

class OfflineDownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private var queueLoopJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundSafe("Preparing offline lossless download...", 0, true)

        val trackId = intent?.getStringExtra(EXTRA_TRACK_ID)
        when (intent?.action) {
            ACTION_PAUSE -> {
                if (trackId != null) {
                    activeJobs.remove(trackId)?.cancel()
                }
            }
            ACTION_CANCEL -> {
                if (trackId != null) {
                    activeJobs.remove(trackId)?.cancel()
                }
            }
            else -> {
                triggerQueueProcessing()
            }
        }
        return START_NOT_STICKY
    }

    private fun triggerQueueProcessing() {
        if (queueLoopJob?.isActive == true) return
        queueLoopJob = scope.launch {
            val app = application as PureBitApplication
            val repo = app.repository
            while (true) {
                val pending = repo.getPendingDownloads()
                val next = pending.firstOrNull { !activeJobs.containsKey(it.trackId) }
                if (next == null) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    break
                }
                val job = launch {
                    downloadTrackAtomically(app, next.trackId)
                }
                activeJobs[next.trackId] = job
                job.join()
                activeJobs.remove(next.trackId)
            }
        }
    }

    private suspend fun downloadTrackAtomically(app: PureBitApplication, trackId: String) {
        val repo = app.repository
        val track = repo.getTrackWithDownload(trackId)?.track ?: return
        val targetFile = app.downloadManagerController.targetFileForTrack(track)
        val partFile = File("${targetFile.absolutePath}.part")

        var existingBytes = if (partFile.exists()) partFile.length() else 0L
        var totalBytes = track.fileSizeBytes

        try {
            repo.updateDownloadProgress(
                trackId = trackId,
                status = DownloadStatus.DOWNLOADING,
                bytesDownloaded = existingBytes,
                totalBytes = totalBytes
            )
            updateNotification("Downloading ${track.title}", 0, totalBytes <= 0L)

            val requestBuilder = Request.Builder().url(track.streamUri)
            if (existingBytes > 0L) {
                requestBuilder.header("Range", "bytes=$existingBytes-")
            }

            app.okHttpClient.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful && response.code != 206) {
                    throw IllegalStateException("Server responded HTTP ${response.code}")
                }
                val isResumed = response.code == 206
                if (!isResumed) {
                    existingBytes = 0L
                }
                val body = response.body ?: throw IllegalStateException("Empty audio response body")
                val contentLength = body.contentLength()
                if (contentLength > 0L) {
                    totalBytes = if (isResumed) existingBytes + contentLength else contentLength
                }

                FileOutputStream(partFile, isResumed).use { output ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(32 * 1024)
                        var downloaded = existingBytes
                        var lastEmitTime = 0L

                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastEmitTime >= 350L) {
                                lastEmitTime = now
                                repo.updateDownloadProgress(
                                    trackId = trackId,
                                    status = DownloadStatus.DOWNLOADING,
                                    bytesDownloaded = downloaded,
                                    totalBytes = totalBytes
                                )
                                val pct = if (totalBytes > 0L) ((downloaded * 100) / totalBytes).toInt() else 0
                                updateNotification("Downloading ${track.title}", pct, totalBytes <= 0L)
                            }
                        }
                        output.flush()
                        existingBytes = downloaded
                    }
                }
            }

            if (targetFile.exists()) targetFile.delete()
            val renamed = partFile.renameTo(targetFile)
            if (!renamed) {
                partFile.copyTo(targetFile, overwrite = true)
                partFile.delete()
            }

            // Enrich technical audio specs directly from downloaded raw lossless file
            runCatching {
                FileInputStream(targetFile).use { fis ->
                    val parsed = AudioHeaderParser.parseStreamHeader(fis, targetFile.name, targetFile.length())
                    if (parsed.sampleRateHz > 0) {
                        repo.updateTrackTechnicalSpecs(
                            trackId = track.id,
                            codec = parsed.codec,
                            sampleRateHz = parsed.sampleRateHz,
                            bitDepth = parsed.bitDepth,
                            bitrateKbps = parsed.bitrateKbps,
                            channels = parsed.channels,
                            durationMs = parsed.durationMs,
                            isLossless = parsed.isLossless,
                            isHiRes = parsed.isHiRes
                        )
                    }
                }
            }

            repo.markDownloadCompleted(
                trackId = trackId,
                localFilePath = targetFile.absolutePath,
                bytesDownloaded = targetFile.length(),
                totalBytes = targetFile.length()
            )
            updateNotification("Saved offline: ${track.title}", 100, false)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e("OfflineDownloadService", "Download failed for ${track.title}", e)
            repo.updateDownloadProgress(
                trackId = trackId,
                status = DownloadStatus.FAILED,
                bytesDownloaded = existingBytes,
                totalBytes = totalBytes,
                errorMessage = e.localizedMessage ?: "Network transfer interrupted"
            )
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_downloads_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.channel_downloads_desc)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun startForegroundSafe(contentText: String, progress: Int, indeterminate: Boolean) {
        val notification = buildNotification(contentText, progress, indeterminate)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(contentText: String, progress: Int, indeterminate: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(contentText, progress, indeterminate))
    }

    private fun buildNotification(contentText: String, progress: Int, indeterminate: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("PureBit Offline Engine")
            .setContentText(contentText)
            .setContentIntent(openIntent)
            .setOngoing(progress < 100)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress, indeterminate)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "purebit_downloads"
        const val NOTIFICATION_ID = 44096
        const val ACTION_PROCESS_QUEUE = "com.example.action.PROCESS_QUEUE"
        const val ACTION_PAUSE = "com.example.action.PAUSE_DOWNLOAD"
        const val ACTION_CANCEL = "com.example.action.CANCEL_DOWNLOAD"
        const val EXTRA_TRACK_ID = "extra_track_id"
    }
}
