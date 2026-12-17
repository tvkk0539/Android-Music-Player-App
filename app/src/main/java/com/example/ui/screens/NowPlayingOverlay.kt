package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lyrics
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import com.example.R
import com.example.audio.BitPerfectStatus
import com.example.audio.PlaybackUiState
import com.example.audio.ReplayGainSource
import com.example.audio.SignalPathState
import com.example.audio.r128.ReplayGainAnalysisUiState
import com.example.data.local.MediaSourceEntity
import com.example.data.local.PlaylistWithCount
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import com.example.data.prefs.ReplayGainNeonPriority
import com.example.data.vault.VaultTrackEntity
import com.example.source.ExternalAudioResolver
import com.example.source.opensubsonic.OpenSubsonicDownloadResolver
import com.example.ui.LyricsUiState
import com.example.ui.components.AlbumArtwork
import com.example.ui.components.AudioSpecBadge
import com.example.ui.components.LyricsViewportStyle
import com.example.ui.components.ReplayGainAnalysisProgressBanner
import com.example.ui.components.SignalPathPill
import com.example.ui.components.SyncedLyricsViewport
import com.example.ui.components.buildReplayGainMenuSubtitle
import com.example.ui.components.formatDuration
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle
import com.example.ui.theme.MonoTimestampStyle

