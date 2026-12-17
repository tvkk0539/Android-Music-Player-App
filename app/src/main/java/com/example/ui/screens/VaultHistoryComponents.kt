package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import com.example.data.local.TrackEntity
import com.example.data.local.VaultMatchStatus
import com.example.data.vault.VaultDeliveryMode
import com.example.data.vault.VaultHistoryEntryWithTrack
import com.example.data.vault.VaultPlaybackHistoryEntity
import com.example.data.vault.VaultResolvedTrack
import com.example.data.vault.VaultTrackEntity
import com.example.ui.components.AlbumArtwork
import com.example.ui.components.AudioSpecBadge
import com.example.ui.components.formatDuration
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle
import java.util.Locale

data class VaultHistoryUiEntry(
    val history: VaultPlaybackHistoryEntity,
    val vaultTrack: VaultTrackEntity,
    val resolved: VaultResolvedTrack?
)

enum class VaultDeliveryTone {
    OFFLINE,
    STREAM,
    LOCAL,
    VAULT
}

fun resolveVaultDeliveryTone(deliveryMode: String): Pair<String, VaultDeliveryTone> {
    return when (deliveryMode.uppercase(Locale.US)) {
        VaultDeliveryMode.OFFLINE -> VaultDeliveryMode.OFFLINE to VaultDeliveryTone.OFFLINE
        VaultDeliveryMode.STREAM -> VaultDeliveryMode.STREAM to VaultDeliveryTone.STREAM
        VaultDeliveryMode.LOCAL -> VaultDeliveryMode.LOCAL to VaultDeliveryTone.LOCAL
        else -> VaultDeliveryMode.VAULT to VaultDeliveryTone.VAULT
    }
}

/**
 * Joins portable [VaultHistoryEntryWithTrack] rows from `purebit_vault.db` against live
 * device-local [VaultResolvedTrack] reconciliation entries and filters by [searchQuery].
 */
fun joinAndFilterVaultHistory(
    historyItems: List<VaultHistoryEntryWithTrack>,
    resolvedTracks: List<VaultResolvedTrack>,
    searchQuery: String
): List<VaultHistoryUiEntry> {
    val resolvedByVaultId = resolvedTracks.associateBy { it.vaultTrack.vaultId }
    val cleanQuery = searchQuery.trim()
    return historyItems.mapNotNull { entry ->
        val vt = entry.vaultTrack
        val resolved = resolvedByVaultId[vt.vaultId]
        val matches = cleanQuery.isEmpty() ||
            vt.title.contains(cleanQuery, ignoreCase = true) ||
            vt.artist.contains(cleanQuery, ignoreCase = true) ||
            vt.album.contains(cleanQuery, ignoreCase = true) ||
            vt.codec.contains(cleanQuery, ignoreCase = true) ||
            entry.history.deliveryMode.contains(cleanQuery, ignoreCase = true)
        if (matches) VaultHistoryUiEntry(entry.history, vt, resolved) else null
    }
}

