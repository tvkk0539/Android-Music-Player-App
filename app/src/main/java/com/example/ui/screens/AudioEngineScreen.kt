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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import com.example.audio.BitPerfectStatus
import com.example.audio.SignalPathState
import com.example.data.prefs.AudioEngineSettings
import com.example.data.prefs.BufferProfile
import com.example.ui.PureBitViewModel
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle

/**
 * Dedicated Audio Engine & USB DAC screen hosted inside `Menu -> Audio Engine`.
 *
 * Exposes live hardware signal telemetry, Android 14+ Bit-Perfect USB DAC negotiation,
 * Media3 DefaultAudioSink precision controls, and cloud streaming buffer profiles.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioEngineScreen(
    viewModel: PureBitViewModel,
    settings: AudioEngineSettings,
    signalPath: SignalPathState,
    onOpenSignalPath: () -> Unit,
    bottomContentPadding: Dp
) {
    val ext = LocalPureBitColors.current
    val isBitPerfect = signalPath.bitPerfectStatus == BitPerfectStatus.BIT_PERFECT_LOCKED

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 840.dp)
                .fillMaxSize()
                .testTag("audio_engine_list"),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 14.dp,
                bottom = bottomContentPadding
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Live Audio Hardware & Signal Path Card
            item(key = "audio_signal_path") {
                val gradientStart = if (isBitPerfect) {
                    ext.hiResGoldContainer.copy(alpha = 0.5f)
                } else {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.32f)
                }

                Surface(
                    onClick = onOpenSignalPath,
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (isBitPerfect) ext.hiResGold.copy(alpha = 0.65f) else ext.hairlineBorder
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_signal_path_card")
                ) {
                    Column(
                        modifier = Modifier
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(gradientStart, MaterialTheme.colorScheme.surface)
                                )
                            )
                            .padding(16.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (signalPath.isUsbDacConnected) {
                                        Icons.Outlined.Usb
                                    } else {
                                        Icons.Outlined.GraphicEq
                                    },
                                    contentDescription = null,
                                    tint = if (isBitPerfect) ext.hiResGold else MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.audio_signal_path_eyebrow),
                                    style = MonoSpecStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Surface(
                                color = if (isBitPerfect) {
                                    ext.hiResGoldContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                shape = RoundedCornerShape(999.dp)
                            ) {
                                Text(
                                    text = signalPath.bitPerfectStatus.label.uppercase(),
                                    style = MonoSpecStyle,
                                    color = if (isBitPerfect) {
                                        ext.hiResGold
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${signalPath.outputDeviceName} (${signalPath.outputDeviceType})",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = signalPath.diagnosticNote,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Icon(
                                imageVector = Icons.Filled.ChevronRight,
                                contentDescription = stringResource(R.string.cd_signal_path),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        if (signalPath.availableUsbSampleRates.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.audio_hardware_rates_prefix),
                                style = MonoSpecStyle,
                                color = ext.mutedText
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                signalPath.availableUsbSampleRates.forEach { rateHz ->
                                    val isNegotiated = signalPath.negotiatedSampleRateHz == rateHz
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (isNegotiated) {
                                            ext.hiResGoldContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant
                                        },
                                        border = BorderStroke(
                                            1.dp,
                                            if (isNegotiated) ext.hiResGold.copy(alpha = 0.6f) else ext.hairlineBorder
                                        )
                                    ) {
                                        Text(
                                            text = formatSampleRateKhz(rateHz),
                                            style = MonoSpecStyle,
                                            color = if (isNegotiated) {
                                                ext.hiResGold
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            },
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Core Audiophile Pipeline Switches
            item(key = "audio_pipeline_switches") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.audio_pipeline_section),
                        style = MonoSpecStyle,
                        color = ext.mutedText,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, ext.hairlineBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(vertical = 4.dp)) {
                            AudioToggleRow(
                                title = stringResource(R.string.audio_bit_perfect_title),
                                subtitle = stringResource(R.string.audio_bit_perfect_subtitle),
                                checked = settings.bitPerfectUsbEnabled,
                                testTag = "toggle_bit_perfect",
                                onCheckedChange = { viewModel.setBitPerfectUsbEnabled(it) }
                            )
                            HorizontalDivider(
                                color = ext.hairlineBorder,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )
                            AudioToggleRow(
                                title = stringResource(R.string.audio_gapless_title),
                                subtitle = stringResource(R.string.audio_gapless_subtitle),
                                checked = settings.gaplessEnabled,
                                testTag = "toggle_gapless",
                                onCheckedChange = { viewModel.setGaplessEnabled(it) }
                            )
                            HorizontalDivider(
                                color = ext.hairlineBorder,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )
                            AudioToggleRow(
                                title = stringResource(R.string.audio_float_pcm_title),
                                subtitle = stringResource(R.string.audio_float_pcm_subtitle),
                                checked = settings.floatPcmEnabled,
                                testTag = "toggle_float_pcm",
                                onCheckedChange = { viewModel.setFloatPcmEnabled(it) }
                            )
                            HorizontalDivider(
                                color = ext.hairlineBorder,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )
                            AudioToggleRow(
                                title = stringResource(R.string.audio_wifi_only_title),
                                subtitle = stringResource(R.string.audio_wifi_only_subtitle),
                                checked = settings.wifiOnlyDownloads,
                                testTag = "toggle_wifi_only",
                                onCheckedChange = { viewModel.setWifiOnlyDownloads(it) }
                            )
                        }
                    }
                }
            }

            // Strictly Optional OpenSubsonic Server Lyrics Fallback (OFF by default)
            item(key = "audio_opensubsonic_lyrics") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.audio_opensubsonic_lyrics_section),
                        style = MonoSpecStyle,
                        color = ext.mutedText,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, ext.hairlineBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        AudioToggleRow(
                            title = stringResource(R.string.audio_opensubsonic_lyrics_title),
                            subtitle = stringResource(R.string.audio_opensubsonic_lyrics_subtitle),
                            checked = settings.openSubsonicServerLyricsFallback,
                            testTag = "toggle_opensubsonic_lyrics_fallback",
                            onCheckedChange = { viewModel.setOpenSubsonicServerLyricsFallback(it) }
                        )
                    }
                }
            }

            // Streaming Buffer Profile Selector
            item(key = "audio_buffer_profiles") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.audio_buffer_section),
                        style = MonoSpecStyle,
                        color = ext.mutedText,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, ext.hairlineBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(vertical = 6.dp)) {
                            BufferProfile.entries.forEachIndexed { index, profile ->
                                val selected = settings.bufferProfile == profile
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 52.dp)
                                        .clickable { viewModel.setBufferProfile(profile) }
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                        .testTag("buffer_profile_${profile.name.lowercase()}"),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = selected,
                                        onClick = { viewModel.setBufferProfile(profile) }
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = profile.label,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = "MIN ${profile.minBufferMs / 1000}S · MAX ${profile.maxBufferMs / 1000}S",
                                            style = MonoSpecStyle,
                                            color = if (selected) MaterialTheme.colorScheme.primary else ext.mutedText
                                        )
                                    }
                                }
                                if (index < BufferProfile.entries.lastIndex) {
                                    HorizontalDivider(
                                        color = ext.hairlineBorder,
                                        modifier = Modifier.padding(horizontal = 16.dp)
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

@Composable
private fun AudioToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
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

private fun formatSampleRateKhz(rateHz: Int): String {
    val khz = rateHz / 1000.0
    return if (khz % 1.0 == 0.0) {
        "${khz.toInt()}kHz"
    } else {
        String.format("%.1fkHz", khz)
    }
}
