package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.vault.StagedVaultBackup
import com.example.data.vault.VaultRestoreResult
import com.example.ui.VaultBackupUiState
import com.example.ui.components.formatFileSize
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun VaultBackupControlsSection(
    backupUi: VaultBackupUiState,
    lastBackupAt: Long,
    lastBackupLabel: String,
    onExportVaultFile: () -> Unit,
    onRestoreVaultFile: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = LocalPureBitColors.current
    val formattedLastBackup = remember(lastBackupAt) {
        if (lastBackupAt <= 0L) null
        else SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault()).format(Date(lastBackupAt))
    }

    Column(modifier = modifier.fillMaxWidth()) {
        if (formattedLastBackup != null) {
            Text(
                text = "LAST BACKUP: $formattedLastBackup" +
                    if (lastBackupLabel.isNotBlank()) " ($lastBackupLabel)" else "",
                style = MonoSpecStyle,
                color = ext.verifiedEmerald
            )
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (backupUi.isBusy) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 8.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = ext.hiResGold
                )
                Text(
                    text = backupUi.busyLabel.ifBlank { "Processing Vault backup..." },
                    style = MaterialTheme.typography.bodySmall,
                    color = ext.hiResGold
                )
            }
            LinearProgressIndicator(
                color = ext.hiResGold,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onExportVaultFile,
                enabled = !backupUi.isBusy,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, ext.hiResGold.copy(alpha = 0.55f)),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("export_vault_file_btn")
            ) {
                Icon(
                    imageVector = Icons.Filled.CloudUpload,
                    contentDescription = null,
                    tint = ext.hiResGold,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Export .db",
                    color = ext.hiResGold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            OutlinedButton(
                onClick = onRestoreVaultFile,
                enabled = !backupUi.isBusy,
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("restore_vault_file_btn")
            ) {
                Icon(
                    imageVector = Icons.Filled.CloudDownload,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Restore .db",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun ConfirmVaultRestoreDialog(
    staged: StagedVaultBackup,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val modifiedLabel = remember(staged.lastModifiedMs) {
        if (staged.lastModifiedMs <= 0L) "Unknown"
        else SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault()).format(Date(staged.lastModifiedMs))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        icon = {
            Icon(
                imageVector = Icons.Filled.VerifiedUser,
                contentDescription = null,
                tint = ext.verifiedEmerald,
                modifier = Modifier.size(32.dp)
            )
        },
        title = {
            Text(
                text = "Restore Lifetime Vault?",
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    color = ext.verifiedEmerald.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, ext.verifiedEmerald.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = ext.verifiedEmerald,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "SQLITE INTEGRITY CHECK: OK",
                            style = MonoSpecStyle,
                            color = ext.verifiedEmerald
                        )
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.hairlineBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = staged.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${staged.trackCount} track${if (staged.trackCount == 1) "" else "s"} · ${staged.albumCount} album${if (staged.albumCount == 1) "" else "s"} · ${staged.playlistCount} playlist${if (staged.playlistCount == 1) "" else "s"}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = ext.hiResGold
                        )
                        Text(
                            text = "SIZE: ${formatFileSize(staged.fileSizeBytes)} · UPDATED: $modifiedLabel",
                            style = MonoSpecStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Text(
                    text = "This atomically replaces purebit_vault.db (with automatic rollback safety) without touching your scanned folders, then immediately matches your curated tracks against this device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ext.hiResGold,
                    contentColor = Color(0xFF14110A)
                ),
                modifier = Modifier.testTag("confirm_vault_restore_btn")
            ) {
                Text("Restore & Auto-Link")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun VaultRestoreCompleteDialog(
    result: VaultRestoreResult,
    onSwitchToVaultMode: () -> Unit,
    onOpenReviewSheet: () -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val recon = result.reconciliation

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        icon = {
            Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = ext.hiResGold,
                modifier = Modifier.size(34.dp)
            )
        },
        title = {
            Text(
                text = "Lifetime Vault Restored",
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Restored ${result.restoredTracks} curated track${if (result.restoredTracks == 1) "" else "s"} and ${result.restoredPlaylists} playlist${if (result.restoredPlaylists == 1) "" else "s"} from '${result.sourceDisplayName}'.",
                    style = MaterialTheme.typography.bodyMedium
                )

                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.hairlineBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "AUTO-RECONCILIATION (${recon.durationMs}ms)",
                            style = MonoSpecStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${recon.matchedCount} linked & ready to play",
                            style = MaterialTheme.typography.titleSmall,
                            color = ext.verifiedEmerald
                        )
                        if (recon.reviewNeededCount > 0) {
                            Text(
                                text = "${recon.reviewNeededCount} uncertain match${if (recon.reviewNeededCount == 1) "" else "es"} waiting in Review",
                                style = MaterialTheme.typography.bodySmall,
                                color = ext.hiResGold
                            )
                        }
                        if (recon.hydratedReplayGainCount > 0) {
                            Text(
                                text = "${recon.hydratedReplayGainCount} ReplayGain profile${if (recon.hydratedReplayGainCount == 1) "" else "s"} synced to Library",
                                style = MaterialTheme.typography.bodySmall,
                                color = ext.hiResGold
                            )
                        }
                        if (recon.unmatchedCount > 0) {
                            Text(
                                text = "${recon.unmatchedCount} missing (shown dimmed until their folders are scanned)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSwitchToVaultMode,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ext.hiResGold,
                    contentColor = Color(0xFF14110A)
                ),
                modifier = Modifier.testTag("restore_done_open_vault_btn")
            ) {
                Text("Open My Vault")
            }
        },
        dismissButton = {
            if (recon.needsAttentionCount > 0) {
                TextButton(
                    onClick = onOpenReviewSheet,
                    modifier = Modifier.testTag("restore_done_review_btn")
                ) {
                    Text("Review & Link (${recon.needsAttentionCount})")
                }
            } else {
                TextButton(onClick = onDismiss) {
                    Text("Done")
                }
            }
        }
    )
}
