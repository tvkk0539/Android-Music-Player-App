package com.example

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.local.DownloadStatus
import com.example.data.local.TrackEntity
import com.example.data.prefs.LibraryWorkspaceMode
import com.example.diagnostics.CrashReport
import com.example.diagnostics.CrashReportSharer
import com.example.ui.PureBitViewModel
import com.example.ui.screens.ConfirmRemoveFavoriteDialog
import com.example.ui.screens.ConfirmVaultRestoreDialog
import com.example.ui.screens.CrashRecoveryDialog
import com.example.ui.screens.CrashReportViewerDialog
import com.example.ui.screens.DiagnosticsSheet
import com.example.ui.screens.DownloadsScreen
import com.example.ui.screens.FullNowPlayingOverlay
import com.example.ui.screens.FullScreenLyricsOverlay
import com.example.ui.screens.GoogleDriveSnapshotsSheet
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.MiniPlayerBar
import com.example.ui.screens.NowPlayingLibraryPlaylistSheet
import com.example.ui.screens.OnboardingScreen
import com.example.ui.screens.QueueBottomSheet
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SignalPathBottomSheet
import com.example.ui.screens.SourcesScreen
import com.example.ui.screens.VaultRestoreCompleteDialog
import com.example.ui.screens.VaultReviewSheet
import com.example.ui.screens.VaultTrackManageDialog
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.PureBitTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class PureBitDestination(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    LIBRARY("library", R.string.nav_library, Icons.Filled.LibraryMusic, Icons.Outlined.LibraryMusic),
    SOURCES("sources", R.string.nav_sources, Icons.Filled.CloudQueue, Icons.Outlined.CloudQueue),
    DOWNLOADS("downloads", R.string.nav_downloads, Icons.Filled.DownloadForOffline, Icons.Outlined.DownloadForOffline),
    SETTINGS("settings", R.string.nav_settings, Icons.Filled.GraphicEq, Icons.Outlined.GraphicEq)
}

class MainActivity : ComponentActivity() {

