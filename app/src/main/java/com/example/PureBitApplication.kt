package com.example

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.example.audio.PlaybackController
import com.example.audio.PlaybackHistoryCoordinator
import com.example.audio.ReplayGainAudioProcessor
import com.example.audio.ReplayGainResolver
import com.example.audio.UsbDacAudioController
import com.example.audio.r128.ReplayGainAnalysisCoordinator
import com.example.cloud.GoogleDriveAuthManager
import com.example.cloud.GoogleDriveVaultClient
import com.example.data.local.PureBitDatabase
import com.example.data.prefs.PureBitPreferences
import com.example.data.repo.PureBitRepository
import com.example.data.vault.VaultBackupManager
import com.example.data.vault.VaultReconciliationEngine
import com.example.data.vault.TrackMetadataNormalizer
import com.example.data.vault.VaultRepository
import com.example.data.vault.VaultTrackEntity
import com.example.diagnostics.CrashReportManager
import com.example.download.DownloadManagerController
import com.example.lyrics.OfflineLyricsRepository
import com.example.source.DirectUrlImporter
import com.example.source.ExternalAudioResolver
import com.example.source.LocalFolderScanner
import com.example.source.WebDavClient
import com.example.source.opensubsonic.OpenSubsonicAuthInterceptor
import com.example.source.opensubsonic.OpenSubsonicClient
import com.example.source.opensubsonic.OpenSubsonicSyncEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class PureBitApplication : Application(), ImageLoaderFactory {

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
    lateinit var replayGainAudioProcessor: ReplayGainAudioProcessor
        private set
    lateinit var playbackHistoryCoordinator: PlaybackHistoryCoordinator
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
    lateinit var openSubsonicClient: OpenSubsonicClient
        private set
    lateinit var openSubsonicSyncEngine: OpenSubsonicSyncEngine
        private set
    lateinit var replayGainAnalysisCoordinator: ReplayGainAnalysisCoordinator
        private set

    override fun onCreate() {
        // Install global crash catcher first so even early startup crashes are captured
        CrashReportManager.install(this)
        super.onCreate()

        database = PureBitDatabase.getInstance(this)
        preferences = PureBitPreferences(this)
        repository = PureBitRepository(database, preferences)
        vaultRepository = VaultRepository(this)
        vaultReconciliationEngine = VaultReconciliationEngine(
            vaultRepository = vaultRepository,
            libraryRepository = repository,
            onLibraryTracksHydrated = { hydratedTracks ->
                appScope.launch(Dispatchers.Main.immediate) {
                    if (::playbackController.isInitialized) {
                        playbackController.refreshCurrentTrackMetadata(hydratedTracks)
                    }
                }
            }
        )
        vaultBackupManager = VaultBackupManager(this, vaultRepository, vaultReconciliationEngine)

        // Preload WebDAV auth header cache and verify Vault bridge links asynchronously
        appScope.launch { preferences.preloadAuthCache() }
        appScope.launch { vaultReconciliationEngine.reconcileAll(triggerReason = "startup") }

        okHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .addInterceptor(OpenSubsonicAuthInterceptor(preferences))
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
        replayGainAudioProcessor = ReplayGainAudioProcessor()
        openSubsonicClient = OpenSubsonicClient(okHttpClient)
        openSubsonicSyncEngine = OpenSubsonicSyncEngine(openSubsonicClient, repository)
        playbackHistoryCoordinator = PlaybackHistoryCoordinator(
            repository = repository,
            vaultRepository = vaultRepository,
            scope = appScope
        )
        playbackController = PlaybackController(
            context = this,
            repository = repository,
            usbDacAudioController = usbDacAudioController,
            onTrackPlaybackStarted = { track -> playbackHistoryCoordinator.onTrackPlaybackStarted(track) },
            openSubsonicSyncEngine = openSubsonicSyncEngine
        )

        // Reactively drive ReplayGainAudioProcessor & Signal Path telemetry from track, queue,
        // Vault fallback metadata, preferences, and live Bit-Perfect USB DAC lock status.
        val vaultReplayGainIndexFlow = combine(
            vaultRepository.allVaultTracksFlow,
            repository.vaultLinksFlow
        ) { vaultTracks, links ->
            val byVaultId = vaultTracks.associateBy { it.vaultId }
            val byLocalId = HashMap<String, VaultTrackEntity>(links.size)
            for (link in links) {
                val localId = link.localTrackId ?: continue
                val vt = byVaultId[link.vaultTrackId] ?: continue
                if (vt.hasReplayGain) byLocalId[localId] = vt
            }
            val bySignature = vaultTracks
                .filter { it.hasReplayGain }
                .groupBy { it.signatureHash }
            byLocalId to bySignature
        }

        appScope.launch {
            combine(
                repository.settingsFlow,
                playbackController.state,
                usbDacAudioController.signalPath
                    .map { it.bitPerfectStatus }
                    .distinctUntilChanged(),
                vaultReplayGainIndexFlow
            ) { settings, playback, bitPerfectStatus, (byLocalId, bySignature) ->
                val activeTrack = playback.currentTrack?.track
                val vaultFallback = if (activeTrack != null) {
                    byLocalId[activeTrack.id] ?: run {
                        val sig = TrackMetadataNormalizer.computeSignatureHash(
                            activeTrack.title,
                            activeTrack.artist,
                            activeTrack.album
                        )
                        bySignature[sig]?.firstOrNull { candidate ->
                            candidate.durationMs == 0L || activeTrack.durationMs == 0L ||
                                kotlin.math.abs(candidate.durationMs - activeTrack.durationMs) <= 4_000L
                        }
                    }
                } else {
                    null
                }
                ReplayGainResolver.resolve(
                    track = activeTrack,
                    queue = playback.queue.map { it.track },
                    currentIndex = playback.currentIndex,
                    shuffleEnabled = playback.shuffleEnabled,
                    mode = settings.replayGainMode,
                    preampDb = settings.replayGainPreampDb,
                    preventClipping = settings.replayGainPreventClipping,
                    bitPerfectStatus = bitPerfectStatus,
                    vaultFallback = vaultFallback,
                    neonPriority = settings.replayGainNeonPriority
                )
            }
                .distinctUntilChanged()
                .collectLatest { decision ->
                    replayGainAudioProcessor.setTargetGainMultiplier(decision.linearMultiplier)
                    usbDacAudioController.updateReplayGainTelemetry(decision)
                }
        }
        localFolderScanner = LocalFolderScanner(this, repository)
        webDavClient = WebDavClient(okHttpClient, repository)
        directUrlImporter = DirectUrlImporter(okHttpClient, webDavClient, repository)
        downloadManagerController = DownloadManagerController(this, repository)
        googleDriveAuthManager = GoogleDriveAuthManager(this, okHttpClient)
        googleDriveVaultClient = GoogleDriveVaultClient(okHttpClient)
        offlineLyricsRepository = OfflineLyricsRepository(
            context = this,
            pureBitRepository = repository,
            openSubsonicClient = openSubsonicClient,
            preferences = preferences
        )
        externalAudioResolver = ExternalAudioResolver(this, repository)
        replayGainAnalysisCoordinator = ReplayGainAnalysisCoordinator(
            context = this,
            repository = repository,
            vaultRepository = vaultRepository,
            scope = appScope,
            onTracksUpdated = { updatedTracks ->
                appScope.launch(Dispatchers.Main.immediate) {
                    playbackController.refreshCurrentTrackMetadata(updatedTracks)
                }
            }
        )

        // Attach lock-free live audio engine snapshot to crash & diagnostic reports
        CrashReportManager.registerLiveContextProvider {
            val sp = usbDacAudioController.signalPath.value
            val pb = playbackController.state.value
            val activeTrack = pb.currentTrack?.track
            linkedMapOf(
                "Output Device" to "${sp.outputDeviceName} (${sp.outputDeviceType})",
                "USB DAC Connected" to sp.isUsbDacConnected.toString(),
                "Bit-Perfect Status" to sp.bitPerfectStatus.label,
                "ReplayGain DSP" to sp.replayGainDecision.signalStageLabel,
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

    /**
     * Provides a shared Coil [ImageLoader] backed by PureBit's authenticated [okHttpClient]
     * so unsigned OpenSubsonic `/rest/getCoverArt` URLs are signed dynamically on cache misses
     * and disk-cached across launches under deterministic unsigned keys.
     */
    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .okHttpClient { okHttpClient }
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.20)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "coil_artwork_cache"))
                    .maxSizeBytes(64L * 1024L * 1024L)
                    .build()
            }
            .respectCacheHeaders(false)
            .crossfade(false)
            .build()
    }
}
