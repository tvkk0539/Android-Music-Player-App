package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.audio.PlaybackUiState
import com.example.audio.SignalPathState
import com.example.audio.r128.ReplayGainAlbumPassMode
import com.example.data.local.AlbumSummary
import com.example.data.local.ArtistSummary
import com.example.data.local.MediaSourceEntity
import com.example.data.local.PlaybackHistoryItem
import com.example.data.local.PlaylistWithCount
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import com.example.data.prefs.LibraryWorkspaceMode
import com.example.data.vault.VaultHistoryEntryWithTrack
import com.example.data.vault.VaultPlaylistWithCount
import com.example.data.vault.VaultReconciliationSummary
import com.example.data.vault.VaultResolvedAlbum
import com.example.data.vault.VaultResolvedArtist
import com.example.data.vault.VaultResolvedTrack
import com.example.source.ScanProgress
import com.example.ui.LyricsUiState
import com.example.ui.PureBitViewModel
import com.example.ui.components.AlbumArtwork
import com.example.ui.components.AlbumEditionPill
import com.example.ui.components.AudioSpecBadge
import com.example.ui.components.SignalPathPill
import com.example.ui.components.TrackListItem
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle

private enum class LibraryTab(val label: String) {
    TRACKS("Tracks"),
    ALBUMS("Albums"),
    ARTISTS("Artists"),
    PLAYLISTS("Playlists"),
    FAVORITES("Favorites"),
    HISTORY("History")
}

private enum class QualityFilter(val label: String) {
    ALL("All"),
    HI_RES("Hi-Res 24-bit"),
    LOSSLESS("Lossless"),
    LOCAL("Local"),
    CLOUD("Cloud"),
    OFFLINE("Offline Ready")
}

