package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.audio.ReplayGainResolver
import com.example.audio.ReplayGainSource
import com.example.audio.r128.PendingReplayGainAnalysisPrompt
import com.example.audio.r128.StoredReplayGainSummary
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle
import com.example.ui.theme.MonoTimestampStyle

@Composable
fun ReplayGainOverwriteWarningDialog(
    prompt: PendingReplayGainAnalysisPrompt.SingleTrack,
    onConfirmAnalyzeAnyway: () -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val track = prompt.target.track
    val scrollState = rememberScrollState()

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = true),
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.testTag("rg_overwrite_warning_dialog"),
        icon = {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = ext.hiResGold,
                modifier = Modifier.size(30.dp)
            )
        },
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = stringResource(R.string.rg_warning_eyebrow_track),
                    style = MonoSpecStyle,
                    color = ext.hiResGold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.rg_warning_track_title),
                    style = MaterialTheme.typography.headlineSmall
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(scrollState),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.hairlineBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = listOf(track.artist, track.album)
                                .filter { it.isNotBlank() }
                                .joinToString(" — "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    prompt.existingProfiles.forEach { profile ->
                        StoredReplayGainIdentityRow(profile = profile)
                    }
                }

                Text(
                    text = stringResource(
                        if (prompt.hasNeonArchive) {
                            R.string.rg_warning_track_neon_note
                        } else {
                            R.string.rg_warning_track_other_note
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirmAnalyzeAnyway,
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ext.hiResGold,
                    contentColor = Color(0xFF14110A)
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("rg_overwrite_confirm_btn")
            ) {
                Text(stringResource(R.string.rg_warning_confirm_track))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("rg_overwrite_cancel_btn")
            ) {
                Text(stringResource(R.string.rg_warning_cancel))
            }
        }
    )
}

@Composable
fun ReplayGainAlbumWarningDialog(
    prompt: PendingReplayGainAnalysisPrompt.Album,
    onAnalyzeMissingOnly: () -> Unit,
    onAnalyzeFullAlbum: () -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val scrollState = rememberScrollState()
    val hasMissing = prompt.missingOfflineCount > 0

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = true),
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.testTag("rg_album_warning_dialog"),
        icon = {
            Icon(
                imageVector = if (hasMissing) Icons.Outlined.GraphicEq else Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = ext.hiResGold,
                modifier = Modifier.size(30.dp)
            )
        },
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = stringResource(R.string.rg_warning_eyebrow_album),
                    style = MonoSpecStyle,
                    color = ext.hiResGold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(
                        if (hasMissing) {
                            R.string.rg_warning_album_partial_title
                        } else {
                            R.string.rg_warning_album_all_title
                        }
                    ),
                    style = MaterialTheme.typography.headlineSmall
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(scrollState),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.hairlineBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = prompt.albumName,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${prompt.taggedOfflineCount} of ${prompt.offlineTrackCount} offline tracks already have ReplayGain" +
                                if (hasMissing) " · ${prompt.missingOfflineCount} missing" else "",
                            style = MonoTimestampStyle,
                            color = ext.hiResGold
                        )
                        val breakdown = buildList {
                            if (prompt.neonServerTaggedCount > 0) {
                                add("${prompt.neonServerTaggedCount} Server/Neon")
                            }
                            if (prompt.embeddedTaggedCount > 0) {
                                add("${prompt.embeddedTaggedCount} Embedded")
                            }
                            if (prompt.r128TaggedCount > 0) {
                                add("${prompt.r128TaggedCount} PureBit R128")
                            }
                        }.joinToString(" · ")
                        if (breakdown.isNotEmpty()) {
                            Text(
                                text = breakdown,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Text(
                    text = stringResource(
                        if (hasMissing) {
                            R.string.rg_warning_album_partial_note
                        } else {
                            R.string.rg_warning_album_all_note
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (hasMissing) {
                    Button(
                        onClick = onAnalyzeMissingOnly,
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ext.hiResGold,
                            contentColor = Color(0xFF14110A)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("rg_album_missing_only_btn")
                    ) {
                        Text(
                            text = stringResource(
                                R.string.rg_warning_analyze_missing_only,
                                prompt.missingOfflineCount
                            )
                        )
                    }
                    OutlinedButton(
                        onClick = onAnalyzeFullAlbum,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, ext.hairlineBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("rg_album_full_recalc_btn")
                    ) {
                        Text(
                            text = stringResource(
                                R.string.rg_warning_analyze_full_album,
                                prompt.offlineTrackCount
                            )
                        )
                    }
                } else {
                    Button(
                        onClick = onAnalyzeFullAlbum,
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("rg_album_full_recalc_btn")
                    ) {
                        Text(
                            text = stringResource(
                                R.string.rg_warning_reanalyze_full_album,
                                prompt.offlineTrackCount
                            )
                        )
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("rg_album_cancel_btn")
                ) {
                    Text(stringResource(R.string.rg_warning_cancel))
                }
            }
        }
    )
}

@Composable
private fun StoredReplayGainIdentityRow(profile: StoredReplayGainSummary) {
    val ext = LocalPureBitColors.current
    val accentColor = when {
        profile.source == ReplayGainSource.EMBEDDED_TAG -> ext.verifiedEmerald
        profile.isNeonArchive || profile.source == ReplayGainSource.PUREBIT_R128_ENGINE -> ext.hiResGold
        else -> MaterialTheme.colorScheme.primary
    }
    val valuesSummary = buildList {
        profile.trackGainDb?.let { add("Track ${ReplayGainResolver.formatDb(it)}") }
        profile.albumGainDb?.let { add("Album ${ReplayGainResolver.formatDb(it)}") }
    }.joinToString(" · ")

    Surface(
        color = accentColor.copy(alpha = 0.08f),
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = profile.displayTitle,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = accentColor,
                modifier = Modifier.weight(1f, fill = false),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (valuesSummary.isNotEmpty()) {
                Text(
                    text = valuesSummary,
                    style = MonoTimestampStyle,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}
