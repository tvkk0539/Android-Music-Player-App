package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.source.ScanProgress
import com.example.ui.SystemHealthState
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle

/**
 * Dedicated System Health, Diagnostics & Local Catalog screen hosted inside
 * `Menu -> System & Diagnostics`.
 *
 * Groups background playback stability, flight-recorder crash reports,
 * `purebit_library.db` index telemetry, and runtime architecture details.
 */
@Composable
fun SystemDiagnosticsScreen(
    health: SystemHealthState,
    scanProgress: ScanProgress,
    totalTracks: Int,
    crashReportCount: Int,
    onOpenSystemHealth: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onRescanAllSources: () -> Unit,
    bottomContentPadding: Dp
) {
    val ext = LocalPureBitColors.current
    val allHealthy = health.notificationsGranted && health.batteryUnrestricted

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 840.dp)
                .fillMaxSize()
                .testTag("system_diagnostics_list"),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 14.dp,
                bottom = bottomContentPadding
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Section 1: Background Stability & Crash Diagnostics
            item(key = "system_health_and_logs") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.system_health_section),
                        style = MonoSpecStyle,
                        color = ext.mutedText,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )

                    // Permissions & Background Stability Card
                    Surface(
                        onClick = onOpenSystemHealth,
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (allHealthy) {
                                ext.verifiedEmerald.copy(alpha = 0.5f)
                            } else {
                                ext.hiResGold.copy(alpha = 0.5f)
                            }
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
                                imageVector = if (allHealthy) {
                                    Icons.Filled.CheckCircle
                                } else {
                                    Icons.Outlined.HealthAndSafety
                                },
                                contentDescription = null,
                                tint = if (allHealthy) ext.verifiedEmerald else ext.hiResGold,
                                modifier = Modifier.size(26.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.system_permissions_title),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (allHealthy) {
                                            ext.verifiedEmeraldContainer
                                        } else {
                                            ext.hiResGoldContainer
                                        }
                                    ) {
                                        Text(
                                            text = stringResource(
                                                if (allHealthy) R.string.system_status_optimal else R.string.system_status_action
                                            ),
                                            style = MonoSpecStyle,
                                            color = if (allHealthy) ext.verifiedEmerald else ext.hiResGold,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = "Notifications: ${if (health.notificationsGranted) "OK" else "Needed"} · Battery: ${if (health.batteryUnrestricted) "Unrestricted" else "Optimized"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Filled.ChevronRight,
                                contentDescription = stringResource(R.string.cd_open_section),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // Crash Reports & Developer Diagnostics Card
                    Surface(
                        onClick = onOpenDiagnostics,
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (crashReportCount > 0) {
                                MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
                            } else {
                                ext.hairlineBorder
                            }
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
                                tint = if (crashReportCount > 0) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                modifier = Modifier.size(26.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.system_crash_title),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (crashReportCount > 0) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.errorContainer
                                        ) {
                                            Text(
                                                text = "$crashReportCount LOG${if (crashReportCount == 1) "" else "S"}",
                                                style = MonoSpecStyle,
                                                color = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = if (crashReportCount > 0) {
                                        "$crashReportCount saved report${if (crashReportCount == 1) "" else "s"} · Tap to inspect or email developer"
                                    } else {
                                        stringResource(R.string.system_crash_idle_subtitle)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Filled.ChevronRight,
                                contentDescription = stringResource(R.string.cd_open_section),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Section 2: Room SQLite Catalog Overview
            item(key = "system_catalog_card") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.system_catalog_section),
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
                            .testTag("system_catalog_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CatalogMetricTile(
                                    label = stringResource(R.string.system_stat_tracks),
                                    value = totalTracks.toString(),
                                    modifier = Modifier.weight(1f)
                                )
                                CatalogMetricTile(
                                    label = stringResource(R.string.system_stat_folders),
                                    value = health.localFolderCount.toString(),
                                    modifier = Modifier.weight(1f)
                                )
                                CatalogMetricTile(
                                    label = stringResource(R.string.system_stat_cloud),
                                    value = health.cloudSourceCount.toString(),
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            OutlinedButton(
                                onClick = onRescanAllSources,
                                enabled = !scanProgress.isScanning,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("rescan_all_btn")
                            ) {
                                if (scanProgress.isScanning) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Scanning ${scanProgress.sourceName} (${scanProgress.scannedFiles})…")
                                } else {
                                    Icon(
                                        imageVector = Icons.Filled.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.system_rescan_all))
                                }
                            }
                        }
                    }
                }
            }

            // Section 3: Runtime & Architecture Info Footer
            item(key = "system_about_card") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.system_about_section),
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
                            .testTag("system_about_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Memory,
                                        contentDescription = null,
                                        tint = ext.hiResGold,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "PureBit v${BuildConfig.VERSION_NAME}",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (health.bitPerfectOsReady) {
                                        ext.hiResGoldContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    }
                                ) {
                                    Text(
                                        text = health.androidVersionLabel,
                                        style = MonoSpecStyle,
                                        color = if (health.bitPerfectOsReady) {
                                            ext.hiResGold
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                    )
                                }
                            }

                            Text(
                                text = stringResource(
                                    if (health.bitPerfectOsReady) {
                                        R.string.system_bit_perfect_os_ready
                                    } else {
                                        R.string.system_standard_os_hal
                                    }
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (health.bitPerfectOsReady) {
                                    ext.verifiedEmerald
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            Text(
                                text = stringResource(R.string.system_about_dual_db),
                                style = MonoSpecStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogMetricTile(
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
