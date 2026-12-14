package com.example

import android.app.Application
import com.example.audio.PlaybackController
import com.example.audio.UsbDacAudioController
import com.example.cloud.GoogleDriveAuthManager
import com.example.cloud.GoogleDriveVaultClient
import com.example.data.local.PureBitDatabase
import com.example.data.prefs.PureBitPreferences
import com.example.data.repo.PureBitRepository
import com.example.data.vault.VaultBackupManager
import com.example.data.vault.VaultReconciliationEngine
import com.example.data.vault.VaultRepository
import com.example.diagnostics.CrashReportManager
import com.example.download.DownloadManagerController
import com.example.lyrics.OfflineLyricsRepository
import com.example.source.DirectUrlImporter
import com.example.source.ExternalAudioResolver
import com.example.source.LocalFolderScanner
import com.example.source.WebDavClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class PureBitApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var database: PureBitDatabase
        private set
    lateinit var preferences: PureBitPreferences
        private set
    lateinit var repository: PureBitRepository
        private set
    lateinit var vaultRepository: VaultRepository
        private set
    lateinit var vaultReconciliationEngine: VaultReconciliationEngine
        private set
    lateinit var vaultBackupManager: VaultBackupManager
        private set
    lateinit var okHttpClient: OkHttpClient
        private set
    lateinit var usbDacAudioController: UsbDacAudioController
        private set
    lateinit var playbackController: PlaybackController
        private set
    lateinit var localFolderScanner: LocalFolderScanner
        private set
    lateinit var webDavClient: WebDavClient
        private set
    lateinit var directUrlImporter: DirectUrlImporter
        private set
    lateinit var downloadManagerController: DownloadManagerController
        private set
    lateinit var googleDriveAuthManager: GoogleDriveAuthManager
        private set
    lateinit var googleDriveVaultClient: GoogleDriveVaultClient
        private set
    lateinit var offlineLyricsRepository: OfflineLyricsRepository
        private set
    lateinit var externalAudioResolver: ExternalAudioResolver
        private set

    override fun onCreate() {
        // Install global crash catcher first so even early startup crashes are captured
        CrashReportManager.install(this)
        super.onCreate()

        database = PureBitDatabase.getInstance(this)
        preferences = PureBitPreferences(this)
        repository = PureBitRepository(database, preferences)
        vaultRepository = VaultRepository(this)
        vaultReconciliationEngine = VaultReconciliationEngine(vaultRepository, repository)
        vaultBackupManager = VaultBackupManager(this, vaultRepository, vaultReconciliationEngine)

        // Preload WebDAV auth header cache and verify Vault bridge links asynchronously
        appScope.launch { preferences.preloadAuthCache() }
        appScope.launch { vaultReconciliationEngine.reconcileAll(triggerReason = "startup") }

        okHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .addInterceptor { chain ->
                val original = chain.request()
                if (original.header("Authorization") != null) {
                    chain.proceed(original)
                } else {
                    val auth = preferences.getCachedAuthHeaderForUrl(original.url.toString())
                    if (!auth.isNullOrBlank()) {
                        chain.proceed(original.newBuilder().header("Authorization", auth).build())
                    } else {
                        chain.proceed(original)
                    }
                }
            }
            .build()

        usbDacAudioController = UsbDacAudioController(this)
        playbackController = PlaybackController(this, repository, usbDacAudioController)
        localFolderScanner = LocalFolderScanner(this, repository)
        webDavClient = WebDavClient(okHttpClient, repository)
        directUrlImporter = DirectUrlImporter(okHttpClient, webDavClient, repository)
        downloadManagerController = DownloadManagerController(this, repository)
        googleDriveAuthManager = GoogleDriveAuthManager(this, okHttpClient)
        googleDriveVaultClient = GoogleDriveVaultClient(okHttpClient)
        offlineLyricsRepository = OfflineLyricsRepository(this, repository)
        externalAudioResolver = ExternalAudioResolver(this, repository)

        // Attach lock-free live audio engine snapshot to crash & diagnostic reports
        CrashReportManager.registerLiveContextProvider {
            val sp = usbDacAudioController.signalPath.value
            val pb = playbackController.state.value
            val activeTrack = pb.currentTrack?.track
            linkedMapOf(
                "Output Device" to "${sp.outputDeviceName} (${sp.outputDeviceType})",
                "USB DAC Connected" to sp.isUsbDacConnected.toString(),
                "Bit-Perfect Status" to sp.bitPerfectStatus.label,
                "Signal Path" to sp.sourceFormatLabel,
                "Playback Active" to "${pb.isPlaying} (buffering=${pb.isBuffering}, queueSize=${pb.queue.size}, index=${pb.currentIndex})",
                "Active Track Format" to if (activeTrack != null) {
                    "${activeTrack.codec} · ${activeTrack.bitDepth}-bit · ${activeTrack.sampleRateHz}Hz · ${activeTrack.sourceType} (offlineCache=${pb.playingFromOfflineCache})"
                } else {
                    "None"
                }
            )
        }
    }
}
