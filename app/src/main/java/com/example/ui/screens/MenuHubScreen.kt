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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.audio.BitPerfectStatus
import com.example.audio.SignalPathState
import com.example.data.prefs.AudioEngineSettings
import com.example.data.vault.VaultReconciliationSummary
import com.example.data.vault.VaultStats
import com.example.source.ScanProgress
import com.example.ui.GoogleDriveUiState
import com.example.ui.SystemHealthState
import com.example.ui.components.formatFileSize
import com.example.ui.navigation.MenuSection
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle

/**
 * Editorial PureBit Command Center (`Menu` tab root).
 *
 * Groups media sources, offline storage, audiophile hardware settings, Lifetime Vault backup,
 * and system diagnostics into glanceable status rows that drill cleanly into dedicated sub-screens.
 */
@Composable
fun MenuHubScreen(
    signalPath: SignalPathState,
    settings: AudioEngineSettings,
    health: SystemHealthState,
    scanProgress: ScanProgress,
    totalTracks: Int,
    sourceCount: Int,
    activeDownloadCount: Int,
    completedDownloadCount: Int,
    offlineStorageBytes: Long,
    vaultStats: VaultStats,
    vaultSummary: VaultReconciliationSummary,
    googleDriveUi: GoogleDriveUiState,
    crashReportCount: Int,
    onOpenSection: (MenuSection) -> Unit,
    onOpenSignalPath: () -> Unit,
    onQuickRescanAll: () -> Unit,
    bottomContentPadding: Dp
) {
    val ext = LocalPureBitColors.current
    val isBitPerfect = signalPath.bitPerfectStatus == BitPerfectStatus.BIT_PERFECT_LOCKED
    val needsPermissionsCheck = !health.notificationsGranted || !health.batteryUnrestricted

    val sourcesSubtitle = when {
        scanProgress.isScanning ->
            "Scanning ${scanProgress.sourceName} · ${scanProgress.scannedFiles} files"
        sourceCount == 0 ->
            stringResource(R.string.menu_row_sources_empty)
        else ->
            "${health.localFolderCount} local folder${if (health.localFolderCount == 1) "" else "s"} · ${health.cloudSourceCount} cloud"
    }

    val downloadsSubtitle = when {
        activeDownloadCount > 0 ->
            "$activeDownloadCount downloading · $completedDownloadCount ready · ${formatFileSize(offlineStorageBytes)}"
        completedDownloadCount > 0 ->
            "$completedDownloadCount offline track${if (completedDownloadCount == 1) "" else "s"} · ${formatFileSize(offlineStorageBytes)}"
        else ->
            stringResource(R.string.menu_row_downloads_empty)
    }

    val audioSubtitle = "${signalPath.bitPerfectStatus.label} · ${settings.bufferProfile.label}"

    val vaultSyncTail = when {
        googleDriveUi.isConnected && googleDriveUi.accountEmail.isNotBlank() ->
            "Drive synced"
        settings.lastVaultBackupAt > 0L ->
            "Backup saved"
        else ->
            "Portable purebit_vault.db"
    }
    val vaultSubtitle = "${vaultStats.trackCount} track${if (vaultStats.trackCount == 1) "" else "s"} · ${vaultStats.playlistCount} playlist${if (vaultStats.playlistCount == 1) "" else "s"} · $vaultSyncTail"

    val systemSubtitle = buildString {
        append("Notifications: ")
        append(if (health.notificationsGranted) "OK" else "Needed")
        append(" · Battery: ")
        append(if (health.batteryUnrestricted) "Unrestricted" else "Optimized")
        if (crashReportCount > 0) {
            append(" · $crashReportCount crash log${if (crashReportCount == 1) "" else "s"}")
        }
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 840.dp)
                .fillMaxSize()
                .testTag("menu_hub_list"),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 14.dp,
                bottom = bottomContentPadding
            ),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Editorial Header
            item(key = "menu_header") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.menu_eyebrow),
                        style = MonoSpecStyle,
                        color = ext.hiResGold
                    )
                    Text(
                        text = stringResource(R.string.menu_title),
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "$totalTracks indexed · ${vaultStats.trackCount} in Vault · ${formatFileSize(offlineStorageBytes)} offline",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Live Audio Signal Path Hero Banner
            item(key = "menu_live_output") {
                LiveOutputHeroCard(
                    signalPath = signalPath,
                    isBitPerfect = isBitPerfect,
                    onClick = onOpenSignalPath
                )
            }

            // Group 1: Media & Storage
            item(key = "menu_group_media") {
                MenuSectionGroup(
                    eyebrow = stringResource(R.string.menu_section_media_storage)
                ) {
                    MenuHubRow(
                        icon = Icons.Outlined.CloudQueue,
                        iconTint = MaterialTheme.colorScheme.primary,
                        iconContainer = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                        title = stringResource(R.string.menu_row_sources_title),
                        subtitle = sourcesSubtitle,
                        testTag = "menu_row_sources",
                        trailingAccessory = {
                            if (scanProgress.isScanning) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = ext.hiResGold
                                )
                            } else if (sourceCount > 0) {
                                Surface(
                                    onClick = onQuickRescanAll,
                                    shape = RoundedCornerShape(999.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    border = BorderStroke(1.dp, ext.hairlineBorder),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("menu_quick_scan_button")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Refresh,
                                            contentDescription = stringResource(R.string.cd_menu_quick_scan),
                                            tint = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = stringResource(R.string.menu_quick_scan),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                        },
                        onClick = { onOpenSection(MenuSection.SOURCES) }
                    )

                    HorizontalDivider(
                        color = ext.hairlineBorder,
                        modifier = Modifier.padding(start = 68.dp, end = 14.dp)
                    )

                    MenuHubRow(
                        icon = Icons.Outlined.DownloadForOffline,
                        iconTint = ext.verifiedEmerald,
                        iconContainer = ext.verifiedEmeraldContainer.copy(alpha = 0.75f),
                        title = stringResource(R.string.menu_row_downloads_title),
                        subtitle = downloadsSubtitle,
                        testTag = "menu_row_downloads",
                        badgeText = if (activeDownloadCount > 0) "$activeDownloadCount ACTIVE" else null,
                        badgeColor = ext.verifiedEmerald,
                        badgeContainer = ext.verifiedEmeraldContainer,
                        onClick = { onOpenSection(MenuSection.DOWNLOADS) }
                    )
                }
            }

            // Group 2: Audio & Playback
            item(key = "menu_group_audio") {
                MenuSectionGroup(
                    eyebrow = stringResource(R.string.menu_section_audio_playback)
                ) {
                    MenuHubRow(
                        icon = Icons.Outlined.GraphicEq,
                        iconTint = if (isBitPerfect) ext.hiResGold else MaterialTheme.colorScheme.primary,
                        iconContainer = if (isBitPerfect) {
                            ext.hiResGoldContainer.copy(alpha = 0.85f)
                        } else {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                        },
                        title = stringResource(R.string.menu_row_audio_title),
                        subtitle = audioSubtitle,
                        testTag = "menu_row_audio_engine",
                        badgeText = if (isBitPerfect) "BIT-PERFECT" else null,
                        badgeColor = ext.hiResGold,
                        badgeContainer = ext.hiResGoldContainer,
                        onClick = { onOpenSection(MenuSection.AUDIO_ENGINE) }
                    )
                }
            }

            // Group 3: Lifetime Vault
            item(key = "menu_group_vault") {
                MenuSectionGroup(
                    eyebrow = stringResource(R.string.menu_section_lifetime_vault)
                ) {
                    MenuHubRow(
                        icon = Icons.Filled.BookmarkAdded,
                        iconTint = ext.hiResGold,
                        iconContainer = ext.hiResGoldContainer.copy(alpha = 0.85f),
                        title = stringResource(R.string.menu_row_vault_title),
                        subtitle = vaultSubtitle,
                        testTag = "menu_row_vault_backup",
                        badgeText = if (vaultSummary.reviewNeededCount > 0) {
                            "${vaultSummary.reviewNeededCount} REVIEW"
                        } else {
                            null
                        },
                        badgeColor = ext.hiResGold,
                        badgeContainer = ext.hiResGoldContainer,
                        onClick = { onOpenSection(MenuSection.VAULT_BACKUP) }
                    )
                }
            }

            // Group 4: System & Diagnostics
            item(key = "menu_group_system") {
                MenuSectionGroup(
                    eyebrow = stringResource(R.string.menu_section_system_diagnostics)
                ) {
                    val systemBadgeText = when {
                        crashReportCount > 0 -> "$crashReportCount LOG${if (crashReportCount == 1) "" else "S"}"
                        needsPermissionsCheck -> "CHECK"
                        else -> null
                    }
                    val systemBadgeColor = if (crashReportCount > 0) {
                        MaterialTheme.colorScheme.error
                    } else {
                        ext.hiResGold
                    }
                    val systemBadgeContainer = if (crashReportCount > 0) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        ext.hiResGoldContainer
                    }
                    MenuHubRow(
                        icon = Icons.Outlined.HealthAndSafety,
                        iconTint = if (crashReportCount > 0) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.secondary
                        },
                        iconContainer = if (crashReportCount > 0) {
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.8f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        title = stringResource(R.string.menu_row_system_title),
                        subtitle = systemSubtitle,
                        testTag = "menu_row_system_diagnostics",
                        badgeText = systemBadgeText,
                        badgeColor = systemBadgeColor,
                        badgeContainer = systemBadgeContainer,
                        onClick = { onOpenSection(MenuSection.SYSTEM_DIAGNOSTICS) }
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveOutputHeroCard(
    signalPath: SignalPathState,
    isBitPerfect: Boolean,
    onClick: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val accentTint = if (isBitPerfect) ext.hiResGold else MaterialTheme.colorScheme.primary
    val gradientStart = if (isBitPerfect) {
        ext.hiResGoldContainer.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 1.dp,
            color = if (isBitPerfect) ext.hiResGold.copy(alpha = 0.6f) else ext.hairlineBorder
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("menu_live_output_card")
    ) {
        Column(
            modifier = Modifier
                .background(
                    Brush.linearGradient(
                        colors = listOf(gradientStart, MaterialTheme.colorScheme.surface)
                    )
                )
                .padding(16.dp),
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
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (isBitPerfect) ext.hiResGold else ext.verifiedEmerald)
                    )
                    Text(
                        text = stringResource(R.string.menu_live_output_eyebrow),
                        style = MonoSpecStyle,
                        color = accentTint
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.menu_inspect_signal_short),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Icon(
                        imageVector = Icons.Filled.ChevronRight,
                        contentDescription = stringResource(R.string.cd_signal_path),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (isBitPerfect) ext.hiResGoldContainer else MaterialTheme.colorScheme.surfaceVariant
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (signalPath.isUsbDacConnected) {
                            Icons.Outlined.Usb
                        } else {
                            Icons.Outlined.GraphicEq
                        },
                        contentDescription = null,
                        tint = accentTint,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${signalPath.outputDeviceName} (${signalPath.outputDeviceType})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val rateTelemetry = if (signalPath.negotiatedSampleRateHz > 0) {
                        val rateKhz = signalPath.negotiatedSampleRateHz / 1000.0
                        val rateFormatted = if (rateKhz % 1.0 == 0.0) {
                            "${rateKhz.toInt()} kHz"
                        } else {
                            String.format("%.1f kHz", rateKhz)
                        }
                        val depthPart = if (signalPath.negotiatedBitDepth > 0) {
                            "${signalPath.negotiatedBitDepth}-bit · "
                        } else {
                            ""
                        }
                        "${signalPath.bitPerfectStatus.label} · $depthPart$rateFormatted"
                    } else {
                        "${signalPath.bitPerfectStatus.label} · ${signalPath.sourceFormatLabel}"
                    }
                    Text(
                        text = rateTelemetry,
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
private fun MenuSectionGroup(
    eyebrow: String,
    content: @Composable () -> Unit
) {
    val ext = LocalPureBitColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = eyebrow,
            style = MonoSpecStyle,
            color = ext.mutedText,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, ext.hairlineBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun MenuHubRow(
    icon: ImageVector,
    iconTint: Color,
    iconContainer: Color,
    title: String,
    subtitle: String,
    testTag: String,
    badgeText: String? = null,
    badgeColor: Color = MaterialTheme.colorScheme.primary,
    badgeContainer: Color = MaterialTheme.colorScheme.primaryContainer,
    trailingAccessory: (@Composable () -> Unit)? = null,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 14.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(iconContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp)
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (badgeText != null) {
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = badgeContainer
            ) {
                Text(
                    text = badgeText,
                    style = MonoSpecStyle,
                    color = badgeColor,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                )
            }
        }

        if (trailingAccessory != null) {
            Spacer(modifier = Modifier.width(8.dp))
            trailingAccessory()
        }

        Spacer(modifier = Modifier.width(4.dp))

        Icon(
            imageVector = Icons.Filled.ChevronRight,
            contentDescription = stringResource(R.string.cd_open_section),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
    }
}

/**
 * Unified top navigation bar for every drill-down sub-screen hosted inside [MenuHubScreen].
 * Enforces a 48dp Back touch target, PureBit eyebrow/title hierarchy, and hairline separation.
 */
@Composable
fun MenuSubScreenHeader(
    eyebrow: String,
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    trailingAction: (@Composable () -> Unit)? = null
) {
    val ext = LocalPureBitColors.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .testTag("menu_subscreen_header")
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            Row(
                modifier = Modifier
                    .widthIn(max = 840.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("menu_subscreen_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.cd_back),
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }

                Spacer(modifier = Modifier.width(4.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = eyebrow,
                        style = MonoSpecStyle,
                        color = ext.hiResGold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (trailingAction != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    trailingAction()
                }
            }
        }
        HorizontalDivider(color = ext.hairlineBorder)
    }
}
