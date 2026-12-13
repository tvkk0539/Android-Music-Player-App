package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderSpecial
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.cloud.DriveVaultSnapshot
import com.example.cloud.GoogleDriveVaultClient
import com.example.ui.GoogleDriveUiState
import com.example.ui.components.formatFileSize
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun GoogleDriveConnectSection(
    driveUi: GoogleDriveUiState,
    onConnect: () -> Unit,
    onBackupNow: () -> Unit,
    onOpenSnapshots: () -> Unit,
    onDisconnect: () -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = LocalPureBitColors.current

    Column(modifier = modifier.fillMaxWidth()) {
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
                    imageVector = if (driveUi.isConnected) Icons.Filled.CloudDone else Icons.Filled.CloudQueue,
                    contentDescription = null,
                    tint = if (driveUi.isConnected) ext.verifiedEmerald else ext.hiResGold,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "GOOGLE DRIVE CLOUD SYNC",
                    style = MonoSpecStyle,
                    color = if (driveUi.isConnected) ext.verifiedEmerald else ext.hiResGold
                )
            }

            if (driveUi.isConnected) {
                Surface(
                    color = ext.verifiedEmerald.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, ext.verifiedEmerald.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(ext.verifiedEmerald)
                        )
                        Text(
                            text = "CONNECTED",
                            style = MonoSpecStyle,
                            color = ext.verifiedEmerald
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (driveUi.isConnected) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, ext.hairlineBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = driveUi.accountEmail.ifBlank { "Google Drive Connected" },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.FolderSpecial,
                                contentDescription = null,
                                tint = ext.hiResGold,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "${GoogleDriveVaultClient.BACKUP_FOLDER_NAME}/ · drive.file only",
                                style = MonoSpecStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    IconButton(
                        onClick = onDisconnect,
                        enabled = !driveUi.isBusy,
                        modifier = Modifier.testTag("disconnect_google_drive_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.LinkOff,
                            contentDescription = "Disconnect Google Drive",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (driveUi.isBusy) {
                DriveProgressRow(label = driveUi.busyLabel)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onBackupNow,
                    enabled = !driveUi.isBusy,
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ext.hiResGold,
                        contentColor = Color(0xFF14110A)
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("gdrive_backup_now_btn")
                ) {
                    Icon(
                        imageVector = Icons.Filled.CloudUpload,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Backup to Drive",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                OutlinedButton(
                    onClick = onOpenSnapshots,
                    enabled = !driveUi.isBusy,
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("gdrive_open_snapshots_btn")
                ) {
                    Icon(
                        imageVector = Icons.Filled.History,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    val label = if (driveUi.snapshots.isNotEmpty()) {
                        "Snapshots (${driveUi.snapshots.size})"
                    } else {
                        "Cloud Backups"
                    }
                    Text(
                        text = label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        } else {
            Text(
                text = "Connect your Google Drive to save versioned Vault backups into a visible '${GoogleDriveVaultClient.BACKUP_FOLDER_NAME}' folder and restore with 1 tap on any new phone. Uses least-privilege drive.file scope only.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(10.dp))

            if (driveUi.isBusy) {
                DriveProgressRow(label = driveUi.busyLabel)
            }

            Button(
                onClick = onConnect,
                enabled = !driveUi.isBusy,
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ext.hiResGold,
                    contentColor = Color(0xFF14110A)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("connect_google_drive_btn")
            ) {
                Icon(
                    imageVector = Icons.Filled.CloudQueue,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Connect Google Drive")
            }
        }

        if (driveUi.lastError != null) {
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                color = if (driveUi.isSha1ConfigError) {
                    ext.hiResGoldContainer.copy(alpha = 0.65f)
                } else {
                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                },
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(
                    1.dp,
                    if (driveUi.isSha1ConfigError) ext.hiResGold.copy(alpha = 0.6f)
                    else MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            tint = if (driveUi.isSha1ConfigError) ext.hiResGold else MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (driveUi.isSha1ConfigError) "OAUTH SHA-1 SETUP REQUIRED" else "GOOGLE DRIVE NOTICE",
                            style = MonoSpecStyle,
                            color = if (driveUi.isSha1ConfigError) ext.hiResGold else MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = driveUi.lastError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = onDismissError) {
                            Text("Dismiss")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DriveProgressRow(label: String) {
    val ext = LocalPureBitColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(bottom = 6.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(15.dp),
                strokeWidth = 2.dp,
                color = ext.hiResGold
            )
            Text(
                text = label.ifBlank { "Syncing with Google Drive..." },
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
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoogleDriveSnapshotsSheet(
    driveUi: GoogleDriveUiState,
    onRefresh: () -> Unit,
    onBackupNow: () -> Unit,
    onRestoreSnapshot: (DriveVaultSnapshot) -> Unit,
    onDeleteSnapshot: (DriveVaultSnapshot) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalPureBitColors.current
    var snapshotPendingDelete by remember { mutableStateOf<DriveVaultSnapshot?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "GOOGLE DRIVE · ${GoogleDriveVaultClient.BACKUP_FOLDER_NAME.uppercase()}",
                        style = MonoSpecStyle,
                        color = ext.hiResGold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Cloud Vault Snapshots",
                        style = MaterialTheme.typography.headlineSmall
                    )
                    if (driveUi.accountEmail.isNotBlank()) {
                        Text(
                            text = driveUi.accountEmail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = onRefresh,
                    enabled = !driveUi.isLoadingSnapshots && !driveUi.isBusy,
                    modifier = Modifier.testTag("gdrive_snapshots_refresh_btn")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Refresh Google Drive snapshots"
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Button(
                onClick = onBackupNow,
                enabled = !driveUi.isBusy && !driveUi.isLoadingSnapshots,
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ext.hiResGold,
                    contentColor = Color(0xFF14110A)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("gdrive_sheet_backup_now_btn")
            ) {
                Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Create New Cloud Snapshot")
            }

            if (driveUi.isBusy) {
                Spacer(modifier = Modifier.height(10.dp))
                DriveProgressRow(label = driveUi.busyLabel)
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = ext.hairlineBorder)
            Spacer(modifier = Modifier.height(10.dp))

            when {
                driveUi.isLoadingSnapshots -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.dp,
                            color = ext.hiResGold
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "Reading '${GoogleDriveVaultClient.BACKUP_FOLDER_NAME}'...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                driveUi.snapshots.isEmpty() -> {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, ext.hairlineBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "No Cloud Snapshots Yet",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Tap 'Create New Cloud Snapshot' above to upload an integrity-verified copy of purebit_vault.db to your visible Google Drive folder.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        itemsIndexed(driveUi.snapshots, key = { _, item -> item.fileId }) { index, snapshot ->
                            DriveSnapshotCard(
                                snapshot = snapshot,
                                isLatest = index == 0,
                                enabled = !driveUi.isBusy,
                                onRestore = { onRestoreSnapshot(snapshot) },
                                onDelete = { snapshotPendingDelete = snapshot }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }

    val pendingDelete = snapshotPendingDelete
    if (pendingDelete != null) {
        AlertDialog(
            onDismissRequest = { snapshotPendingDelete = null },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("Delete Cloud Snapshot?") },
            text = {
                Text(
                    text = "Permanently remove '${pendingDelete.name}' from '${GoogleDriveVaultClient.BACKUP_FOLDER_NAME}' in Google Drive? Your Vault on this phone is unaffected.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteSnapshot(pendingDelete)
                        snapshotPendingDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { snapshotPendingDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun DriveSnapshotCard(
    snapshot: DriveVaultSnapshot,
    isLatest: Boolean,
    enabled: Boolean,
    onRestore: () -> Unit,
    onDelete: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val dateLabel = remember(snapshot.modifiedTimeMs) {
        if (snapshot.modifiedTimeMs <= 0L) "Unknown date"
        else SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault()).format(Date(snapshot.modifiedTimeMs))
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(
            1.dp,
            if (isLatest) ext.verifiedEmerald.copy(alpha = 0.45f) else ext.hairlineBorder
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("gdrive_snapshot_card_${snapshot.fileId}")
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = dateLabel,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (isLatest) {
                    Surface(
                        color = ext.verifiedEmerald.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(
                            text = "LATEST",
                            style = MonoSpecStyle,
                            color = ext.verifiedEmerald,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            if (snapshot.trackCount >= 0) {
                Text(
                    text = "${snapshot.trackCount} track${if (snapshot.trackCount == 1) "" else "s"} · ${snapshot.albumCount.coerceAtLeast(0)} albums · ${snapshot.playlistCount.coerceAtLeast(0)} playlists",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.hiResGold
                )
            }
            Text(
                text = buildString {
                    append(formatFileSize(snapshot.sizeBytes))
                    if (snapshot.deviceModel.isNotBlank()) {
                        append(" · ")
                        append(snapshot.deviceModel)
                    }
                    if (snapshot.appVersion.isNotBlank()) {
                        append(" · v")
                        append(snapshot.appVersion)
                    }
                },
                style = MonoSpecStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = snapshot.name,
                style = MonoSpecStyle,
                color = ext.mutedText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onRestore,
                    enabled = enabled,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, ext.hiResGold.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .testTag("gdrive_restore_${snapshot.fileId}")
                ) {
                    Icon(
                        imageVector = Icons.Filled.CloudDownload,
                        contentDescription = null,
                        tint = ext.hiResGold,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Verify & Restore", color = ext.hiResGold)
                }

                IconButton(
                    onClick = onDelete,
                    enabled = enabled,
                    modifier = Modifier.testTag("gdrive_delete_${snapshot.fileId}")
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = "Delete snapshot ${snapshot.name}",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}