    private val _pendingExternalAudioUri = MutableStateFlow<Uri?>(null)
    private val pendingExternalAudioUri: StateFlow<Uri?> = _pendingExternalAudioUri.asStateFlow()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        captureExternalAudioIntent(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        setContent {
            PureBitTheme {
                PureBitAppShell(
                    pendingExternalAudioUri = pendingExternalAudioUri,
                    onExternalAudioUriConsumed = { _pendingExternalAudioUri.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureExternalAudioIntent(intent)
    }

    private fun captureExternalAudioIntent(incoming: Intent?) {
        if (incoming?.action != Intent.ACTION_VIEW) return
        val uri = incoming.data ?: incoming.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
        if (uri != null) {
            _pendingExternalAudioUri.value = uri
            // Clear intent data after capture so configuration changes do not replay the open action
            incoming.data = null
            incoming.clipData = null
        }
    }
}

@Composable
fun PureBitAppShell(
    pendingExternalAudioUri: StateFlow<Uri?>,
    onExternalAudioUriConsumed: () -> Unit,
    viewModel: PureBitViewModel = viewModel()
) {
    val context = LocalContext.current
    val ext = LocalPureBitColors.current

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val sources by viewModel.sources.collectAsStateWithLifecycle()
    val allTracks by viewModel.allTracks.collectAsStateWithLifecycle()
    val albums by viewModel.albums.collectAsStateWithLifecycle()
    val artists by viewModel.artists.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val playback by viewModel.playbackState.collectAsStateWithLifecycle()
    val signalPath by viewModel.signalPathState.collectAsStateWithLifecycle()
    val scanProgress by viewModel.scanProgress.collectAsStateWithLifecycle()
    val systemHealth by viewModel.systemHealth.collectAsStateWithLifecycle()
    val webDavBrowser by viewModel.webDavBrowser.collectAsStateWithLifecycle()
    val offlineStorageBytes by viewModel.offlineStorageBytes.collectAsStateWithLifecycle()
    val vaultSignatures by viewModel.vaultSignatures.collectAsStateWithLifecycle()
    val vaultStats by viewModel.vaultStats.collectAsStateWithLifecycle()
    val resolvedVaultTracks by viewModel.resolvedVaultTracks.collectAsStateWithLifecycle()
    val vaultAlbums by viewModel.vaultAlbums.collectAsStateWithLifecycle()
    val vaultArtists by viewModel.vaultArtists.collectAsStateWithLifecycle()
    val vaultPlaylists by viewModel.vaultPlaylists.collectAsStateWithLifecycle()
    val vaultSummary by viewModel.vaultReconciliationSummary.collectAsStateWithLifecycle()
    val vaultBackupUi by viewModel.vaultBackupUi.collectAsStateWithLifecycle()
    val vaultTrackManageState by viewModel.vaultTrackManageState.collectAsStateWithLifecycle()
    val pendingFavoriteRemoval by viewModel.pendingFavoriteRemoval.collectAsStateWithLifecycle()
    val googleDriveUi by viewModel.googleDriveUi.collectAsStateWithLifecycle()
    val lyricsState by viewModel.lyricsState.collectAsStateWithLifecycle()
    val pendingCrashReport by viewModel.pendingCrashReport.collectAsStateWithLifecycle()
    val crashReports by viewModel.crashReports.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var activeTab by rememberSaveable { mutableStateOf(PureBitDestination.LIBRARY) }
    var showSystemHealthModal by rememberSaveable { mutableStateOf(false) }
    var showNowPlaying by rememberSaveable { mutableStateOf(false) }
    var showFullScreenLyrics by rememberSaveable { mutableStateOf(false) }
    var showSignalPathSheet by remember { mutableStateOf(false) }
    var showQueueSheet by remember { mutableStateOf(false) }
    var showDiagnosticsSheet by remember { mutableStateOf(false) }
    var showVaultReviewSheet by remember { mutableStateOf(false) }
    var inspectedCrashReport by remember { mutableStateOf<CrashReport?>(null) }
    var nowPlayingTrackForLibraryPlaylist by remember { mutableStateOf<TrackEntity?>(null) }
    var trackForLyricsAttachment by remember { mutableStateOf<TrackEntity?>(null) }

    val activeDownloadCount = remember(downloads) {
        downloads.count {
            it.download.status == DownloadStatus.DOWNLOADING || it.download.status == DownloadStatus.QUEUED
        }
    }

    // Refresh permissions, battery optimization status, attached USB DAC, and crash reports on resume
    LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        viewModel.refreshSystemHealth()
        viewModel.refreshCrashReports()
    }

    val pendingExternalUri by pendingExternalAudioUri.collectAsStateWithLifecycle()

    LaunchedEffect(pendingExternalUri) {
        val uri = pendingExternalUri ?: return@LaunchedEffect
        onExternalAudioUriConsumed()
        if (!settings.onboardingCompleted) {
            viewModel.completeOnboarding()
        }
        showSystemHealthModal = false
        viewModel.openExternalAudioUri(uri)
    }

    LaunchedEffect(Unit) {
        viewModel.openNowPlayingEvents.collect {
            showFullScreenLyrics = false
            showNowPlaying = true
        }
    }

    LaunchedEffect(Unit) {
        viewModel.snackbarEvents.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    // Persistent Storage Access Framework Folder Picker (zero broad storage permissions)
    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewModel.addAndScanLocalFolder(treeUri)
        }
    }

    // Zero-permission SAF Vault Export (saves purebit_vault.db directly to Google Drive app, Local, or SD card)
    val exportVaultLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { destinationUri ->
        if (destinationUri != null) {
            viewModel.exportVaultToDocumentUri(destinationUri)
        }
    }

    // Zero-permission SAF Vault Restore (inspects & validates before atomic swap)
    val importVaultLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { sourceUri ->
        if (sourceUri != null) {
            viewModel.inspectVaultBackupUri(sourceUri)
        }
    }

    val launchVaultExport = {
        exportVaultLauncher.launch(viewModel.suggestedVaultBackupFileName())
    }
    val launchVaultRestore = {
        importVaultLauncher.launch(arrayOf("*/*"))
    }

    // Zero-permission SAF Lyrics Picker (.ttml / .xml / .lrc / .txt)
    val attachLyricsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { lyricsUri ->
        val targetTrack = trackForLyricsAttachment ?: playback.currentTrack?.track
        trackForLyricsAttachment = null
        if (lyricsUri != null && targetTrack != null) {
            viewModel.attachLyricsForTrack(targetTrack, lyricsUri)
        }
    }

    // Native Google Drive OAuth2 Consent Launcher (least-privilege drive.file scope)
    val googleDriveConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { activityResult ->
        viewModel.onGoogleDriveConsentResult(
            resultOk = activityResult.resultCode == Activity.RESULT_OK,
            data = activityResult.data
        )
    }

    LaunchedEffect(Unit) {
        viewModel.driveConsentEvents.collect { intentSender ->
            runCatching {
                googleDriveConsentLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
            }.onFailure { err ->
                viewModel.showMessage("Could not open Google Drive sign-in: ${err.localizedMessage ?: "Unknown error"}")
            }
        }
    }

    BackHandler(enabled = showSystemHealthModal) {
        showSystemHealthModal = false
    }

    if (!settings.onboardingCompleted || showSystemHealthModal) {
        OnboardingScreen(
            health = systemHealth,
            signalPath = signalPath,
            isModalRevisit = showSystemHealthModal,
            onRefreshHealth = { viewModel.refreshSystemHealth() },
            onPickLocalFolder = { folderPickerLauncher.launch(null) },
            onComplete = {
                viewModel.completeOnboarding()
                showSystemHealthModal = false
            }
        )
        return
    }

    val hasMiniPlayer = playback.currentTrack != null
    val contentBottomPadding = if (hasMiniPlayer) 92.dp else 20.dp

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.navigationBarsPadding()
                )
            },
            bottomBar = {
                if (!useNavigationRail) {
                    Column(modifier = Modifier.navigationBarsPadding()) {
                        if (hasMiniPlayer) {
                            MiniPlayerBar(
                                playback = playback,
                                onExpand = { showNowPlaying = true },
                                onTogglePlayPause = { viewModel.togglePlayPause() },
                                onSkipNext = { viewModel.skipNext() }
                            )
                        }
                        HorizontalDivider(color = ext.hairlineBorder)
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            windowInsets = WindowInsets(0, 0, 0, 0)
                        ) {
                            PureBitDestination.entries.forEach { dest ->
                                val selected = activeTab == dest
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { activeTab = dest },
                                    modifier = Modifier.testTag("nav_${dest.route}"),
                                    icon = {
                                        if (dest == PureBitDestination.DOWNLOADS && activeDownloadCount > 0) {
                                            BadgedBox(
                                                badge = {
                                                    Badge { Text(activeDownloadCount.toString()) }
                                                }
                                            ) {
                                                Icon(
                                                    imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                                    contentDescription = stringResource(dest.labelRes)
                                                )
                                            }
                                        } else {
                                            Icon(
                                                imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                                contentDescription = stringResource(dest.labelRes)
                                            )
                                        }
                                    },
                                    label = {
                                        Text(
                                            text = stringResource(dest.labelRes),
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .statusBarsPadding()
            ) {
                if (useNavigationRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.navigationBarsPadding()
                    ) {
                        PureBitDestination.entries.forEach { dest ->
                            val selected = activeTab == dest
                            NavigationRailItem(
                                selected = selected,
                                onClick = { activeTab = dest },
                                modifier = Modifier.testTag("rail_${dest.route}"),
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.labelRes)
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) }
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Box(modifier = Modifier.weight(1f)) {
                        when (activeTab) {
                            PureBitDestination.LIBRARY -> LibraryScreen(
                                viewModel = viewModel,
                                workspaceMode = settings.workspaceMode,
                                allTracks = allTracks,
                                albums = albums,
                                artists = artists,
                                playlists = playlists,
                                vaultSignatures = vaultSignatures,
                                resolvedVaultTracks = resolvedVaultTracks,
                                vaultAlbums = vaultAlbums,
                                vaultArtists = vaultArtists,
                                vaultPlaylists = vaultPlaylists,
                                vaultSummary = vaultSummary,
                                currentTrackId = playback.currentTrack?.track?.id,
                                signalPath = signalPath,
                                scanProgress = scanProgress,
                                onWorkspaceModeChange = { viewModel.setWorkspaceMode(it) },
                                onOpenSources = { activeTab = PureBitDestination.SOURCES },
                                onOpenSignalPath = { showSignalPathSheet = true },
                                onOpenVaultReview = { showVaultReviewSheet = true },
                                bottomContentPadding = contentBottomPadding
                            )

                            PureBitDestination.SOURCES -> SourcesScreen(
                                viewModel = viewModel,
                                sources = sources,
                                scanProgress = scanProgress,
                                webDavBrowser = webDavBrowser,
                                vaultStats = vaultStats,
                                vaultBackupUi = vaultBackupUi,
                                googleDriveUi = googleDriveUi,
                                lastVaultBackupAt = settings.lastVaultBackupAt,
                                lastVaultBackupLabel = settings.lastVaultBackupLabel,
                                onPickLocalFolder = { folderPickerLauncher.launch(null) },
                                onExportVaultFile = launchVaultExport,
                                onRestoreVaultFile = launchVaultRestore,
                                bottomContentPadding = contentBottomPadding
                            )

                            PureBitDestination.DOWNLOADS -> DownloadsScreen(
                                viewModel = viewModel,
                                downloads = downloads,
                                offlineStorageBytes = offlineStorageBytes,
                                bottomContentPadding = contentBottomPadding
                            )

                            PureBitDestination.SETTINGS -> SettingsScreen(
                                viewModel = viewModel,
                                settings = settings,
                                signalPath = signalPath,
                                health = systemHealth,
                                totalTracks = allTracks.size,
                                vaultStats = vaultStats,
                                vaultSummary = vaultSummary,
                                vaultBackupUi = vaultBackupUi,
                                googleDriveUi = googleDriveUi,
                                crashReportCount = crashReports.size,
                                onOpenSystemHealth = { showSystemHealthModal = true },
                                onOpenSignalPath = { showSignalPathSheet = true },
                                onOpenDiagnostics = {
                                    viewModel.refreshCrashReports()
                                    showDiagnosticsSheet = true
                                },
                                onOpenVaultReview = { showVaultReviewSheet = true },
                                onExportVaultFile = launchVaultExport,
                                onRestoreVaultFile = launchVaultRestore,
                                bottomContentPadding = contentBottomPadding
                            )
                        }
                    }

                    if (useNavigationRail && hasMiniPlayer) {
                        MiniPlayerBar(
                            playback = playback,
                            onExpand = { showNowPlaying = true },
                            onTogglePlayPause = { viewModel.togglePlayPause() },
                            onSkipNext = { viewModel.skipNext() },
                            modifier = Modifier.navigationBarsPadding()
                        )
                    }
                }
            }
        }

        // Expandable Editorial Full Now Playing Overlay
        AnimatedVisibility(
            visible = showNowPlaying && playback.currentTrack != null,
            enter = slideInVertically(initialOffsetY = { it }),
            exit = slideOutVertically(targetOffsetY = { it })
        ) {
            val activeTrackEntity = playback.currentTrack?.track
            val matchedVaultTrack = remember(activeTrackEntity?.id, resolvedVaultTracks) {
                activeTrackEntity?.let { viewModel.findVaultTrackFor(it, resolvedVaultTracks) }
            }
            val isInVault = matchedVaultTrack != null ||
                (activeTrackEntity != null && viewModel.isTrackInVault(activeTrackEntity, vaultSignatures))
            val isActiveFavorite = if (matchedVaultTrack != null) {
                matchedVaultTrack.isFavorite
            } else {
                activeTrackEntity?.isFavorite == true
            }
            FullNowPlayingOverlay(
                playback = playback,
                signalPath = signalPath,
                lyricsState = lyricsState,
                isInVault = isInVault,
                isActiveFavorite = isActiveFavorite,
                onCollapse = { showNowPlaying = false },
                onTogglePlayPause = { viewModel.togglePlayPause() },
                onSkipNext = { viewModel.skipNext() },
                onSkipPrevious = { viewModel.skipPrevious() },
                onSeekTo = { viewModel.seekTo(it) },
                onToggleShuffle = { viewModel.toggleShuffle() },
                onCycleRepeat = { viewModel.cycleRepeatMode() },
                onSaveToVault = {
                    activeTrackEntity?.let { viewModel.toggleTrackInVault(it) }
                },
                onManageVaultPlaylists = {
                    val vt = matchedVaultTrack
                    if (vt != null) {
                        viewModel.openVaultTrackManager(vt)
                    } else if (activeTrackEntity != null) {
                        viewModel.toggleTrackInVault(activeTrackEntity)
                    }
                },
                onRemoveFromVault = {
                    val vt = matchedVaultTrack
                    if (vt != null) {
                        viewModel.requestSafeRemoveVaultTrack(vt)
                    } else if (activeTrackEntity != null) {
                        viewModel.toggleTrackInVault(activeTrackEntity)
                    }
                },
                onToggleFavorite = {
                    activeTrackEntity?.let { track ->
                        viewModel.toggleNowPlayingFavorite(track, matchedVaultTrack)
                    }
                },
                onAddToLibraryPlaylist = {
                    activeTrackEntity?.let { nowPlayingTrackForLibraryPlaylist = it }
                },
                onDownloadClick = {
                    activeTrackEntity?.let { viewModel.enqueueDownload(it) }
                },
                onAttachLyrics = {
                    if (activeTrackEntity != null) {
                        trackForLyricsAttachment = activeTrackEntity
                        attachLyricsLauncher.launch(arrayOf("*/*"))
                    }
                },
                onClearAttachedLyrics = {
                    activeTrackEntity?.let { viewModel.clearAttachedLyricsForTrack(it) }
                },
                onExpandFullScreenLyrics = {
                    showFullScreenLyrics = true
                },
                onOpenSignalPath = { showSignalPathSheet = true },
                onOpenQueue = { showQueueSheet = true },
                onDismissError = { viewModel.clearPlaybackError() }
            )
        }

        // Stage 2: Immersive Full-Screen Cinema Lyrics Overlay
        LaunchedEffect(showNowPlaying, playback.currentTrack == null) {
            if (!showNowPlaying || playback.currentTrack == null) {
                showFullScreenLyrics = false
            }
        }

        AnimatedVisibility(
            visible = showNowPlaying && showFullScreenLyrics && playback.currentTrack != null,
            enter = fadeIn(tween(240)) + scaleIn(initialScale = 0.96f, animationSpec = tween(260)),
            exit = fadeOut(tween(180)) + scaleOut(targetScale = 0.97f, animationSpec = tween(180))
        ) {
            val activeTrackEntity = playback.currentTrack?.track
            FullScreenLyricsOverlay(
                playback = playback,
                lyricsState = lyricsState,
                onCollapse = { showFullScreenLyrics = false },
                onTogglePlayPause = { viewModel.togglePlayPause() },
                onSkipNext = { viewModel.skipNext() },
                onSkipPrevious = { viewModel.skipPrevious() },
                onSeekTo = { viewModel.seekTo(it) },
                onAttachLyrics = {
                    if (activeTrackEntity != null) {
                        trackForLyricsAttachment = activeTrackEntity
                        attachLyricsLauncher.launch(arrayOf("*/*"))
                    }
                }
            )
        }

        if (showSignalPathSheet) {
            SignalPathBottomSheet(
                signalPath = signalPath,
                onDismiss = { showSignalPathSheet = false }
            )
        }

        if (showQueueSheet) {
            QueueBottomSheet(
                playback = playback,
                onSelectIndex = { viewModel.jumpToQueueIndex(it) },
                onDismiss = { showQueueSheet = false }
            )
        }

        if (showDiagnosticsSheet) {
            DiagnosticsSheet(
                reports = crashReports,
                onInspectReport = { fileName ->
                    viewModel.loadCrashReport(fileName) { loaded ->
                        if (loaded != null) {
                            inspectedCrashReport = loaded
                        } else {
                            viewModel.showMessage("Unable to open diagnostic report")
                        }
                    }
                },
                onDeleteReport = { fileName ->
                    viewModel.deleteCrashReport(fileName)
                },
                onCreateAndEmailSnapshot = {
                    viewModel.createManualDiagnosticSnapshot { snapshot ->
                        if (snapshot != null) {
                            val opened = CrashReportSharer.sendToDeveloperEmail(context, snapshot)
                            if (!opened) {
                                viewModel.showMessage("No email app found — report saved in Diagnostics")
                            }
                        } else {
                            viewModel.showMessage("Could not capture diagnostic snapshot")
                        }
                    }
                },
                onClearAll = { viewModel.clearAllCrashReports() },
                onDismiss = { showDiagnosticsSheet = false }
            )
        }

        if (showVaultReviewSheet) {
            VaultReviewSheet(
                resolvedTracks = resolvedVaultTracks,
                summary = vaultSummary,
                allLocalTracks = allTracks,
                onReconcileNow = { viewModel.reconcileVaultNow(showFeedback = true) },
                onApproveCandidate = { vaultTrackId, title ->
                    viewModel.approveVaultCandidate(vaultTrackId, title)
                },
                onApproveAllCandidates = { viewModel.approveAllVaultCandidates() },
                onRejectCandidate = { vaultTrackId, title ->
                    viewModel.rejectVaultCandidate(vaultTrackId, title)
                },
                onPinManualLink = { vaultTrackId, vaultTitle, localTrack ->
                    viewModel.pinVaultManualLink(vaultTrackId, vaultTitle, localTrack)
                },
                onClearManualPin = { vaultTrackId, title ->
                    viewModel.clearVaultManualPin(vaultTrackId, title)
                },
                onDismiss = { showVaultReviewSheet = false }
            )
        }

        if (googleDriveUi.isSnapshotsSheetOpen) {
            GoogleDriveSnapshotsSheet(
                driveUi = googleDriveUi,
                onRefresh = { viewModel.refreshGoogleDriveSnapshots() },
                onBackupNow = { viewModel.backupVaultToGoogleDrive() },
                onRestoreSnapshot = { snapshot -> viewModel.restoreVaultFromGoogleDrive(snapshot) },
                onDeleteSnapshot = { snapshot -> viewModel.deleteGoogleDriveSnapshot(snapshot) },
                onDismiss = { viewModel.closeGoogleDriveSnapshots() }
            )
        }

        val pendingRestore = vaultBackupUi.pendingRestorePreview
        if (pendingRestore != null) {
            ConfirmVaultRestoreDialog(
                staged = pendingRestore,
                onConfirm = { viewModel.confirmPendingVaultRestore() },
                onDismiss = { viewModel.cancelPendingVaultRestore() }
            )
        }

        val restoreSummary = vaultBackupUi.lastRestoreResult
        if (restoreSummary != null) {
            VaultRestoreCompleteDialog(
                result = restoreSummary,
                onSwitchToVaultMode = {
                    viewModel.dismissVaultRestoreResult()
                    viewModel.setWorkspaceMode(LibraryWorkspaceMode.VAULT_ONLY)
                    activeTab = PureBitDestination.LIBRARY
                },
                onOpenReviewSheet = {
                    viewModel.dismissVaultRestoreResult()
                    showVaultReviewSheet = true
                },
                onDismiss = { viewModel.dismissVaultRestoreResult() }
            )
        }

        val managedVaultTrack = vaultTrackManageState
        if (managedVaultTrack != null) {
            VaultTrackManageDialog(
                state = managedVaultTrack,
                allVaultPlaylists = vaultPlaylists,
                onTogglePlaylist = { playlistId, playlistName ->
                    viewModel.toggleManagedVaultTrackPlaylist(playlistId, playlistName)
                },
                onCreatePlaylistAndAdd = { name ->
                    viewModel.createVaultPlaylistAndAddManagedTrack(name)
                },
                onConfirmRemove = { viewModel.confirmRemoveManagedVaultTrack() },
                onDismiss = { viewModel.dismissVaultTrackManage() }
            )
        }

        val trackForLibPlaylist = nowPlayingTrackForLibraryPlaylist
        if (trackForLibPlaylist != null) {
            NowPlayingLibraryPlaylistSheet(
                track = trackForLibPlaylist,
                playlists = playlists,
                onSelectPlaylist = { playlistId, playlistName ->
                    viewModel.addTrackToPlaylist(playlistId, playlistName, trackForLibPlaylist)
                },
                onCreatePlaylistAndAdd = { name ->
                    viewModel.createLibraryPlaylistAndAddTrack(name, trackForLibPlaylist)
                },
                onDismiss = { nowPlayingTrackForLibraryPlaylist = null }
            )
        }

        val favoriteToRemove = pendingFavoriteRemoval
        if (favoriteToRemove != null) {
            ConfirmRemoveFavoriteDialog(
                pending = favoriteToRemove,
                onConfirm = { viewModel.confirmRemoveFavorite() },
                onDismiss = { viewModel.dismissRemoveFavorite() }
            )
        }

        // Automatic Post-Crash Recovery Prompt (shown once after an unexpected stop)
        val pendingCrash = pendingCrashReport
        if (pendingCrash != null && inspectedCrashReport == null) {
            CrashRecoveryDialog(
                report = pendingCrash,
                onEmailDeveloper = {
                    val launched = CrashReportSharer.sendToDeveloperEmail(context, pendingCrash)
                    viewModel.dismissPendingCrashPrompt()
                    if (!launched) {
                        viewModel.showMessage("No email app found — log copied & saved in Diagnostics")
                        CrashReportSharer.copyReportToClipboard(context, pendingCrash)
                    }
                },
                onCopyLog = {
                    if (CrashReportSharer.copyReportToClipboard(context, pendingCrash)) {
                        viewModel.showMessage("Full crash log copied to clipboard")
                    }
                    viewModel.dismissPendingCrashPrompt()
                },
                onInspectTrace = {
                    inspectedCrashReport = pendingCrash
                    viewModel.dismissPendingCrashPrompt()
                },
                onDismiss = { viewModel.dismissPendingCrashPrompt() }
            )
        }

        val activeInspected = inspectedCrashReport
        if (activeInspected != null) {
            CrashReportViewerDialog(
                report = activeInspected,
                onEmailDeveloper = {
                    val launched = CrashReportSharer.sendToDeveloperEmail(context, activeInspected)
                    if (!launched) {
                        viewModel.showMessage("No email app found — try Copy Full Log or Share")
                    }
                },
                onCopyLog = {
                    if (CrashReportSharer.copyReportToClipboard(context, activeInspected)) {
                        viewModel.showMessage("Full diagnostic log copied to clipboard")
                    }
                },
                onShareFile = {
                    if (!CrashReportSharer.shareReportFile(context, activeInspected)) {
                        viewModel.showMessage("Unable to open share sheet")
                    }
                },
                onDelete = {
                    viewModel.deleteCrashReport(activeInspected.summary.fileName)
                    inspectedCrashReport = null
                },
                onDismiss = { inspectedCrashReport = null }
            )
        }
    }
}