private sealed interface LibraryDrilldown {
    data class Album(val summary: AlbumSummary) : LibraryDrilldown
    data class Artist(val summary: ArtistSummary) : LibraryDrilldown
    data class Playlist(val item: PlaylistWithCount) : LibraryDrilldown
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    viewModel: PureBitViewModel,
    workspaceMode: LibraryWorkspaceMode,
    sources: List<MediaSourceEntity> = emptyList(),
    allTracks: List<TrackWithDownload>,
    albums: List<AlbumSummary>,
    artists: List<ArtistSummary>,
    playlists: List<PlaylistWithCount>,
    historyItems: List<PlaybackHistoryItem> = emptyList(),
    vaultSignatures: Set<String>,
    resolvedVaultTracks: List<VaultResolvedTrack>,
    vaultAlbums: List<VaultResolvedAlbum>,
    vaultArtists: List<VaultResolvedArtist>,
    vaultPlaylists: List<VaultPlaylistWithCount>,
    vaultHistoryItems: List<VaultHistoryEntryWithTrack> = emptyList(),
    vaultSummary: VaultReconciliationSummary,
    currentTrackId: String?,
    signalPath: SignalPathState,
    scanProgress: ScanProgress,
    onWorkspaceModeChange: (LibraryWorkspaceMode) -> Unit,
    onOpenSources: () -> Unit,
    onOpenSignalPath: () -> Unit,
    onOpenVaultReview: () -> Unit,
    bottomContentPadding: androidx.compose.ui.unit.Dp
) {
    val ext = LocalPureBitColors.current
    var selectedTab by remember { mutableStateOf(LibraryTab.TRACKS) }
    var activeFilter by remember { mutableStateOf(QualityFilter.ALL) }
    var activeSourceFilter by remember { mutableStateOf<LibrarySourceFilter>(LibrarySourceFilter.AllSources) }
    var searchQuery by remember { mutableStateOf("") }
    var drilldown by remember { mutableStateOf<LibraryDrilldown?>(null) }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var trackForPlaylistPicker by remember { mutableStateOf<TrackEntity?>(null) }
    var trackForDetailsSheet by remember { mutableStateOf<TrackWithDownload?>(null) }

    val sourceFilterOptions = remember(sources) { buildLibrarySourceFilterOptions(sources) }
    LaunchedEffect(sourceFilterOptions) {
        if (!isSourceFilterStillValid(activeSourceFilter, sourceFilterOptions)) {
            activeSourceFilter = LibrarySourceFilter.AllSources
        }
    }

    BackHandler(enabled = drilldown != null) {
        drilldown = null
    }

    val sourceScopedTracks = remember(allTracks, activeSourceFilter) {
        filterTracksBySource(allTracks, activeSourceFilter)
    }

    val scopedAlbums = remember(albums, sourceScopedTracks, activeSourceFilter) {
        if (activeSourceFilter == LibrarySourceFilter.AllSources) {
            albums
        } else {
            deriveAlbumsFromTracks(sourceScopedTracks)
        }
    }

    val scopedArtists = remember(artists, sourceScopedTracks, activeSourceFilter) {
        if (activeSourceFilter == LibrarySourceFilter.AllSources) {
            artists
        } else {
            deriveArtistsFromTracks(sourceScopedTracks)
        }
    }

    val filteredTracks = remember(sourceScopedTracks, activeFilter, searchQuery, selectedTab) {
        sourceScopedTracks.filter { item ->
            val t = item.track
            val tabMatches = if (selectedTab == LibraryTab.FAVORITES) t.isFavorite else true
            val filterMatches = when (activeFilter) {
                QualityFilter.ALL -> true
                QualityFilter.HI_RES -> t.isHiRes
                QualityFilter.LOSSLESS -> t.isLossless
                QualityFilter.LOCAL -> t.sourceType == TrackOrigin.LOCAL
                QualityFilter.CLOUD -> t.sourceType == TrackOrigin.CLOUD
                QualityFilter.OFFLINE -> item.isOfflineReady
            }
            val queryMatches = searchQuery.isBlank() ||
                t.title.contains(searchQuery, ignoreCase = true) ||
                t.artist.contains(searchQuery, ignoreCase = true) ||
                t.album.contains(searchQuery, ignoreCase = true) ||
                t.codec.contains(searchQuery, ignoreCase = true)
            tabMatches && filterMatches && queryMatches
        }
    }

    val filteredHistory = remember(historyItems, activeSourceFilter, searchQuery) {
        filterLibraryHistory(historyItems, activeSourceFilter, searchQuery)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Editorial Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = if (workspaceMode == LibraryWorkspaceMode.VAULT_ONLY) {
                        "LIFETIME CURATION · ZERO PATHS"
                    } else {
                        "PUREBIT CATALOG"
                    },
                    style = MonoSpecStyle,
                    color = ext.hiResGold
                )
                Text(
                    text = if (workspaceMode == LibraryWorkspaceMode.VAULT_ONLY) "My Vault" else "Library",
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
            SignalPathPill(signalPath = signalPath, onClick = onOpenSignalPath)
        }

        // Crisp Segmented Workspace Switcher (All Library ↔ My Vault)
        WorkspaceModeSwitcher(
            activeMode = workspaceMode,
            allLibraryCount = allTracks.size,
            vaultCount = vaultSummary.totalVaultTracks,
            onSelectMode = { mode ->
                drilldown = null
                onWorkspaceModeChange(mode)
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp)
        )

        if (workspaceMode == LibraryWorkspaceMode.VAULT_ONLY) {
            VaultWorkspaceView(
                viewModel = viewModel,
                resolvedTracks = resolvedVaultTracks,
                vaultAlbums = vaultAlbums,
                vaultArtists = vaultArtists,
                vaultPlaylists = vaultPlaylists,
                vaultHistoryItems = vaultHistoryItems,
                summary = vaultSummary,
                allLocalTracks = allTracks,
                sources = sources,
                currentTrackId = currentTrackId,
                signalPath = signalPath,
                onSwitchToAllLibrary = { onWorkspaceModeChange(LibraryWorkspaceMode.ALL_LIBRARY) },
                onOpenVaultReview = onOpenVaultReview,
                onOpenSignalPath = onOpenSignalPath,
                bottomContentPadding = bottomContentPadding
            )
            return
        }

        if (vaultSummary.reviewNeededCount > 0) {
            Surface(
                onClick = onOpenVaultReview,
                color = ext.hiResGoldContainer,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, ext.hiResGold.copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp)
                    .testTag("library_vault_review_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "${vaultSummary.reviewNeededCount} Vault match${if (vaultSummary.reviewNeededCount == 1) "" else "es"} ready to review",
                        style = MaterialTheme.typography.labelLarge,
                        color = ext.hiResGold
                    )
                    Text(
                        text = "REVIEW →",
                        style = MonoSpecStyle,
                        color = ext.hiResGold
                    )
                }
            }
        }

        if (scanProgress.isScanning) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "Indexing ${scanProgress.sourceName} · ${scanProgress.scannedFiles} files",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (scanProgress.currentFileName.isNotBlank()) {
                        Text(
                            text = scanProgress.currentFileName,
                            style = MonoSpecStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        val currentDrill = drilldown
        if (currentDrill != null) {
            DrilldownView(
                drilldown = currentDrill,
                viewModel = viewModel,
                allTracks = sourceScopedTracks,
                vaultSignatures = vaultSignatures,
                currentTrackId = currentTrackId,
                bottomContentPadding = bottomContentPadding,
                onBack = { drilldown = null },
                onAddToPlaylist = { trackForPlaylistPicker = it }
            )
        } else {
            // Search field
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search tracks, albums, artists, FLAC...") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotBlank()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag("library_search_input")
            )

            // 1-Tap Source Filter Strip (appears when cloud/OpenSubsonic or multiple sources exist)
            if (sourceFilterOptions.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("library_source_filter_row")
                ) {
                    items(
                        items = sourceFilterOptions,
                        key = { option ->
                            when (option) {
                                LibrarySourceFilter.AllSources -> "all"
                                LibrarySourceFilter.LocalOnly -> "local"
                                is LibrarySourceFilter.SpecificSource -> option.sourceId
                            }
                        }
                    ) { option ->
                        val isSelected = activeSourceFilter == option
                        val isOpenSubsonicOption = option is LibrarySourceFilter.SpecificSource &&
                            option.sourceType == SourceType.OPENSUBSONIC
                        val label = when (option) {
                            LibrarySourceFilter.AllSources -> stringResource(R.string.library_source_all)
                            LibrarySourceFilter.LocalOnly -> stringResource(R.string.library_source_local)
                            is LibrarySourceFilter.SpecificSource -> option.label
                        }
                        val icon = when (option) {
                            LibrarySourceFilter.AllSources -> Icons.Outlined.LibraryMusic
                            LibrarySourceFilter.LocalOnly -> Icons.Outlined.Folder
                            is LibrarySourceFilter.SpecificSource -> when (option.sourceType) {
                                SourceType.OPENSUBSONIC -> Icons.Outlined.Dns
                                SourceType.LOCAL_FOLDER -> Icons.Outlined.Folder
                                else -> Icons.Outlined.CloudQueue
                            }
                        }
                        val chipTag = when (option) {
                            LibrarySourceFilter.AllSources -> "source_filter_all"
                            LibrarySourceFilter.LocalOnly -> "source_filter_local"
                            is LibrarySourceFilter.SpecificSource -> "source_filter_${option.sourceId}"
                        }
                        FilterChip(
                            selected = isSelected,
                            onClick = { activeSourceFilter = option },
                            leadingIcon = {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = if (isOpenSubsonicOption) {
                                    ext.hiResGoldContainer
                                } else {
                                    MaterialTheme.colorScheme.primaryContainer
                                },
                                selectedLabelColor = if (isOpenSubsonicOption) {
                                    ext.hiResGold
                                } else {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                },
                                selectedLeadingIconColor = if (isOpenSubsonicOption) {
                                    ext.hiResGold
                                } else {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                }
                            ),
                            modifier = Modifier.testTag(chipTag)
                        )
                    }
                }
            }

            // Segmented Tabs
            ScrollableTabRow(
                selectedTabIndex = selectedTab.ordinal,
                containerColor = MaterialTheme.colorScheme.background,
                edgePadding = 16.dp,
                divider = { HorizontalDivider(color = ext.hairlineBorder) }
            ) {
                LibraryTab.entries.forEach { tab ->
                    Tab(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        modifier = Modifier.testTag("library_tab_${tab.name.lowercase()}"),
                        text = {
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (selectedTab == tab) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    )
                }
            }

            if (selectedTab == LibraryTab.TRACKS || selectedTab == LibraryTab.FAVORITES) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(QualityFilter.entries) { filter ->
                        FilterChip(
                            selected = activeFilter == filter,
                            onClick = { activeFilter = filter },
                            label = { Text(filter.label, style = MaterialTheme.typography.labelMedium) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = if (filter == QualityFilter.HI_RES) {
                                    ext.hiResGoldContainer
                                } else {
                                    MaterialTheme.colorScheme.primaryContainer
                                },
                                selectedLabelColor = if (filter == QualityFilter.HI_RES) {
                                    ext.hiResGold
                                } else {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                }
                            ),
                            modifier = Modifier.testTag("filter_${filter.name.lowercase()}")
                        )
                    }
                }
            }

            // Tab Content
            when (selectedTab) {
                LibraryTab.TRACKS, LibraryTab.FAVORITES -> {
                    if (filteredTracks.isEmpty()) {
                        LibraryEmptyState(
                            title = if (allTracks.isEmpty()) "Your Audiophile Catalog Is Ready" else "No Matching Tracks",
                            subtitle = if (allTracks.isEmpty()) {
                                "Link a local lossless folder, connect an OpenSubsonic or WebDAV server, or add a direct HTTPS FLAC stream from Sources."
                            } else {
                                "Adjust your source filter, quality filter, or search query to reveal more recordings."
                            },
                            showAddSourcesButton = allTracks.isEmpty(),
                            onOpenSources = onOpenSources
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(bottom = bottomContentPadding)
                        ) {
                            item {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${filteredTracks.size} RECORDING${if (filteredTracks.size == 1) "" else "S"}",
                                        style = MonoSpecStyle,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    TextButton(
                                        onClick = { viewModel.playQueue(filteredTracks, 0) },
                                        modifier = Modifier.testTag("play_all_tracks_btn")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.PlayArrow,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Play All")
                                    }
                                }
                            }
                            itemsIndexed(filteredTracks, key = { _, it -> it.track.id }) { index, item ->
                                TrackListItem(
                                    item = item,
                                    isCurrentlyPlaying = item.track.id == currentTrackId,
                                    isInVault = viewModel.isTrackInVault(item.track, vaultSignatures),
                                    onPlayClick = { viewModel.playQueue(filteredTracks, index) },
                                    onFavoriteClick = { viewModel.toggleFavorite(item.track) },
                                    onToggleVaultClick = { viewModel.toggleTrackInVault(item.track) },
                                    onDownloadClick = { viewModel.enqueueDownload(item.track) },
                                    onAddToPlaylistClick = { trackForPlaylistPicker = item.track },
                                    onAnalyzeReplayGainClick = { viewModel.analyzeTrackReplayGain(item) },
                                    onDeleteTrackClick = { viewModel.deleteTrack(item.track) }
                                )
                                HorizontalDivider(
                                    color = ext.hairlineBorder.copy(alpha = 0.5f),
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                            }
                        }
                    }
                }

                LibraryTab.ALBUMS -> {
                    val filteredAlbums = remember(scopedAlbums, searchQuery) {
                        if (searchQuery.isBlank()) scopedAlbums
                        else scopedAlbums.filter {
                            it.album.contains(searchQuery, true) || it.artist.contains(searchQuery, true)
                        }
                    }
                    if (filteredAlbums.isEmpty()) {
                        LibraryEmptyState(
                            title = if (allTracks.isEmpty()) "No Albums Indexed Yet" else "No Matching Albums",
                            subtitle = if (allTracks.isEmpty()) {
                                "Add a local folder or connect an OpenSubsonic / WebDAV server to browse your collection by album cover."
                            } else {
                                "Switch your source filter or clear your search to view more albums."
                            },
                            showAddSourcesButton = allTracks.isEmpty(),
                            onOpenSources = onOpenSources
                        )
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 164.dp),
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 14.dp,
                                bottom = bottomContentPadding
                            ),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            items(filteredAlbums, key = { "${it.album}_${it.artist}" }) { album ->
                                val parsedEdition = remember(album.album) {
                                    AlbumEditionBadgeParser.parse(album.album)
                                }
                                Surface(
                                    onClick = { drilldown = LibraryDrilldown.Album(album) },
                                    color = MaterialTheme.colorScheme.surface,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, ext.hairlineBorder),
                                    modifier = Modifier.testTag("album_card_${album.album}")
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        var albumMenuExpanded by remember { mutableStateOf(false) }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .aspectRatio(1f)
                                        ) {
                                            AlbumArtwork(
                                                artworkPath = album.artworkPath,
                                                modifier = Modifier.fillMaxSize(),
                                                cornerRadius = 6.dp
                                            )
                                            Box(modifier = Modifier.align(Alignment.TopEnd)) {
                                                IconButton(
                                                    onClick = { albumMenuExpanded = true },
                                                    modifier = Modifier.testTag("album_card_more_${album.album}")
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(28.dp)
                                                            .background(
                                                                color = Color.Black.copy(alpha = 0.56f),
                                                                shape = CircleShape
                                                            ),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Filled.MoreVert,
                                                            contentDescription = stringResource(R.string.cd_album_more_options),
                                                            tint = Color.White,
                                                            modifier = Modifier.size(16.dp)
                                                        )
                                                    }
                                                }
                                                DropdownMenu(
                                                    expanded = albumMenuExpanded,
                                                    onDismissRequest = { albumMenuExpanded = false },
                                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                                ) {
                                                    DropdownMenuItem(
                                                        text = {
                                                            Column {
                                                                Text(stringResource(R.string.rg_analyze_album_action))
                                                                Text(
                                                                    text = "Prioritizes untagged offline tracks",
                                                                    style = MaterialTheme.typography.bodySmall,
                                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                                )
                                                            }
                                                        },
                                                        leadingIcon = {
                                                            Icon(
                                                                imageVector = Icons.Outlined.GraphicEq,
                                                                contentDescription = null,
                                                                tint = ext.hiResGold
                                                            )
                                                        },
                                                        onClick = {
                                                            albumMenuExpanded = false
                                                            viewModel.analyzeAlbumReplayGain(
                                                                albumName = album.album,
                                                                mode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED
                                                            )
                                                        }
                                                    )
                                                    DropdownMenuItem(
                                                        text = {
                                                            Column {
                                                                Text(stringResource(R.string.rg_recalculate_album_action))
                                                                Text(
                                                                    text = "Re-analyzes all offline tracks",
                                                                    style = MaterialTheme.typography.bodySmall,
                                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                                )
                                                            }
                                                        },
                                                        leadingIcon = {
                                                            Icon(
                                                                imageVector = Icons.Outlined.GraphicEq,
                                                                contentDescription = null,
                                                                tint = MaterialTheme.colorScheme.primary
                                                            )
                                                        },
                                                        onClick = {
                                                            albumMenuExpanded = false
                                                            viewModel.analyzeAlbumReplayGain(
                                                                albumName = album.album,
                                                                mode = ReplayGainAlbumPassMode.FULL_ALBUM_RECALCULATE
                                                            )
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(10.dp))
                                        Text(
                                            text = parsedEdition.baseTitle,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = album.artist,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (parsedEdition.hasEditionTag) {
                                            Spacer(modifier = Modifier.height(5.dp))
                                            AlbumEditionPill(
                                                edition = parsedEdition,
                                                isHiRes = album.isHiRes,
                                                modifier = Modifier.testTag("album_edition_pill_${album.album}")
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Row(
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            AudioSpecBadge(
                                                label = if (album.isHiRes) "HI-RES" else album.codec,
                                                isHiRes = album.isHiRes,
                                                isLossless = album.isLossless
                                            )
                                            Text(
                                                text = "${album.trackCount} trk",
                                                style = MonoSpecStyle,
                                                color = ext.mutedText
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                LibraryTab.ARTISTS -> {
                    val filteredArtists = remember(scopedArtists, searchQuery) {
                        if (searchQuery.isBlank()) scopedArtists
                        else scopedArtists.filter { it.artist.contains(searchQuery, true) }
                    }
                    if (filteredArtists.isEmpty()) {
                        LibraryEmptyState(
                            title = if (allTracks.isEmpty()) "No Artists Indexed" else "No Matching Artists",
                            subtitle = if (allTracks.isEmpty()) {
                                "Scan local folders or connect an OpenSubsonic / WebDAV server to organize by artist."
                            } else {
                                "Switch your source filter or clear your search to view more artists."
                            },
                            showAddSourcesButton = allTracks.isEmpty(),
                            onOpenSources = onOpenSources
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(top = 8.dp, bottom = bottomContentPadding)
                        ) {
                            items(filteredArtists, key = { it.artist }) { artist ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { drilldown = LibraryDrilldown.Artist(artist) }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, ext.hairlineBorder),
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Outlined.Person,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = artist.artist,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = "${artist.albumCount} album${if (artist.albumCount == 1) "" else "s"} · ${artist.trackCount} track${if (artist.trackCount == 1) "" else "s"}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                HorizontalDivider(
                                    color = ext.hairlineBorder.copy(alpha = 0.5f),
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                            }
                        }
                    }
                }

                LibraryTab.PLAYLISTS -> {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 12.dp,
                            bottom = bottomContentPadding
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item {
                            OutlinedButton(
                                onClick = { showCreatePlaylistDialog = true },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("create_playlist_btn"),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Create New Playlist")
                            }
                        }
                        if (playlists.isEmpty()) {
                            item {
                                Surface(
                                    color = MaterialTheme.colorScheme.surface,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, ext.hairlineBorder),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(24.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(34.dp)
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(
                                            text = "No playlists yet",
                                            style = MaterialTheme.typography.titleMedium
                                        )
                                        Text(
                                            text = "Curate lossless listening sessions mixing local and cloud tracks.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        } else {
                            items(playlists, key = { it.playlist.id }) { pwc ->
                                Surface(
                                    onClick = { drilldown = LibraryDrilldown.Playlist(pwc) },
                                    color = MaterialTheme.colorScheme.surface,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, ext.hairlineBorder),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("playlist_card_${pwc.playlist.id}")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                            contentDescription = null,
                                            tint = ext.hiResGold,
                                            modifier = Modifier.size(28.dp)
                                        )
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = pwc.playlist.name,
                                                style = MaterialTheme.typography.titleMedium,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Text(
                                                text = "${pwc.trackCount} track${if (pwc.trackCount == 1) "" else "s"}",
                                                style = MonoSpecStyle,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        IconButton(
                                            onClick = { viewModel.copyPlaylistToVault(pwc) },
                                            modifier = Modifier.testTag("save_playlist_vault_${pwc.playlist.id}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.BookmarkAdd,
                                                contentDescription = stringResource(R.string.cd_save_to_vault),
                                                tint = ext.hiResGold
                                            )
                                        }
                                        IconButton(
                                            onClick = { viewModel.deletePlaylist(pwc.playlist.id, pwc.playlist.name) }
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.DeleteOutline,
                                                contentDescription = "Delete playlist",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                LibraryTab.HISTORY -> {
                    LibraryHistoryTabContent(
                        allHistoryCount = historyItems.size,
                        filteredHistory = filteredHistory,
                        currentTrackId = currentTrackId,
                        vaultSignatures = vaultSignatures,
                        isTrackInVault = viewModel::isTrackInVault,
                        onPlayHistoryItem = { item ->
                            viewModel.playFromHistory(item.entry.historyKey, filteredHistory)
                        },
                        onToggleFavorite = viewModel::toggleFavorite,
                        onToggleVault = viewModel::toggleTrackInVault,
                        onAddToPlaylist = { trackForPlaylistPicker = it },
                        onDownload = viewModel::enqueueDownload,
                        onInspectDetails = { trackForDetailsSheet = it },
                        onRemoveHistoryEntry = viewModel::removeHistoryItem,
                        onClearAllHistory = viewModel::clearLibraryHistory,
                        bottomContentPadding = bottomContentPadding,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    if (showCreatePlaylistDialog) {
        var name by remember { mutableStateOf("") }
        var desc by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreatePlaylistDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("New Playlist", style = MaterialTheme.typography.headlineMedium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Playlist Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = desc,
                        onValueChange = { desc = it },
                        label = { Text("Notes (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = name.isNotBlank(),
                    onClick = {
                        viewModel.createPlaylist(name, desc)
                        showCreatePlaylistDialog = false
                    }
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreatePlaylistDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    val pendingTrack = trackForPlaylistPicker
    if (pendingTrack != null) {
        ModalBottomSheet(
            onDismissRequest = { trackForPlaylistPicker = null },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) {
                Text(
                    text = "Add to Playlist",
                    style = MaterialTheme.typography.headlineMedium
                )
                Text(
                    text = pendingTrack.title,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(14.dp))
                if (playlists.isEmpty()) {
                    Text(
                        text = "No playlists yet. Create one first.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = {
                            trackForPlaylistPicker = null
                            showCreatePlaylistDialog = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Create Playlist")
                    }
                } else {
                    playlists.forEach { pwc ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.addTrackToPlaylist(pwc.playlist.id, pwc.playlist.name, pendingTrack)
                                    trackForPlaylistPicker = null
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                contentDescription = null,
                                tint = ext.hiResGold
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = pwc.playlist.name,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${pwc.trackCount}",
                                style = MonoSpecStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        HorizontalDivider(color = ext.hairlineBorder)
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    val detailsTarget = trackForDetailsSheet
    if (detailsTarget != null) {
        val playbackSnapshot by viewModel.playbackState.collectAsState()
        val lyricsSnapshot by viewModel.lyricsState.collectAsState()
        val replayGainSnapshot by viewModel.replayGainAnalysisState.collectAsState()
        val settingsSnapshot by viewModel.settings.collectAsState()
        val isTargetCurrent = detailsTarget.track.id == currentTrackId
        val detailsSource = remember(detailsTarget.track.sourceId, sources) {
            sources.firstOrNull { it.id == detailsTarget.track.sourceId }
        }
        val matchedVaultTrack = remember(detailsTarget.track.id, resolvedVaultTracks) {
            viewModel.findVaultTrackFor(detailsTarget.track, resolvedVaultTracks)
        }
        TrackDetailsBottomSheet(
            current = detailsTarget,
            playback = if (isTargetCurrent) playbackSnapshot else PlaybackUiState(),
            signalPath = signalPath,
            lyricsState = if (isTargetCurrent) lyricsSnapshot else LyricsUiState(),
            isInVault = matchedVaultTrack != null || viewModel.isTrackInVault(detailsTarget.track, vaultSignatures),
            source = detailsSource,
            matchedVaultTrack = matchedVaultTrack,
            neonPriority = settingsSnapshot.replayGainNeonPriority,
            isAnalyzingReplayGain = replayGainSnapshot.isRunning,
            onAnalyzeReplayGain = if (detailsTarget.isOfflineReady) {
                { viewModel.analyzeTrackReplayGain(detailsTarget) }
            } else {
                null
            },
            onInspectSignalPath = {
                trackForDetailsSheet = null
                onOpenSignalPath()
            },
            onDismiss = { trackForDetailsSheet = null }
        )
    }
}

@Composable
private fun DrilldownView(
    drilldown: LibraryDrilldown,
    viewModel: PureBitViewModel,
    allTracks: List<TrackWithDownload>,
    vaultSignatures: Set<String>,
    currentTrackId: String?,
    bottomContentPadding: androidx.compose.ui.unit.Dp,
    onBack: () -> Unit,
    onAddToPlaylist: (TrackEntity) -> Unit
) {
    val ext = LocalPureBitColors.current
    val tracks: List<TrackWithDownload> = when (drilldown) {
        is LibraryDrilldown.Album -> remember(allTracks, drilldown.summary.album) {
            allTracks.filter { it.track.album.ifBlank { "Single / Unknown Album" } == drilldown.summary.album }
        }
        is LibraryDrilldown.Artist -> remember(allTracks, drilldown.summary.artist) {
            allTracks.filter { it.track.artist.ifBlank { "Unknown Artist" } == drilldown.summary.artist }
        }
        is LibraryDrilldown.Playlist -> {
            val flowTracks by viewModel.observePlaylistTracks(drilldown.item.playlist.id)
                .collectAsState(initial = emptyList())
            flowTracks
        }
    }

    val parsedAlbumEdition = remember(drilldown) {
        if (drilldown is LibraryDrilldown.Album) {
            AlbumEditionBadgeParser.parse(drilldown.summary.album)
        } else {
            null
        }
    }
    val headerTitle = when (drilldown) {
        is LibraryDrilldown.Album -> parsedAlbumEdition?.baseTitle ?: drilldown.summary.album
        is LibraryDrilldown.Artist -> drilldown.summary.artist
        is LibraryDrilldown.Playlist -> drilldown.item.playlist.name
    }
    val headerSubtitle = when (drilldown) {
        is LibraryDrilldown.Album -> "${drilldown.summary.artist} · ${tracks.size} tracks"
        is LibraryDrilldown.Artist -> "${drilldown.summary.albumCount} albums · ${tracks.size} tracks"
        is LibraryDrilldown.Playlist -> drilldown.item.playlist.description.ifBlank { "${tracks.size} curated tracks" }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = headerTitle,
                    style = MaterialTheme.typography.headlineMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (drilldown is LibraryDrilldown.Album && parsedAlbumEdition?.hasEditionTag == true) {
                    Spacer(modifier = Modifier.height(3.dp))
                    AlbumEditionPill(
                        edition = parsedAlbumEdition,
                        isHiRes = drilldown.summary.isHiRes,
                        modifier = Modifier.testTag("drilldown_album_edition_pill")
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                }
                Text(
                    text = headerSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (tracks.isNotEmpty()) {
                IconButton(
                    onClick = {
                        when (drilldown) {
                            is LibraryDrilldown.Playlist -> viewModel.copyPlaylistToVault(drilldown.item)
                            is LibraryDrilldown.Album -> viewModel.addTracksToVault(
                                drilldown.summary.album,
                                tracks.map { it.track }
                            )
                            is LibraryDrilldown.Artist -> viewModel.addTracksToVault(
                                drilldown.summary.artist,
                                tracks.map { it.track }
                            )
                        }
                    },
                    modifier = Modifier.testTag("drilldown_save_vault_btn")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.BookmarkAdd,
                        contentDescription = stringResource(R.string.cd_save_to_vault),
                        tint = ext.hiResGold
                    )
                }
                if (drilldown is LibraryDrilldown.Album) {
                    var albumMenuExpanded by remember { mutableStateOf(false) }
                    val offlineCount = remember(tracks) { tracks.count { it.isOfflineReady } }
                    val missingOfflineCount = remember(tracks) {
                        tracks.count { it.isOfflineReady && !it.track.hasReplayGain }
                    }
                    Box {
                        IconButton(
                            onClick = { albumMenuExpanded = true },
                            modifier = Modifier.testTag("library_album_more_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.MoreVert,
                                contentDescription = stringResource(R.string.cd_album_more_options),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        DropdownMenu(
                            expanded = albumMenuExpanded,
                            onDismissRequest = { albumMenuExpanded = false },
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(stringResource(R.string.rg_analyze_album_action))
                                        Text(
                                            text = if (offlineCount == 0) {
                                                stringResource(R.string.rg_download_offline_hint)
                                            } else {
                                                "$missingOfflineCount missing · missing prioritized"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Outlined.GraphicEq,
                                        contentDescription = null,
                                        tint = if (offlineCount > 0) ext.hiResGold else ext.mutedText
                                    )
                                },
                                enabled = offlineCount > 0,
                                onClick = {
                                    albumMenuExpanded = false
                                    viewModel.analyzeAlbumReplayGain(
                                        albumName = drilldown.summary.album,
                                        albumTracks = tracks,
                                        mode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED
                                    )
                                },
                                modifier = Modifier.testTag("album_menu_analyze_rg")
                            )
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(stringResource(R.string.rg_recalculate_album_action))
                                        Text(
                                            text = "$offlineCount of ${tracks.size} tracks offline",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Outlined.GraphicEq,
                                        contentDescription = null,
                                        tint = if (offlineCount > 0) MaterialTheme.colorScheme.primary else ext.mutedText
                                    )
                                },
                                enabled = offlineCount > 0,
                                onClick = {
                                    albumMenuExpanded = false
                                    viewModel.analyzeAlbumReplayGain(
                                        albumName = drilldown.summary.album,
                                        albumTracks = tracks,
                                        mode = ReplayGainAlbumPassMode.FULL_ALBUM_RECALCULATE
                                    )
                                },
                                modifier = Modifier.testTag("album_menu_recalc_rg")
                            )
                        }
                    }
                }
                Button(
                    onClick = { viewModel.playQueue(tracks, 0) },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Play")
                }
            }
        }
        HorizontalDivider(color = ext.hairlineBorder)

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = bottomContentPadding)
        ) {
            itemsIndexed(tracks, key = { _, it -> it.track.id }) { index, item ->
                TrackListItem(
                    item = item,
                    isCurrentlyPlaying = item.track.id == currentTrackId,
                    isInVault = viewModel.isTrackInVault(item.track, vaultSignatures),
                    onPlayClick = { viewModel.playQueue(tracks, index) },
                    onFavoriteClick = { viewModel.toggleFavorite(item.track) },
                    onToggleVaultClick = { viewModel.toggleTrackInVault(item.track) },
                    onDownloadClick = { viewModel.enqueueDownload(item.track) },
                    onAddToPlaylistClick = { onAddToPlaylist(item.track) },
                    onAnalyzeReplayGainClick = { viewModel.analyzeTrackReplayGain(item) },
                    onDeleteTrackClick = {
                        if (drilldown is LibraryDrilldown.Playlist) {
                            viewModel.removeTrackFromPlaylist(drilldown.item.playlist.id, item.track.id)
                        } else {
                            viewModel.deleteTrack(item.track)
                        }
                    }
                )
                HorizontalDivider(
                    color = ext.hairlineBorder.copy(alpha = 0.5f),
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
        }
    }
}

@Composable
private fun LibraryEmptyState(
    title: String,
    subtitle: String,
    showAddSourcesButton: Boolean,
    onOpenSources: () -> Unit
) {
    val ext = LocalPureBitColors.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, ext.hairlineBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = Icons.Outlined.LibraryMusic,
                    contentDescription = null,
                    tint = ext.hiResGold,
                    modifier = Modifier.size(40.dp)
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (showAddSourcesButton) {
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = onOpenSources,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("empty_library_add_sources_btn"),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Outlined.CloudQueue, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Add Local Folders or Cloud Streams")
                    }
                }
            }
        }
    }
}