@Composable
fun MiniPlayerBar(
    playback: PlaybackUiState,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    val current = playback.currentTrack ?: return
    val track = current.track
    val ext = LocalPureBitColors.current
    val progress = if (playback.durationMs > 0L) {
        (playback.positionMs.toFloat() / playback.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clickable(onClick = onExpand)
            .testTag("mini_player_bar"),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, ext.hairlineBorder)
    ) {
        Column {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = if (track.isHiRes) ext.hiResGold else MaterialTheme.colorScheme.primary,
                trackColor = ext.hairlineBorder
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AlbumArtwork(
                    artworkPath = track.artworkPath,
                    modifier = Modifier.size(44.dp),
                    cornerRadius = 6.dp
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = track.artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        AudioSpecBadge(
                            label = if (track.isHiRes) "HI-RES" else track.codec,
                            isHiRes = track.isHiRes,
                            isLossless = track.isLossless
                        )
                    }
                }
                IconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier.testTag("mini_play_pause_btn")
                ) {
                    if (playback.isBuffering) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            imageVector = if (playback.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = stringResource(if (playback.isPlaying) R.string.cd_pause else R.string.cd_play),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                IconButton(
                    onClick = onSkipNext,
                    modifier = Modifier.testTag("mini_next_btn")
                ) {
                    Icon(
                        imageVector = Icons.Filled.SkipNext,
                        contentDescription = stringResource(R.string.cd_next),
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@Composable
fun FullNowPlayingOverlay(
    playback: PlaybackUiState,
    signalPath: SignalPathState,
    lyricsState: LyricsUiState,
    isInVault: Boolean,
    isActiveFavorite: Boolean,
    activeTrackSource: MediaSourceEntity? = null,
    matchedVaultTrack: VaultTrackEntity? = null,
    neonPriority: ReplayGainNeonPriority = ReplayGainNeonPriority.PREFER_NEON_SERVER,
    replayGainAnalysisState: ReplayGainAnalysisUiState = ReplayGainAnalysisUiState(),
    onAnalyzeTrackReplayGain: () -> Unit = {},
    onAnalyzeAlbumReplayGain: () -> Unit = {},
    onCancelReplayGainAnalysis: () -> Unit = {},
    onCollapse: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSaveToVault: () -> Unit,
    onManageVaultPlaylists: () -> Unit,
    onRemoveFromVault: () -> Unit,
    onToggleFavorite: () -> Unit,
    onAddToLibraryPlaylist: () -> Unit,
    onDownloadClick: () -> Unit,
    onAttachLyrics: () -> Unit,
    onClearAttachedLyrics: () -> Unit,
    onFetchServerLyrics: () -> Unit = {},
    onClearServerLyrics: () -> Unit = {},
    onExpandFullScreenLyrics: (() -> Unit)? = null,
    onOpenSignalPath: () -> Unit,
    onOpenQueue: () -> Unit,
    onDismissError: () -> Unit
) {
    val current = playback.currentTrack ?: return
    val track = current.track
    val isExternalPreview = ExternalAudioResolver.isTransientExternalTrack(track)
    val isOpenSubsonicTrack = activeTrackSource?.type == SourceType.OPENSUBSONIC ||
        OpenSubsonicDownloadResolver.isOpenSubsonicTrack(track)
    val ext = LocalPureBitColors.current

    var isScrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }
    var moreMenuExpanded by remember { mutableStateOf(false) }
    var showInlineLyrics by remember { mutableStateOf(false) }
    var isInlineExpanded by remember { mutableStateOf(false) }
    var showTrackDetailsSheet by remember { mutableStateOf(false) }

    BackHandler {
        when {
            showTrackDetailsSheet -> showTrackDetailsSheet = false
            isInlineExpanded -> isInlineExpanded = false
            showInlineLyrics -> showInlineLyrics = false
            else -> onCollapse()
        }
    }

    LaunchedEffect(track.id) {
        isScrubbing = false
        moreMenuExpanded = false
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
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.surfaceVariant,
                        MaterialTheme.colorScheme.background,
                        MaterialTheme.colorScheme.background
                    )
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxSize()
                .align(Alignment.Center)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onCollapse,
                    modifier = Modifier.testTag("collapse_now_playing_btn")
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.cd_back),
                        modifier = Modifier.size(30.dp)
                    )
                }
                SignalPathPill(signalPath = signalPath, onClick = onOpenSignalPath)
                IconButton(
                    onClick = onOpenQueue,
                    modifier = Modifier.testTag("open_queue_btn")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                        contentDescription = stringResource(R.string.cd_queue)
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Framed Editorial Album Artwork <-> Stage 1 Inline Live Lyrics Card
            // Use BoxWithConstraints to give both AlbumArtwork and Crossfade exact deterministic
            // pixel dimensions so verticalScroll + AnimatedVisibility re-entry can never collapse
            // or clip the cover art.
            BoxWithConstraints(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                val artworkSide = minOf(maxWidth, 340.dp).coerceAtLeast(180.dp)
                val compactInlineHeight = maxOf(artworkSide, 320.dp)
                val stageHeight by animateDpAsState(
                    targetValue = when {
                        !showInlineLyrics -> artworkSide
                        isInlineExpanded -> 430.dp
                        else -> compactInlineHeight
                    },
                    animationSpec = tween(durationMillis = 260),
                    label = "now_playing_stage_height"
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(stageHeight),
                    contentAlignment = Alignment.Center
                ) {
                    Crossfade(
                        targetState = showInlineLyrics,
                        animationSpec = tween(durationMillis = 220),
                        label = "artwork_lyrics_switcher",
                        modifier = Modifier.fillMaxSize()
                    ) { lyricsOpen ->
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            if (!lyricsOpen) {
                                AlbumArtwork(
                                    artworkPath = track.artworkPath,
                                    modifier = Modifier.size(artworkSide),
                                    cornerRadius = 12.dp
                                )
                            } else {
                                InlineLyricsCard(
                                    lyricsState = lyricsState,
                                    playback = playback,
                                    isOpenSubsonicTrack = isOpenSubsonicTrack,
                                    isExpandedHeight = isInlineExpanded,
                                    onSeekTo = onSeekTo,
                                    onAttachLyrics = onAttachLyrics,
                                    onFetchServerLyrics = onFetchServerLyrics,
                                    onExpandClick = {
                                        if (onExpandFullScreenLyrics != null) {
                                            onExpandFullScreenLyrics()
                                        } else {
                                            isInlineExpanded = !isInlineExpanded
                                        }
                                    },
                                    modifier = Modifier
                                        .widthIn(max = 360.dp)
                                        .fillMaxWidth()
                                        .fillMaxHeight()
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Dedicated Action & Passive Status Row:
            // Left = Track Details Info (+ compact Cloud Download/Offline icon) | Center = Lyrics Pill | Right = Vault + Fav badges + 3-dot Menu
            val showLeftCloudSlot = track.sourceType == TrackOrigin.CLOUD
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {

                // Left Slot: Compact Track Details Info button + optional icon-only Cloud Download / Offline indicator
                Row(
                    modifier = Modifier.align(Alignment.CenterStart),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        onClick = { showTrackDetailsSheet = true },
                        color = if (showTrackDetailsSheet) ext.hiResGoldContainer else MaterialTheme.colorScheme.surfaceVariant,
                        shape = CircleShape,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (showTrackDetailsSheet) ext.hiResGold.copy(alpha = 0.75f) else ext.hairlineBorder
                        ),
                        modifier = Modifier
                            .size(38.dp)
                            .testTag("now_playing_track_details_btn")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.Info,
                                contentDescription = stringResource(R.string.cd_track_details),
                                tint = if (showTrackDetailsSheet) ext.hiResGold else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    if (showLeftCloudSlot) {
                        if (current.isOfflineReady || playback.playingFromOfflineCache) {
                            Surface(
                                color = ext.verifiedEmeraldContainer,
                                shape = CircleShape,
                                border = BorderStroke(1.dp, ext.verifiedEmerald.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .size(30.dp)
                                    .testTag("now_playing_offline_badge")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Filled.DownloadDone,
                                        contentDescription = stringResource(R.string.cd_offline_ready),
                                        tint = ext.verifiedEmerald,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        } else {
                            Surface(
                                onClick = onDownloadClick,
                                color = MaterialTheme.colorScheme.surface,
                                shape = CircleShape,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .size(38.dp)
                                    .testTag("now_playing_download_btn")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Outlined.DownloadForOffline,
                                        contentDescription = stringResource(R.string.cd_download),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Center Slot: Compact Icon-Only Offline Lyrics Pill
                Surface(
                    onClick = {
                        showInlineLyrics = !showInlineLyrics
                        if (!showInlineLyrics) isInlineExpanded = false
                    },
                    color = if (showInlineLyrics) ext.hiResGoldContainer else MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(
                        width = 1.dp,
                        color = when {
                            showInlineLyrics -> ext.hiResGold.copy(alpha = 0.8f)
                            lyricsState.hasLyrics -> ext.hiResGold.copy(alpha = 0.42f)
                            else -> ext.hairlineBorder
                        }
                    ),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .widthIn(min = 48.dp)
                        .heightIn(min = 38.dp)
                        .testTag("now_playing_lyrics_btn")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
                    ) {
                        Icon(
                            imageVector = if (showInlineLyrics) Icons.Filled.Lyrics else Icons.Outlined.Lyrics,
                            contentDescription = stringResource(R.string.cd_lyrics),
                            tint = if (showInlineLyrics || lyricsState.hasLyrics) {
                                ext.hiResGold
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(18.dp)
                        )
                        if (lyricsState.isLoading) {
                            CircularProgressIndicator(
                                strokeWidth = 1.5.dp,
                                color = ext.hiResGold,
                                modifier = Modifier.size(10.dp)
                            )
                        } else if (lyricsState.hasLyrics) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(ext.hiResGold)
                            )
                        }
                    }
                }

                // Right Slot: Read-only Vault & Favorite status badges + Single 3-dot Track Options menu
                Row(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (isInVault) {
                        Surface(
                            color = ext.hiResGoldContainer,
                            shape = CircleShape,
                            border = BorderStroke(1.dp, ext.hiResGold.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .size(26.dp)
                                .testTag("now_playing_vault_badge")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Filled.BookmarkAdded,
                                    contentDescription = stringResource(R.string.cd_in_vault),
                                    tint = ext.hiResGold,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }

                    if (isActiveFavorite) {
                        Surface(
                            color = ext.hiResGoldContainer,
                            shape = CircleShape,
                            border = BorderStroke(1.dp, ext.hiResGold.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .size(26.dp)
                                .testTag("now_playing_favorite_badge")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Filled.Favorite,
                                    contentDescription = stringResource(R.string.cd_favorite),
                                    tint = ext.hiResGold,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }

                    Box {
                        IconButton(
                            onClick = { moreMenuExpanded = true },
                            modifier = Modifier.testTag("now_playing_more_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.MoreVert,
                                contentDescription = stringResource(R.string.cd_more_options),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        DropdownMenu(
                            expanded = moreMenuExpanded,
                            onDismissRequest = { moreMenuExpanded = false },
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            if (isInVault) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "Add to Vault Playlist",
                                            color = ext.hiResGold
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                                            contentDescription = null,
                                            tint = ext.hiResGold
                                        )
                                    },
                                    onClick = {
                                        moreMenuExpanded = false
                                        onManageVaultPlaylists()
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            if (isActiveFavorite) "Remove from Vault Favorites"
                                            else "Add to Vault Favorites"
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = if (isActiveFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                            contentDescription = null,
                                            tint = if (isActiveFavorite) ext.hiResGold else MaterialTheme.colorScheme.onSurface
                                        )
                                    },
                                    onClick = {
                                        moreMenuExpanded = false
                                        onToggleFavorite()
                                    }
                                )
                                if (!isExternalPreview) {
                                    DropdownMenuItem(
                                        text = { Text("Add to Library Playlist") },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                                contentDescription = null
                                            )
                                        },
                                        onClick = {
                                            moreMenuExpanded = false
                                            onAddToLibraryPlaylist()
                                        }
                                    )
                                }
                            } else {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.vault_add_action)) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.BookmarkAdd,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    onClick = {
                                        moreMenuExpanded = false
                                        onSaveToVault()
                                    }
                                )
                                if (!isExternalPreview) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (isActiveFavorite) "Remove from Favorites"
                                                else "Add to Favorites"
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = if (isActiveFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                                contentDescription = null,
                                                tint = if (isActiveFavorite) ext.hiResGold else MaterialTheme.colorScheme.onSurface
                                            )
                                        },
                                        onClick = {
                                            moreMenuExpanded = false
                                            onToggleFavorite()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Add to Playlist") },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                                contentDescription = null
                                            )
                                        },
                                        onClick = {
                                            moreMenuExpanded = false
                                            onAddToLibraryPlaylist()
                                        }
                                    )
                                }
                            }

                            HorizontalDivider(color = ext.hairlineBorder)

                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (lyricsState.hasAttachedLyrics) {
                                                R.string.lyrics_replace_action
                                            } else {
                                                R.string.lyrics_attach_action
                                            }
                                        )
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.AttachFile,
                                        contentDescription = null,
                                        tint = ext.hiResGold
                                    )
                                },
                                onClick = {
                                    moreMenuExpanded = false
                                    onAttachLyrics()
                                }
                            )

                            if (isOpenSubsonicTrack && !lyricsState.hasLyrics) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = stringResource(
                                                if (lyricsState.isFetchingServerLyrics) {
                                                    R.string.lyrics_fetching_server
                                                } else {
                                                    R.string.lyrics_fetch_server_action
                                                }
                                            ),
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.CloudDownload,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    enabled = !lyricsState.isFetchingServerLyrics,
                                    onClick = {
                                        moreMenuExpanded = false
                                        showInlineLyrics = true
                                        onFetchServerLyrics()
                                    },
                                    modifier = Modifier.testTag("menu_fetch_server_lyrics")
                                )
                            }

                            if (lyricsState.hasAttachedLyrics) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.lyrics_clear_action)) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.DeleteOutline,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    },
                                    onClick = {
                                        moreMenuExpanded = false
                                        onClearAttachedLyrics()
                                    }
                                )
                            } else if (lyricsState.hasServerCachedLyrics) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.lyrics_clear_server_action)) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.DeleteOutline,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    },
                                    onClick = {
                                        moreMenuExpanded = false
                                        onClearServerLyrics()
                                    },
                                    modifier = Modifier.testTag("menu_clear_server_lyrics")
                                )
                            }

                            if (track.sourceType == TrackOrigin.CLOUD && !current.isOfflineReady) {
                                DropdownMenuItem(
                                    text = { Text("Download Offline") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.DownloadForOffline,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    onClick = {
                                        moreMenuExpanded = false
                                        onDownloadClick()
                                    }
                                )
                            }

                            HorizontalDivider(color = ext.hairlineBorder)

                            val trackRgSource = when {
                                track.hasReplayGain -> track.replayGainSourceEnum
                                matchedVaultTrack?.hasReplayGain == true -> matchedVaultTrack.replayGainSourceEnum
                                else -> ReplayGainSource.NONE
                            }
                            val trackRgSubtitle = buildReplayGainMenuSubtitle(
                                source = trackRgSource,
                                isOfflineReady = current.isOfflineReady
                            )
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(
                                            text = stringResource(
                                                if (trackRgSource == ReplayGainSource.NONE) {
                                                    R.string.rg_analyze_track_action
                                                } else {
                                                    R.string.rg_reanalyze_track_action
                                                }
                                            )
                                        )
                                        if (trackRgSubtitle != null) {
                                            Text(
                                                text = trackRgSubtitle,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Outlined.GraphicEq,
                                        contentDescription = null,
                                        tint = if (current.isOfflineReady) ext.hiResGold else ext.mutedText
                                    )
                                },
                                enabled = current.isOfflineReady && !replayGainAnalysisState.isRunning,
                                onClick = {
                                    moreMenuExpanded = false
                                    onAnalyzeTrackReplayGain()
                                },
                                modifier = Modifier.testTag("menu_now_playing_analyze_track_rg")
                            )

                            if (!isExternalPreview && track.album.isNotBlank()) {
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(stringResource(R.string.rg_analyze_album_action))
                                            Text(
                                                text = "Prioritizes untagged offline tracks",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.GraphicEq,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    enabled = !replayGainAnalysisState.isRunning,
                                    onClick = {
                                        moreMenuExpanded = false
                                        onAnalyzeAlbumReplayGain()
                                    },
                                    modifier = Modifier.testTag("menu_now_playing_analyze_album_rg")
                                )
                            }

                            if (isInVault) {
                                HorizontalDivider(color = ext.hairlineBorder)
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "Remove from My Vault...",
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.DeleteOutline,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    },
                                    onClick = {
                                        moreMenuExpanded = false
                                        onRemoveFromVault()
                                    }
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Full-Width Editorial Track Title & Artist/Album
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = "${track.artist} — ${track.album}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Pure Audiophile Technical Telemetry Strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AudioSpecBadge(
                    label = track.detailedSpecLine,
                    isHiRes = track.isHiRes,
                    isLossless = track.isLossless
                )
                if (isExternalPreview) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, ext.hairlineBorder),
                        modifier = Modifier.testTag("now_playing_external_badge")
                    ) {
                        Text(
                            text = "EXTERNAL FILE",
                            style = MonoSpecStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            if (playback.errorMessage != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = playback.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onDismissError) {
                            Text("Dismiss")
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Precision Scrubber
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
                    inactiveTrackColor = ext.hairlineBorder
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("now_playing_scrubber")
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

            Spacer(modifier = Modifier.height(18.dp))

            // Primary Transport Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onToggleShuffle,
                    modifier = Modifier.testTag("shuffle_btn")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Shuffle,
                        contentDescription = stringResource(R.string.cd_shuffle),
                        tint = if (playback.shuffleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onSkipPrevious,
                    modifier = Modifier
                        .size(54.dp)
                        .testTag("prev_track_btn")
                ) {
                    Icon(
                        imageVector = Icons.Filled.SkipPrevious,
                        contentDescription = stringResource(R.string.cd_previous),
                        modifier = Modifier.size(34.dp)
                    )
                }
                Surface(
                    onClick = onTogglePlayPause,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier
                        .size(68.dp)
                        .testTag("main_play_pause_btn")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (playback.isBuffering) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.background,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(28.dp)
                            )
                        } else {
                            Icon(
                                imageVector = if (playback.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = stringResource(if (playback.isPlaying) R.string.cd_pause else R.string.cd_play),
                                tint = MaterialTheme.colorScheme.background,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                    }
                }
                IconButton(
                    onClick = onSkipNext,
                    modifier = Modifier
                        .size(54.dp)
                        .testTag("next_track_btn")
                ) {
                    Icon(
                        imageVector = Icons.Filled.SkipNext,
                        contentDescription = stringResource(R.string.cd_next),
                        modifier = Modifier.size(34.dp)
                    )
                }
                IconButton(
                    onClick = onCycleRepeat,
                    modifier = Modifier.testTag("repeat_btn")
                ) {
                    val repeatIcon = if (playback.repeatMode == Player.REPEAT_MODE_ONE) {
                        Icons.Filled.RepeatOne
                    } else {
                        Icons.Filled.Repeat
                    }
                    Icon(
                        imageVector = repeatIcon,
                        contentDescription = stringResource(R.string.cd_repeat),
                        tint = if (playback.repeatMode != Player.REPEAT_MODE_OFF) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }

            ReplayGainAnalysisProgressBanner(
                state = replayGainAnalysisState,
                onCancel = onCancelReplayGainAnalysis
            )

            Spacer(modifier = Modifier.height(16.dp))
        }

        if (showTrackDetailsSheet) {
            TrackDetailsBottomSheet(
                current = current,
                playback = playback,
                signalPath = signalPath,
                lyricsState = lyricsState,
                isInVault = isInVault,
                source = activeTrackSource,
                matchedVaultTrack = matchedVaultTrack,
                neonPriority = neonPriority,
                isAnalyzingReplayGain = replayGainAnalysisState.isRunning,
                onAnalyzeReplayGain = if (current.isOfflineReady) {
                    { onAnalyzeTrackReplayGain() }
                } else {
                    null
                },
                onInspectSignalPath = onOpenSignalPath,
                onDismiss = { showTrackDetailsSheet = false }
            )
        }
    }
}

@Composable
private fun InlineLyricsCard(
    lyricsState: LyricsUiState,
    playback: PlaybackUiState,
    isOpenSubsonicTrack: Boolean,
    isExpandedHeight: Boolean,
    onSeekTo: (Long) -> Unit,
    onAttachLyrics: () -> Unit,
    onFetchServerLyrics: () -> Unit,
    onExpandClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = LocalPureBitColors.current
    val document = lyricsState.document

    Surface(
        modifier = modifier.testTag("inline_lyrics_card"),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 1.dp,
            color = if (lyricsState.hasLyrics) {
                ext.hiResGold.copy(alpha = 0.35f)
            } else {
                ext.hairlineBorder
            }
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.92f),
                            MaterialTheme.colorScheme.background.copy(alpha = 0.96f)
                        )
                    )
                )
        ) {
            when {
                lyricsState.isLoading -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            color = ext.hiResGold,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(28.dp)
                        )
                        Text(
                            text = "Reading offline lyrics...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                document != null && document.lines.isNotEmpty() -> {
                    SyncedLyricsViewport(
                        document = document,
                        playback = playback,
                        style = LyricsViewportStyle.INLINE,
                        onSeekTo = onSeekTo,
                        topContentPadding = 52.dp,
                        bottomContentPadding = 40.dp,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                else -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 24.dp, vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, ext.hairlineBorder),
                            modifier = Modifier.size(48.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Outlined.Lyrics,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                        Text(
                            text = "No Offline Lyrics Found",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (isOpenSubsonicTrack) {
                                "No local or embedded lyrics found. Attach a .ttml / .lrc file or fetch optionally from your OpenSubsonic server."
                            } else {
                                "Place a matching .ttml or .lrc file beside this track, embed lyrics tags, or attach one manually."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        if (isOpenSubsonicTrack) {
                            OutlinedButton(
                                onClick = onFetchServerLyrics,
                                enabled = !lyricsState.isFetchingServerLyrics,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)),
                                shape = RoundedCornerShape(999.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("inline_lyrics_fetch_server_btn")
                            ) {
                                if (lyricsState.isFetchingServerLyrics) {
                                    CircularProgressIndicator(
                                        color = MaterialTheme.colorScheme.primary,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(16.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Outlined.CloudDownload,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))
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
                        }
                        OutlinedButton(
                            onClick = onAttachLyrics,
                            border = BorderStroke(1.dp, ext.hiResGold.copy(alpha = 0.65f)),
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("inline_lyrics_attach_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AttachFile,
                                contentDescription = null,
                                tint = ext.hiResGold,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Attach .ttml / .lrc File",
                                style = MaterialTheme.typography.labelLarge,
                                color = ext.hiResGold
                            )
                        }
                        if (!lyricsState.serverLyricsMessage.isNullOrBlank()) {
                            Text(
                                text = lyricsState.serverLyricsMessage,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Floating Top Bar inside Inline Card: Left = Sync Mode Badge | Right = Expand Button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (document != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.background.copy(alpha = 0.82f),
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(
                            1.dp,
                            if (document.isSyllableSynced) {
                                ext.hiResGold.copy(alpha = 0.55f)
                            } else {
                                ext.hairlineBorder
                            }
                        ),
                        modifier = Modifier.testTag("inline_lyrics_mode_badge")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = document.syncMode.badgeLabel,
                                style = MonoSpecStyle,
                                color = if (document.isSyllableSynced) ext.hiResGold else MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "· ${document.sourceType.label}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                } else {
                    Surface(
                        color = MaterialTheme.colorScheme.background.copy(alpha = 0.72f),
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, ext.hairlineBorder)
                    ) {
                        Text(
                            text = "OFFLINE LYRICS",
                            style = MonoSpecStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                    }
                }

                if (document != null && document.lines.isNotEmpty()) {
                    Surface(
                        onClick = onExpandClick,
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.background.copy(alpha = 0.82f),
                        border = BorderStroke(1.dp, ext.hairlineBorder),
                        modifier = Modifier
                            .size(36.dp)
                            .testTag("inline_lyrics_expand_btn")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isExpandedHeight) Icons.Filled.CloseFullscreen else Icons.Filled.OpenInFull,
                                contentDescription = stringResource(
                                    if (isExpandedHeight) R.string.cd_collapse_lyrics else R.string.cd_expand_lyrics
                                ),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignalPathBottomSheet(
    signalPath: SignalPathState,
    onDismiss: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val statusColor = when (signalPath.bitPerfectStatus) {
        BitPerfectStatus.BIT_PERFECT_LOCKED -> ext.hiResGold
        BitPerfectStatus.USB_HAL_RESAMPLED -> MaterialTheme.colorScheme.primary
        BitPerfectStatus.SYSTEM_OUTPUT -> ext.verifiedEmerald
        BitPerfectStatus.DISABLED_BY_USER -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Text(text = "AUDIO TELEMETRY", style = MonoSpecStyle, color = ext.hiResGold)
                    Text(text = "Signal Path", style = MaterialTheme.typography.headlineMedium)
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, statusColor.copy(alpha = 0.6f))
                ) {
                    Text(
                        text = signalPath.bitPerfectStatus.label.uppercase(),
                        style = MonoSpecStyle,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }

            val replayGainDotColor = when {
                signalPath.replayGainDecision.isBypassedForBitPerfect -> ext.hiResGold
                signalPath.replayGainDecision.isApplied -> ext.verifiedEmerald
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }

            val rgDecision = signalPath.replayGainDecision
            val effectiveBadge = rgDecision.provenanceBadgeLabel ?: rgDecision.provenance.shortBadge
            val rgDisplayValue = if (rgDecision.provenance != ReplayGainSource.NONE &&
                !rgDecision.signalStageLabel.contains(effectiveBadge)
            ) {
                "${rgDecision.signalStageLabel} · $effectiveBadge"
            } else {
                rgDecision.signalStageLabel
            }

            SignalStageRow("01 · SOURCE", signalPath.sourceFormatLabel, statusColor)
            SignalStageRow("02 · MEDIA3 DECODER", signalPath.decoderFormatLabel, statusColor)
            SignalStageRow(
                stageLabel = "03 · REPLAYGAIN DSP",
                value = rgDisplayValue,
                subtitle = rgDecision.selectionReason.takeIf { it.isNotBlank() },
                dotColor = replayGainDotColor,
                modifier = Modifier.testTag("signal_path_replaygain_stage")
            )
            SignalStageRow("04 · ANDROID AUDIO SINK", signalPath.audioTrackFormatLabel, statusColor)
            SignalStageRow(
                "05 · OUTPUT HARDWARE",
                "${signalPath.outputDeviceName} (${signalPath.outputDeviceType})",
                statusColor
            )

            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, ext.hairlineBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = signalPath.diagnosticNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp)
                )
            }
            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

@Composable
private fun SignalStageRow(
    stageLabel: String,
    value: String,
    dotColor: androidx.compose.ui.graphics.Color,
    subtitle: String? = null,
    modifier: Modifier = Modifier
) {
    val ext = LocalPureBitColors.current
    Surface(
        color = MaterialTheme.colorScheme.background,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, ext.hairlineBorder),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(text = stageLabel, style = MonoSpecStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(text = value, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueBottomSheet(
    playback: PlaybackUiState,
    onSelectIndex: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalPureBitColors.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Text(
                text = "Up Next (${playback.queue.size})",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
            Spacer(modifier = Modifier.height(10.dp))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(360.dp)
            ) {
                itemsIndexed(playback.queue, key = { idx, item -> "${idx}_${item.track.id}" }) { index, item ->
                    val isCurrent = index == playback.currentIndex
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onSelectIndex(index)
                                onDismiss()
                            }
                            .padding(vertical = 10.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "%02d".format(index + 1),
                            style = MonoSpecStyle,
                            color = if (isCurrent) ext.hiResGold else ext.mutedText,
                            modifier = Modifier.width(28.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.track.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${item.track.artist} · ${item.track.technicalBadge}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    HorizontalDivider(color = ext.hairlineBorder.copy(alpha = 0.5f))
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingLibraryPlaylistSheet(
    track: TrackEntity,
    playlists: List<PlaylistWithCount>,
    onSelectPlaylist: (playlistId: String, playlistName: String) -> Unit,
    onCreatePlaylistAndAdd: (name: String) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalPureBitColors.current
    var showCreateRow by remember(track.id) { mutableStateOf(playlists.isEmpty()) }
    var newName by remember(track.id) { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "ALL LIBRARY PLAYLISTS",
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Add to Playlist",
                        style = MaterialTheme.typography.headlineSmall
                    )
                }
                TextButton(
                    onClick = { showCreateRow = !showCreateRow },
                    modifier = Modifier.testTag("now_playing_new_library_playlist_btn")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (showCreateRow) "Close" else "New")
                }
            }

            Text(
                text = track.title,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(12.dp))

            if (showCreateRow) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        placeholder = { Text("New playlist name") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("now_playing_new_library_playlist_input")
                    )
                    Button(
                        enabled = newName.isNotBlank(),
                        onClick = {
                            onCreatePlaylistAndAdd(newName)
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ext.hiResGold,
                            contentColor = Color(0xFF14110A)
                        ),
                        modifier = Modifier.testTag("now_playing_create_library_playlist_btn")
                    ) {
                        Text("Add")
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            if (playlists.isEmpty()) {
                Text(
                    text = "No Library playlists yet — create one above to add this track.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp)
                ) {
                    items(playlists, key = { it.playlist.id }) { pwc ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectPlaylist(pwc.playlist.id, pwc.playlist.name)
                                    onDismiss()
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                contentDescription = null,
                                tint = ext.hiResGold
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = pwc.playlist.name,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${pwc.trackCount}",
                                style = MonoSpecStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        HorizontalDivider(color = ext.hairlineBorder)
                    }
                }
            }
            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}
