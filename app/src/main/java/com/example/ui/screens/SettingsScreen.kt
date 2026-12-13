package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.audio.BitPerfectStatus
import com.example.audio.SignalPathState
import com.example.data.prefs.AudioEngineSettings
import com.example.data.prefs.BufferProfile
import com.example.data.vault.VaultReconciliationSummary
import com.example.data.vault.VaultStats
import com.example.ui.GoogleDriveUiState
import com.example.ui.PureBitViewModel
import com.example.ui.SystemHealthState
import com.example.ui.VaultBackupUiState
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle

@Composable
fun SettingsScreen(
    viewModel: PureBitViewModel,
    settings: AudioEngineSettings,
    signalPath: SignalPathState,
    health: SystemHealthState,
    totalTracks: Int,
    vaultStats: VaultStats,
    vaultSummary: VaultReconciliationSummary,
    vaultBackupUi: VaultBackupUiState,
    googleDriveUi: GoogleDriveUiState,
    crashReportCount: Int,
    onOpenSystemHealth: () -> Unit,
    onOpenSignalPath: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenVaultReview: () -> Unit,
    onExportVaultFile: () -> Unit,
    onRestoreVaultFile: () -> Unit,
    bottomContentPadding: Dp
) {
    val ext = LocalPureBitColors.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 14.dp,
            bottom = bottomContentPadding
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column {
                Text(
                    text = "PLAYBACK ENGINE & HARDWARE",
                    style = MonoSpecStyle,
                    color = ext.hiResGold
                )
                Text(
                    text = "Audio Engine",
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        // Live Audio Hardware & Signal Path Card
        item {
            Surface(
                onClick = onOpenSignalPath,
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(
                    1.dp,
                    if (signalPath.bitPerfectStatus == BitPerfectStatus.BIT_PERFECT_LOCKED) {
                        ext.hiResGold.copy(alpha = 0.65f)
                    } else {
                        ext.hairlineBorder
                    }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_signal_path_card")
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (signalPath.isUsbDacConnected) Icons.Outlined.Usb else Icons.Outlined.GraphicEq,
                                contentDescription = null,
                                tint = if (signalPath.bitPerfectStatus == BitPerfectStatus.BIT_PERFECT_LOCKED) {
                                    ext.hiResGold
                                } else {
                                    MaterialTheme.colorScheme.primary
                                }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "LIVE AUDIO SIGNAL PATH",
                                style = MonoSpecStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Surface(
                            color = if (signalPath.bitPerfectStatus == BitPerfectStatus.BIT_PERFECT_LOCKED) {
                                ext.hiResGoldContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Text(
                                text = signalPath.bitPerfectStatus.label.uppercase(),
                                style = MonoSpecStyle,
                                color = if (signalPath.bitPerfectStatus == BitPerfectStatus.BIT_PERFECT_LOCKED) {
                                    ext.hiResGold
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "${signalPath.outputDeviceName} (${signalPath.outputDeviceType})",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = signalPath.diagnosticNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (signalPath.availableUsbSampleRates.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "HARDWARE RATES: ${signalPath.availableUsbSampleRates.joinToString(" · ") { "${it / 1000}kHz" }}",
                            style = MonoSpecStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        // Core Audiophile Switches
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, ext.hairlineBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    SettingsToggleRow(
                        title = "Android 14+ Bit-Perfect USB DAC",
                        subtitle = "Negotiates MIXER_BEHAVIOR_BIT_PERFECT directly with USB DAC HAL when supported by device & track format.",
                        checked = settings.bitPerfectUsbEnabled,
                        testTag = "toggle_bit_perfect",
                        onCheckedChange = { viewModel.setBitPerfectUsbEnabled(it) }
                    )
                    HorizontalDivider(color = ext.hairlineBorder, modifier = Modifier.padding(horizontal = 16.dp))
                    SettingsToggleRow(
                        title = "Gapless Lossless Playback",
                        subtitle = "Seamless frame-accurate transitions for live albums and classical suites.",
                        checked = settings.gaplessEnabled,
                        testTag = "toggle_gapless",
                        onCheckedChange = { viewModel.setGaplessEnabled(it) }
                    )
                    HorizontalDivider(color = ext.hairlineBorder, modifier = Modifier.padding(horizontal = 16.dp))
                    SettingsToggleRow(
                        title = "High-Precision Float PCM Output",
                        subtitle = "Preserves 24-bit/32-bit dynamic headroom through Media3 DefaultAudioSink.",
                        checked = settings.floatPcmEnabled,
                        testTag = "toggle_float_pcm",
                        onCheckedChange = { viewModel.setFloatPcmEnabled(it) }
                    )
                    HorizontalDivider(color = ext.hairlineBorder, modifier = Modifier.padding(horizontal = 16.dp))
                    SettingsToggleRow(
                        title = "Wi-Fi Only Offline Downloads",
                        subtitle = "Prefer Wi-Fi before downloading large 24-bit FLAC/WAV files.",
                        checked = settings.wifiOnlyDownloads,
                        testTag = "toggle_wifi_only",
                        onCheckedChange = { viewModel.setWifiOnlyDownloads(it) }
                    )
                }
            }
        }

        // Streaming Buffer Profile
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, ext.hairlineBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "CLOUD STREAMING BUFFER PROFILE",
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    BufferProfile.entries.forEach { profile ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.setBufferProfile(profile) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = settings.bufferProfile == profile,
                                onClick = { viewModel.setBufferProfile(profile) }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = profile.label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }

        // System Health & Background Stability Entry Point
        item {
            val allHealthy = health.notificationsGranted && health.batteryUnrestricted
            Surface(
                onClick = onOpenSystemHealth,
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(
                    1.dp,
                    if (allHealthy) ext.verifiedEmerald.copy(alpha = 0.5f) else ext.hairlineBorder
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("open_system_health_btn")
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (allHealthy) Icons.Filled.CheckCircle else Icons.Outlined.HealthAndSafety,
                        contentDescription = null,
                        tint = if (allHealthy) ext.verifiedEmerald else ext.hiResGold,
                        modifier = Modifier.size(26.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Permissions & Background Stability",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "Notifications: ${if (health.notificationsGranted) "OK" else "Needed"} · Battery: ${if (health.batteryUnrestricted) "Unrestricted" else "Optimized"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        imageVector = Icons.Filled.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Crash Reports & Developer Diagnostics Entry Point
        item {
            Surface(
                onClick = onOpenDiagnostics,
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(
                    1.dp,
                    if (crashReportCount > 0) ext.hiResGold.copy(alpha = 0.55f) else ext.hairlineBorder
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("open_diagnostics_btn")
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.BugReport,
                        contentDescription = null,
                        tint = if (crashReportCount > 0) ext.hiResGold else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(26.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Crash Reports & Diagnostics",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = if (crashReportCount > 0) {
                                "$crashReportCount saved report${if (crashReportCount == 1) "" else "s"} · Tap to inspect or email developer"
                            } else {
                                "Flight recorder armed · Email bug snapshots anytime"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        imageVector = Icons.Filled.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Separate Lifetime Vault SQLite Database & Smart Bridge Status Card
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(
                    1.dp,
                    if (vaultSummary.needsAttentionCount > 0 || vaultStats.trackCount > 0) {
                        ext.hiResGold.copy(alpha = 0.55f)
                    } else {
                        ext.hairlineBorder
                    }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_vault_status_card")
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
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
                                text = "LIFETIME VAULT · PUREBIT_VAULT.DB",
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

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "${vaultStats.trackCount} curated track${if (vaultStats.trackCount == 1) "" else "s"} · ${vaultStats.albumCount} album${if (vaultStats.albumCount == 1) "" else "s"} · ${vaultStats.playlistCount} playlist${if (vaultStats.playlistCount == 1) "" else "s"}",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    if (vaultSummary.totalVaultTracks > 0) {
                        Spacer(modifier = Modifier.height(8.dp))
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
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "BRIDGE: ${vaultSummary.matchedCount} linked · ${vaultSummary.reviewNeededCount} review · ${vaultSummary.unmatchedCount} missing" +
                                if (vaultSummary.manualPinCount > 0) " (${vaultSummary.manualPinCount} pinned)" else "",
                            style = MonoSpecStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Stored in a separate portable SQLite database with zero device file paths. Save tracks, albums, or playlists from your Library or Now Playing.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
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
                            Icon(Icons.Filled.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (vaultSummary.needsAttentionCount > 0) {
                                    "Review & Link (${vaultSummary.needsAttentionCount})"
                                } else {
                                    "Inspect Links"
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
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Re-Match")
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = ext.hairlineBorder)
                    Spacer(modifier = Modifier.height(12.dp))

                    GoogleDriveConnectSection(
                        driveUi = googleDriveUi,
                        onConnect = { viewModel.connectGoogleDrive() },
                        onBackupNow = { viewModel.backupVaultToGoogleDrive() },
                        onOpenSnapshots = { viewModel.openGoogleDriveSnapshots() },
                        onDisconnect = { viewModel.disconnectGoogleDrive() },
                        onDismissError = { viewModel.clearGoogleDriveError() }
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = ext.hairlineBorder)
                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = "INSTANT FILE PICKER · LOCAL / SD / DRIVE APP",
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))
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

        // Room Database Index Maintenance
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, ext.hairlineBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "ROOM SQLITE CATALOG",
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "$totalTracks indexed track${if (totalTracks == 1) "" else "s"} across ${health.localFolderCount} local folder(s) & ${health.cloudSourceCount} cloud source(s).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = { viewModel.rescanAllSources() },
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("rescan_all_btn")
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Rescan All Local & WebDAV Sources")
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag),
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = MaterialTheme.colorScheme.primary
            )
        )
    }
}
