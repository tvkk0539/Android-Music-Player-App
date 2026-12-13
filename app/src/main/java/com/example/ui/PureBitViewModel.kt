package com.example.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.PureBitApplication
import com.example.audio.PlaybackUiState
import com.example.audio.SignalPathState
import com.example.data.local.AlbumSummary
import com.example.data.local.ArtistSummary
import com.example.data.local.DownloadWithTrack
import com.example.data.local.MediaSourceEntity
import com.example.data.local.PlaylistWithCount
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackWithDownload
import com.example.data.prefs.AudioEngineSettings
import com.example.data.prefs.BufferProfile
import com.example.data.vault.VaultReconciliationSummary
import com.example.data.vault.VaultRepository
import com.example.data.vault.VaultResolvedTrack
import com.example.data.vault.VaultStats
import com.example.diagnostics.CrashReport
import com.example.diagnostics.CrashReportManager
import com.example.diagnostics.CrashReportSummary
import com.example.source.ScanProgress
import com.example.source.WebDavItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SystemHealthState(
    val notificationsGranted: Boolean = true,
    val batteryUnrestricted: Boolean = false,
    val localFolderCount: Int = 0,
    val cloudSourceCount: Int = 0,
    val androidVersionLabel: String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
    val bitPerfectOsReady: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
)

data class WebDavBrowserState(
    val isOpen: Boolean = false,
    val source: MediaSourceEntity? = null,
    val currentUrl: String = "",
    val pathStack: List<String> = emptyList(),
    val items: List<WebDavItem> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null
)

class PureBitViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as PureBitApplication
    private val repository = app.repository
    private val vaultRepository = app.vaultRepository
    private val vaultReconciliation = app.vaultReconciliationEngine
    private val playbackController = app.playbackController
    private val localScanner = app.localFolderScanner
    private val webDavClient = app.webDavClient
    private val directUrlImporter = app.directUrlImporter
    private val downloadController = app.downloadManagerController

    val settings: StateFlow<AudioEngineSettings> = repository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AudioEngineSettings())

    val sources: StateFlow<List<MediaSourceEntity>> = repository.sourcesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allTracks: StateFlow<List<TrackWithDownload>> = repository.allTracksFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val albums: StateFlow<List<AlbumSummary>> = repository.albumsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val artists: StateFlow<List<ArtistSummary>> = repository.artistsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val playlists: StateFlow<List<PlaylistWithCount>> = repository.playlistsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val downloads: StateFlow<List<DownloadWithTrack>> = repository.downloadsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val vaultSignatures: StateFlow<Set<String>> = vaultRepository.vaultSignatureSetFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val vaultStats: StateFlow<VaultStats> = vaultRepository.vaultStatsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), VaultStats())

    val resolvedVaultTracks: StateFlow<List<VaultResolvedTrack>> = vaultReconciliation.resolvedVaultTracksFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val vaultReconciliationSummary: StateFlow<VaultReconciliationSummary> = vaultReconciliation.summaryFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), VaultReconciliationSummary())

    val playbackState: StateFlow<PlaybackUiState> = playbackController.state
    val signalPathState: StateFlow<SignalPathState> = app.usbDacAudioController.signalPath

    private val _scanProgress = MutableStateFlow(ScanProgress())
    val scanProgress: StateFlow<ScanProgress> = _scanProgress.asStateFlow()

    private val _systemHealth = MutableStateFlow(SystemHealthState())
    val systemHealth: StateFlow<SystemHealthState> = _systemHealth.asStateFlow()

    private val _webDavBrowser = MutableStateFlow(WebDavBrowserState())
    val webDavBrowser: StateFlow<WebDavBrowserState> = _webDavBrowser.asStateFlow()

    private val _offlineStorageBytes = MutableStateFlow(0L)
    val offlineStorageBytes: StateFlow<Long> = _offlineStorageBytes.asStateFlow()

    private val _pendingCrashReport = MutableStateFlow<CrashReport?>(null)
    val pendingCrashReport: StateFlow<CrashReport?> = _pendingCrashReport.asStateFlow()

    private val _crashReports = MutableStateFlow<List<CrashReportSummary>>(emptyList())
    val crashReports: StateFlow<List<CrashReportSummary>> = _crashReports.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    init {
        playbackController.connect()
        refreshSystemHealth()
        refreshOfflineStorageFootprint()
        refreshCrashReports(checkPendingPrompt = true)

        viewModelScope.launch {
            sources.collectLatest { list ->
                _systemHealth.update {
                    it.copy(
                        localFolderCount = list.count { s -> s.type == SourceType.LOCAL_FOLDER },
                        cloudSourceCount = list.count { s -> s.type != SourceType.LOCAL_FOLDER }
                    )
                }
            }
        }

        viewModelScope.launch {
            allTracks.collectLatest { tracks ->
                playbackController.refreshCurrentTrackMetadata(tracks)
            }
        }

        viewModelScope.launch {
            downloads.collectLatest {
                refreshOfflineStorageFootprint()
            }
        }
    }

    fun refreshSystemHealth() {
        val ctx = getApplication<Application>()
        val notificationsOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryOk = pm.isIgnoringBatteryOptimizations(ctx.packageName)

        app.usbDacAudioController.refreshOutputDevices()
        _systemHealth.update {
            it.copy(
                notificationsGranted = notificationsOk,
                batteryUnrestricted = batteryOk
            )
        }
    }

    fun refreshOfflineStorageFootprint() {
        _offlineStorageBytes.value = downloadController.calculateTotalOfflineBytes()
    }

    fun completeOnboarding() {
        viewModelScope.launch { repository.setOnboardingCompleted(true) }
    }

    // Playback controls
    fun playQueue(tracks: List<TrackWithDownload>, startIndex: Int = 0) {
        playbackController.playQueue(tracks, startIndex)
    }

    fun togglePlayPause() = playbackController.togglePlayPause()
    fun skipNext() = playbackController.skipToNext()
    fun skipPrevious() = playbackController.skipToPrevious()
    fun seekTo(positionMs: Long) = playbackController.seekTo(positionMs)
    fun jumpToQueueIndex(index: Int) = playbackController.jumpToQueueIndex(index)
    fun toggleShuffle() = playbackController.toggleShuffle()
    fun cycleRepeatMode() = playbackController.cycleRepeatMode()
    fun clearPlaybackError() = playbackController.clearError()

    // Library actions
    fun toggleFavorite(track: TrackEntity) {
        viewModelScope.launch {
            repository.toggleFavorite(track.id, track.isFavorite)
        }
    }

    fun deleteTrack(track: TrackEntity) {
        viewModelScope.launch {
            repository.deleteTrack(track.id)
            vaultReconciliation.reconcileAll(triggerReason = "track_deleted")
            _snackbarEvents.tryEmit("Removed '${track.title}' from PureBit catalog")
        }
    }

    fun observePlaylistTracks(playlistId: String): Flow<List<TrackWithDownload>> =
        repository.observePlaylistTracks(playlistId)

    fun createPlaylist(name: String, description: String = "") {
        if (name.isBlank()) return
        viewModelScope.launch {
            repository.createPlaylist(name, description)
            _snackbarEvents.tryEmit("Created playlist '${name.trim()}'")
        }
    }

    fun addTrackToPlaylist(playlistId: String, playlistName: String, track: TrackEntity) {
        viewModelScope.launch {
            repository.addTrackToPlaylist(playlistId, track.id)
            _snackbarEvents.tryEmit("Added '${track.title}' to $playlistName")
        }
    }

    fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        viewModelScope.launch {
            repository.removeTrackFromPlaylist(playlistId, trackId)
        }
    }

    fun deletePlaylist(playlistId: String, playlistName: String) {
        viewModelScope.launch {
            repository.deletePlaylist(playlistId)
            _snackbarEvents.tryEmit("Deleted playlist '$playlistName'")
        }
    }

    // Local Folder Source
    fun addAndScanLocalFolder(treeUri: Uri) {
        viewModelScope.launch {
            _snackbarEvents.tryEmit("Scanning selected folder for lossless audio...")
            val result = localScanner.registerAndScanFolder(treeUri) { progress ->
                _scanProgress.value = progress
            }
            result.onSuccess { count ->
                val recon = vaultReconciliation.reconcileAll(triggerReason = "local_folder_scan")
                val suffix = if (recon.reviewNeededCount > 0) {
                    " · ${recon.reviewNeededCount} Vault match${if (recon.reviewNeededCount == 1) "" else "es"} to review"
                } else ""
                _snackbarEvents.tryEmit("Indexed $count local audio track${if (count == 1) "" else "s"}$suffix")
            }.onFailure { err ->
                _snackbarEvents.tryEmit("Folder scan failed: ${err.localizedMessage ?: "Unknown error"}")
            }
        }
    }

    // WebDAV Source
    fun testWebDavConnection(
        baseUrl: String,
        username: String,
        password: String,
        onResult: (Result<Int>) -> Unit
    ) {
        viewModelScope.launch {
            val res = webDavClient.testConnection(baseUrl, username, password)
            onResult(res.map { it.size })
        }
    }

    fun saveAndIndexWebDav(name: String, baseUrl: String, username: String, password: String) {
        viewModelScope.launch {
            _snackbarEvents.tryEmit("Connecting and indexing WebDAV library...")
            val res = webDavClient.saveAndIndexWebDavSource(name, baseUrl, username, password) { progress ->
                _scanProgress.value = progress
            }
            res.onSuccess { count ->
                vaultReconciliation.reconcileAll(triggerReason = "webdav_scan")
                _snackbarEvents.tryEmit("Indexed $count cloud track${if (count == 1) "" else "s"} from WebDAV")
            }.onFailure { err ->
                _snackbarEvents.tryEmit("WebDAV indexing failed: ${err.localizedMessage ?: "Check URL & credentials"}")
            }
        }
    }

    fun openWebDavBrowser(source: MediaSourceEntity) {
        _webDavBrowser.value = WebDavBrowserState(
            isOpen = true,
            source = source,
            currentUrl = source.rootUri,
            pathStack = listOf(source.rootUri),
            isLoading = true
        )
        loadWebDavDirectory(source.rootUri)
    }

    fun navigateWebDavDirectory(url: String) {
        val currentStack = _webDavBrowser.value.pathStack
        _webDavBrowser.update {
            it.copy(
                currentUrl = url,
                pathStack = currentStack + url,
                isLoading = true,
                errorMessage = null
            )
        }
        loadWebDavDirectory(url)
    }

    fun navigateWebDavUp() {
        val stack = _webDavBrowser.value.pathStack
        if (stack.size <= 1) return
        val newStack = stack.dropLast(1)
        val target = newStack.last()
        _webDavBrowser.update {
            it.copy(
                currentUrl = target,
                pathStack = newStack,
                isLoading = true,
                errorMessage = null
            )
        }
        loadWebDavDirectory(target)
    }

    fun closeWebDavBrowser() {
        _webDavBrowser.value = WebDavBrowserState(isOpen = false)
    }

    private fun loadWebDavDirectory(url: String) {
        viewModelScope.launch {
            val result = webDavClient.listDirectory(url)
            result.onSuccess { items ->
                _webDavBrowser.update {
                    it.copy(items = items, isLoading = false, errorMessage = null)
                }
            }.onFailure { err ->
                _webDavBrowser.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.localizedMessage ?: "Unable to read remote WebDAV directory"
                    )
                }
            }
        }
    }

    // Direct HTTPS URL / M3U / JSON Catalog
    fun importDirectUrlOrCatalog(
        url: String,
        title: String = "",
        artist: String = "",
        album: String = ""
    ) {
        viewModelScope.launch {
            _snackbarEvents.tryEmit("Probing HTTPS stream headers...")
            val res = directUrlImporter.importDirectOrCatalogUrl(url, title, artist, album)
            res.onSuccess { count ->
                vaultReconciliation.reconcileAll(triggerReason = "direct_url_import")
                _snackbarEvents.tryEmit("Added $count HTTPS audio track${if (count == 1) "" else "s"}")
            }.onFailure { err ->
                _snackbarEvents.tryEmit("Import failed: ${err.localizedMessage ?: "Invalid URL"}")
            }
        }
    }

    fun rescanSource(source: MediaSourceEntity) {
        viewModelScope.launch {
            when (source.type) {
                SourceType.LOCAL_FOLDER -> {
                    val res = localScanner.scanExistingSource(source) { _scanProgress.value = it }
                    res.onSuccess { c ->
                        vaultReconciliation.reconcileAll(triggerReason = "rescan_local")
                        _snackbarEvents.tryEmit("Rescanned '${source.name}' ($c tracks)")
                    }.onFailure { e -> _snackbarEvents.tryEmit("Rescan failed: ${e.localizedMessage}") }
                }
                SourceType.WEBDAV -> {
                    val res = webDavClient.indexExistingSource(source) { _scanProgress.value = it }
                    res.onSuccess { c ->
                        vaultReconciliation.reconcileAll(triggerReason = "rescan_webdav")
                        _snackbarEvents.tryEmit("Synced '${source.name}' ($c tracks)")
                    }.onFailure { e -> _snackbarEvents.tryEmit("WebDAV sync failed: ${e.localizedMessage}") }
                }
                SourceType.DIRECT_URL -> {
                    if (source.rootUri.startsWith("http")) {
                        val res = directUrlImporter.importDirectOrCatalogUrl(source.rootUri, customAlbum = source.name)
                        res.onSuccess { c ->
                            vaultReconciliation.reconcileAll(triggerReason = "rescan_url")
                            _snackbarEvents.tryEmit("Refreshed catalog ($c tracks)")
                        }.onFailure { e -> _snackbarEvents.tryEmit("Refresh failed: ${e.localizedMessage}") }
                    } else {
                        _snackbarEvents.tryEmit("Direct streams are up to date")
                    }
                }
            }
        }
    }

    fun rescanAllSources() {
        viewModelScope.launch {
            val all = repository.getAllSourcesOnce()
            if (all.isEmpty()) {
                _snackbarEvents.tryEmit("No local folders or cloud sources configured yet")
                return@launch
            }
            var total = 0
            all.forEach { source ->
                when (source.type) {
                    SourceType.LOCAL_FOLDER -> localScanner.scanExistingSource(source) { _scanProgress.value = it }
                        .onSuccess { total += it }
                    SourceType.WEBDAV -> webDavClient.indexExistingSource(source) { _scanProgress.value = it }
                        .onSuccess { total += it }
                }
            }
            val recon = vaultReconciliation.reconcileAll(triggerReason = "rescan_all")
            val vaultNote = if (recon.totalVaultTracks > 0) {
                " · Vault: ${recon.matchedCount}/${recon.totalVaultTracks} linked"
            } else ""
            _snackbarEvents.tryEmit("Library sync complete ($total tracks verified$vaultNote)")
        }
    }

    fun deleteSource(source: MediaSourceEntity) {
        viewModelScope.launch {
            repository.deleteSource(source)
            vaultReconciliation.reconcileAll(triggerReason = "source_deleted")
            _snackbarEvents.tryEmit("Removed source '${source.name}'")
        }
    }

    // Offline Downloads
    fun enqueueDownload(track: TrackEntity) {
        viewModelScope.launch {
            downloadController.enqueueDownload(track)
            _snackbarEvents.tryEmit("Queued offline download: ${track.title}")
        }
    }

    fun pauseDownload(trackId: String) {
        viewModelScope.launch { downloadController.pauseDownload(trackId) }
    }

    fun resumeDownload(trackId: String) {
        viewModelScope.launch { downloadController.resumeDownload(trackId) }
    }

    fun deleteDownload(trackId: String, title: String) {
        viewModelScope.launch {
            downloadController.cancelOrDeleteDownload(trackId)
            refreshOfflineStorageFootprint()
            _snackbarEvents.tryEmit("Removed offline copy of '$title'")
        }
    }

    fun clearAllCompletedDownloads() {
        viewModelScope.launch {
            downloadController.clearAllCompleted()
            refreshOfflineStorageFootprint()
            _snackbarEvents.tryEmit("Cleared all offline downloaded audio files")
        }
    }

    // Audio Engine Settings
    fun setBitPerfectUsbEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.setBitPerfectUsbEnabled(enabled)
            app.usbDacAudioController.refreshOutputDevices()
        }
    }

    fun setGaplessEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setGaplessEnabled(enabled) }
    }

    fun setFloatPcmEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setFloatPcmEnabled(enabled) }
    }

    fun setWifiOnlyDownloads(enabled: Boolean) {
        viewModelScope.launch { repository.setWifiOnlyDownloads(enabled) }
    }

    fun setBufferProfile(profile: BufferProfile) {
        viewModelScope.launch {
            repository.setBufferProfile(profile)
            _snackbarEvents.tryEmit("Buffer profile updated: ${profile.label}")
        }
    }

    // Crash Reports & Diagnostics
    fun refreshCrashReports(checkPendingPrompt: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val list = CrashReportManager.listReports(ctx)
            _crashReports.value = list
            if (checkPendingPrompt) {
                _pendingCrashReport.value = CrashReportManager.getPendingFatalCrash(ctx)
            }
        }
    }

    fun dismissPendingCrashPrompt() {
        _pendingCrashReport.value = null
        viewModelScope.launch(Dispatchers.IO) {
            CrashReportManager.acknowledgePendingCrash(getApplication())
        }
    }

    fun loadCrashReport(fileName: String, onLoaded: (CrashReport?) -> Unit) {
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                CrashReportManager.loadReport(getApplication(), fileName)
            }
            onLoaded(report)
        }
    }

    fun createManualDiagnosticSnapshot(note: String = "", onCreated: (CrashReport?) -> Unit) {
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                CrashReportManager.createManualSnapshot(note)
            }
            refreshCrashReports(checkPendingPrompt = false)
            onCreated(report)
        }
    }

    fun deleteCrashReport(fileName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            CrashReportManager.deleteReport(ctx, fileName)
            _crashReports.value = CrashReportManager.listReports(ctx)
            if (_pendingCrashReport.value?.summary?.fileName == fileName) {
                _pendingCrashReport.value = null
            }
            _snackbarEvents.tryEmit("Deleted diagnostic report")
        }
    }

    fun clearAllCrashReports() {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            CrashReportManager.clearAllReports(ctx)
            _crashReports.value = emptyList()
            _pendingCrashReport.value = null
            _snackbarEvents.tryEmit("Cleared all saved diagnostic reports")
        }
    }

    fun showMessage(message: String) {
        _snackbarEvents.tryEmit(message)
    }

    // Lifetime Vault Curation (Phase 1 — pure portable metadata, zero file paths)
    fun isTrackInVault(track: TrackEntity, signatures: Set<String>): Boolean =
        VaultRepository.signatureFor(track) in signatures

    fun toggleTrackInVault(track: TrackEntity) {
        viewModelScope.launch {
            val sig = VaultRepository.signatureFor(track)
            if (sig in vaultSignatures.value) {
                vaultRepository.removeTrackFromVaultByTrack(track)
                vaultReconciliation.reconcileAll(triggerReason = "vault_remove")
                _snackbarEvents.tryEmit("Removed '${track.title}' from My Vault")
            } else {
                val (_, newlyAdded) = vaultRepository.addTrackToVault(track)
                vaultReconciliation.reconcileAll(triggerReason = "vault_add")
                _snackbarEvents.tryEmit(
                    if (newlyAdded) "Saved '${track.title}' to My Lifetime Vault"
                    else "'${track.title}' updated in My Lifetime Vault"
                )
            }
        }
    }

    fun addTracksToVault(label: String, tracks: List<TrackEntity>) {
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            val result = vaultRepository.addTracksBatchToVault(tracks)
            vaultReconciliation.reconcileAll(triggerReason = "vault_batch_add")
            val msg = when {
                result.newlyAdded > 0 && result.alreadyPresent > 0 ->
                    "Saved ${result.newlyAdded} new track${if (result.newlyAdded == 1) "" else "s"} from '$label' to My Vault (${result.alreadyPresent} already saved)"
                result.newlyAdded > 0 ->
                    "Saved ${result.newlyAdded} track${if (result.newlyAdded == 1) "" else "s"} from '$label' to My Lifetime Vault"
                else ->
                    "All ${result.totalProcessed} tracks from '$label' are already in My Vault"
            }
            _snackbarEvents.tryEmit(msg)
        }
    }

    fun copyPlaylistToVault(playlist: PlaylistWithCount) {
        viewModelScope.launch {
            val tracks = repository.observePlaylistTracks(playlist.playlist.id).first().map { it.track }
            val result = vaultRepository.copyPlaylistToVault(
                playlistName = playlist.playlist.name,
                description = playlist.playlist.description,
                tracks = tracks
            )
            vaultReconciliation.reconcileAll(triggerReason = "vault_playlist_copy")
            _snackbarEvents.tryEmit(
                "Saved playlist '${playlist.playlist.name}' (${result.totalProcessed} tracks) to My Lifetime Vault"
            )
        }
    }

    // Cross-DB Vault Reconciliation Bridge & Review Queue (Phase 2)
    fun reconcileVaultNow(showFeedback: Boolean = true) {
        viewModelScope.launch {
            val result = vaultReconciliation.reconcileAll(triggerReason = "manual_button")
            if (showFeedback) {
                val msg = if (result.totalVaultTracks == 0) {
                    "Your Lifetime Vault is empty — save favorite tracks first"
                } else {
                    "Vault matched ${result.matchedCount}/${result.totalVaultTracks} (${result.reviewNeededCount} review, ${result.unmatchedCount} missing) in ${result.durationMs}ms"
                }
                _snackbarEvents.tryEmit(msg)
            }
        }
    }

    fun approveVaultCandidate(vaultTrackId: String, title: String) {
        viewModelScope.launch {
            val ok = vaultReconciliation.approveCandidate(vaultTrackId)
            if (ok) {
                _snackbarEvents.tryEmit("Linked '$title' and pinned to this device")
            } else {
                _snackbarEvents.tryEmit("Suggested file is no longer available — pick manually")
            }
        }
    }

    fun approveAllVaultCandidates() {
        viewModelScope.launch {
            val count = vaultReconciliation.approveAllCandidates()
            if (count > 0) {
                _snackbarEvents.tryEmit("Confirmed & linked $count Vault match${if (count == 1) "" else "es"}")
            }
        }
    }

    fun rejectVaultCandidate(vaultTrackId: String, title: String) {
        viewModelScope.launch {
            vaultReconciliation.rejectCandidate(vaultTrackId)
            _snackbarEvents.tryEmit("Dismissed suggestion for '$title'")
        }
    }

    fun pinVaultManualLink(vaultTrackId: String, vaultTitle: String, localTrack: TrackEntity) {
        viewModelScope.launch {
            val ok = vaultReconciliation.pinManualLink(vaultTrackId, localTrack.id)
            if (ok) {
                _snackbarEvents.tryEmit("Manually linked '$vaultTitle' → '${localTrack.title}'")
            }
        }
    }

    fun clearVaultManualPin(vaultTrackId: String, title: String) {
        viewModelScope.launch {
            vaultReconciliation.clearManualPin(vaultTrackId)
            _snackbarEvents.tryEmit("Removed manual pin for '$title' and re-matched")
        }
    }
}

