package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.audio.SignalPathState
import com.example.ui.SystemHealthState
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle

@Composable
fun OnboardingScreen(
    health: SystemHealthState,
    signalPath: SignalPathState,
    isModalRevisit: Boolean,
    onRefreshHealth: () -> Unit,
    onPickLocalFolder: () -> Unit,
    onComplete: () -> Unit
) {
    val context = LocalContext.current
    val ext = LocalPureBitColors.current

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        onRefreshHealth()
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                // Editorial Hero Banner
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(248.dp)
                    ) {
                        Image(
                            painter = painterResource(R.drawable.img_onboarding_hero_1797129132900),
                            contentDescription = "PureBit studio hardware banner",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            MaterialTheme.colorScheme.background.copy(alpha = 0.25f),
                                            MaterialTheme.colorScheme.background.copy(alpha = 0.72f),
                                            MaterialTheme.colorScheme.background
                                        )
                                    )
                                )
                        )
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .statusBarsPadding()
                                .padding(horizontal = 20.dp, vertical = 16.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.onboarding_eyebrow),
                                style = MonoSpecStyle,
                                color = ext.hiResGold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = if (isModalRevisit) "System Health & Permissions" else stringResource(R.string.onboarding_title),
                                style = MaterialTheme.typography.displaySmall,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = stringResource(R.string.onboarding_subtitle),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Step 1: Notifications (Android 13+ runtime prompt)
                item {
                    ReadinessChecklistCard(
                        icon = Icons.Outlined.NotificationsActive,
                        stepTag = "STEP 01 · FOREGROUND SERVICE",
                        title = "Media & Download Notifications",
                        description = "Keeps lossless background playback controls on your lock screen and prevents Android from terminating active offline downloads.",
                        isReady = health.notificationsGranted,
                        readyLabel = "Permission Granted",
                        actionLabel = "Grant Notification Access",
                        testTag = "onboarding_notifications_btn",
                        onActionClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                onRefreshHealth()
                            }
                        }
                    )
                }

                // Step 2: SAF Local Folder Access
                item {
                    ReadinessChecklistCard(
                        icon = Icons.Outlined.FolderOpen,
                        stepTag = "STEP 02 · PERSISTENT SAF STORAGE",
                        title = "Local Lossless Music Folders",
                        description = "Select one or more folders containing FLAC, WAV, or ALAC files. Uses scoped folder grants with zero broad storage permissions.",
                        isReady = health.localFolderCount > 0,
                        readyLabel = "${health.localFolderCount} Folder${if (health.localFolderCount == 1) "" else "s"} Linked",
                        actionLabel = if (health.localFolderCount > 0) "Add Another Folder" else "Select Music Folder",
                        allowActionWhenReady = true,
                        testTag = "onboarding_folder_btn",
                        onActionClick = onPickLocalFolder
                    )
                }

                // Step 3: Battery Optimization Exemption ("Unrestricted")
                item {
                    ReadinessChecklistCard(
                        icon = Icons.Outlined.BatteryChargingFull,
                        stepTag = "STEP 03 · BACKGROUND STABILITY",
                        title = "Unrestricted Battery Mode",
                        description = "Prevents Android Doze mode from stuttering 24-bit/192 kHz streams or killing background offline FLAC transfers. Choose App Battery Usage → Unrestricted.",
                        isReady = health.batteryUnrestricted,
                        readyLabel = "Unrestricted Enabled",
                        actionLabel = "Open Battery Settings",
                        testTag = "onboarding_battery_btn",
                        onActionClick = {
                            val appDetails = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null)
                            )
                            val batteryList = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            runCatching {
                                context.startActivity(appDetails)
                            }.onFailure {
                                runCatching { context.startActivity(batteryList) }
                            }
                        }
                    )
                }

                // Step 4: Audio Output & Android 14+ USB DAC Check
                item {
                    ReadinessChecklistCard(
                        icon = Icons.Outlined.Usb,
                        stepTag = "STEP 04 · HARDWARE AUDIO PATH",
                        title = "Audio Engine & USB DAC Output",
                        description = "${health.androidVersionLabel} · Active route: ${signalPath.outputDeviceName} (${signalPath.outputDeviceType}). ${signalPath.diagnosticNote}",
                        isReady = health.bitPerfectOsReady || signalPath.isUsbDacConnected,
                        readyLabel = if (signalPath.isUsbDacConnected) {
                            signalPath.bitPerfectStatus.label
                        } else if (health.bitPerfectOsReady) {
                            "Android 14+ Bit-Perfect Ready"
                        } else {
                            "High-Precision PCM Active"
                        },
                        actionLabel = "Refresh Audio Devices",
                        allowActionWhenReady = true,
                        testTag = "onboarding_dac_btn",
                        onActionClick = onRefreshHealth
                    )
                }
            }

            // Bottom Action Bar
            Surface(
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, ext.hairlineBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!isModalRevisit) {
                        TextButton(
                            onClick = onComplete,
                            modifier = Modifier.testTag("onboarding_skip_btn")
                        ) {
                            Text(
                                text = stringResource(R.string.onboarding_skip),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Button(
                        onClick = onComplete,
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("onboarding_enter_btn"),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Text(
                            text = if (isModalRevisit) "Done" else stringResource(R.string.onboarding_continue),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadinessChecklistCard(
    icon: ImageVector,
    stepTag: String,
    title: String,
    description: String,
    isReady: Boolean,
    readyLabel: String,
    actionLabel: String,
    testTag: String,
    allowActionWhenReady: Boolean = false,
    onActionClick: () -> Unit
) {
    val ext = LocalPureBitColors.current

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 7.dp),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (isReady) ext.verifiedEmerald.copy(alpha = 0.45f) else ext.hairlineBorder
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(
                                if (isReady) ext.verifiedEmeraldContainer else MaterialTheme.colorScheme.surfaceVariant
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isReady) Icons.Filled.CheckCircle else icon,
                            contentDescription = null,
                            tint = if (isReady) ext.verifiedEmerald else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stepTag,
                        style = MonoSpecStyle,
                        color = if (isReady) ext.verifiedEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (isReady) {
                    Surface(
                        color = ext.verifiedEmeraldContainer,
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(
                            text = readyLabel,
                            style = MonoSpecStyle,
                            color = ext.verifiedEmerald,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!isReady || allowActionWhenReady) {
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(
                    onClick = onActionClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag(testTag),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        containerColor = Color.Transparent
                    )
                ) {
                    Text(text = actionLabel, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}
