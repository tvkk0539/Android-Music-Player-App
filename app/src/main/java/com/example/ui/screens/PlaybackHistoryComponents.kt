package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PlaylistAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.local.PlaybackHistoryEntity
import com.example.data.local.PlaybackHistoryItem
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import com.example.ui.components.AlbumArtwork
import com.example.ui.components.AudioSpecBadge
import com.example.ui.components.formatDuration
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class HistoryBadgeSpec(
    val label: String,
    val isHiRes: Boolean,
    val isLossless: Boolean
)

/**
 * Applies active [LibrarySourceFilter] and [searchQuery] against Library [PlaybackHistoryItem] rows,
 * using live track fields when present and falling back to snapshot fields for rescan-removed tracks.
 */
fun filterLibraryHistory(
    items: List<PlaybackHistoryItem>,
    sourceFilter: LibrarySourceFilter,
    searchQuery: String
): List<PlaybackHistoryItem> {
    val cleanQuery = searchQuery.trim()
    return items.filter { item ->
        val live = item.liveTrack?.track
        val sourceId = live?.sourceId ?: item.entry.sourceId
        val sourceType = live?.sourceType ?: item.entry.sourceType

        val sourceMatches = when (sourceFilter) {
            LibrarySourceFilter.AllSources -> true
            LibrarySourceFilter.LocalOnly -> sourceType == TrackOrigin.LOCAL
            is LibrarySourceFilter.SpecificSource -> sourceId == sourceFilter.sourceId
        }
        if (!sourceMatches) return@filter false

        if (cleanQuery.isEmpty()) return@filter true
        val title = live?.title ?: item.entry.title
        val artist = live?.artist ?: item.entry.artist
        val album = live?.album ?: item.entry.album
        val codec = live?.codec ?: item.entry.codec
        title.contains(cleanQuery, ignoreCase = true) ||
            artist.contains(cleanQuery, ignoreCase = true) ||
            album.contains(cleanQuery, ignoreCase = true) ||
            codec.contains(cleanQuery, ignoreCase = true)
    }
}

fun resolveHistoryTechnicalBadge(item: PlaybackHistoryItem): HistoryBadgeSpec {
    val live = item.liveTrack?.track
    if (live != null) {
        return HistoryBadgeSpec(
            label = live.technicalBadge,
            isHiRes = live.isHiRes,
            isLossless = live.isLossless
        )
    }
    val entry = item.entry
    val parts = mutableListOf(entry.codec.uppercase(Locale.US))
    if (entry.bitDepth > 0 && entry.sampleRateHz > 0) {
        parts.add("${entry.bitDepth}-bit/${TrackEntity.formatSampleRateKhz(entry.sampleRateHz)}")
    } else if (entry.sampleRateHz > 0) {
        parts.add(TrackEntity.formatSampleRateKhz(entry.sampleRateHz))
    } else if (entry.bitrateKbps > 0) {
        parts.add("${entry.bitrateKbps} kbps")
    }
    return HistoryBadgeSpec(
        label = parts.joinToString(" • "),
        isHiRes = entry.isHiRes,
        isLossless = entry.isLossless
    )
}

fun formatPlayedAtLabel(
    playedAtMs: Long,
    nowMs: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault()
): String {
    if (playedAtMs <= 0L) return ""
    val diffMs = (nowMs - playedAtMs).coerceAtLeast(0L)
    val playedZoned = Instant.ofEpochMilli(playedAtMs).atZone(zoneId)
    val nowZoned = Instant.ofEpochMilli(nowMs).atZone(zoneId)
    val playedDate = playedZoned.toLocalDate()
    val nowDate = nowZoned.toLocalDate()

    return when {
        diffMs < 60_000L -> "Just now"
        diffMs < 3_600_000L -> "${diffMs / 60_000L}m ago"
        playedDate == nowDate -> "${diffMs / 3_600_000L}h ago"
        playedDate == nowDate.minusDays(1L) ->
            "Yesterday · ${playedZoned.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))}"
        playedDate.year == nowDate.year ->
            playedZoned.format(DateTimeFormatter.ofPattern("MMM d · h:mm a", Locale.US))
        else ->
            playedZoned.format(DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US))
    }
}

