package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.audio.ReplayGainSource
import com.example.audio.r128.ReplayGainAnalysisUiState
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle

data class ReplayGainProvenancePalette(
    val containerColor: Color,
    val contentColor: Color,
    val borderColor: Color
)

@Composable
fun replayGainProvenancePalette(source: ReplayGainSource): ReplayGainProvenancePalette {
    val ext = LocalPureBitColors.current
    return when (source) {
        ReplayGainSource.PUREBIT_R128_ENGINE -> ReplayGainProvenancePalette(
            containerColor = ext.verifiedEmeraldContainer,
            contentColor = ext.verifiedEmerald,
            borderColor = ext.verifiedEmerald.copy(alpha = 0.55f)
        )
        ReplayGainSource.OPENSUBSONIC_SERVER -> ReplayGainProvenancePalette(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
            contentColor = MaterialTheme.colorScheme.primary,
            borderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.50f)
        )
        ReplayGainSource.EMBEDDED_TAG -> ReplayGainProvenancePalette(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
            borderColor = ext.hairlineBorder
        )
        ReplayGainSource.NONE -> ReplayGainProvenancePalette(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            contentColor = ext.mutedText,
            borderColor = ext.hairlineBorder
        )
    }
}

fun buildReplayGainMenuSubtitle(
    source: ReplayGainSource,
    isOfflineReady: Boolean,
    isPlayable: Boolean = true
): String? = when {
    !isPlayable -> "Link offline file to analyze"
    !isOfflineReady -> "Download offline to analyze"
    source != ReplayGainSource.NONE -> "Current: ${source.shortBadge}"
    else -> null
}

@Composable
fun ReplayGainAnalysisProgressBanner(
    state: ReplayGainAnalysisUiState,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = LocalPureBitColors.current
    AnimatedVisibility(
        visible = state.isRunning,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
        modifier = modifier
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, ext.hiResGold.copy(alpha = 0.55f)),
            tonalElevation = 4.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .testTag("rg_analysis_progress_banner")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, top = 8.dp, bottom = 10.dp, end = 4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.GraphicEq,
                        contentDescription = null,
                        tint = ext.hiResGold,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (state.isAlbumScope) {
                                    "EBU R128 ENGINE · ALBUM"
                                } else {
                                    "EBU R128 ENGINE · TRACK"
                                },
                                style = MonoSpecStyle,
                                color = ext.hiResGold
                            )
                            val activeStep = (state.completedCount + 1).coerceAtMost(state.totalCount.coerceAtLeast(1))
                            Text(
                                text = "$activeStep/${state.totalCount.coerceAtLeast(1)}",
                                style = MonoSpecStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = state.currentTrackTitle.ifBlank { state.scopeLabel },
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = onCancel,
                        modifier = Modifier.testTag("rg_analysis_cancel_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.cd_cancel_replaygain),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                val progress = if (state.totalCount <= 1) null else state.progressFraction.coerceAtLeast(0.05f)
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress },
                        color = ext.hiResGold,
                        trackColor = MaterialTheme.colorScheme.background,
                        strokeCap = StrokeCap.Round,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = 8.dp)
                            .height(3.dp)
                    )
                } else {
                    LinearProgressIndicator(
                        color = ext.hiResGold,
                        trackColor = MaterialTheme.colorScheme.background,
                        strokeCap = StrokeCap.Round,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = 8.dp)
                            .height(3.dp)
                    )
                }
            }
        }
    }
}