@Composable
fun VaultHistoryTabContent(
    allVaultHistoryCount: Int,
    filteredHistory: List<VaultHistoryUiEntry>,
    currentTrackId: String?,
    onPlayEntry: (VaultHistoryUiEntry) -> Unit,
    onToggleFavorite: (VaultTrackEntity) -> Unit,
    onAddToVaultPlaylist: (VaultTrackEntity) -> Unit,
    onInspectInfo: (VaultHistoryUiEntry) -> Unit,
    onLinkManually: (VaultTrackEntity) -> Unit,
    onOpenReview: () -> Unit,
    onRemoveEntry: (VaultTrackEntity) -> Unit,
    onClearAllVaultHistory: () -> Unit,
    bottomContentPadding: Dp,
    modifier: Modifier = Modifier
) {
    val ext = LocalPureBitColors.current
    var showClearConfirmDialog by remember { mutableStateOf(false) }

    if (filteredHistory.isEmpty()) {
        val isEmptyCompletely = allVaultHistoryCount == 0
        HistoryEditorialEmptyState(
            title = stringResource(
                if (isEmptyCompletely) R.string.vault_history_empty_title else R.string.vault_history_filtered_empty_title
            ),
            subtitle = stringResource(
                if (isEmptyCompletely) R.string.vault_history_empty_subtitle else R.string.vault_history_filtered_empty_subtitle
            ),
            modifier = modifier.testTag("vault_history_empty_state")
        )
    } else {
        val nowMs = remember(filteredHistory) { System.currentTimeMillis() }
        LazyColumn(
            modifier = modifier
                .fillMaxSize()
                .testTag("vault_history_list"),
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
                        modifier = Modifier.testTag("clear_vault_history_btn")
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

            items(filteredHistory, key = { it.vaultTrack.vaultId }) { item ->
                val resolved = item.resolved
                val liveTrackId = resolved?.matchedTrack?.track?.id
                val isPlaying = liveTrackId != null && liveTrackId == currentTrackId
                val playedAtLabel = remember(item.history.playedAt, nowMs) {
                    formatPlayedAtLabel(item.history.playedAt, nowMs)
                }

                VaultHistoryRow(
                    entry = item,
                    playedAtLabel = playedAtLabel,
                    isCurrentlyPlaying = isPlaying,
                    onPlayOrLinkClick = {
                        when {
                            resolved?.isPlayable == true -> onPlayEntry(item)
                            resolved?.effectiveStatus == VaultMatchStatus.REVIEW_NEEDED -> onOpenReview()
                            else -> onLinkManually(item.vaultTrack)
                        }
                    },
                    onToggleFavorite = { onToggleFavorite(item.vaultTrack) },
                    onAddToVaultPlaylist = { onAddToVaultPlaylist(item.vaultTrack) },
                    onInspectInfo = { onInspectInfo(item) },
                    onLinkManually = { onLinkManually(item.vaultTrack) },
                    onOpenReview = onOpenReview,
                    onRemoveClick = { onRemoveEntry(item.vaultTrack) }
                )
                HorizontalDivider(
                    color = ext.hairlineBorder,
                    modifier = Modifier.padding(start = 78.dp, end = 16.dp)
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
                    text = stringResource(R.string.vault_history_clear_dialog_title),
                    style = MaterialTheme.typography.headlineSmall
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.vault_history_clear_dialog_message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirmDialog = false
                        onClearAllVaultHistory()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_clear_vault_history_btn")
                ) {
                    Text(stringResource(R.string.history_clear_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmDialog = false }) { Text("Cancel") }
            },
            modifier = Modifier.testTag("confirm_clear_vault_history_dialog")
        )
    }
}

@Composable
private fun VaultHistoryRow(
    entry: VaultHistoryUiEntry,
    playedAtLabel: String,
    isCurrentlyPlaying: Boolean,
    onPlayOrLinkClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onAddToVaultPlaylist: () -> Unit,
    onInspectInfo: () -> Unit,
    onLinkManually: () -> Unit,
    onOpenReview: () -> Unit,
    onRemoveClick: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val vt = entry.vaultTrack
    val history = entry.history
    val resolved = entry.resolved
    val liveTrack = resolved?.matchedTrack?.track
    val isMissing = resolved == null || resolved.effectiveStatus == VaultMatchStatus.UNMATCHED
    val isReview = resolved?.effectiveStatus == VaultMatchStatus.REVIEW_NEEDED
    var menuExpanded by remember { mutableStateOf(false) }

    val (deliveryLabel, deliveryTone) = resolveVaultDeliveryTone(history.deliveryMode)
    val (deliveryBg, deliveryFg, deliveryBorder) = when (deliveryTone) {
        VaultDeliveryTone.OFFLINE -> Triple(
            ext.verifiedEmeraldContainer,
            ext.verifiedEmerald,
            ext.verifiedEmerald.copy(alpha = 0.45f)
        )
        VaultDeliveryTone.STREAM -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
        )
        VaultDeliveryTone.LOCAL -> Triple(
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
            ext.hairlineBorder
        )
        VaultDeliveryTone.VAULT -> Triple(
            ext.hiResGoldContainer,
            ext.hiResGold,
            ext.hiResGold.copy(alpha = 0.45f)
        )
    }

    val rowBackground = if (isCurrentlyPlaying) {
        ext.hiResGoldContainer.copy(alpha = 0.35f)
    } else {
        Color.Transparent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBackground)
            .clickable(onClick = onPlayOrLinkClick)
            .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp)
            .testTag("vault_history_row_${vt.vaultId}"),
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
                Surface(
                    color = deliveryBg,
                    shape = RoundedCornerShape(4.dp),
                    border = BorderStroke(0.75.dp, deliveryBorder),
                    modifier = Modifier.testTag("vault_history_delivery_${vt.vaultId}")
                ) {
                    Text(
                        text = deliveryLabel,
                        style = MonoSpecStyle.copy(fontSize = 9.sp, lineHeight = 11.sp),
                        color = deliveryFg,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }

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
                                text = "REVIEW ${resolved?.confidence ?: 0}%",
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
                            imageVector = if (resolved?.isManualPin == true) Icons.Filled.PushPin else Icons.Filled.CheckCircle,
                            contentDescription = if (resolved?.isManualPin == true) "Pinned link" else "Linked track",
                            tint = if (resolved?.isManualPin == true) ext.hiResGold else ext.verifiedEmerald,
                            modifier = Modifier.size(13.dp)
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
                if (history.playCount > 1) {
                    Surface(
                        color = ext.hiResGoldContainer,
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(0.75.dp, ext.hiResGold.copy(alpha = 0.4f))
                    ) {
                        Text(
                            text = "${history.playCount}×",
                            style = MonoSpecStyle.copy(fontSize = 10.sp, lineHeight = 12.sp),
                            color = ext.hiResGold,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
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
                modifier = Modifier.testTag("vault_history_link_${vt.vaultId}")
            ) {
                Icon(Icons.Filled.Link, contentDescription = null, modifier = Modifier.size(16.dp), tint = ext.hiResGold)
                Spacer(modifier = Modifier.width(4.dp))
                Text("Link", color = ext.hiResGold, style = MaterialTheme.typography.labelLarge)
            }
        } else {
            IconButton(
                onClick = onToggleFavorite,
                modifier = Modifier.testTag("vault_history_fav_${vt.vaultId}")
            ) {
                Icon(
                    imageVector = if (vt.isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                    contentDescription = stringResource(R.string.cd_favorite),
                    tint = if (vt.isFavorite) ext.hiResGold else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Box {
            IconButton(
                onClick = { menuExpanded = true },
                modifier = Modifier.testTag("vault_history_menu_${vt.vaultId}")
            ) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = stringResource(R.string.cd_vault_history_options),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ) {
                if (resolved?.isPlayable == true) {
                    DropdownMenuItem(
                        text = { Text("Play") },
                        leadingIcon = { Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = ext.hiResGold) },
                        onClick = {
                            menuExpanded = false
                            onPlayOrLinkClick()
                        }
                    )
                }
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
                    text = { Text("Track Info") },
                    leadingIcon = { Icon(Icons.Outlined.Info, contentDescription = null) },
                    onClick = {
                        menuExpanded = false
                        onInspectInfo()
                    },
                    modifier = Modifier.testTag("vault_history_info_${vt.vaultId}")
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
                DropdownMenuItem(
                    text = { Text("Remove from Vault History", color = MaterialTheme.colorScheme.error) },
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
                    },
                    modifier = Modifier.testTag("vault_history_remove_${vt.vaultId}")
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VaultPortableTrackInfoSheet(
    entry: VaultHistoryUiEntry,
    onLinkManually: () -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val vt = entry.vaultTrack
    val history = entry.history

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .navigationBarsPadding()
                .testTag("vault_portable_track_info_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "PORTABLE VAULT RECORD",
                style = MonoSpecStyle,
                color = ext.hiResGold
            )
            Text(
                text = vt.title,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "${vt.artist} · ${vt.album}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AudioSpecBadge(
                    label = vt.technicalBadge,
                    isHiRes = vt.isHiRes,
                    isLossless = vt.isLossless
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(4.dp),
                    border = BorderStroke(0.75.dp, ext.hairlineBorder)
                ) {
                    Text(
                        text = "${history.deliveryMode} · ${history.playCount}× PLAYS",
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }
            }
            HorizontalDivider(color = ext.hairlineBorder)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (vt.composer.isNotBlank()) {
                    Text("Composer: ${vt.composer}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                }
                if (vt.year > 0) {
                    Text("Year: ${vt.year}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                }
                if (vt.durationMs > 0L) {
                    Text("Duration: ${formatDuration(vt.durationMs)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                }
                if (vt.sampleRateHz > 0) {
                    Text(
                        "Portable Spec: ${vt.codec.uppercase(Locale.US)} · ${TrackEntity.formatSampleRateKhz(vt.sampleRateHz)}",
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    "Vault Signature: ${vt.signatureHash.take(16)}… (path-free)",
                    style = MonoSpecStyle,
                    color = ext.mutedText
                )
            }
            Button(
                onClick = {
                    onDismiss()
                    onLinkManually()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = ext.hiResGold,
                    contentColor = Color(0xFF14110A)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("vault_portable_info_link_btn")
            ) {
                Icon(Icons.Filled.Link, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Link File on This Device")
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