@Composable
fun LibraryHistoryTabContent(
    allHistoryCount: Int,
    filteredHistory: List<PlaybackHistoryItem>,
    currentTrackId: String?,
    vaultSignatures: Set<String>,
    isTrackInVault: (TrackEntity, Set<String>) -> Boolean,
    onPlayHistoryItem: (PlaybackHistoryItem) -> Unit,
    onToggleFavorite: (TrackEntity) -> Unit,
    onToggleVault: (TrackEntity) -> Unit,
    onAddToPlaylist: (TrackEntity) -> Unit,
    onDownload: (TrackEntity) -> Unit,
    onInspectDetails: (TrackWithDownload) -> Unit,
    onRemoveHistoryEntry: (PlaybackHistoryEntity) -> Unit,
    onClearAllHistory: () -> Unit,
    bottomContentPadding: Dp,
    modifier: Modifier = Modifier
) {
    val ext = LocalPureBitColors.current
    var showClearConfirmDialog by remember { mutableStateOf(false) }

    if (filteredHistory.isEmpty()) {
        val isEmptyCompletely = allHistoryCount == 0
        HistoryEditorialEmptyState(
            title = stringResource(
                if (isEmptyCompletely) R.string.history_empty_title else R.string.history_filtered_empty_title
            ),
            subtitle = stringResource(
                if (isEmptyCompletely) R.string.history_empty_subtitle else R.string.history_filtered_empty_subtitle
            ),
            modifier = modifier.testTag("library_history_empty_state")
        )
    } else {
        val nowMs = remember(filteredHistory) { System.currentTimeMillis() }
        LazyColumn(
            modifier = modifier
                .fillMaxSize()
                .testTag("library_history_list"),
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
                        text = "${filteredHistory.size} PLAYED · CAP 200",
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(
                        onClick = { showClearConfirmDialog = true },
                        modifier = Modifier.testTag("clear_library_history_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteSweep,
                            contentDescription = stringResource(R.string.cd_clear_history),
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = stringResource(R.string.history_clear_action),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            items(filteredHistory, key = { it.entry.historyKey }) { item ->
                val live = item.liveTrack
                val isPlaying = live != null && live.track.id == currentTrackId
                val inVault = live != null && isTrackInVault(live.track, vaultSignatures)
                val badgeSpec = remember(item) { resolveHistoryTechnicalBadge(item) }
                val playedAtLabel = remember(item.entry.playedAt, nowMs) {
                    formatPlayedAtLabel(item.entry.playedAt, nowMs)
                }

                LibraryHistoryRow(
                    item = item,
                    badgeSpec = badgeSpec,
                    playedAtLabel = playedAtLabel,
                    isCurrentlyPlaying = isPlaying,
                    isInVault = inVault,
                    onPlayClick = { onPlayHistoryItem(item) },
                    onFavoriteClick = { live?.let { onToggleFavorite(it.track) } },
                    onToggleVaultClick = { live?.let { onToggleVault(it.track) } },
                    onAddToPlaylistClick = { live?.let { onAddToPlaylist(it.track) } },
                    onDownloadClick = { live?.let { onDownload(it.track) } },
                    onInspectDetailsClick = { live?.let { onInspectDetails(it) } },
                    onRemoveClick = { onRemoveHistoryEntry(item.entry) }
                )
                HorizontalDivider(
                    color = ext.hairlineBorder.copy(alpha = 0.5f),
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
        }
    }

    if (showClearConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = {
                Text(
                    text = stringResource(R.string.history_clear_dialog_title),
                    style = MaterialTheme.typography.headlineSmall
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.history_clear_dialog_message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirmDialog = false
                        onClearAllHistory()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_clear_library_history_btn")
                ) {
                    Text(stringResource(R.string.history_clear_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmDialog = false }) {
                    Text("Cancel")
                }
            },
            modifier = Modifier.testTag("confirm_clear_library_history_dialog")
        )
    }
}

@Composable
private fun LibraryHistoryRow(
    item: PlaybackHistoryItem,
    badgeSpec: HistoryBadgeSpec,
    playedAtLabel: String,
    isCurrentlyPlaying: Boolean,
    isInVault: Boolean,
    onPlayClick: () -> Unit,
    onFavoriteClick: () -> Unit,
    onToggleVaultClick: () -> Unit,
    onAddToPlaylistClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onInspectDetailsClick: () -> Unit,
    onRemoveClick: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val live = item.liveTrack
    val entry = item.entry
    val title = live?.track?.title ?: entry.title
    val artist = live?.track?.artist ?: entry.artist
    val album = live?.track?.album ?: entry.album
    val artworkPath = live?.track?.artworkPath ?: entry.artworkPath
    val durationMs = live?.track?.durationMs ?: entry.durationMs
    val sourceType = live?.track?.sourceType ?: entry.sourceType
    val isOfflineReady = live?.isOfflineReady == true
    val isFavorite = live?.track?.isFavorite == true

    var menuExpanded by remember { mutableStateOf(false) }

    val rowBackground = if (isCurrentlyPlaying) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
    } else {
        Color.Transparent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBackground)
            .clickable(onClick = onPlayClick)
            .alpha(if (live == null) 0.72f else 1f)
            .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp)
            .testTag("library_history_row_${entry.historyKey}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.size(50.dp)) {
            AlbumArtwork(
                artworkPath = artworkPath,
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
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isCurrentlyPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "$artist · $album",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AudioSpecBadge(
                    label = badgeSpec.label,
                    isHiRes = badgeSpec.isHiRes,
                    isLossless = badgeSpec.isLossless
                )
                val (originIcon, originDescription, originTint) = when {
                    sourceType == TrackOrigin.LOCAL -> Triple(
                        Icons.Outlined.Folder,
                        stringResource(R.string.cd_history_local_file),
                        MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    isOfflineReady -> Triple(
                        Icons.Filled.CloudDone,
                        stringResource(R.string.cd_history_offline_ready),
                        ext.verifiedEmerald
                    )
                    else -> Triple(
                        Icons.Outlined.CloudQueue,
                        stringResource(R.string.cd_history_cloud_stream),
                        MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = originIcon,
                    contentDescription = originDescription,
                    tint = originTint,
                    modifier = Modifier.size(14.dp)
                )
                if (isInVault) {
                    Icon(
                        imageVector = Icons.Filled.BookmarkAdded,
                        contentDescription = stringResource(R.string.cd_in_vault),
                        tint = ext.hiResGold,
                        modifier = Modifier.size(14.dp)
                    )
                }
                if (live == null) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(0.75.dp, ext.hairlineBorder)
                    ) {
                        Text(
                            text = "NOT INDEXED",
                            style = MonoSpecStyle.copy(fontSize = 9.sp, lineHeight = 11.sp),
                            color = ext.mutedText,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (playedAtLabel.isNotBlank()) {
                    Text(
                        text = playedAtLabel,
                        style = MonoSpecStyle,
                        color = ext.mutedText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (entry.playCount > 1) {
                    Surface(
                        color = ext.hiResGoldContainer,
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(0.75.dp, ext.hiResGold.copy(alpha = 0.4f))
                    ) {
                        Text(
                            text = "${entry.playCount}×",
                            style = MonoSpecStyle.copy(fontSize = 10.sp, lineHeight = 12.sp),
                            color = ext.hiResGold,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
                if (durationMs > 0L) {
                    Text(
                        text = formatDuration(durationMs),
                        style = MonoSpecStyle,
                        color = ext.mutedText
                    )
                }
            }
        }

        if (live != null) {
            IconButton(
                onClick = onFavoriteClick,
                modifier = Modifier.testTag("history_fav_${entry.historyKey}")
            ) {
                Icon(
                    imageVector = if (isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                    contentDescription = stringResource(R.string.cd_favorite),
                    tint = if (isFavorite) ext.hiResGold else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.testTag("history_menu_${entry.historyKey}")
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = stringResource(R.string.cd_history_options),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (isInVault) {
                                    stringResource(R.string.vault_manage_action)
                                } else {
                                    stringResource(R.string.vault_add_action)
                                },
                                color = if (isInVault) ext.hiResGold else MaterialTheme.colorScheme.onSurface
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (isInVault) Icons.Filled.BookmarkAdded else Icons.Outlined.BookmarkAdd,
                                contentDescription = null,
                                tint = if (isInVault) ext.hiResGold else MaterialTheme.colorScheme.primary
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onToggleVaultClick()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Add to Playlist") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.PlaylistAdd,
                                contentDescription = null
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onAddToPlaylistClick()
                        }
                    )
                    if (live.track.sourceType == TrackOrigin.CLOUD && !live.isOfflineReady) {
                        DropdownMenuItem(
                            text = { Text("Download Offline") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.DownloadForOffline,
                                    contentDescription = null
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onDownloadClick()
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Track Details") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Info,
                                contentDescription = null
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onInspectDetailsClick()
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "Remove from History",
                                color = MaterialTheme.colorScheme.error
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.DeleteOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onRemoveClick()
                        }
                    )
                }
            }
        } else {
            IconButton(
                onClick = onRemoveClick,
                modifier = Modifier.testTag("history_remove_${entry.historyKey}")
            ) {
                Icon(
                    imageVector = Icons.Filled.DeleteOutline,
                    contentDescription = stringResource(R.string.cd_remove_history_entry),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun HistoryEditorialEmptyState(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    val ext = LocalPureBitColors.current
    Box(
        modifier = modifier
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
                    imageVector = Icons.Outlined.History,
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
            }
        }
    }
}
