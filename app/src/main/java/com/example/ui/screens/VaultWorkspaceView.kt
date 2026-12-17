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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.audio.PlaybackUiState
import com.example.audio.ReplayGainSource
import com.example.audio.SignalPathState
import com.example.audio.r128.ReplayGainAlbumPassMode
import com.example.data.local.MediaSourceEntity
import com.example.data.local.TrackWithDownload
import com.example.data.local.VaultMatchStatus
import com.example.data.vault.VaultHistoryEntryWithTrack
import com.example.data.vault.VaultPlaylistWithCount
import com.example.data.vault.VaultReconciliationSummary
import com.example.data.vault.VaultResolvedAlbum
import com.example.data.vault.VaultResolvedArtist
import com.example.data.vault.VaultResolvedTrack
import com.example.data.vault.VaultTrackEntity
import com.example.ui.LyricsUiState
import com.example.ui.PureBitViewModel
import com.example.ui.components.AlbumArtwork
import com.example.ui.components.AudioSpecBadge
import com.example.ui.components.buildReplayGainMenuSubtitle
import com.example.ui.components.formatDuration
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle

private enum class VaultTab(val label: String) {
    TRACKS("Tracks"),
    ALBUMS("Albums"),
    ARTISTS("Artists"),
    PLAYLISTS("Playlists"),
    FAVORITES("Favorites"),
    HISTORY("History")
}

private enum class VaultAvailabilityFilter(val label: String) {
    ALL("All"),
    PLAYABLE("Playable"),
    MISSING("Missing"),
    REVIEW("Review"),
    HI_RES("Hi-Res"),
    LOSSLESS("Lossless")
}

private sealed interface VaultDrilldown {
    data class Album(val summary: VaultResolvedAlbum) : VaultDrilldown
    data class Artist(val summary: VaultResolvedArtist) : VaultDrilldown
    data class Playlist(val item: VaultPlaylistWithCount) : VaultDrilldown
}

