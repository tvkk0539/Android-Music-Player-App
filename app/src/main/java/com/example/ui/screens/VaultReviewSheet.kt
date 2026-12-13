package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.local.TrackEntity
import com.example.data.local.TrackWithDownload
import com.example.data.local.VaultMatchStatus
import com.example.data.local.VaultMatchTier
import com.example.data.vault.VaultReconciliationSummary
import com.example.data.vault.VaultResolvedTrack
import com.example.data.vault.VaultTrackEntity
import com.example.data.vault.VaultTrackMatcher
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle

private enum class VaultReviewFilter(val label: String) {
    ATTENTION("Needs Attention"),
    REVIEW("Review"),
    MISSING("Missing"),
    LINKED("Linked")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultReviewSheet(
    resolvedTracks: List<VaultResolvedTrack>,
    summary: VaultReconciliationSummary,
    allLocalTracks: List<TrackWithDownload>,
    onReconcileNow: () -> Unit,
    onApproveCandidate: (vaultTrackId: String, title: String) -> Unit,
    onApproveAllCandidates: () -> Unit,
    onRejectCandidate: (vaultTrackId: String, title: String) -> Unit,
    onPinManualLink: (vaultTrackId: String, vaultTitle: String, localTrack: TrackEntity) -> Unit,
    onClearManualPin: (vaultTrackId: String, title: String) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var activeFilter by remember(summary.needsAttentionCount) {
        mutableStateOf(
            if (summary.needsAttentionCount > 0) VaultReviewFilter.ATTENTION else VaultReviewFilter.LINKED
        )
    }
    var trackForManualPicker by remember { mutableStateOf<VaultTrackEntity?>(null) }

    val filteredItems = remember(resolvedTracks, activeFilter) {
        when (activeFilter) {
            VaultReviewFilter.ATTENTION -> resolvedTracks
                .filter { it.effectiveStatus != VaultMatchStatus.MATCHED }
                .sortedBy { if (it.effectiveStatus == VaultMatchStatus.REVIEW_NEEDED) 0 else 1 }
            VaultReviewFilter.REVIEW -> resolvedTracks
                .filter { it.effectiveStatus == VaultMatchStatus.REVIEW_NEEDED }
                .sortedByDescending { it.confidence }
            VaultReviewFilter.MISSING -> resolvedTracks
                .filter { it.effectiveStatus == VaultMatchStatus.UNMATCHED }
            VaultReviewFilter.LINKED -> resolvedTracks
                .filter { it.effectiveStatus == VaultMatchStatus.MATCHED }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.testTag("vault_review_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
        ) {
            // Sheet Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "VAULT BRIDGE · SMART RECONCILIATION",
                        style = MonoSpecStyle,
                        color = ext.hiResGold
                    )
                    Text(
                        text = "Review & Link Tracks",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                OutlinedButton(
                    onClick = onReconcileNow,
                    enabled = !summary.isReconciling,
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .height(44.dp)
                        .testTag("vault_sheet_rematch_btn")
                ) {
                    if (summary.isReconciling) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Re-Match", style = MaterialTheme.typography.labelLarge)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Compact Status Telemetry Strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VaultStatPill(
                    label = "LINKED",
                    value = summary.matchedCount.toString(),
                    accent = ext.verifiedEmerald,
                    modifier = Modifier.weight(1f)
                )
                VaultStatPill(
                    label = "REVIEW",
                    value = summary.reviewNeededCount.toString(),
                    accent = ext.hiResGold,
                    modifier = Modifier.weight(1f)
                )
                VaultStatPill(
                    label = "MISSING",
                    value = summary.unmatchedCount.toString(),
                    accent = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Filter Chips Row
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(VaultReviewFilter.entries) { filter ->
                    val count = when (filter) {
                        VaultReviewFilter.ATTENTION -> summary.needsAttentionCount
                        VaultReviewFilter.REVIEW -> summary.reviewNeededCount
                        VaultReviewFilter.MISSING -> summary.unmatchedCount
                        VaultReviewFilter.LINKED -> summary.matchedCount
                    }
                    FilterChip(
                        selected = activeFilter == filter,
                        onClick = { activeFilter = filter },
                        label = { Text("${filter.label} ($count)") },
                        modifier = Modifier.testTag("vault_filter_${filter.name.lowercase()}"),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ext.hiResGoldContainer,
                            selectedLabelColor = ext.hiResGold
                        )
                    )
                }
            }

            // Bulk Approve Action Banner when multiple fuzzy candidates await confirmation
            if (summary.reviewNeededCount > 0 &&
                (activeFilter == VaultReviewFilter.ATTENTION || activeFilter == VaultReviewFilter.REVIEW)
            ) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    color = ext.hiResGoldContainer.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.hiResGold.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${summary.reviewNeededCount} suggested match${if (summary.reviewNeededCount == 1) "" else "es"} ready",
                                style = MaterialTheme.typography.titleSmall,
                                color = ext.hiResGold
                            )
                            Text(
                                text = "Confirming pins them safely to this device",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = onApproveAllCandidates,
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ext.hiResGold,
                                contentColor = Color(0xFF14110A)
                            ),
                            modifier = Modifier
                                .height(40.dp)
                                .testTag("vault_approve_all_btn")
                        ) {
                            Icon(Icons.Filled.DoneAll, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Approve All")
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = ext.hairlineBorder)

            // Main Scrollable Reconciliation List
            if (resolvedTracks.isEmpty()) {
                VaultReviewEmptyBox(
                    title = "Your Lifetime Vault is Empty",
                    subtitle = "Save favorite tracks, albums, or playlists from your Library or Now Playing. They stay portable forever in purebit_vault.db."
                )
            } else if (filteredItems.isEmpty()) {
                val (emptyTitle, emptySubtitle) = when (activeFilter) {
                    VaultReviewFilter.ATTENTION -> "All Curated Tracks Linked" to
                        "Every track in your Lifetime Vault is cleanly connected to playable audio on this device."
                    VaultReviewFilter.REVIEW -> "No Uncertain Matches" to
                        "All high-confidence tracks linked automatically."
                    VaultReviewFilter.MISSING -> "Zero Missing Tracks" to
                        "Every Vault track was found in your scanned folders or sources."
                    VaultReviewFilter.LINKED -> "No Linked Tracks Yet" to
                        "Scan a music folder in Sources, then tap Re-Match to connect your Vault."
                }
                VaultReviewEmptyBox(title = emptyTitle, subtitle = emptySubtitle)
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 460.dp),
                    contentPadding = PaddingValues(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(filteredItems, key = { it.vaultTrack.vaultId }) { item ->
                        when (item.effectiveStatus) {
                            VaultMatchStatus.REVIEW_NEEDED -> ReviewCandidateCard(
                                item = item,
                                onApprove = { onApproveCandidate(item.vaultTrack.vaultId, item.vaultTrack.title) },
                                onPickManual = { trackForManualPicker = item.vaultTrack },
                                onDismissSuggestion = { onRejectCandidate(item.vaultTrack.vaultId, item.vaultTrack.title) }
                            )

                            VaultMatchStatus.UNMATCHED -> MissingVaultTrackCard(
                                item = item,
                                hasLocalLibrary = allLocalTracks.isNotEmpty(),
                                onPickManual = { trackForManualPicker = item.vaultTrack }
                            )

                            else -> MatchedVaultTrackCard(
                                item = item,
                                onChangeLink = { trackForManualPicker = item.vaultTrack },
                                onClearPin = { onClearManualPin(item.vaultTrack.vaultId, item.vaultTrack.title) }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    val activePickerTarget = trackForManualPicker
    if (activePickerTarget != null) {
        ManualVaultLinkPickerDialog(
            vaultTrack = activePickerTarget,
            allLocalTracks = allLocalTracks,
            onSelectTrack = { chosen ->
                onPinManualLink(activePickerTarget.vaultId, activePickerTarget.title, chosen)
                trackForManualPicker = null
            },
            onDismiss = { trackForManualPicker = null }
        )
    }
}

@Composable
private fun VaultStatPill(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val ext = LocalPureBitColors.current
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, ext.hairlineBorder),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(text = value, style = MaterialTheme.typography.titleLarge, color = accent)
            Text(text = label, style = MonoSpecStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ReviewCandidateCard(
    item: VaultResolvedTrack,
    onApprove: () -> Unit,
    onPickManual: () -> Unit,
    onDismissSuggestion: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val candidate = item.candidateTrack?.track

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, ext.hiResGold.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vault_review_card_${item.vaultTrack.vaultId}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "VAULT TRACK · ${item.confidence}% MATCH",
                    style = MonoSpecStyle,
                    color = ext.hiResGold
                )
                Surface(
                    color = ext.hiResGoldContainer,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text(
                        text = "REVIEW",
                        style = MonoSpecStyle,
                        color = ext.hiResGold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = item.vaultTrack.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${item.vaultTrack.artist} · ${item.vaultTrack.album}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            if (candidate != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, ext.hairlineBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Outlined.AutoAwesome,
                                contentDescription = null,
                                tint = ext.hiResGold,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "SUGGESTED FILE IN LIBRARY",
                                style = MonoSpecStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = candidate.title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${candidate.artist} · ${candidate.album} · ${candidate.technicalBadge}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (item.matchReason.isNotBlank()) {
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = item.matchReason,
                                style = MonoSpecStyle,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onApprove,
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .testTag("vault_confirm_btn_${item.vaultTrack.vaultId}")
                ) {
                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Confirm Link")
                }
                OutlinedButton(
                    onClick = onPickManual,
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.height(44.dp)
                ) {
                    Text("Pick Other")
                }
                IconButton(
                    onClick = onDismissSuggestion,
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Dismiss suggestion",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun MissingVaultTrackCard(
    item: VaultResolvedTrack,
    hasLocalLibrary: Boolean,
    onPickManual: () -> Unit
) {
    val ext = LocalPureBitColors.current

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, ext.hairlineBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vault_missing_card_${item.vaultTrack.vaultId}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .alpha(0.72f)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            text = "MISSING",
                            style = MonoSpecStyle,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = item.vaultTrack.technicalBadge,
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = item.vaultTrack.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${item.vaultTrack.artist} · ${item.vaultTrack.album}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            OutlinedButton(
                onClick = onPickManual,
                enabled = hasLocalLibrary,
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier
                    .height(44.dp)
                    .testTag("vault_manual_link_btn_${item.vaultTrack.vaultId}")
            ) {
                Icon(Icons.Filled.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Link")
            }
        }
    }
}

@Composable
private fun MatchedVaultTrackCard(
    item: VaultResolvedTrack,
    onChangeLink: () -> Unit,
    onClearPin: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val matched = item.matchedTrack?.track

    val tierLabel = when (item.matchTier) {
        VaultMatchTier.MANUAL -> "MANUAL PIN"
        VaultMatchTier.EXACT -> "EXACT ${item.confidence}%"
        VaultMatchTier.METADATA -> "SMART ${item.confidence}%"
        else -> "LINKED"
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            1.dp,
            if (item.isManualPin) ext.hiResGold.copy(alpha = 0.45f) else ext.verifiedEmerald.copy(alpha = 0.35f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vault_matched_card_${item.vaultTrack.vaultId}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (item.isManualPin) Icons.Filled.PushPin else Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = if (item.isManualPin) ext.hiResGold else ext.verifiedEmerald,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = tierLabel,
                        style = MonoSpecStyle,
                        color = if (item.isManualPin) ext.hiResGold else ext.verifiedEmerald
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (item.isManualPin) {
                        TextButton(
                            onClick = onClearPin,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(36.dp)
                        ) {
                            Icon(Icons.Filled.LinkOff, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Unpin", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    TextButton(
                        onClick = onChangeLink,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Text("Change", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            Text(
                text = item.vaultTrack.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${item.vaultTrack.artist} · ${item.vaultTrack.album}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            if (matched != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "→ ${matched.title} · ${matched.technicalBadge}",
                    style = MonoSpecStyle,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (item.matchReason.isNotBlank()) {
                    Text(
                        text = item.matchReason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun VaultReviewEmptyBox(
    title: String,
    subtitle: String
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Filled.CheckCircle,
            contentDescription = null,
            tint = LocalPureBitColors.current.verifiedEmerald,
            modifier = Modifier.size(34.dp)
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun ManualVaultLinkPickerDialog(
    vaultTrack: VaultTrackEntity,
    allLocalTracks: List<TrackWithDownload>,
    onSelectTrack: (TrackEntity) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalPureBitColors.current
    var query by remember { mutableStateOf("") }

    val localEntities = remember(allLocalTracks) { allLocalTracks.map { it.track } }
    val rankedMatches = remember(vaultTrack, localEntities, query) {
        VaultTrackMatcher.rankManualCandidates(
            vaultTrack = vaultTrack,
            localTracks = localEntities,
            query = query,
            limit = 60
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, ext.hairlineBorder),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 620.dp)
                .testTag("manual_vault_link_picker_dialog")
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "MANUAL VAULT LINK",
                            style = MonoSpecStyle,
                            color = ext.hiResGold
                        )
                        Text(
                            text = vaultTrack.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${vaultTrack.artist} · ${vaultTrack.album}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = "Close manual link picker")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search scanned library by title, artist, album or folder...") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Filled.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manual_link_search_field")
                )

                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = if (query.isBlank()) "SMART RANKED CANDIDATES (${rankedMatches.size})" else "MATCHING FILES (${rankedMatches.size})",
                    style = MonoSpecStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))

                if (rankedMatches.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No matching tracks in your scanned library",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(rankedMatches, key = { it.track.id }) { candidate ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (candidate.similarityScore >= 75) ext.hiResGold.copy(alpha = 0.45f) else ext.hairlineBorder
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectTrack(candidate.track) }
                                    .testTag("manual_candidate_${candidate.track.id}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.MusicNote,
                                        contentDescription = null,
                                        tint = if (candidate.track.isHiRes) ext.hiResGold else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = candidate.track.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${candidate.track.artist} · ${candidate.track.technicalBadge}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val folderHint = candidate.track.relativePath.ifBlank { candidate.reason }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            if (candidate.track.relativePath.isNotBlank()) {
                                                Icon(
                                                    imageVector = Icons.Outlined.FolderOpen,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(12.dp)
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                            }
                                            Text(
                                                text = folderHint,
                                                style = MonoSpecStyle,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    if (candidate.similarityScore >= 40) {
                                        Text(
                                            text = "${candidate.similarityScore}%",
                                            style = MonoSpecStyle,
                                            color = if (candidate.similarityScore >= 75) ext.hiResGold else MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
