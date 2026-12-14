package com.example.ui.screens

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Lyrics
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.audio.PlaybackUiState
import com.example.source.opensubsonic.OpenSubsonicDownloadResolver
import com.example.ui.LyricsUiState
import com.example.ui.components.AlbumArtwork
import com.example.ui.components.rememberPureBitArtworkRequest
import com.example.ui.components.AudioSpecBadge
import com.example.ui.components.LyricsViewportStyle
import com.example.ui.components.SyncedLyricsViewport
import com.example.ui.components.formatDuration
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle
import com.example.ui.theme.MonoTimestampStyle
import java.io.File

/**
 * Stage 2 Immersive Full-Screen Cinema Lyrics Overlay:
 * - Atmospheric blurred album artwork backdrop with high-contrast editorial scrim
 * - Sticky compact top header (42dp artwork + title/artist + sync badge + Collapse button)
 * - Edge-to-edge 60fps syllable sweep lyrics canvas (duets, background vocals, breathing dots,
 *   tap-to-seek, and manual-scroll Resume Sync pill)
 * - Slim floating bottom transport dock with hairline scrubber and compact transport controls
 */
@Composable
fun FullScreenLyricsOverlay(
    playback: PlaybackUiState,
    lyricsState: LyricsUiState,
    onCollapse: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onAttachLyrics: () -> Unit,
    onFetchServerLyrics: () -> Unit = {}
) {
    BackHandler(onBack = onCollapse)

    val current = playback.currentTrack ?: return
    val track = current.track
    val isOpenSubsonicTrack = OpenSubsonicDownloadResolver.isOpenSubsonicTrack(track)
    val ext = LocalPureBitColors.current

    var isScrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(track.id) {
        isScrubbing = false
    }

    val hasValidDuration = playback.durationMs > 0L
    val durationMs = playback.durationMs.coerceAtLeast(1L)
    val liveFraction = if (hasValidDuration) {
        (playback.positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val sliderValue = if (isScrubbing) scrubFraction else liveFraction
    val displayPosMs = if (isScrubbing && hasValidDuration) {
        (scrubFraction * durationMs).toLong()
    } else {
        playback.positionMs
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("fullscreen_lyrics_overlay")
    ) {
        // Layer 1: Atmospheric Blurred Artwork Backdrop + High-Contrast Editorial Scrim
        CinemaArtworkBackdrop(
            artworkPath = track.artworkPath,
            accentGlow = if (track.isHiRes || lyricsState.document?.isSyllableSynced == true) {
                ext.hiResGold
            } else {
                MaterialTheme.colorScheme.primary
            }
        )

        // Layer 2: Foreground Cinema Layout (Sticky Header + 75% Lyrics Canvas + Slim Dock)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
                .align(Alignment.Center)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Sticky Compact Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                AlbumArtwork(
                    artworkPath = track.artworkPath,
                    modifier = Modifier.size(44.dp),
                    cornerRadius = 8.dp
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = track.artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        val doc = lyricsState.document
                        if (doc != null) {
                            Surface(
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                                shape = RoundedCornerShape(999.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (doc.isSyllableSynced) {
                                        ext.hiResGold.copy(alpha = 0.5f)
                                    } else {
                                        ext.hairlineBorder
                                    }
                                )
                            ) {
                                Text(
                                    text = doc.syncMode.badgeLabel,
                                    style = MonoSpecStyle,
                                    color = if (doc.isSyllableSynced) {
                                        ext.hiResGold
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }

                Surface(
                    onClick = onCollapse,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.76f),
                    border = BorderStroke(1.dp, ext.hairlineBorder),
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("fullscreen_lyrics_collapse_btn")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.CloseFullscreen,
                            contentDescription = stringResource(R.string.cd_collapse_lyrics),
                            tint = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Main Edge-to-Edge 60fps Syllable Lyrics Canvas (smoothly cross-fades across track skips)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                AnimatedContent(
                    targetState = Triple(track.id, lyricsState.isLoading, lyricsState.document),
                    transitionSpec = {
                        fadeIn(tween(240)).togetherWith(fadeOut(tween(180)))
                    },
                    label = "cinema_lyrics_track_transition",
                    modifier = Modifier.fillMaxSize()
                ) { (_, isLoading, document) ->
                    when {
                        isLoading -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(32.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                CircularProgressIndicator(
                                    color = ext.hiResGold,
                                    strokeWidth = 2.5.dp,
                                    modifier = Modifier.size(32.dp)
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                                Text(
                                    text = "Reading offline lyrics...",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        document != null && document.lines.isNotEmpty() -> {
                            SyncedLyricsViewport(
                                document = document,
                                playback = playback,
                                style = LyricsViewportStyle.CINEMA,
                                onSeekTo = onSeekTo,
                                topContentPadding = 32.dp,
                                bottomContentPadding = 88.dp,
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        else -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 36.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                                    border = BorderStroke(1.dp, ext.hairlineBorder),
                                    modifier = Modifier.size(58.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Outlined.Lyrics,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(28.dp)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(14.dp))
                                Text(
                                    text = "No Offline Lyrics for This Track",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = if (isOpenSubsonicTrack) {
                                        "Attach a local .ttml or .lrc file now, or optionally fetch lyrics on demand from your OpenSubsonic server."
                                    } else {
                                        "Attach a local .ttml or .lrc file now, or add matching sidecar / embedded tags to your audio folder."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(18.dp))
                                if (isOpenSubsonicTrack) {
                                    OutlinedButton(
                                        onClick = onFetchServerLyrics,
                                        enabled = !lyricsState.isFetchingServerLyrics,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)),
                                        shape = RoundedCornerShape(999.dp),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("fullscreen_lyrics_fetch_server_btn")
                                    ) {
                                        if (lyricsState.isFetchingServerLyrics) {
                                            CircularProgressIndicator(
                                                color = MaterialTheme.colorScheme.primary,
                                                strokeWidth = 2.dp,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Outlined.CloudDownload,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = stringResource(
                                                if (lyricsState.isFetchingServerLyrics) {
                                                    R.string.lyrics_fetching_server
                                                } else {
                                                    R.string.lyrics_fetch_server_action
                                                }
                                            ),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(10.dp))
                                }
                                OutlinedButton(
                                    onClick = onAttachLyrics,
                                    border = BorderStroke(1.dp, ext.hiResGold.copy(alpha = 0.7f)),
                                    shape = RoundedCornerShape(999.dp),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("fullscreen_lyrics_attach_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.AttachFile,
                                        contentDescription = null,
                                        tint = ext.hiResGold,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Attach .ttml / .lrc File",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = ext.hiResGold
                                    )
                                }
                                if (!lyricsState.serverLyricsMessage.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Text(
                                        text = lyricsState.serverLyricsMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Slim Floating Bottom Transport Dock
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Slider(
                    value = sliderValue,
                    enabled = hasValidDuration,
                    onValueChange = {
                        isScrubbing = true
                        scrubFraction = it
                    },
                    onValueChangeFinished = {
                        if (hasValidDuration) {
                            onSeekTo((scrubFraction * durationMs).toLong())
                        }
                        isScrubbing = false
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = MaterialTheme.colorScheme.onBackground,
                        activeTrackColor = if (track.isHiRes) ext.hiResGold else MaterialTheme.colorScheme.primary,
                        inactiveTrackColor = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.22f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("fullscreen_lyrics_scrubber")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = formatDuration(displayPosMs),
                        style = MonoTimestampStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = formatDuration(playback.durationMs),
                        style = MonoTimestampStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 58.dp)
                ) {
                    // Left utility: quick attach/replace local lyrics file
                    IconButton(
                        onClick = onAttachLyrics,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .testTag("fullscreen_lyrics_dock_attach_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AttachFile,
                            contentDescription = stringResource(R.string.lyrics_attach_action),
                            tint = if (lyricsState.hasAttachedLyrics) {
                                ext.hiResGold
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    // Center compact transport controls
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = onSkipPrevious,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("fullscreen_lyrics_prev_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.SkipPrevious,
                                contentDescription = stringResource(R.string.cd_previous),
                                tint = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.size(30.dp)
                            )
                        }

                        Surface(
                            onClick = onTogglePlayPause,
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier
                                .size(56.dp)
                                .testTag("fullscreen_lyrics_play_pause_btn")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                if (playback.isBuffering) {
                                    CircularProgressIndicator(
                                        color = MaterialTheme.colorScheme.background,
                                        strokeWidth = 2.2.dp,
                                        modifier = Modifier.size(24.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = if (playback.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                        contentDescription = stringResource(
                                            if (playback.isPlaying) R.string.cd_pause else R.string.cd_play
                                        ),
                                        tint = MaterialTheme.colorScheme.background,
                                        modifier = Modifier.size(30.dp)
                                    )
                                }
                            }
                        }

                        IconButton(
                            onClick = onSkipNext,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("fullscreen_lyrics_next_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.SkipNext,
                                contentDescription = stringResource(R.string.cd_next),
                                tint = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                    }

                    // Right quiet audiophile codec badge
                    Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                        AudioSpecBadge(
                            label = if (track.isHiRes) "HI-RES" else track.codec,
                            isHiRes = track.isHiRes,
                            isLossless = track.isLossless
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CinemaArtworkBackdrop(
    artworkPath: String?,
    accentGlow: Color
) {
    val bg = MaterialTheme.colorScheme.background
    val imageRequest = rememberPureBitArtworkRequest(artworkPath)

    Box(modifier = Modifier.fillMaxSize()) {
        if (imageRequest != null) {
            val blurModifier = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = 1.22f
                        scaleY = 1.22f
                    }
                    .blur(radius = 56.dp, edgeTreatment = BlurredEdgeTreatment.Unbounded)
                    .alpha(0.55f)
            } else {
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = 1.15f
                        scaleY = 1.15f
                    }
                    .alpha(0.24f)
            }

            AsyncImage(
                model = imageRequest,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = blurModifier
            )
        }

        // Subtle atmospheric accent tint + deep editorial scrim for crisp WCAG contrast
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            accentGlow.copy(alpha = 0.14f),
                            Color.Transparent
                        )
                    )
                )
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to bg.copy(alpha = 0.74f),
                        0.45f to bg.copy(alpha = 0.80f),
                        0.82f to bg.copy(alpha = 0.92f),
                        1.0f to bg.copy(alpha = 0.97f)
                    )
                )
        )
    }
}
