package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.prefs.AudioEngineSettings
import com.example.data.vault.VaultReconciliationSummary
import com.example.data.vault.VaultStats
import com.example.ui.GoogleDriveUiState
import com.example.ui.PureBitViewModel
import com.example.ui.VaultBackupUiState
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle

/**
 * Single authoritative hub for PureBit's portable Lifetime Vault (`purebit_vault.db`)
 * hosted inside `Menu -> Vault Sync & Backup`.
 *
 * Separates Vault inventory & smart bridge reconciliation, Google Drive cloud snapshots,
 * and zero-permission SAF export/restore into calm, dedicated architectural cards.
 */
@Composable
fun VaultBackupScreen(
    viewModel: PureBitViewModel,
    settings: AudioEngineSettings,
    vaultStats: VaultStats,
    vaultSummary: VaultReconciliationSummary,
    vaultBackupUi: VaultBackupUiState,
    googleDriveUi: GoogleDriveUiState,
    onOpenVaultReview: () -> Unit,
    onExportVaultFile: () -> Unit,
    onRestoreVaultFile: () -> Unit,
    bottomContentPadding: Dp
) {
    val ext = LocalPureBitColors.current

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 840.dp)
                .fillMaxSize()
                .testTag("vault_backup_list"),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 14.dp,
                bottom = bottomContentPadding
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Card 1: Vault Inventory & Smart Bridge Reconciliation
            item(key = "vault_inventory_card") {
                val hasAccent = vaultSummary.needsAttentionCount > 0 || vaultStats.trackCount > 0
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (hasAccent) ext.hiResGold.copy(alpha = 0.55f) else ext.hairlineBorder
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_vault_status_card")
                ) {
                    Column(
                        modifier = Modifier
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(
                                        ext.hiResGoldContainer.copy(alpha = if (hasAccent) 0.42f else 0.18f),
                                        MaterialTheme.colorScheme.surface
                                    )
                                )
                            )
                            .padding(16.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.BookmarkAdded,
                                    contentDescription = null,
                                    tint = ext.hiResGold,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = stringResource(R.string.vault_db_eyebrow),
                                    style = MonoSpecStyle,
                                    color = ext.hiResGold
                                )
                            }
                            if (vaultSummary.reviewNeededCount > 0) {
                                Surface(
                                    color = ext.hiResGoldContainer,
                                    shape = RoundedCornerShape(999.dp)
                                ) {
                                    Text(
                                        text = "${vaultSummary.reviewNeededCount} REVIEW",
                                        style = MonoSpecStyle,
                                        color = ext.hiResGold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        // 3-Column Curated Inventory Metric Strip
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            VaultStatTile(
                                label = stringResource(R.string.vault_stat_tracks),
                                value = vaultStats.trackCount.toString(),
                                modifier = Modifier.weight(1f)
                            )
                            VaultStatTile(
                                label = stringResource(R.string.vault_stat_albums),
                                value = vaultStats.albumCount.toString(),
                                modifier = Modifier.weight(1f)
                            )
                            VaultStatTile(
                                label = stringResource(R.string.vault_stat_playlists),
                                value = vaultStats.playlistCount.toString(),
                                modifier = Modifier.weight(1f)
                            )
                        }

                        if (vaultSummary.totalVaultTracks > 0) {
                            Spacer(modifier = Modifier.height(14.dp))
                            LinearProgressIndicator(
                                progress = { vaultSummary.matchFraction },
                                color = if (vaultSummary.unmatchedCount == 0 && vaultSummary.reviewNeededCount == 0) {
                                    ext.verifiedEmerald
                                } else {
                                    ext.hiResGold
                                },
                                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "BRIDGE: ${vaultSummary.matchedCount} linked · ${vaultSummary.reviewNeededCount} review · ${vaultSummary.unmatchedCount} missing" +
                                    if (vaultSummary.manualPinCount > 0) " (${vaultSummary.manualPinCount} pinned)" else "",
                                style = MonoSpecStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = stringResource(R.string.vault_empty_description),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onOpenVaultReview,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("open_vault_review_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Link,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (vaultSummary.needsAttentionCount > 0) {
                                        "Review & Link (${vaultSummary.needsAttentionCount})"
                                    } else {
                                        stringResource(R.string.vault_inspect_links)
                                    }
                                )
                            }
                            OutlinedButton(
                                onClick = { viewModel.reconcileVaultNow(showFeedback = true) },
                                enabled = !vaultSummary.isReconciling,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("reconcile_vault_now_btn")
                            ) {
                                if (vaultSummary.isReconciling) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Filled.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.vault_rematch))
                            }
                        }
                    }
                }
            }

            // Card 2: Google Drive Automatic Cloud Snapshots
            item(key = "vault_google_drive_card") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.vault_cloud_backup_eyebrow),
                        style = MonoSpecStyle,
                        color = ext.mutedText,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, ext.hairlineBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vault_google_drive_card")
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            GoogleDriveConnectSection(
                                driveUi = googleDriveUi,
                                onConnect = { viewModel.connectGoogleDrive() },
                                onBackupNow = { viewModel.backupVaultToGoogleDrive() },
                                onOpenSnapshots = { viewModel.openGoogleDriveSnapshots() },
                                onDisconnect = { viewModel.disconnectGoogleDrive() },
                                onDismissError = { viewModel.clearGoogleDriveError() }
                            )
                        }
                    }
                }
            }

            // Card 3: Zero-Permission SAF Portable File Export & Restore
            item(key = "vault_portable_file_card") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.vault_portable_file_eyebrow),
                        style = MonoSpecStyle,
                        color = ext.mutedText,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, ext.hairlineBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vault_portable_file_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.vault_portable_file_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            VaultBackupControlsSection(
                                backupUi = vaultBackupUi,
                                lastBackupAt = settings.lastVaultBackupAt,
                                lastBackupLabel = settings.lastVaultBackupLabel,
                                onExportVaultFile = onExportVaultFile,
                                onRestoreVaultFile = onRestoreVaultFile
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultStatTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    val ext = LocalPureBitColors.current
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, ext.hairlineBorder),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MonoSpecStyle,
                color = ext.mutedText
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
