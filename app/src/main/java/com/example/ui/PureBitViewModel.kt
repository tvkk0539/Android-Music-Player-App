package com.example.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentSender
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
import com.example.audio.r128.PendingReplayGainAnalysisPrompt
import com.example.audio.r128.ReplayGainAlbumPassMode
import com.example.audio.r128.ReplayGainAnalysisUiState
import com.example.audio.r128.ReplayGainPromptController
import com.example.cloud.DriveAuthOutcome
import com.example.cloud.DriveUnauthorizedException
import com.example.cloud.DriveVaultSnapshot
import com.example.data.local.AlbumSummary
import com.example.data.local.ArtistSummary
import com.example.data.local.DownloadWithTrack
import com.example.data.local.MediaSourceEntity
import com.example.data.local.PlaybackHistoryEntity
import com.example.data.local.PlaybackHistoryItem
import com.example.data.local.PlaylistWithCount
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackWithDownload
import com.example.data.prefs.AudioEngineSettings
import com.example.data.prefs.BufferProfile
import com.example.data.prefs.LibraryWorkspaceMode
import com.example.data.prefs.ReplayGainMode
import com.example.data.prefs.ReplayGainNeonPriority
import com.example.data.vault.StagedVaultBackup
import com.example.data.vault.VaultHistoryEntryWithTrack
import com.example.data.vault.VaultPlaylistWithCount
import com.example.data.vault.VaultReconciliationSummary
import com.example.data.vault.VaultRepository
import com.example.data.vault.VaultResolvedAlbum
import com.example.data.vault.VaultResolvedArtist
import com.example.data.vault.VaultResolvedTrack
import com.example.data.vault.VaultRestoreResult
import com.example.data.vault.VaultStats
import com.example.data.vault.VaultTrackEntity
import com.example.diagnostics.CrashReport
import com.example.diagnostics.CrashReportManager
import com.example.diagnostics.CrashReportSummary
import com.example.lyrics.LyricsDocument
import com.example.source.ExternalAudioResolver
import com.example.source.ScanProgress
import com.example.source.WebDavItem
import com.example.source.opensubsonic.OpenSubsonicAuthMode
import com.example.source.opensubsonic.OpenSubsonicAuthSigner
import com.example.source.opensubsonic.OpenSubsonicPlaylistSummary
import com.example.source.opensubsonic.OpenSubsonicServerInfo
import com.example.source.opensubsonic.OpenSubsonicServerInspection
import com.example.source.opensubsonic.OpenSubsonicStarSyncOutcome
import com.example.source.opensubsonic.OpenSubsonicUrlUpdateResult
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
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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

data class OpenSubsonicInspectorUiState(
    val isOpen: Boolean = false,
    val source: MediaSourceEntity? = null,
    val isLoading: Boolean = false,
    val inspection: OpenSubsonicServerInspection? = null,
    val errorMessage: String? = null,
    val isUpdatingStarSync: Boolean = false,
    val isUpdatingScrobbleSync: Boolean = false,
    val importingPlaylistIds: Set<String> = emptySet(),
    val importedPlaylistIds: Set<String> = emptySet()
)

data class VaultBackupUiState(
    val isBusy: Boolean = false,
    val busyLabel: String = "",
    val pendingRestorePreview: StagedVaultBackup? = null,
    val lastRestoreResult: VaultRestoreResult? = null
)

data class GoogleDriveUiState(
    val isConnected: Boolean = false,
    val accountEmail: String = "",
    val accountName: String = "",
    val isBusy: Boolean = false,
    val busyLabel: String = "",
    val isLoadingSnapshots: Boolean = false,
    val snapshots: List<DriveVaultSnapshot> = emptyList(),
    val lastError: String? = null,
    val isSha1ConfigError: Boolean = false,
    val isSnapshotsSheetOpen: Boolean = false
)

data class VaultTrackManageState(
    val vaultTrack: VaultTrackEntity,
    val memberPlaylistIds: Set<String> = emptySet(),
    val memberPlaylistNames: List<String> = emptyList(),
    val openDirectlyToRemoveConfirm: Boolean = false
)

data class LyricsUiState(
    val trackId: String? = null,
    val isLoading: Boolean = false,
    val isFetchingServerLyrics: Boolean = false,
    val document: LyricsDocument? = null,
    val hasAttachedLyrics: Boolean = false,
    val hasServerCachedLyrics: Boolean = false,
    val serverLyricsMessage: String? = null
) {
    val hasLyrics: Boolean
        get() = document != null && document.lines.isNotEmpty()
}

sealed interface PendingFavoriteRemoval {
    val title: String
    val artist: String
    val album: String
    val isVaultScope: Boolean

    data class LibraryTrack(val track: TrackEntity) : PendingFavoriteRemoval {
        override val title: String get() = track.title
        override val artist: String get() = track.artist
        override val album: String get() = track.album
        override val isVaultScope: Boolean get() = false
    }

    data class VaultTrack(val vaultTrack: VaultTrackEntity) : PendingFavoriteRemoval {
        override val title: String get() = vaultTrack.title
        override val artist: String get() = vaultTrack.artist
        override val album: String get() = vaultTrack.album
        override val isVaultScope: Boolean get() = true
    }
}

private sealed interface PendingDriveAction {
    data object ConnectAndList : PendingDriveAction
    data object BackupNow : PendingDriveAction
    data object OpenSnapshots : PendingDriveAction
    data class RestoreSnapshot(val snapshot: DriveVaultSnapshot) : PendingDriveAction
    data class DeleteSnapshot(val snapshot: DriveVaultSnapshot) : PendingDriveAction
}

class PureBitViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as PureBitApplication
    private val repository = app.repository
    private val vaultRepository = app.vaultRepository
    private val vaultReconciliation = app.vaultReconciliationEngine
    private val vaultBackupManager = app.vaultBackupManager
    private val googleDriveAuth = app.googleDriveAuthManager
    private val googleDriveClient = app.googleDriveVaultClient
    private val playbackController = app.playbackController
    private val localScanner = app.localFolderScanner
    private val webDavClient = app.webDavClient
    private val directUrlImporter = app.directUrlImporter
    private val downloadController = app.downloadManagerController
    private val offlineLyricsRepository = app.offlineLyricsRepository
    private val externalAudioResolver = app.externalAudioResolver
    private val openSubsonicSyncEngine = app.openSubsonicSyncEngine
    private val replayGainAnalysisCoordinator = app.replayGainAnalysisCoordinator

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

    val vaultAlbums: StateFlow<List<VaultResolvedAlbum>> = vaultReconciliation.resolvedVaultAlbumsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val vaultArtists: StateFlow<List<VaultResolvedArtist>> = vaultReconciliation.resolvedVaultArtistsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val vaultPlaylists: StateFlow<List<VaultPlaylistWithCount>> = vaultRepository.vaultPlaylistsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val vaultReconciliationSummary: StateFlow<VaultReconciliationSummary> = vaultReconciliation.summaryFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), VaultReconciliationSummary())

    val historyItems: StateFlow<List<PlaybackHistoryItem>> = repository.playbackHistoryFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val vaultHistoryItems: StateFlow<List<VaultHistoryEntryWithTrack>> = vaultRepository.vaultHistoryFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val playbackState: StateFlow<PlaybackUiState> = playbackController.state
    val signalPathState: StateFlow<SignalPathState> = app.usbDacAudioController.signalPath
    val replayGainAnalysisState: StateFlow<ReplayGainAnalysisUiState> = replayGainAnalysisCoordinator.uiState

    private val _scanProgress = MutableStateFlow(ScanProgress())
    val scanProgress: StateFlow<ScanProgress> = _scanProgress.asStateFlow()

    private val _systemHealth = MutableStateFlow(SystemHealthState())
    val systemHealth: StateFlow<SystemHealthState> = _systemHealth.asStateFlow()

    private val _webDavBrowser = MutableStateFlow(WebDavBrowserState())
    val webDavBrowser: StateFlow<WebDavBrowserState> = _webDavBrowser.asStateFlow()

    private val _openSubsonicInspector = MutableStateFlow(OpenSubsonicInspectorUiState())
    val openSubsonicInspector: StateFlow<OpenSubsonicInspectorUiState> = _openSubsonicInspector.asStateFlow()

    private val _offlineStorageBytes = MutableStateFlow(0L)
    val offlineStorageBytes: StateFlow<Long> = _offlineStorageBytes.asStateFlow()

    private val _pendingCrashReport = MutableStateFlow<CrashReport?>(null)
    val pendingCrashReport: StateFlow<CrashReport?> = _pendingCrashReport.asStateFlow()

    private val _crashReports = MutableStateFlow<List<CrashReportSummary>>(emptyList())
    val crashReports: StateFlow<List<CrashReportSummary>> = _crashReports.asStateFlow()

    private val _vaultBackupUi = MutableStateFlow(VaultBackupUiState())
    val vaultBackupUi: StateFlow<VaultBackupUiState> = _vaultBackupUi.asStateFlow()

    private val _vaultTrackManageState = MutableStateFlow<VaultTrackManageState?>(null)
    val vaultTrackManageState: StateFlow<VaultTrackManageState?> = _vaultTrackManageState.asStateFlow()

    private val _pendingFavoriteRemoval = MutableStateFlow<PendingFavoriteRemoval?>(null)
    val pendingFavoriteRemoval: StateFlow<PendingFavoriteRemoval?> = _pendingFavoriteRemoval.asStateFlow()

    private val replayGainPromptController = ReplayGainPromptController(
        coordinator = replayGainAnalysisCoordinator,
        scope = viewModelScope,
        loadAlbumTracks = { albumName -> repository.getAlbumTracksWithDownloads(albumName) }
    )
    val pendingReplayGainPrompt: StateFlow<PendingReplayGainAnalysisPrompt?> = replayGainPromptController.pendingPrompt

    private val _googleDriveUi = MutableStateFlow(GoogleDriveUiState())
    val googleDriveUi: StateFlow<GoogleDriveUiState> = _googleDriveUi.asStateFlow()

    private val _driveConsentEvents = MutableSharedFlow<IntentSender>(extraBufferCapacity = 2)
    val driveConsentEvents: SharedFlow<IntentSender> = _driveConsentEvents.asSharedFlow()

    private var pendingDriveAction: PendingDriveAction? = null

    private val _lyricsState = MutableStateFlow(LyricsUiState())
    val lyricsState: StateFlow<LyricsUiState> = _lyricsState.asStateFlow()

    private val _openNowPlayingEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 2)
    val openNowPlayingEvents: SharedFlow<Unit> = _openNowPlayingEvents.asSharedFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    init {
        playbackController.connect()
        refreshSystemHealth()
        refreshOfflineStorageFootprint()
        refreshCrashReports(checkPendingPrompt = true)

        viewModelScope.launch {
            settings.collectLatest { prefs ->
                _googleDriveUi.update { current ->
                    val email = prefs.googleDriveEmail
                    current.copy(
                        isConnected = email.isNotBlank(),
                        accountEmail = email,
                        accountName = prefs.googleDriveDisplayName
                    )
                }
            }
        }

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

        // Automatically resolve 100% offline lyrics whenever the active track or its offline cache changes
        viewModelScope.launch {
            playbackState
                .map { it.currentTrack }
                .distinctUntilChangedBy { item ->
                    item?.let { Triple(it.track.id, it.track.streamUri, it.download?.localFilePath) }
                }
                .collectLatest { currentTrack ->
                    loadLyricsForTrackInternal(currentTrack, forceRefresh = false)
                }
        }

        viewModelScope.launch {
            replayGainAnalysisCoordinator.completionEvents.collect { outcome ->
                if (outcome.summaryMessage.isNotBlank()) {
                    _snackbarEvents.tryEmit(outcome.summaryMessage)
                }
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

    // Dual-Database Playback History actions (Phase 2)
    fun playFromHistory(
        historyKey: String,
        scopedItems: List<PlaybackHistoryItem> = historyItems.value
    ) {
        val target = scopedItems.firstOrNull { it.entry.historyKey == historyKey } ?: return
        val liveByTrackId = allTracks.value.associateBy { it.track.id }
        val resolvedTarget = target.liveTrack ?: target.entry.trackId?.let { liveByTrackId[it] }
        if (resolvedTarget == null) {
            _snackbarEvents.tryEmit(
                "'${target.entry.title}' is no longer indexed in your active sources — rescan its source to play it"
            )
            return
        }
        val playableQueue = scopedItems.mapNotNull { item ->
            item.liveTrack ?: item.entry.trackId?.let { liveByTrackId[it] }
        }
        if (playableQueue.isEmpty()) return
        val startIdx = playableQueue.indexOfFirst { it.track.id == resolvedTarget.track.id }.coerceAtLeast(0)
        playbackController.playQueue(playableQueue, startIdx)
    }

    fun playFromVaultHistory(
        vaultTrackId: String,
        scopedEntries: List<VaultHistoryEntryWithTrack> = vaultHistoryItems.value
    ): Boolean {
        val resolvedByVaultId = resolvedVaultTracks.value.associateBy { it.vaultTrack.vaultId }
        val targetResolved = resolvedByVaultId[vaultTrackId] ?: return false
        val contextResolved = scopedEntries.mapNotNull { resolvedByVaultId[it.vaultTrack.vaultId] }
            .ifEmpty { listOf(targetResolved) }
        return playVaultTrack(targetResolved, contextResolved)
    }

    fun removeHistoryItem(entry: PlaybackHistoryEntity) {
        viewModelScope.launch {
            repository.deleteHistoryEntry(entry.historyKey)
            _snackbarEvents.tryEmit("Removed '${entry.title}' from Playback History")
        }
    }

    fun clearLibraryHistory() {
        viewModelScope.launch {
            repository.clearPlaybackHistory()
            _snackbarEvents.tryEmit("Cleared Playback History")
        }
    }

    fun removeVaultHistoryItem(vaultTrackId: String, title: String) {
        viewModelScope.launch {
            vaultRepository.deleteVaultHistoryEntry(vaultTrackId)
            _snackbarEvents.tryEmit("Removed '$title' from Vault History")
        }
    }

    fun clearVaultHistory() {
        viewModelScope.launch {
            vaultRepository.clearVaultHistory()
            _snackbarEvents.tryEmit("Cleared Vault History")
        }
    }

    // Library actions (Asymmetric favorite guard: 1-tap add, confirmation prompt before removing)
    fun toggleFavorite(track: TrackEntity) {
        if (track.isFavorite) {
            _pendingFavoriteRemoval.value = PendingFavoriteRemoval.LibraryTrack(track)
        } else {
            viewModelScope.launch {
                repository.toggleFavorite(track.id, currentlyFavorite = false)
                _snackbarEvents.tryEmit("Added '${track.title}' to Favorites")
                syncOpenSubsonicFavoriteAsync(track, starred = true)
            }
        }
    }

    fun confirmRemoveFavorite() {
        val pending = _pendingFavoriteRemoval.value ?: return
        _pendingFavoriteRemoval.value = null
        viewModelScope.launch {
            when (pending) {
                is PendingFavoriteRemoval.VaultTrack -> {
                    vaultRepository.toggleVaultFavorite(pending.vaultTrack.vaultId, currentFavorite = true)
                    _snackbarEvents.tryEmit("Removed '${pending.title}' from Vault Favorites")
                }
                is PendingFavoriteRemoval.LibraryTrack -> {
                    repository.toggleFavorite(pending.track.id, currentlyFavorite = true)
                    _snackbarEvents.tryEmit("Removed '${pending.title}' from Favorites")
                    syncOpenSubsonicFavoriteAsync(pending.track, starred = false)
                }
            }
        }
    }

    private fun syncOpenSubsonicFavoriteAsync(track: TrackEntity, starred: Boolean) {
        viewModelScope.launch {
            openSubsonicSyncEngine.syncTrackStarWithOutbox(track, starred)
                .onSuccess { outcome ->
                    if (outcome == OpenSubsonicStarSyncOutcome.QUEUED_OFFLINE) {
                        _snackbarEvents.tryEmit("Saved locally · queued to sync on next server Sync")
                    }
                }
                .onFailure { err ->
                    val safeMsg = OpenSubsonicAuthSigner.redactUrl(
                        err.localizedMessage ?: "server unreachable"
                    )
                    _snackbarEvents.tryEmit("Saved locally · server star sync skipped ($safeMsg)")
                }
        }
    }

    fun dismissRemoveFavorite() {
        _pendingFavoriteRemoval.value = null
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
        if (ExternalAudioResolver.isTransientExternalTrack(track)) {
            _snackbarEvents.tryEmit("Add this track's folder in Sources to save it into Library playlists")
            return
        }
        viewModelScope.launch {
            repository.addTrackToPlaylist(playlistId, track.id)
            _snackbarEvents.tryEmit("Added '${track.title}' to $playlistName")
        }
    }

    fun createLibraryPlaylistAndAddTrack(name: String, track: TrackEntity) {
        if (ExternalAudioResolver.isTransientExternalTrack(track)) {
            _snackbarEvents.tryEmit("Add this track's folder in Sources to save it into Library playlists")
            return
        }
        val cleanName = name.trim()
        if (cleanName.isBlank()) return
        viewModelScope.launch {
            val created = repository.createPlaylist(cleanName)
            repository.addTrackToPlaylist(created.id, track.id)
            _snackbarEvents.tryEmit("Created '$cleanName' and added '${track.title}'")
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

    // OpenSubsonic / Subsonic 1.16.1 Source
    fun testOpenSubsonicConnection(
        baseUrl: String,
        username: String,
        secret: String,
        authMode: OpenSubsonicAuthMode,
        onResult: (Result<OpenSubsonicServerInfo>) -> Unit
    ) {
        viewModelScope.launch {
            val res = openSubsonicSyncEngine.testConnection(
                baseUrl = baseUrl,
                username = username,
                secret = secret,
                authMode = authMode
            )
            onResult(res)
        }
    }

    fun saveAndSyncOpenSubsonic(
        name: String,
        baseUrl: String,
        username: String,
        secret: String,
        authMode: OpenSubsonicAuthMode,
        discoveryUrl: String = ""
    ) {
        viewModelScope.launch {
            _snackbarEvents.tryEmit("Connecting and syncing OpenSubsonic catalog...")
            val res = openSubsonicSyncEngine.saveAndSyncServer(
                name = name,
                baseUrl = baseUrl,
                username = username,
                secret = secret,
                authMode = authMode,
                discoveryUrl = discoveryUrl
            ) { progress ->
                _scanProgress.value = progress
            }
            res.onSuccess { syncResult ->
                val recon = vaultReconciliation.reconcileAll(triggerReason = "opensubsonic_scan")
                val count = syncResult.syncedTrackCount
                val vaultSuffix = if (recon.reviewNeededCount > 0) {
                    " · ${recon.reviewNeededCount} Vault match${if (recon.reviewNeededCount == 1) "" else "es"} to review"
                } else ""
                _snackbarEvents.tryEmit(
                    "Synced $count track${if (count == 1) "" else "s"} from '${syncResult.source.name}'$vaultSuffix"
                )
            }.onFailure { err ->
                val safeMsg = OpenSubsonicAuthSigner.redactUrl(err.localizedMessage ?: "Check server URL & credentials")
                _snackbarEvents.tryEmit("OpenSubsonic sync failed: $safeMsg")
            }
        }
    }

    fun resolveOpenSubsonicDiscoveryUrl(
        discoveryUrl: String,
        onResult: (Result<String>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(openSubsonicSyncEngine.resolveDiscoveryUrl(discoveryUrl))
        }
    }

    fun loadOpenSubsonicDiscoveryUrl(
        source: MediaSourceEntity,
        onResult: (String) -> Unit
    ) {
        viewModelScope.launch {
            onResult(openSubsonicSyncEngine.getSavedDiscoveryUrl(source))
        }
    }

    fun updateOpenSubsonicServerUrl(
        source: MediaSourceEntity,
        newBaseUrl: String,
        discoveryUrl: String,
        onResult: (Result<OpenSubsonicUrlUpdateResult>) -> Unit
    ) {
        viewModelScope.launch {
            val res = openSubsonicSyncEngine.updateServerUrl(
                source = source,
                newBaseUrl = newBaseUrl,
                discoveryUrl = discoveryUrl
            )
            res.onSuccess { updateResult ->
                val currentInspector = _openSubsonicInspector.value
                if (currentInspector.isOpen && currentInspector.source?.id == source.id) {
                    _openSubsonicInspector.update {
                        it.copy(
                            source = updateResult.updatedSource,
                            isLoading = true,
                            errorMessage = null
                        )
                    }
                    loadOpenSubsonicInspection(updateResult.updatedSource)
                }
                val trackNote = if (updateResult.rewrittenTrackCount > 0) {
                    " · ${updateResult.rewrittenTrackCount} tracks & offline downloads preserved"
                } else {
                    " · offline downloads & playlists preserved"
                }
                _snackbarEvents.tryEmit("Updated '${updateResult.updatedSource.name}' URL$trackNote")

                // Non-blocking flush of any offline stars & scrobbles queued under the immutable sourceId
                viewModelScope.launch {
                    openSubsonicSyncEngine.flushPendingOutboxes(updateResult.updatedSource)
                        .onSuccess { (stars, scrobbles) ->
                            val flushedStars = stars.replayedCount
                            val flushedScrobbles = scrobbles.replayedCount
                            if (flushedStars > 0 || flushedScrobbles > 0) {
                                val parts = buildList {
                                    if (flushedStars > 0) {
                                        add("$flushedStars favorite${if (flushedStars == 1) "" else "s"}")
                                    }
                                    if (flushedScrobbles > 0) {
                                        add("$flushedScrobbles play${if (flushedScrobbles == 1) "" else "s"}")
                                    }
                                }
                                _snackbarEvents.tryEmit(
                                    "Synced queued ${parts.joinToString(" & ")} to '${updateResult.updatedSource.name}'"
                                )
                            }
                            val refreshedInspector = _openSubsonicInspector.value
                            if (refreshedInspector.isOpen && refreshedInspector.source?.id == source.id &&
                                (flushedStars > 0 || flushedScrobbles > 0 ||
                                    stars.droppedDeadCount > 0 || scrobbles.droppedPermanentCount > 0)
                            ) {
                                loadOpenSubsonicInspection(updateResult.updatedSource)
                            }
                        }
                }
            }
            onResult(res)
        }
    }

    fun openOpenSubsonicInspector(source: MediaSourceEntity) {
        if (source.type != SourceType.OPENSUBSONIC) return
        _openSubsonicInspector.value = OpenSubsonicInspectorUiState(
            isOpen = true,
            source = source,
            isLoading = true,
            inspection = null,
            errorMessage = null
        )
        loadOpenSubsonicInspection(source)
    }

    fun refreshOpenSubsonicInspector() {
        val currentSource = _openSubsonicInspector.value.source ?: return
        _openSubsonicInspector.update {
            it.copy(isLoading = true, errorMessage = null)
        }
        loadOpenSubsonicInspection(currentSource)
    }

    fun closeOpenSubsonicInspector() {
        _openSubsonicInspector.value = OpenSubsonicInspectorUiState(isOpen = false)
    }

    private fun loadOpenSubsonicInspection(source: MediaSourceEntity) {
        viewModelScope.launch {
            val result = openSubsonicSyncEngine.inspectServer(source)
            result.onSuccess { inspection ->
                _openSubsonicInspector.update { state ->
                    if (!state.isOpen || state.source?.id != source.id) return@update state
                    state.copy(
                        isLoading = false,
                        inspection = inspection,
                        errorMessage = null
                    )
                }
            }.onFailure { err ->
                val safeMsg = OpenSubsonicAuthSigner.redactUrl(
                    err.localizedMessage ?: "Unable to reach OpenSubsonic server."
                )
                _openSubsonicInspector.update { state ->
                    if (!state.isOpen || state.source?.id != source.id) return@update state
                    state.copy(
                        isLoading = false,
                        errorMessage = safeMsg
                    )
                }
            }
        }
    }

    fun importOpenSubsonicServerPlaylist(playlist: OpenSubsonicPlaylistSummary) {
        val source = _openSubsonicInspector.value.source ?: return
        if (_openSubsonicInspector.value.importingPlaylistIds.contains(playlist.id)) return
        viewModelScope.launch {
            _openSubsonicInspector.update {
                it.copy(importingPlaylistIds = it.importingPlaylistIds + playlist.id)
            }
            val result = openSubsonicSyncEngine.importServerPlaylist(source, playlist)
            result.onSuccess { imported ->
                if (imported.newlyIndexedTrackCount > 0) {
                    vaultReconciliation.reconcileAll(triggerReason = "opensubsonic_playlist_import")
                }
                _openSubsonicInspector.update {
                    it.copy(
                        importingPlaylistIds = it.importingPlaylistIds - playlist.id,
                        importedPlaylistIds = it.importedPlaylistIds + playlist.id
                    )
                }
                val indexedNote = if (imported.newlyIndexedTrackCount > 0) {
                    " (+${imported.newlyIndexedTrackCount} indexed)"
                } else ""
                _snackbarEvents.tryEmit(
                    "Imported '${imported.playlistName}' (${imported.importedTrackCount} tracks$indexedNote) into Library Playlists"
                )
            }.onFailure { err ->
                _openSubsonicInspector.update {
                    it.copy(importingPlaylistIds = it.importingPlaylistIds - playlist.id)
                }
                val safeMsg = OpenSubsonicAuthSigner.redactUrl(
                    err.localizedMessage ?: "Playlist import failed."
                )
                _snackbarEvents.tryEmit("Could not import playlist: $safeMsg")
            }
        }
    }

    fun setOpenSubsonicTwoWayStarSync(enabled: Boolean) {
        val source = _openSubsonicInspector.value.source ?: return
        if (_openSubsonicInspector.value.isUpdatingStarSync) return
        viewModelScope.launch {
            _openSubsonicInspector.update { it.copy(isUpdatingStarSync = true) }
            val result = openSubsonicSyncEngine.setTwoWayStarSync(source, enabled)
            result.onSuccess { saved ->
                _openSubsonicInspector.update { state ->
                    if (!state.isOpen || state.source?.id != source.id) return@update state
                    state.copy(
                        isUpdatingStarSync = false,
                        inspection = state.inspection?.copy(twoWayStarSyncEnabled = saved)
                    )
                }
                val msg = if (saved) {
                    "Two-Way Star Sync enabled for '${source.name}'"
                } else {
                    "Two-Way Star Sync disabled for '${source.name}' (favorites stay local)"
                }
                _snackbarEvents.tryEmit(msg)
            }.onFailure { err ->
                _openSubsonicInspector.update { it.copy(isUpdatingStarSync = false) }
                val safeMsg = OpenSubsonicAuthSigner.redactUrl(
                    err.localizedMessage ?: "Unable to update Star Sync preference."
                )
                _snackbarEvents.tryEmit(safeMsg)
            }
        }
    }

    fun setOpenSubsonicScrobbleSync(enabled: Boolean) {
        val source = _openSubsonicInspector.value.source ?: return
        if (_openSubsonicInspector.value.isUpdatingScrobbleSync) return
        viewModelScope.launch {
            _openSubsonicInspector.update { it.copy(isUpdatingScrobbleSync = true) }
            val result = openSubsonicSyncEngine.setScrobbleSync(source, enabled)
            result.onSuccess { saved ->
                _openSubsonicInspector.update { state ->
                    if (!state.isOpen || state.source?.id != source.id) return@update state
                    state.copy(
                        isUpdatingScrobbleSync = false,
                        inspection = state.inspection?.copy(scrobbleSyncEnabled = saved)
                    )
                }
                val msg = if (saved) {
                    "Play History Scrobble Sync enabled for '${source.name}'"
                } else {
                    "Play History Scrobble Sync disabled for '${source.name}' (local history stays separate)"
                }
                _snackbarEvents.tryEmit(msg)
            }.onFailure { err ->
                _openSubsonicInspector.update { it.copy(isUpdatingScrobbleSync = false) }
                val safeMsg = OpenSubsonicAuthSigner.redactUrl(
                    err.localizedMessage ?: "Unable to update Scrobble Sync preference."
                )
                _snackbarEvents.tryEmit(safeMsg)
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
                SourceType.OPENSUBSONIC -> {
                    val res = openSubsonicSyncEngine.syncExistingSource(source) { _scanProgress.value = it }
                    res.onSuccess { c ->
                        vaultReconciliation.reconcileAll(triggerReason = "rescan_opensubsonic")
                        _snackbarEvents.tryEmit("Synced '${source.name}' ($c tracks)")
                    }.onFailure { e ->
                        val safeMsg = OpenSubsonicAuthSigner.redactUrl(e.localizedMessage ?: "Sync error")
                        _snackbarEvents.tryEmit("OpenSubsonic sync failed: $safeMsg")
                    }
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
                    SourceType.OPENSUBSONIC -> openSubsonicSyncEngine.syncExistingSource(source) { _scanProgress.value = it }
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
            if (_openSubsonicInspector.value.source?.id == source.id) {
                closeOpenSubsonicInspector()
            }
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

    fun setOpenSubsonicServerLyricsFallback(enabled: Boolean) {
        viewModelScope.launch {
            repository.setOpenSubsonicServerLyricsFallback(enabled)
            val current = playbackState.value.currentTrack
            if (enabled && current != null && !_lyricsState.value.hasLyrics) {
                loadLyricsForTrackInternal(current, forceRefresh = true, allowServerFallbackOverride = true)
            }
        }
    }

    fun setReplayGainMode(mode: ReplayGainMode) {
        viewModelScope.launch { repository.setReplayGainMode(mode) }
    }

    fun setReplayGainPreampDb(preampDb: Float) {
        viewModelScope.launch { repository.setReplayGainPreampDb(preampDb) }
    }

    fun setReplayGainPreventClipping(enabled: Boolean) {
        viewModelScope.launch { repository.setReplayGainPreventClipping(enabled) }
    }

    fun setReplayGainNeonPriority(priority: ReplayGainNeonPriority) {
        viewModelScope.launch { repository.setReplayGainNeonPriority(priority) }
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

    /**
     * Resolves the matching portable [VaultTrackEntity] for a currently playing or visible track,
     * preferring the active Vault Bridge link (handles manual pins & fuzzy matches) and falling back
     * to portable signature matching.
     */
    fun findVaultTrackFor(
        track: TrackEntity,
        resolved: List<VaultResolvedTrack>
    ): VaultTrackEntity? {
        resolved.firstOrNull { it.matchedTrack?.track?.id == track.id }?.let { return it.vaultTrack }
        val sig = VaultRepository.signatureFor(track)
        return resolved.firstOrNull { it.vaultTrack.signatureHash == sig }?.vaultTrack
    }

    /**
     * Strict Dual-Database Favorite Isolation for Now Playing:
     * - If the playing track IS ALREADY in My Lifetime Vault → toggles `vault_tracks.is_favorite`
     *   EXCLUSIVELY inside `purebit_vault.db` (never pollutes All Library favorites).
     * - If the playing track is NOT in My Lifetime Vault → toggles `tracks.is_favorite`
     *   EXCLUSIVELY inside `purebit_library.db` (never touches `purebit_vault.db`).
     * Both paths enforce 1-tap add + confirmation dialog before removal.
     */
    fun toggleNowPlayingFavorite(track: TrackEntity, matchedVaultTrack: VaultTrackEntity?) {
        if (matchedVaultTrack != null) {
            toggleVaultTrackFavorite(matchedVaultTrack)
        } else if (ExternalAudioResolver.isTransientExternalTrack(track)) {
            _snackbarEvents.tryEmit("Save to My Vault or add its folder in Sources to favorite this track")
        } else {
            toggleFavorite(track)
        }
    }

    fun openVaultTrackManager(vaultTrack: VaultTrackEntity) {
        viewModelScope.launch {
            val inspection = vaultRepository.inspectVaultTrackById(vaultTrack.vaultId)
            val target = inspection?.vaultTrack ?: vaultTrack
            val playlists = inspection?.memberPlaylists.orEmpty()
            _vaultTrackManageState.value = VaultTrackManageState(
                vaultTrack = target,
                memberPlaylistIds = playlists.map { it.id }.toSet(),
                memberPlaylistNames = playlists.map { it.name },
                openDirectlyToRemoveConfirm = false
            )
        }
    }

    /**
     * Asymmetric Vault Curation Guard (prevents accidental removal from Now Playing or Library):
     * - If the track is NOT yet in My Lifetime Vault → 1-tap instant save.
     * - If the track IS ALREADY in My Lifetime Vault → NEVER deletes on tap; opens the Vault Track
     *   Management & Safe Removal dialog with playlist membership info and explicit confirmation.
     */
    fun toggleTrackInVault(track: TrackEntity) {
        viewModelScope.launch {
            val sig = VaultRepository.signatureFor(track)
            if (sig in vaultSignatures.value) {
                val inspection = vaultRepository.inspectVaultTrackByLocalTrack(track)
                if (inspection != null) {
                    _vaultTrackManageState.value = VaultTrackManageState(
                        vaultTrack = inspection.vaultTrack,
                        memberPlaylistIds = inspection.memberPlaylists.map { it.id }.toSet(),
                        memberPlaylistNames = inspection.memberPlaylists.map { it.name },
                        openDirectlyToRemoveConfirm = false
                    )
                } else {
                    _snackbarEvents.tryEmit("'${track.title}' is already saved in My Lifetime Vault")
                }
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

    /**
     * Opens the safe removal confirmation dialog for a Vault track (used from My Vault workspace)
     * showing which Vault playlists will also be affected before deleting.
     */
    fun requestSafeRemoveVaultTrack(vaultTrack: VaultTrackEntity) {
        viewModelScope.launch {
            val inspection = vaultRepository.inspectVaultTrackById(vaultTrack.vaultId)
            val target = inspection?.vaultTrack ?: vaultTrack
            val playlists = inspection?.memberPlaylists.orEmpty()
            _vaultTrackManageState.value = VaultTrackManageState(
                vaultTrack = target,
                memberPlaylistIds = playlists.map { it.id }.toSet(),
                memberPlaylistNames = playlists.map { it.name },
                openDirectlyToRemoveConfirm = true
            )
        }
    }

    fun toggleManagedVaultTrackPlaylist(playlistId: String, playlistName: String) {
        val current = _vaultTrackManageState.value ?: return
        viewModelScope.launch {
            val vaultId = current.vaultTrack.vaultId
            val isMember = playlistId in current.memberPlaylistIds
            if (isMember) {
                vaultRepository.removeVaultTrackFromPlaylist(playlistId, vaultId)
                _snackbarEvents.tryEmit("Removed '${current.vaultTrack.title}' from '$playlistName'")
            } else {
                vaultRepository.addVaultTrackToPlaylist(playlistId, vaultId)
                _snackbarEvents.tryEmit("Added '${current.vaultTrack.title}' to '$playlistName'")
            }
            val refreshed = vaultRepository.inspectVaultTrackById(vaultId)
            if (refreshed != null) {
                _vaultTrackManageState.update { state ->
                    state?.copy(
                        vaultTrack = refreshed.vaultTrack,
                        memberPlaylistIds = refreshed.memberPlaylists.map { it.id }.toSet(),
                        memberPlaylistNames = refreshed.memberPlaylists.map { it.name }
                    )
                }
            }
        }
    }

    fun createVaultPlaylistAndAddManagedTrack(name: String) {
        val cleanName = name.trim()
        val current = _vaultTrackManageState.value ?: return
        if (cleanName.isBlank()) return
        viewModelScope.launch {
            val newPlaylistId = vaultRepository.createVaultPlaylist(cleanName)
            vaultRepository.addVaultTrackToPlaylist(newPlaylistId, current.vaultTrack.vaultId)
            val refreshed = vaultRepository.inspectVaultTrackById(current.vaultTrack.vaultId)
            if (refreshed != null) {
                _vaultTrackManageState.update { state ->
                    state?.copy(
                        vaultTrack = refreshed.vaultTrack,
                        memberPlaylistIds = refreshed.memberPlaylists.map { it.id }.toSet(),
                        memberPlaylistNames = refreshed.memberPlaylists.map { it.name }
                    )
                }
            }
            _snackbarEvents.tryEmit("Created '$cleanName' and added '${current.vaultTrack.title}'")
        }
    }

    fun confirmRemoveManagedVaultTrack() {
        val current = _vaultTrackManageState.value ?: return
        _vaultTrackManageState.value = null
        viewModelScope.launch {
            vaultRepository.removeVaultTrack(current.vaultTrack.vaultId)
            vaultReconciliation.reconcileAll(triggerReason = "vault_confirmed_remove")
            _snackbarEvents.tryEmit("Removed '${current.vaultTrack.title}' from My Lifetime Vault")
        }
    }

    fun dismissVaultTrackManage() {
        _vaultTrackManageState.value = null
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
                    buildString {
                        append("Vault matched ${result.matchedCount}/${result.totalVaultTracks} (${result.reviewNeededCount} review, ${result.unmatchedCount} missing)")
                        if (result.hydratedReplayGainCount > 0) {
                            append(" · ${result.hydratedReplayGainCount} ReplayGain synced")
                        }
                        append(" in ${result.durationMs}ms")
                    }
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

    // Peaceful Vault Mode Switcher & Seamless Cross-DB Playback (Phase 3)
    fun setWorkspaceMode(mode: LibraryWorkspaceMode) {
        viewModelScope.launch {
            repository.setWorkspaceMode(mode)
        }
    }

    fun observeResolvedVaultPlaylistTracks(playlistId: String): Flow<List<VaultResolvedTrack>> =
        vaultReconciliation.observeResolvedVaultPlaylistTracks(playlistId)

    /**
     * Resolves a clicked Vault track into its live local/cloud `TrackWithDownload` and starts
     * seamless playback across all playable tracks in the active Vault list.
     *
     * @return true if playback started; false if the track is missing/unmatched (caller can open Link picker).
     */
    fun playVaultTrack(
        target: VaultResolvedTrack,
        contextTracks: List<VaultResolvedTrack>
    ): Boolean {
        val targetLive = target.matchedTrack ?: return false
        val playableQueue = contextTracks.mapNotNull { it.matchedTrack }
        if (playableQueue.isEmpty()) return false
        val startIndex = playableQueue.indexOfFirst { it.track.id == targetLive.track.id }.coerceAtLeast(0)
        playbackController.playQueue(playableQueue, startIndex)
        return true
    }

    /**
     * Plays all available matched tracks inside a Vault Album, Artist, or Playlist.
     * Skips any missing tracks gracefully with a subtle notification.
     */
    fun playVaultCollection(tracks: List<VaultResolvedTrack>, label: String) {
        val playable = tracks.mapNotNull { it.matchedTrack }
        if (playable.isEmpty()) {
            _snackbarEvents.tryEmit("No tracks from '$label' are linked on this device yet — scan a folder or link manually")
            return
        }
        playbackController.playQueue(playable, 0)
        val skipped = tracks.size - playable.size
        if (skipped > 0) {
            _snackbarEvents.tryEmit(
                "Playing ${playable.size} of ${tracks.size} tracks from '$label' ($skipped missing on this device)"
            )
        }
    }

    fun toggleVaultTrackFavorite(vaultTrack: VaultTrackEntity) {
        if (vaultTrack.isFavorite) {
            _pendingFavoriteRemoval.value = PendingFavoriteRemoval.VaultTrack(vaultTrack)
        } else {
            viewModelScope.launch {
                vaultRepository.toggleVaultFavorite(vaultTrack.vaultId, currentFavorite = false)
                _snackbarEvents.tryEmit("Added '${vaultTrack.title}' to Vault Favorites")
            }
        }
    }

    fun removeVaultTrack(vaultTrack: VaultTrackEntity) {
        viewModelScope.launch {
            vaultRepository.removeVaultTrack(vaultTrack.vaultId)
            vaultReconciliation.reconcileAll(triggerReason = "vault_track_removed")
            _snackbarEvents.tryEmit("Removed '${vaultTrack.title}' from My Lifetime Vault")
        }
    }

    fun createVaultPlaylist(name: String, description: String = "") {
        if (name.isBlank()) return
        viewModelScope.launch {
            vaultRepository.createVaultPlaylist(name, description)
            _snackbarEvents.tryEmit("Created Vault playlist '${name.trim()}'")
        }
    }

    fun addVaultTrackToPlaylist(playlistId: String, playlistName: String, vaultTrack: VaultTrackEntity) {
        viewModelScope.launch {
            vaultRepository.addVaultTrackToPlaylist(playlistId, vaultTrack.vaultId)
            _snackbarEvents.tryEmit("Added '${vaultTrack.title}' to Vault playlist '$playlistName'")
        }
    }

    fun removeVaultTrackFromPlaylist(playlistId: String, vaultTrackId: String) {
        viewModelScope.launch {
            vaultRepository.removeVaultTrackFromPlaylist(playlistId, vaultTrackId)
        }
    }

    fun deleteVaultPlaylist(playlistId: String, playlistName: String) {
        viewModelScope.launch {
            vaultRepository.deleteVaultPlaylist(playlistId)
            _snackbarEvents.tryEmit("Deleted Vault playlist '$playlistName'")
        }
    }

    // Atomic SQLite Vault Backup & Restore (Phase 4 — SAF / Drive App / Local)
    fun suggestedVaultBackupFileName(): String = vaultBackupManager.suggestedBackupFileName()

    fun exportVaultToDocumentUri(destinationUri: Uri) {
        viewModelScope.launch {
            _vaultBackupUi.update { it.copy(isBusy = true, busyLabel = "Checkpointing & verifying Vault backup...") }
            val result = vaultBackupManager.exportToDocumentUri(destinationUri)
            result.onSuccess { snapshot ->
                repository.recordVaultBackup(snapshot.exportedAtMs, "SAF / Drive Export")
                _vaultBackupUi.update { it.copy(isBusy = false, busyLabel = "") }
                _snackbarEvents.tryEmit(
                    "Vault exported (${snapshot.trackCount} tracks, ${snapshot.playlistCount} playlists · Integrity OK)"
                )
            }.onFailure { err ->
                _vaultBackupUi.update { it.copy(isBusy = false, busyLabel = "") }
                _snackbarEvents.tryEmit("Vault export failed: ${err.localizedMessage ?: "Unknown error"}")
            }
        }
    }

    fun inspectVaultBackupUri(sourceUri: Uri) {
        viewModelScope.launch {
            _vaultBackupUi.update { it.copy(isBusy = true, busyLabel = "Verifying SQLite integrity & Vault schema...") }
            val result = vaultBackupManager.stageAndInspectFromUri(sourceUri)
            result.onSuccess { staged ->
                _vaultBackupUi.update {
                    it.copy(
                        isBusy = false,
                        busyLabel = "",
                        pendingRestorePreview = staged
                    )
                }
            }.onFailure { err ->
                _vaultBackupUi.update { it.copy(isBusy = false, busyLabel = "") }
                _snackbarEvents.tryEmit("Invalid backup file: ${err.localizedMessage ?: "Check selected .db file"}")
            }
        }
    }

    fun cancelPendingVaultRestore() {
        val current = _vaultBackupUi.value.pendingRestorePreview
        vaultBackupManager.discardStagedBackup(current)
        _vaultBackupUi.update { it.copy(pendingRestorePreview = null) }
    }

    fun confirmPendingVaultRestore() {
        val staged = _vaultBackupUi.value.pendingRestorePreview ?: return
        viewModelScope.launch {
            _vaultBackupUi.update {
                it.copy(
                    isBusy = true,
                    busyLabel = "Restoring Vault & matching scanned folders...",
                    pendingRestorePreview = null
                )
            }
            val result = vaultBackupManager.commitStagedRestore(staged)
            result.onSuccess { restoreResult ->
                _vaultBackupUi.update {
                    it.copy(
                        isBusy = false,
                        busyLabel = "",
                        lastRestoreResult = restoreResult
                    )
                }
            }.onFailure { err ->
                _vaultBackupUi.update { it.copy(isBusy = false, busyLabel = "") }
                _snackbarEvents.tryEmit("Restore failed safely: ${err.localizedMessage ?: "Original Vault preserved"}")
            }
        }
    }

    fun dismissVaultRestoreResult() {
        _vaultBackupUi.update { it.copy(lastRestoreResult = null) }
    }

    // Native Google Drive Connect & Versioned Cloud Vault Snapshots (Phase 5)
    fun connectGoogleDrive() {
        viewModelScope.launch {
            runDriveAction(PendingDriveAction.ConnectAndList)
        }
    }

    fun openGoogleDriveSnapshots() {
        _googleDriveUi.update { it.copy(isSnapshotsSheetOpen = true, lastError = null) }
        viewModelScope.launch {
            runDriveAction(PendingDriveAction.OpenSnapshots)
        }
    }

    fun closeGoogleDriveSnapshots() {
        _googleDriveUi.update { it.copy(isSnapshotsSheetOpen = false) }
    }

    fun refreshGoogleDriveSnapshots() {
        viewModelScope.launch {
            runDriveAction(PendingDriveAction.OpenSnapshots)
        }
    }

    fun backupVaultToGoogleDrive() {
        viewModelScope.launch {
            runDriveAction(PendingDriveAction.BackupNow)
        }
    }

    fun restoreVaultFromGoogleDrive(snapshot: DriveVaultSnapshot) {
        viewModelScope.launch {
            runDriveAction(PendingDriveAction.RestoreSnapshot(snapshot))
        }
    }

    fun deleteGoogleDriveSnapshot(snapshot: DriveVaultSnapshot) {
        viewModelScope.launch {
            runDriveAction(PendingDriveAction.DeleteSnapshot(snapshot))
        }
    }

    fun clearGoogleDriveError() {
        _googleDriveUi.update { it.copy(lastError = null, isSha1ConfigError = false) }
    }

    fun disconnectGoogleDrive() {
        viewModelScope.launch {
            pendingDriveAction = null
            googleDriveAuth.invalidateToken()
            googleDriveClient.clearCachedFolder()
            repository.clearGoogleDriveAccount()
            _googleDriveUi.value = GoogleDriveUiState()
            _snackbarEvents.tryEmit("Disconnected Google Drive from PureBit (your cloud backups remain safe in Drive)")
        }
    }

    fun onGoogleDriveConsentResult(resultOk: Boolean, data: Intent?) {
        viewModelScope.launch {
            if (!resultOk) {
                pendingDriveAction = null
                _googleDriveUi.update {
                    it.copy(
                        isBusy = false,
                        busyLabel = "",
                        isLoadingSnapshots = false
                    )
                }
                _snackbarEvents.tryEmit("Google Drive authorization was cancelled")
                return@launch
            }
            when (val outcome = googleDriveAuth.handleConsentIntentResult(data)) {
                is DriveAuthOutcome.Authorized -> {
                    syncDriveProfileIfNeeded(outcome.accessToken, forceRefresh = true)
                    val action = pendingDriveAction ?: PendingDriveAction.ConnectAndList
                    pendingDriveAction = null
                    executeDriveActionWithToken(action, outcome.accessToken, allowTokenRetry = false)
                }
                is DriveAuthOutcome.NeedsConsent -> {
                    _driveConsentEvents.tryEmit(outcome.intentSender)
                }
                is DriveAuthOutcome.Error -> {
                    pendingDriveAction = null
                    reportDriveError(outcome.message, outcome.isSha1ConfigError)
                }
            }
        }
    }

    private suspend fun runDriveAction(action: PendingDriveAction) {
        _googleDriveUi.update {
            it.copy(
                lastError = null,
                isSha1ConfigError = false,
                isBusy = action !is PendingDriveAction.OpenSnapshots,
                busyLabel = when (action) {
                    PendingDriveAction.ConnectAndList -> "Connecting to Google Drive..."
                    PendingDriveAction.BackupNow -> "Authorizing Google Drive..."
                    PendingDriveAction.OpenSnapshots -> ""
                    is PendingDriveAction.RestoreSnapshot -> "Downloading '${action.snapshot.name}'..."
                    is PendingDriveAction.DeleteSnapshot -> "Removing snapshot from Google Drive..."
                },
                isLoadingSnapshots = action is PendingDriveAction.OpenSnapshots
            )
        }

        when (val auth = googleDriveAuth.authorize(forceFreshToken = false)) {
            is DriveAuthOutcome.Authorized -> {
                syncDriveProfileIfNeeded(auth.accessToken, forceRefresh = !_googleDriveUi.value.isConnected)
                executeDriveActionWithToken(action, auth.accessToken, allowTokenRetry = true)
            }
            is DriveAuthOutcome.NeedsConsent -> {
                pendingDriveAction = action
                _googleDriveUi.update {
                    it.copy(isBusy = false, busyLabel = "", isLoadingSnapshots = false)
                }
                _driveConsentEvents.tryEmit(auth.intentSender)
            }
            is DriveAuthOutcome.Error -> {
                reportDriveError(auth.message, auth.isSha1ConfigError)
            }
        }
    }

    private suspend fun executeDriveActionWithToken(
        action: PendingDriveAction,
        accessToken: String,
        allowTokenRetry: Boolean
    ) {
        try {
            when (action) {
                PendingDriveAction.ConnectAndList -> {
                    _googleDriveUi.update {
                        it.copy(isBusy = true, busyLabel = "Checking 'PureBit Vault Backups' folder...")
                    }
                    val snapshots = googleDriveClient.listVaultSnapshots(accessToken)
                    _googleDriveUi.update {
                        it.copy(
                            isBusy = false,
                            busyLabel = "",
                            isLoadingSnapshots = false,
                            snapshots = snapshots,
                            lastError = null,
                            isSha1ConfigError = false
                        )
                    }
                    val countNote = if (snapshots.isEmpty()) {
                        "Ready to back up to 'PureBit Vault Backups/'"
                    } else {
                        "Found ${snapshots.size} Vault backup${if (snapshots.size == 1) "" else "s"} in Drive"
                    }
                    _snackbarEvents.tryEmit("Google Drive connected · $countNote")
                }

                PendingDriveAction.OpenSnapshots -> {
                    _googleDriveUi.update { it.copy(isLoadingSnapshots = true, lastError = null) }
                    val snapshots = googleDriveClient.listVaultSnapshots(accessToken)
                    _googleDriveUi.update {
                        it.copy(
                            isBusy = false,
                            busyLabel = "",
                            isLoadingSnapshots = false,
                            snapshots = snapshots
                        )
                    }
                }

                PendingDriveAction.BackupNow -> {
                    _googleDriveUi.update {
                        it.copy(isBusy = true, busyLabel = "Checkpointing & verifying Vault SQLite...")
                    }
                    val exportResult = vaultBackupManager.createVerifiedExportSnapshot()
                    val snapshot = exportResult.getOrElse { err ->
                        reportDriveError("Vault checkpoint failed: ${err.localizedMessage ?: "Unknown error"}")
                        return
                    }
                    try {
                        _googleDriveUi.update {
                            it.copy(isBusy = true, busyLabel = "Uploading snapshot to PureBit Vault Backups/...")
                        }
                        val fileName = vaultBackupManager.suggestedBackupFileName()
                        val uploaded = googleDriveClient.uploadVaultSnapshot(accessToken, snapshot, fileName)
                        repository.recordVaultBackup(System.currentTimeMillis(), "Google Drive")
                        val refreshed = runCatching {
                            googleDriveClient.listVaultSnapshots(accessToken)
                        }.getOrElse { listOf(uploaded) + _googleDriveUi.value.snapshots }
                        _googleDriveUi.update {
                            it.copy(
                                isBusy = false,
                                busyLabel = "",
                                isLoadingSnapshots = false,
                                snapshots = refreshed,
                                lastError = null,
                                isSha1ConfigError = false
                            )
                        }
                        _snackbarEvents.tryEmit(
                            "Backed up to Google Drive (${snapshot.trackCount} tracks, ${snapshot.playlistCount} playlists)"
                        )
                    } finally {
                        runCatching { snapshot.stagedFile.delete() }
                    }
                }

                is PendingDriveAction.RestoreSnapshot -> {
                    _googleDriveUi.update {
                        it.copy(
                            isBusy = true,
                            busyLabel = "Downloading '${action.snapshot.name}' from Drive...",
                            isSnapshotsSheetOpen = false
                        )
                    }
                    val tempFile = vaultBackupManager.createCloudRestoreStagingFile()
                    try {
                        googleDriveClient.downloadSnapshotToFile(
                            accessToken = accessToken,
                            fileId = action.snapshot.fileId,
                            destinationFile = tempFile
                        )
                    } catch (t: Throwable) {
                        runCatching { tempFile.delete() }
                        throw t
                    }

                    _googleDriveUi.update {
                        it.copy(isBusy = true, busyLabel = "Verifying SQLite integrity & Vault tables...")
                    }
                    val stagedResult = vaultBackupManager.stageAndInspectFile(tempFile, action.snapshot.name)
                    stagedResult.onSuccess { staged ->
                        _googleDriveUi.update { it.copy(isBusy = false, busyLabel = "") }
                        // Hand off directly to Phase 4's verified ConfirmVaultRestoreDialog + atomic rollback restore!
                        _vaultBackupUi.update { it.copy(pendingRestorePreview = staged) }
                    }.onFailure { err ->
                        reportDriveError("Cloud backup failed integrity check: ${err.localizedMessage ?: "Corrupted file"}")
                    }
                }

                is PendingDriveAction.DeleteSnapshot -> {
                    _googleDriveUi.update {
                        it.copy(isBusy = true, busyLabel = "Deleting '${action.snapshot.name}'...")
                    }
                    googleDriveClient.deleteSnapshot(accessToken, action.snapshot.fileId)
                    _googleDriveUi.update { state ->
                        state.copy(
                            isBusy = false,
                            busyLabel = "",
                            snapshots = state.snapshots.filterNot { it.fileId == action.snapshot.fileId }
                        )
                    }
                    _snackbarEvents.tryEmit("Deleted '${action.snapshot.name}' from Google Drive")
                }
            }
        } catch (_: DriveUnauthorizedException) {
            googleDriveAuth.invalidateToken()
            if (allowTokenRetry) {
                when (val retryAuth = googleDriveAuth.authorize(forceFreshToken = true)) {
                    is DriveAuthOutcome.Authorized -> {
                        executeDriveActionWithToken(action, retryAuth.accessToken, allowTokenRetry = false)
                    }
                    is DriveAuthOutcome.NeedsConsent -> {
                        pendingDriveAction = action
                        _googleDriveUi.update {
                            it.copy(isBusy = false, busyLabel = "", isLoadingSnapshots = false)
                        }
                        _driveConsentEvents.tryEmit(retryAuth.intentSender)
                    }
                    is DriveAuthOutcome.Error -> {
                        reportDriveError(retryAuth.message, retryAuth.isSha1ConfigError)
                    }
                }
            } else {
                reportDriveError("Google Drive session expired — please reconnect")
            }
        } catch (t: Throwable) {
            reportDriveError(t.localizedMessage ?: "Google Drive request failed")
        }
    }

    private suspend fun syncDriveProfileIfNeeded(accessToken: String, forceRefresh: Boolean) {
        if (!forceRefresh && _googleDriveUi.value.accountEmail.isNotBlank()) return
        googleDriveAuth.fetchUserProfile(accessToken).onSuccess { profile ->
            repository.saveGoogleDriveAccount(profile.email, profile.displayName)
        }.onFailure {
            if (_googleDriveUi.value.accountEmail.isBlank()) {
                repository.saveGoogleDriveAccount("Google Drive Connected", "")
            }
        }
    }

    private fun reportDriveError(message: String, isSha1ConfigError: Boolean = false) {
        _googleDriveUi.update {
            it.copy(
                isBusy = false,
                busyLabel = "",
                isLoadingSnapshots = false,
                lastError = message,
                isSha1ConfigError = isSha1ConfigError
            )
        }
        _snackbarEvents.tryEmit(message)
    }

    // -------------------------------------------------------------------------
    // 100% Offline Lyrics Engine (Phase 1)
    // -------------------------------------------------------------------------

    private suspend fun loadLyricsForTrackInternal(
        trackWithDownload: TrackWithDownload?,
        forceRefresh: Boolean,
        allowServerFallbackOverride: Boolean? = null
    ) {
        if (trackWithDownload == null) {
            _lyricsState.value = LyricsUiState()
            return
        }
        val trackId = trackWithDownload.track.id
        _lyricsState.update { prev ->
            if (prev.trackId == trackId && !forceRefresh) {
                prev.copy(isLoading = true, serverLyricsMessage = null)
            } else {
                LyricsUiState(trackId = trackId, isLoading = true)
            }
        }
        val allowServerFallback = allowServerFallbackOverride
            ?: settings.value.openSubsonicServerLyricsFallback
        val resolved = offlineLyricsRepository.resolveLyrics(
            trackWithDownload = trackWithDownload,
            forceRefresh = forceRefresh,
            allowServerFallback = allowServerFallback
        )
        _lyricsState.value = LyricsUiState(
            trackId = trackId,
            isLoading = false,
            isFetchingServerLyrics = false,
            document = resolved.document,
            hasAttachedLyrics = resolved.hasAttachedLyrics,
            hasServerCachedLyrics = resolved.hasServerCachedLyrics,
            serverLyricsMessage = null
        )
    }

    fun reloadLyricsForCurrentTrack() {
        val current = playbackState.value.currentTrack ?: return
        viewModelScope.launch {
            loadLyricsForTrackInternal(current, forceRefresh = true)
        }
    }

    fun fetchOpenSubsonicLyricsForTrack(trackWithDownload: TrackWithDownload) {
        val track = trackWithDownload.track
        if (_lyricsState.value.isFetchingServerLyrics && _lyricsState.value.trackId == track.id) return

        viewModelScope.launch {
            _lyricsState.update { prev ->
                prev.copy(
                    trackId = track.id,
                    isFetchingServerLyrics = true,
                    serverLyricsMessage = null
                )
            }
            offlineLyricsRepository.fetchOpenSubsonicLyricsOnDemand(trackWithDownload)
                .onSuccess { doc ->
                    if (playbackState.value.currentTrack?.track?.id == track.id) {
                        _lyricsState.value = LyricsUiState(
                            trackId = track.id,
                            isLoading = false,
                            isFetchingServerLyrics = false,
                            document = doc,
                            hasAttachedLyrics = false,
                            hasServerCachedLyrics = true,
                            serverLyricsMessage = null
                        )
                    }
                    _snackbarEvents.tryEmit("Fetched ${doc.syncMode.badgeLabel} lyrics from OpenSubsonic server")
                }
                .onFailure { err ->
                    val safeMsg = OpenSubsonicAuthSigner.redactUrl(
                        err.localizedMessage ?: "No lyrics available on server"
                    )
                    if (playbackState.value.currentTrack?.track?.id == track.id) {
                        _lyricsState.update { prev ->
                            prev.copy(
                                isFetchingServerLyrics = false,
                                serverLyricsMessage = safeMsg
                            )
                        }
                    }
                    _snackbarEvents.tryEmit(safeMsg)
                }
        }
    }

    fun clearServerLyricsForTrack(track: TrackEntity) {
        viewModelScope.launch {
            val removed = offlineLyricsRepository.clearServerCachedLyrics(track)
            if (playbackState.value.currentTrack?.track?.id == track.id) {
                loadLyricsForTrackInternal(
                    trackWithDownload = playbackState.value.currentTrack,
                    forceRefresh = true,
                    allowServerFallbackOverride = false
                )
            }
            if (removed) {
                _snackbarEvents.tryEmit("Cleared cached server lyrics for '${track.title}'")
            }
        }
    }

    fun attachLyricsForTrack(track: TrackEntity, uri: Uri) {
        viewModelScope.launch {
            offlineLyricsRepository.attachLyricsFromUri(track, uri)
                .onSuccess { doc ->
                    if (playbackState.value.currentTrack?.track?.id == track.id) {
                        _lyricsState.value = LyricsUiState(
                            trackId = track.id,
                            isLoading = false,
                            isFetchingServerLyrics = false,
                            document = doc,
                            hasAttachedLyrics = true,
                            hasServerCachedLyrics = offlineLyricsRepository.hasServerCachedLyrics(track),
                            serverLyricsMessage = null
                        )
                    }
                    _snackbarEvents.tryEmit("Attached ${doc.syncMode.badgeLabel} lyrics for '${track.title}'")
                }
                .onFailure { err ->
                    _snackbarEvents.tryEmit(err.localizedMessage ?: "Could not attach lyrics file")
                }
        }
    }

    fun clearAttachedLyricsForTrack(track: TrackEntity) {
        viewModelScope.launch {
            val removed = offlineLyricsRepository.clearAttachedLyrics(track)
            if (playbackState.value.currentTrack?.track?.id == track.id) {
                loadLyricsForTrackInternal(playbackState.value.currentTrack, forceRefresh = true)
            }
            if (removed) {
                _snackbarEvents.tryEmit("Cleared attached lyrics for '${track.title}'")
            }
        }
    }

    // -------------------------------------------------------------------------
    // Android "Open with PureBit" External Audio Handler
    // -------------------------------------------------------------------------

    fun openExternalAudioUri(uri: Uri) {
        viewModelScope.launch {
            externalAudioResolver.resolveExternalUri(uri)
                .onSuccess { resolved ->
                    val isTransient = ExternalAudioResolver.isTransientExternalTrack(resolved.track)
                    CrashReportManager.recordBreadcrumb(
                        "EXTERNAL_OPEN",
                        "Opened '${resolved.track.title}' (${resolved.track.codec}, transient=$isTransient)"
                    )
                    playbackController.playQueue(
                        tracks = listOf(resolved),
                        startIndex = 0,
                        persistSession = !isTransient
                    )
                    _openNowPlayingEvents.tryEmit(Unit)
                }
                .onFailure { err ->
                    _snackbarEvents.tryEmit(
                        "Unable to play external audio: ${err.localizedMessage ?: "Unsupported or unreadable file"}"
                    )
                }
        }
    }

    // -------------------------------------------------------------------------
    // On-Device EBU R128 ReplayGain Engine Actions
    // -------------------------------------------------------------------------

    fun analyzeTrackReplayGain(trackWithDownload: TrackWithDownload) {
        replayGainPromptController.requestTrackAnalysis(trackWithDownload)
    }

    fun analyzeVaultTrackReplayGain(resolvedTrack: VaultResolvedTrack) {
        replayGainPromptController.requestVaultTrackAnalysis(resolvedTrack)
    }

    fun analyzeAlbumReplayGain(
        albumName: String,
        albumTracks: List<TrackWithDownload> = emptyList(),
        mode: ReplayGainAlbumPassMode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED
    ) {
        replayGainPromptController.requestAlbumAnalysis(
            albumName = albumName,
            albumTracks = albumTracks,
            mode = mode
        )
    }

    fun analyzeVaultAlbumReplayGain(
        album: VaultResolvedAlbum,
        mode: ReplayGainAlbumPassMode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED
    ) {
        replayGainPromptController.requestVaultAlbumAnalysis(album = album, mode = mode)
    }

    fun confirmPendingReplayGainSingleTrack() {
        replayGainPromptController.confirmSingleTrack()
    }

    fun confirmPendingReplayGainMissingOnly() {
        replayGainPromptController.confirmMissingOnlyAlbum()
    }

    fun confirmPendingReplayGainFullAlbum() {
        replayGainPromptController.confirmFullAlbum()
    }

    fun dismissPendingReplayGainPrompt() {
        replayGainPromptController.dismiss()
    }

    fun cancelReplayGainAnalysis() {
        replayGainAnalysisCoordinator.cancel()
    }
}