/**
 * Dedicated peaceful "My Vault" workspace powered exclusively by `purebit_vault.db`
 * joined live against `purebit_library.db` through the Phase 2 Reconciliation Bridge.
 *
 * Unmatched tracks are displayed dimmed with a crisp `MISSING` badge and 1-tap `Link`
 * action so curated collections stay 100% visible across device migrations.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultWorkspaceView(
    viewModel: PureBitViewModel,
    resolvedTracks: List<VaultResolvedTrack>,
    vaultAlbums: List<VaultResolvedAlbum>,
    vaultArtists: List<VaultResolvedArtist>,
    vaultPlaylists: List<VaultPlaylistWithCount>,
    vaultHistoryItems: List<VaultHistoryEntryWithTrack> = emptyList(),
    summary: VaultReconciliationSummary,
    allLocalTracks: List<TrackWithDownload>,
    sources: List<MediaSourceEntity> = emptyList(),
    currentTrackId: String?,
    signalPath: SignalPathState = SignalPathState(),
    onSwitchToAllLibrary: () -> Unit,
    onOpenVaultReview: () -> Unit,
    onOpenSignalPath: () -> Unit = {},
    bottomContentPadding: Dp
) {
    val ext = LocalPureBitColors.current
    var selectedTab by remember { mutableStateOf(VaultTab.TRACKS) }
    var activeFilter by remember { mutableStateOf(VaultAvailabilityFilter.ALL) }
    var searchQuery by remember { mutableStateOf("") }
    var drilldown by remember { mutableStateOf<VaultDrilldown?>(null) }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var trackForPlaylistPicker by remember { mutableStateOf<VaultTrackEntity?>(null) }
    var trackForManualLinker by remember { mutableStateOf<VaultTrackEntity?>(null) }
    var trackForVaultInfo by remember { mutableStateOf<VaultHistoryUiEntry?>(null) }

    BackHandler(enabled = drilldown != null) {
        drilldown = null
    }

    val filteredTracks = remember(resolvedTracks, activeFilter, searchQuery, selectedTab) {
        resolvedTracks.filter { item ->
            val vt = item.vaultTrack
            val tabMatches = if (selectedTab == VaultTab.FAVORITES) vt.isFavorite else true
            val filterMatches = when (activeFilter) {
                VaultAvailabilityFilter.ALL -> true
                VaultAvailabilityFilter.PLAYABLE -> item.isPlayable
                VaultAvailabilityFilter.MISSING -> item.effectiveStatus == VaultMatchStatus.UNMATCHED
                VaultAvailabilityFilter.REVIEW -> item.effectiveStatus == VaultMatchStatus.REVIEW_NEEDED
                VaultAvailabilityFilter.HI_RES -> vt.isHiRes || item.matchedTrack?.track?.isHiRes == true
                VaultAvailabilityFilter.LOSSLESS -> vt.isLossless || item.matchedTrack?.track?.isLossless == true
            }
            val queryMatches = searchQuery.isBlank() ||
                vt.title.contains(searchQuery, ignoreCase = true) ||
                vt.artist.contains(searchQuery, ignoreCase = true) ||
                vt.album.contains(searchQuery, ignoreCase = true) ||
                vt.codec.contains(searchQuery, ignoreCase = true)
            tabMatches && filterMatches && queryMatches
        }
    }

    val filteredVaultHistory = remember(vaultHistoryItems, resolvedTracks, searchQuery) {
        joinAndFilterVaultHistory(vaultHistoryItems, resolvedTracks, searchQuery)
    }

    val activeDrilldown = drilldown
    if (activeDrilldown != null) {
        VaultDrilldownView(
            drilldown = activeDrilldown,
            viewModel = viewModel,
            currentTrackId = currentTrackId,
            onBack = { drilldown = null },
            onAddToVaultPlaylist = { trackForPlaylistPicker = it },
            onOpenManualLinker = { trackForManualLinker = it },
            onOpenVaultReview = onOpenVaultReview,
            bottomContentPadding = bottomContentPadding
        )
    } else if (resolvedTracks.isEmpty() && vaultPlaylists.isEmpty() && vaultHistoryItems.isEmpty()) {
        VaultEmptyWorkspaceState(onSwitchToAllLibrary = onSwitchToAllLibrary)
    } else {
        Column(modifier = Modifier.fillMaxSize()) {
            // Subtle Vault Bridge Health Strip when tracks exist
            if (summary.needsAttentionCount > 0) {
                Surface(
                    onClick = onOpenVaultReview,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.hiResGold.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp)
                        .testTag("vault_mode_bridge_strip")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${summary.matchedCount}/${summary.totalVaultTracks} playable · ${summary.reviewNeededCount} review · ${summary.unmatchedCount} missing",
                            style = MonoSpecStyle,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "LINK →",
                            style = MonoSpecStyle,
                            color = ext.hiResGold
                        )
                    }
                }
            }

            // Editorial Vault Sub-Tabs
            ScrollableTabRow(
                selectedTabIndex = selectedTab.ordinal,
                containerColor = MaterialTheme.colorScheme.background,
                contentColor = ext.hiResGold,
                edgePadding = 16.dp,
                divider = { HorizontalDivider(color = ext.hairlineBorder) }
            ) {
                VaultTab.entries.forEach { tab ->
                    Tab(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        modifier = Modifier.testTag("vault_tab_${tab.name.lowercase()}"),
                        text = {
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (selectedTab == tab) ext.hiResGold else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    )
                }
            }

            // Search (Tracks, Favorites & History) + Availability Filter Chips (Tracks & Favorites)
            if (selectedTab == VaultTab.TRACKS || selectedTab == VaultTab.FAVORITES || selectedTab == VaultTab.HISTORY) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Filter your Lifetime Vault...") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Filled.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .testTag("vault_search_field")
                )

                if (selectedTab == VaultTab.TRACKS || selectedTab == VaultTab.FAVORITES) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(bottom = 8.dp)
                    ) {
                        items(VaultAvailabilityFilter.entries) { filter ->
                            FilterChip(
                                selected = activeFilter == filter,
                                onClick = { activeFilter = filter },
                                label = { Text(filter.label) },
                                modifier = Modifier.testTag("vault_chip_${filter.name.lowercase()}"),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = ext.hiResGoldContainer,
                                    selectedLabelColor = ext.hiResGold
                                )
                            )
                        }
                    }
                }
            }

            when (selectedTab) {
                VaultTab.TRACKS, VaultTab.FAVORITES -> {
                    if (filteredTracks.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (selectedTab == VaultTab.FAVORITES) {
                                    "No favorited tracks in your Vault yet."
                                } else {
                                    "No Vault tracks match this filter."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = bottomContentPadding)
                        ) {
                            items(filteredTracks, key = { it.vaultTrack.vaultId }) { item ->
                                VaultTrackListItem(
                                    item = item,
                                    isCurrentlyPlaying = item.matchedTrack != null &&
                                        item.matchedTrack.track.id == currentTrackId,
                                    onRowClick = {
                                        if (item.isPlayable) {
                                            viewModel.playVaultTrack(item, filteredTracks)
                                        } else if (item.effectiveStatus == VaultMatchStatus.REVIEW_NEEDED) {
                                            onOpenVaultReview()
                                        } else {
                                            trackForManualLinker = item.vaultTrack
                                        }
                                    },
                                    onToggleFavorite = { viewModel.toggleVaultTrackFavorite(item.vaultTrack) },
                                    onAddToVaultPlaylist = { trackForPlaylistPicker = item.vaultTrack },
                                    onLinkManually = { trackForManualLinker = item.vaultTrack },
                                    onOpenReview = onOpenVaultReview,
                                    onAnalyzeReplayGainClick = { viewModel.analyzeVaultTrackReplayGain(item) },
                                    onRemoveFromVault = { viewModel.requestSafeRemoveVaultTrack(item.vaultTrack) }
                                )
                                HorizontalDivider(
                                    color = ext.hairlineBorder,
                                    modifier = Modifier.padding(start = 78.dp, end = 16.dp)
                                )
                            }
                        }
                    }
                }

                VaultTab.ALBUMS -> {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 156.dp),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 12.dp,
                            bottom = bottomContentPadding
                        ),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(vaultAlbums, key = { "${it.album}_${it.artist}" }) { album ->
                            VaultAlbumCard(
                                album = album,
                                onClick = { drilldown = VaultDrilldown.Album(album) },
                                onAnalyzeAlbum = {
                                    viewModel.analyzeVaultAlbumReplayGain(
                                        album = album,
                                        mode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED
                                    )
                                },
                                onRecalculateAlbum = {
                                    viewModel.analyzeVaultAlbumReplayGain(
                                        album = album,
                                        mode = ReplayGainAlbumPassMode.FULL_ALBUM_RECALCULATE
                                    )
                                }
                            )
                        }
                    }
                }

                VaultTab.ARTISTS -> {
                    LazyColumn(
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 12.dp,
                            bottom = bottomContentPadding
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(vaultArtists, key = { it.artist }) { artist ->
                            Surface(
                                onClick = { drilldown = VaultDrilldown.Artist(artist) },
                                color = MaterialTheme.colorScheme.surface,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, ext.hairlineBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("vault_artist_${artist.artist}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    AlbumArtwork(
                                        artworkPath = artist.artworkPath,
                                        modifier = Modifier.size(52.dp),
                                        cornerRadius = 26.dp
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = artist.artist,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${artist.albumCount} album${if (artist.albumCount == 1) "" else "s"} · ${artist.playableCount}/${artist.trackCount} playable",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Outlined.Person,
                                        contentDescription = null,
                                        tint = ext.hiResGold
                                    )
                                }
                            }
                        }
                    }
                }

                VaultTab.PLAYLISTS -> {
                    LazyColumn(
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 12.dp,
                            bottom = bottomContentPadding
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        item {
                            OutlinedButton(
                                onClick = { showCreatePlaylistDialog = true },
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, ext.hiResGold.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("create_vault_playlist_btn")
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null, tint = ext.hiResGold)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Create Lifetime Vault Playlist", color = ext.hiResGold)
                            }
                        }
                        if (vaultPlaylists.isEmpty()) {
                            item {
                                Surface(
                                    color = MaterialTheme.colorScheme.surface,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, ext.hairlineBorder),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(20.dp)) {
                                        Text(
                                            text = "No Vault playlists yet",
                                            style = MaterialTheme.typography.titleMedium
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "Create a portable playlist here, or copy an existing playlist from All Library into My Vault.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        } else {
                            items(vaultPlaylists, key = { it.playlist.id }) { pl ->
                                Surface(
                                    onClick = { drilldown = VaultDrilldown.Playlist(pl) },
                                    color = MaterialTheme.colorScheme.surface,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, ext.hairlineBorder),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("vault_playlist_${pl.playlist.id}")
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
                                                text = pl.playlist.name,
                                                style = MaterialTheme.typography.titleMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${pl.trackCount} curated track${if (pl.trackCount == 1) "" else "s"} · Portable",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                viewModel.deleteVaultPlaylist(pl.playlist.id, pl.playlist.name)
                                            }
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.DeleteOutline,
                                                contentDescription = "Delete Vault playlist",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                VaultTab.HISTORY -> {
                    val scopedVaultEntries = remember(filteredVaultHistory) {
                        filteredVaultHistory.map {
                            VaultHistoryEntryWithTrack(history = it.history, vaultTrack = it.vaultTrack)
                        }
                    }
                    VaultHistoryTabContent(
                        allVaultHistoryCount = vaultHistoryItems.size,
                        filteredHistory = filteredVaultHistory,
                        currentTrackId = currentTrackId,
                        onPlayEntry = { entry ->
                            viewModel.playFromVaultHistory(
                                vaultTrackId = entry.vaultTrack.vaultId,
                                scopedEntries = scopedVaultEntries
                            )
                        },
                        onToggleFavorite = { vt -> viewModel.toggleVaultTrackFavorite(vt) },
                        onAddToVaultPlaylist = { vt -> trackForPlaylistPicker = vt },
                        onInspectInfo = { entry -> trackForVaultInfo = entry },
                        onLinkManually = { vt -> trackForManualLinker = vt },
                        onOpenReview = onOpenVaultReview,
                        onRemoveEntry = { vt -> viewModel.removeVaultHistoryItem(vt.vaultId, vt.title) },
                        onClearAllVaultHistory = { viewModel.clearVaultHistory() },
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
            title = { Text("New Lifetime Vault Playlist") },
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
                        label = { Text("Description (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.createVaultPlaylist(name, desc)
                        showCreatePlaylistDialog = false
                    },
                    enabled = name.isNotBlank()
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreatePlaylistDialog = false }) { Text("Cancel") }
            }
        )
    }

    val pendingPlaylistTrack = trackForPlaylistPicker
    if (pendingPlaylistTrack != null) {
        ModalBottomSheet(
            onDismissRequest = { trackForPlaylistPicker = null },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Text(
                    text = "ADD TO VAULT PLAYLIST",
                    style = MonoSpecStyle,
                    color = ext.hiResGold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = pendingPlaylistTrack.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(12.dp))
                if (vaultPlaylists.isEmpty()) {
                    Text(
                        text = "No Vault playlists yet. Create one first.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = {
                            trackForPlaylistPicker = null
                            showCreatePlaylistDialog = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Create Lifetime Vault Playlist")
                    }
                } else {
                    vaultPlaylists.forEach { pl ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.addVaultTrackToPlaylist(
                                        playlistId = pl.playlist.id,
                                        playlistName = pl.playlist.name,
                                        vaultTrack = pendingPlaylistTrack
                                    )
                                    trackForPlaylistPicker = null
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = ext.hiResGold)
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = pl.playlist.name,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${pl.trackCount}",
                                style = MonoSpecStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    val linkerTarget = trackForManualLinker
    if (linkerTarget != null) {
        ManualVaultLinkPickerDialog(
            vaultTrack = linkerTarget,
            allLocalTracks = allLocalTracks,
            onSelectTrack = { chosen ->
                viewModel.pinVaultManualLink(linkerTarget.vaultId, linkerTarget.title, chosen)
                trackForManualLinker = null
            },
            onDismiss = { trackForManualLinker = null }
        )
    }

    val infoTarget = trackForVaultInfo
    if (infoTarget != null) {
        val matchedTrack = infoTarget.resolved?.matchedTrack
        if (matchedTrack != null) {
            val playbackSnapshot by viewModel.playbackState.collectAsState()
            val lyricsSnapshot by viewModel.lyricsState.collectAsState()
            val replayGainSnapshot by viewModel.replayGainAnalysisState.collectAsState()
            val settingsSnapshot by viewModel.settings.collectAsState()
            val isTargetCurrent = matchedTrack.track.id == currentTrackId
            val detailsSource = remember(matchedTrack.track.sourceId, sources) {
                sources.firstOrNull { it.id == matchedTrack.track.sourceId }
            }
            TrackDetailsBottomSheet(
                current = matchedTrack,
                playback = if (isTargetCurrent) playbackSnapshot else PlaybackUiState(),
                signalPath = signalPath,
                lyricsState = if (isTargetCurrent) lyricsSnapshot else LyricsUiState(),
                isInVault = true,
                source = detailsSource,
                matchedVaultTrack = infoTarget.vaultTrack,
                neonPriority = settingsSnapshot.replayGainNeonPriority,
                isAnalyzingReplayGain = replayGainSnapshot.isRunning,
                onAnalyzeReplayGain = if (matchedTrack.isOfflineReady) {
                    {
                        infoTarget.resolved?.let { viewModel.analyzeVaultTrackReplayGain(it) }
                            ?: viewModel.analyzeTrackReplayGain(matchedTrack)
                    }
                } else {
                    null
                },
                onInspectSignalPath = {
                    trackForVaultInfo = null
                    onOpenSignalPath()
                },
                onDismiss = { trackForVaultInfo = null }
            )
        } else {
            VaultPortableTrackInfoSheet(
                entry = infoTarget,
                onLinkManually = { trackForManualLinker = infoTarget.vaultTrack },
                onDismiss = { trackForVaultInfo = null }
            )
        }
    }
}

@Composable
internal fun VaultTrackListItem(
    item: VaultResolvedTrack,
    isCurrentlyPlaying: Boolean,
    onRowClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onAddToVaultPlaylist: () -> Unit,
    onLinkManually: () -> Unit,
    onOpenReview: () -> Unit,
    onAnalyzeReplayGainClick: () -> Unit = {},
    onRemoveFromVault: () -> Unit,
    onRemoveFromPlaylist: (() -> Unit)? = null
) {
    val ext = LocalPureBitColors.current
    val vt = item.vaultTrack
    val liveTrack = item.matchedTrack?.track
    val isMissing = item.effectiveStatus == VaultMatchStatus.UNMATCHED
    val isReview = item.effectiveStatus == VaultMatchStatus.REVIEW_NEEDED
    var menuExpanded by remember { mutableStateOf(false) }

    val rowBackground = when {
        isCurrentlyPlaying -> ext.hiResGoldContainer.copy(alpha = 0.35f)
        else -> Color.Transparent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBackground)
            .clickable(onClick = onRowClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("vault_track_row_${vt.vaultId}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(50.dp)
                .alpha(if (isMissing) 0.45f else 1f)
        ) {
            AlbumArtwork(
                artworkPath = liveTrack?.artworkPath,
                modifier = Modifier.fillMaxSize(),
                cornerRadius = 6.dp
            )
            if (isCurrentlyPlaying) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.background.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.GraphicEq,
                        contentDescription = null,
                        tint = ext.hiResGold,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .alpha(if (isMissing) 0.58f else 1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = vt.title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isCurrentlyPlaying) ext.hiResGold else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${vt.artist} · ${vt.album}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                when {
                    isMissing -> {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                text = "MISSING",
                                style = MonoSpecStyle,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    isReview -> {
                        Surface(
                            color = ext.hiResGoldContainer,
                            shape = RoundedCornerShape(4.dp),
                            border = BorderStroke(0.75.dp, ext.hiResGold.copy(alpha = 0.55f))
                        ) {
                            Text(
                                text = "REVIEW ${item.confidence}%",
                                style = MonoSpecStyle,
                                color = ext.hiResGold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    else -> {
                        AudioSpecBadge(
                            label = liveTrack?.technicalBadge ?: vt.technicalBadge,
                            isHiRes = liveTrack?.isHiRes ?: vt.isHiRes,
                            isLossless = liveTrack?.isLossless ?: vt.isLossless
                        )
                        Icon(
                            imageVector = if (item.isManualPin) Icons.Filled.PushPin else Icons.Filled.CheckCircle,
                            contentDescription = if (item.isManualPin) "Pinned link" else "Linked track",
                            tint = if (item.isManualPin) ext.hiResGold else ext.verifiedEmerald,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }

                if (vt.isFavorite) {
                    Icon(
                        imageVector = Icons.Filled.Favorite,
                        contentDescription = "Vault Favorite",
                        tint = ext.hiResGold,
                        modifier = Modifier.size(13.dp)
                    )
                }

                val duration = liveTrack?.durationMs?.takeIf { it > 0L } ?: vt.durationMs
                if (duration > 0L) {
                    Text(
                        text = formatDuration(duration),
                        style = MonoSpecStyle,
                        color = ext.mutedText
                    )
                }
            }
        }

        if (isMissing) {
            TextButton(
                onClick = onLinkManually,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                modifier = Modifier
                    .height(40.dp)
                    .testTag("vault_missing_link_btn_${vt.vaultId}")
            ) {
                Icon(Icons.Filled.Link, contentDescription = null, modifier = Modifier.size(16.dp), tint = ext.hiResGold)
                Spacer(modifier = Modifier.width(4.dp))
                Text("Link", color = ext.hiResGold, style = MaterialTheme.typography.labelLarge)
            }
        }

        Box {
            IconButton(
                onClick = { menuExpanded = true },
                modifier = Modifier.testTag("vault_track_menu_${vt.vaultId}")
            ) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = "Vault track options",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ) {
                DropdownMenuItem(
                    text = { Text(if (vt.isFavorite) "Remove Vault Favorite" else "Mark Vault Favorite") },
                    leadingIcon = {
                        Icon(
                            imageVector = if (vt.isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                            contentDescription = null,
                            tint = if (vt.isFavorite) ext.hiResGold else MaterialTheme.colorScheme.onSurface
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onToggleFavorite()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Add to Vault Playlist") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null) },
                    onClick = {
                        menuExpanded = false
                        onAddToVaultPlaylist()
                    }
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            when {
                                isMissing -> "Link Local File Manually"
                                isReview -> "Review Suggested Match"
                                else -> "Change Linked File"
                            }
                        )
                    },
                    leadingIcon = { Icon(Icons.Filled.Link, contentDescription = null, tint = ext.hiResGold) },
                    onClick = {
                        menuExpanded = false
                        if (isReview) onOpenReview() else onLinkManually()
                    }
                )
                if (onRemoveFromPlaylist != null) {
                    DropdownMenuItem(
                        text = { Text("Remove from This Playlist") },
                        onClick = {
                            menuExpanded = false
                            onRemoveFromPlaylist()
                        }
                    )
                }
                HorizontalDivider(color = ext.hairlineBorder)
                val isOfflineMatched = item.isPlayable && item.matchedTrack?.isOfflineReady == true
                val vaultRgSource = liveTrack?.replayGainSourceEnum?.takeIf { it != ReplayGainSource.NONE }
                    ?: vt.replayGainSourceEnum
                val vaultRgSubtitle = buildReplayGainMenuSubtitle(
                    source = vaultRgSource,
                    isOfflineReady = item.matchedTrack?.isOfflineReady == true,
                    isPlayable = item.isPlayable
                )
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                text = stringResource(
                                    if (vaultRgSource == ReplayGainSource.NONE) {
                                        R.string.rg_analyze_vault_track_action
                                    } else {
                                        R.string.rg_reanalyze_vault_track_action
                                    }
                                )
                            )
                            if (vaultRgSubtitle != null) {
                                Text(
                                    text = vaultRgSubtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.GraphicEq,
                            contentDescription = null,
                            tint = if (isOfflineMatched) ext.hiResGold else ext.mutedText
                        )
                    },
                    enabled = isOfflineMatched,
                    onClick = {
                        menuExpanded = false
                        onAnalyzeReplayGainClick()
                    },
                    modifier = Modifier.testTag("vault_track_menu_analyze_rg_${vt.vaultId}")
                )
                DropdownMenuItem(
                    text = { Text("Remove from My Vault", color = MaterialTheme.colorScheme.error) },
                    onClick = {
                        menuExpanded = false
                        onRemoveFromVault()
                    }
                )
            }
        }
    }
}

@Composable
private fun VaultAlbumCard(
    album: VaultResolvedAlbum,
    onClick: () -> Unit,
    onAnalyzeAlbum: () -> Unit = {},
    onRecalculateAlbum: () -> Unit = {}
) {
    val ext = LocalPureBitColors.current
    val allMissing = album.playableCount == 0
    val hasOfflineTracks = remember(album.tracks) {
        album.tracks.any { it.isPlayable && it.matchedTrack?.isOfflineReady == true }
    }
    var albumMenuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .alpha(if (allMissing) 0.65f else 1f)
            .testTag("vault_album_card_${album.album}")
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
        ) {
            AlbumArtwork(
                artworkPath = album.artworkPath,
                modifier = Modifier.fillMaxSize(),
                cornerRadius = 10.dp
            )
            Box(modifier = Modifier.align(Alignment.TopEnd)) {
                IconButton(
                    onClick = { albumMenuExpanded = true },
                    modifier = Modifier.testTag("vault_album_card_more_${album.album}")
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .background(Color.Black.copy(alpha = 0.56f), CircleShape),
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
                                Text(stringResource(R.string.rg_analyze_vault_album_action))
                                Text(
                                    text = if (hasOfflineTracks) {
                                        "Prioritizes untagged offline tracks"
                                    } else {
                                        stringResource(R.string.rg_link_offline_hint)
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
                                tint = if (hasOfflineTracks) ext.hiResGold else ext.mutedText
                            )
                        },
                        enabled = hasOfflineTracks,
                        onClick = {
                            albumMenuExpanded = false
                            onAnalyzeAlbum()
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(stringResource(R.string.rg_recalculate_vault_album_action))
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
                                tint = if (hasOfflineTracks) MaterialTheme.colorScheme.primary else ext.mutedText
                            )
                        },
                        enabled = hasOfflineTracks,
                        onClick = {
                            albumMenuExpanded = false
                            onRecalculateAlbum()
                        }
                    )
                }
            }
            if (allMissing) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.88f),
                    shape = RoundedCornerShape(4.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                ) {
                    Text(
                        text = "MISSING",
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            } else if (album.isHiRes || album.isLossless) {
                val badgeText = if (album.maxBitDepth > 0 && album.maxSampleRateHz > 0) {
                    "${album.maxBitDepth}-BIT/${album.maxSampleRateHz / 1000}kHz"
                } else {
                    album.codec
                }
                AudioSpecBadge(
                    label = badgeText,
                    isHiRes = album.isHiRes,
                    isLossless = album.isLossless,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = album.album,
            style = MaterialTheme.typography.titleSmall,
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
        Text(
            text = if (album.missingCount > 0 || album.reviewCount > 0) {
                "${album.playableCount}/${album.trackCount} playable"
            } else {
                "${album.trackCount} track${if (album.trackCount == 1) "" else "s"}"
            },
            style = MonoSpecStyle,
            color = if (album.missingCount > 0) ext.hiResGold else ext.mutedText
        )
    }
}

@Composable
private fun VaultDrilldownView(
    drilldown: VaultDrilldown,
    viewModel: PureBitViewModel,
    currentTrackId: String?,
    onBack: () -> Unit,
    onAddToVaultPlaylist: (VaultTrackEntity) -> Unit,
    onOpenManualLinker: (VaultTrackEntity) -> Unit,
    onOpenVaultReview: () -> Unit,
    bottomContentPadding: Dp
) {
    val ext = LocalPureBitColors.current

    val title: String
    val subtitle: String
    val artworkPath: String?
    val tracks: List<VaultResolvedTrack>

    when (drilldown) {
        is VaultDrilldown.Album -> {
            title = drilldown.summary.album
            subtitle = "${drilldown.summary.artist} · ${drilldown.summary.playableCount}/${drilldown.summary.trackCount} playable"
            artworkPath = drilldown.summary.artworkPath
            tracks = drilldown.summary.tracks
        }

        is VaultDrilldown.Artist -> {
            title = drilldown.summary.artist
            subtitle = "${drilldown.summary.albumCount} albums · ${drilldown.summary.playableCount}/${drilldown.summary.trackCount} playable"
            artworkPath = drilldown.summary.artworkPath
            tracks = drilldown.summary.tracks
        }

        is VaultDrilldown.Playlist -> {
            title = drilldown.item.playlist.name
            val plTracks by viewModel.observeResolvedVaultPlaylistTracks(drilldown.item.playlist.id)
                .collectAsState(initial = emptyList())
            val playable = plTracks.count { it.isPlayable }
            subtitle = "Vault Playlist · $playable/${plTracks.size} playable"
            artworkPath = plTracks.firstNotNullOfOrNull { it.matchedTrack?.track?.artworkPath }
            tracks = plTracks
        }
    }

    val playableCount = tracks.count { it.isPlayable }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("vault_drilldown_back_btn")
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Vault")
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (drilldown is VaultDrilldown.Album && tracks.isNotEmpty()) {
                var albumMenuExpanded by remember { mutableStateOf(false) }
                val offlineCount = remember(tracks) {
                    tracks.count { it.isPlayable && it.matchedTrack?.isOfflineReady == true }
                }
                val missingOfflineCount = remember(tracks) {
                    tracks.count {
                        it.isPlayable &&
                            it.matchedTrack?.isOfflineReady == true &&
                            !it.vaultTrack.hasReplayGain &&
                            it.matchedTrack.track.hasReplayGain != true
                    }
                }
                Box {
                    IconButton(
                        onClick = { albumMenuExpanded = true },
                        modifier = Modifier.testTag("vault_album_more_btn")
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
                                    Text(stringResource(R.string.rg_analyze_vault_album_action))
                                    Text(
                                        text = if (offlineCount == 0) {
                                            stringResource(R.string.rg_link_offline_hint)
                                        } else {
                                            "$missingOfflineCount missing · saves to Vault & Library"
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
                                viewModel.analyzeVaultAlbumReplayGain(
                                    album = drilldown.summary,
                                    mode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED
                                )
                            },
                            modifier = Modifier.testTag("vault_album_menu_analyze_rg")
                        )
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(stringResource(R.string.rg_recalculate_vault_album_action))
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
                                viewModel.analyzeVaultAlbumReplayGain(
                                    album = drilldown.summary,
                                    mode = ReplayGainAlbumPassMode.FULL_ALBUM_RECALCULATE
                                )
                            },
                            modifier = Modifier.testTag("vault_album_menu_recalc_rg")
                        )
                    }
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = bottomContentPadding)
        ) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AlbumArtwork(
                        artworkPath = artworkPath,
                        modifier = Modifier.size(92.dp),
                        cornerRadius = 10.dp
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { viewModel.playVaultCollection(tracks, title) },
                            enabled = playableCount > 0,
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ext.hiResGold,
                                contentColor = Color(0xFF14110A)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("vault_drilldown_play_all_btn")
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (playableCount == tracks.size) "Play All" else "Play Available ($playableCount)"
                            )
                        }
                        if (playableCount < tracks.size) {
                            OutlinedButton(
                                onClick = onOpenVaultReview,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(42.dp)
                            ) {
                                Icon(Icons.Filled.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Link ${tracks.size - playableCount} Missing")
                            }
                        }
                    }
                }
                HorizontalDivider(color = ext.hairlineBorder)
            }

            items(tracks, key = { it.vaultTrack.vaultId }) { item ->
                VaultTrackListItem(
                    item = item,
                    isCurrentlyPlaying = item.matchedTrack != null && item.matchedTrack.track.id == currentTrackId,
                    onRowClick = {
                        if (item.isPlayable) {
                            viewModel.playVaultTrack(item, tracks)
                        } else if (item.effectiveStatus == VaultMatchStatus.REVIEW_NEEDED) {
                            onOpenVaultReview()
                        } else {
                            onOpenManualLinker(item.vaultTrack)
                        }
                    },
                    onToggleFavorite = { viewModel.toggleVaultTrackFavorite(item.vaultTrack) },
                    onAddToVaultPlaylist = { onAddToVaultPlaylist(item.vaultTrack) },
                    onLinkManually = { onOpenManualLinker(item.vaultTrack) },
                    onOpenReview = onOpenVaultReview,
                    onAnalyzeReplayGainClick = { viewModel.analyzeVaultTrackReplayGain(item) },
                    onRemoveFromVault = { viewModel.requestSafeRemoveVaultTrack(item.vaultTrack) },
                    onRemoveFromPlaylist = if (drilldown is VaultDrilldown.Playlist) {
                        { viewModel.removeVaultTrackFromPlaylist(drilldown.item.playlist.id, item.vaultTrack.vaultId) }
                    } else null
                )
                HorizontalDivider(
                    color = ext.hairlineBorder,
                    modifier = Modifier.padding(start = 78.dp, end = 16.dp)
                )
            }
        }
    }
}

@Composable
private fun VaultEmptyWorkspaceState(
    onSwitchToAllLibrary: () -> Unit
) {
    val ext = LocalPureBitColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            color = ext.hiResGoldContainer,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, ext.hiResGold.copy(alpha = 0.5f)),
            modifier = Modifier.size(72.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Filled.BookmarkAdded,
                    contentDescription = null,
                    tint = ext.hiResGold,
                    modifier = Modifier.size(34.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(18.dp))
        Text(
            text = "Your Lifetime Vault Awaits",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Switch to All Library and save the songs, albums, or playlists you love. Your Vault stays peaceful, organized, and path-free forever.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(22.dp))
        Button(
            onClick = onSwitchToAllLibrary,
            shape = RoundedCornerShape(8.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = ext.hiResGold,
                contentColor = Color(0xFF14110A)
            ),
            modifier = Modifier
                .height(48.dp)
                .testTag("vault_empty_browse_library_btn")
        ) {
            Icon(Icons.Outlined.LibraryMusic, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Browse All Library to Curate")
        }
    }
}

@Composable
fun WorkspaceModeSwitcher(
    activeMode: com.example.data.prefs.LibraryWorkspaceMode,
    allLibraryCount: Int,
    vaultCount: Int,
    onSelectMode: (com.example.data.prefs.LibraryWorkspaceMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = LocalPureBitColors.current
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, ext.hairlineBorder),
        modifier = modifier.testTag("workspace_mode_switcher")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            val isAll = activeMode == com.example.data.prefs.LibraryWorkspaceMode.ALL_LIBRARY
            val isVault = activeMode == com.example.data.prefs.LibraryWorkspaceMode.VAULT_ONLY

            Surface(
                onClick = { onSelectMode(com.example.data.prefs.LibraryWorkspaceMode.ALL_LIBRARY) },
                color = if (isAll) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                shape = RoundedCornerShape(8.dp),
                border = if (isAll) BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)) else null,
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .testTag("workspace_mode_all_btn")
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.LibraryMusic,
                        contentDescription = null,
                        tint = if (isAll) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "All Library",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isAll) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                    if (allLibraryCount > 0) {
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = allLibraryCount.toString(),
                            style = MonoSpecStyle,
                            color = if (isAll) MaterialTheme.colorScheme.primary else ext.mutedText
                        )
                    }
                }
            }

            Surface(
                onClick = { onSelectMode(com.example.data.prefs.LibraryWorkspaceMode.VAULT_ONLY) },
                color = if (isVault) ext.hiResGoldContainer else Color.Transparent,
                shape = RoundedCornerShape(8.dp),
                border = if (isVault) BorderStroke(1.dp, ext.hiResGold.copy(alpha = 0.65f)) else null,
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .testTag("workspace_mode_vault_btn")
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.BookmarkAdded,
                        contentDescription = null,
                        tint = if (isVault) ext.hiResGold else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "My Vault",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isVault) ext.hiResGold else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                    if (vaultCount > 0) {
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = vaultCount.toString(),
                            style = MonoSpecStyle,
                            color = if (isVault) ext.hiResGold else ext.mutedText
                        )
                    }
                }
            }
        }
    }
}

