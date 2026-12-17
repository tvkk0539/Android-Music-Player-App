package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.audio.BitPerfectStatus
import com.example.audio.ReplayGainSource
import com.example.audio.SignalPathState
import com.example.data.local.DownloadStatus
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import com.example.ui.screens.ParsedAlbumEdition
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle
import java.io.File
import java.util.Locale

/**
 * Builds a memoized Coil [ImageRequest] supporting both:
 * 1. Authenticated remote artwork URLs (e.g. unsigned OpenSubsonic `/rest/getCoverArt`), cached
 *    deterministically by their unsigned URL while [OpenSubsonicAuthInterceptor] signs network fetches.
 * 2. Local extracted/folder artwork files in app-private storage.
 */
@Composable
fun rememberPureBitArtworkRequest(artworkPath: String?): ImageRequest? {
    val context = LocalContext.current
    val trimmed = artworkPath?.trim().orEmpty()
    if (trimmed.isEmpty()) return null

    val isRemoteUrl = trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("http://", ignoreCase = true)

    return if (isRemoteUrl) {
        remember(trimmed) {
            ImageRequest.Builder(context)
                .data(trimmed)
                .memoryCacheKey(trimmed)
                .diskCacheKey(trimmed)
                .crossfade(false)
                .allowHardware(false)
                .build()
        }
    } else {
        val file = File(trimmed).takeIf { it.exists() && it.length() > 0L }
        remember(file?.absolutePath, file?.lastModified(), file?.length()) {
            file?.let { artFile ->
                ImageRequest.Builder(context)
                    .data(artFile)
                    .crossfade(false)
                    .allowHardware(false)
                    .build()
            }
        }
    }
}

@Composable
fun AlbumArtwork(
    artworkPath: String?,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 8.dp
) {
    val shape = RoundedCornerShape(cornerRadius)
    val imageRequest = rememberPureBitArtworkRequest(artworkPath)

    Box(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, LocalPureBitColors.current.hairlineBorder, shape)
    ) {
        if (imageRequest != null) {
            AsyncImage(
                model = imageRequest,
                contentDescription = stringResource(R.string.cd_album_art),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                error = painterResource(R.drawable.img_album_placeholder_1797129132692),
                placeholder = painterResource(R.drawable.img_album_placeholder_1797129132692)
            )
        } else {
            Image(
                painter = painterResource(R.drawable.img_album_placeholder_1797129132692),
                contentDescription = stringResource(R.string.cd_album_art),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun AudioSpecBadge(
    label: String,
    isHiRes: Boolean,
    isLossless: Boolean,
    modifier: Modifier = Modifier
) {
    val ext = LocalPureBitColors.current
    val (bg, fg, border) = when {
        isHiRes -> Triple(ext.hiResGoldContainer, ext.hiResGold, ext.hiResGold.copy(alpha = 0.45f))
        isLossless -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
        )
        else -> Triple(
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
            ext.hairlineBorder
        )
    }

    Surface(
        modifier = modifier,
        color = bg,
        shape = RoundedCornerShape(4.dp),
        border = BorderStroke(0.75.dp, border)
    ) {
        Text(
            text = label,
            style = MonoSpecStyle,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

/**
 * Subtle editorial mono pill badge for parsed Neon Archive `[Provider · Quality]` album editions
 * (e.g. `Qobuz · 24B/96kHz FLAC`, `Apple · E-AC-3`). Uses a single [buildAnnotatedString] text node
 * so provider accenting stays sharp while long specs ellipsize gracefully on compact 2-column cards.
 */
@Composable
fun AlbumEditionPill(
    edition: ParsedAlbumEdition,
    isHiRes: Boolean,
    modifier: Modifier = Modifier
) {
    val provider = edition.provider ?: return
    val quality = edition.qualitySpec ?: return
    val pillLabel = edition.pillLabel ?: return
    val ext = LocalPureBitColors.current

    val containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f)
    val borderColor = if (isHiRes) {
        ext.hiResGold.copy(alpha = 0.36f)
    } else {
        ext.hairlineBorder
    }
    val providerColor = if (isHiRes) {
        ext.hiResGold
    } else {
        MaterialTheme.colorScheme.primary
    }
    val separatorColor = ext.mutedText
    val qualityColor = MaterialTheme.colorScheme.onSurfaceVariant
    val accessibilityLabel = stringResource(R.string.cd_album_edition_badge, pillLabel)

    val annotated = remember(provider, quality, providerColor, separatorColor, qualityColor) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = providerColor, fontWeight = FontWeight.SemiBold)) {
                append(provider)
            }
            withStyle(SpanStyle(color = separatorColor)) {
                append(" · ")
            }
            withStyle(SpanStyle(color = qualityColor)) {
                append(quality)
            }
        }
    }

    Surface(
        modifier = modifier.semantics { contentDescription = accessibilityLabel },
        color = containerColor,
        shape = RoundedCornerShape(4.dp),
        border = BorderStroke(0.75.dp, borderColor)
    ) {
        Text(
            text = annotated,
            style = MonoSpecStyle.copy(fontSize = 10.sp, lineHeight = 13.sp, letterSpacing = 0.35.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
fun SignalPathPill(
    signalPath: SignalPathState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = LocalPureBitColors.current
    val (dotColor, label) = when (signalPath.bitPerfectStatus) {
        BitPerfectStatus.BIT_PERFECT_LOCKED -> ext.hiResGold to "BIT-PERFECT USB"
        BitPerfectStatus.USB_HAL_RESAMPLED -> MaterialTheme.colorScheme.primary to "USB DAC • PCM"
        BitPerfectStatus.SYSTEM_OUTPUT -> ext.verifiedEmerald to signalPath.outputDeviceType.uppercase()
        BitPerfectStatus.DISABLED_BY_USER -> MaterialTheme.colorScheme.onSurfaceVariant to "OS MIXER"
    }

    Surface(
        onClick = onClick,
        modifier = modifier.testTag("signal_path_pill"),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, ext.hairlineBorder)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = label,
                style = MonoSpecStyle,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
fun TrackListItem(
    item: TrackWithDownload,
    isCurrentlyPlaying: Boolean,
    isInVault: Boolean = false,
    onPlayClick: () -> Unit,
    onFavoriteClick: () -> Unit,
    onToggleVaultClick: () -> Unit = {},
    onDownloadClick: () -> Unit,
    onAddToPlaylistClick: () -> Unit,
    onAnalyzeReplayGainClick: (() -> Unit)? = null,
    onDeleteTrackClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val track = item.track
    val download = item.download
    val ext = LocalPureBitColors.current
    var menuExpanded by remember { mutableStateOf(false) }

    val rowBackground = if (isCurrentlyPlaying) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
    } else {
        Color.Transparent
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(rowBackground)
            .clickable(onClick = onPlayClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("track_row_${track.id}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.size(50.dp)) {
            AlbumArtwork(
                artworkPath = track.artworkPath,
                modifier = Modifier.fillMaxSize(),
                cornerRadius = 6.dp
            )
            if (isCurrentlyPlaying) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.background.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.GraphicEq,
                        contentDescription = null,
                        tint = ext.hiResGold,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isCurrentlyPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${track.artist} · ${track.album}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AudioSpecBadge(
                    label = track.technicalBadge,
                    isHiRes = track.isHiRes,
                    isLossless = track.isLossless
                )
                val originIcon = when {
                    track.sourceType == TrackOrigin.LOCAL -> Icons.Outlined.Folder
                    item.isOfflineReady -> Icons.Filled.CloudDone
                    else -> Icons.Outlined.CloudQueue
                }
                val originTint = if (item.isOfflineReady && track.sourceType == TrackOrigin.CLOUD) {
                    ext.verifiedEmerald
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
                Icon(
                    imageVector = originIcon,
                    contentDescription = null,
                    tint = originTint,
                    modifier = Modifier.size(14.dp)
                )
                if (isInVault) {
                    Icon(
                        imageVector = Icons.Filled.BookmarkAdded,
                        contentDescription = stringResource(R.string.cd_in_vault),
                        tint = ext.hiResGold,
                        modifier = Modifier.size(14.dp)
                    )
                }
                if (track.durationMs > 0L) {
                    Text(
                        text = formatDuration(track.durationMs),
                        style = MonoSpecStyle,
                        color = ext.mutedText
                    )
                }
            }
        }

        if (track.sourceType == TrackOrigin.CLOUD) {
            when (download?.status) {
                DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> {
                    Box(
                        modifier = Modifier.size(48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            progress = { download.progress.coerceAtLeast(0.08f) },
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                DownloadStatus.COMPLETED -> {
                    IconButton(
                        onClick = onDownloadClick,
                        modifier = Modifier.testTag("offline_done_${track.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DownloadDone,
                            contentDescription = "Saved offline",
                            tint = ext.verifiedEmerald
                        )
                    }
                }
                else -> {
                    IconButton(
                        onClick = onDownloadClick,
                        modifier = Modifier.testTag("download_track_${track.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DownloadForOffline,
                            contentDescription = stringResource(R.string.cd_download),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        Box {
            IconButton(
                onClick = { menuExpanded = true },
                modifier = Modifier.testTag("track_menu_${track.id}")
            ) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = "Track options",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (isInVault) {
                                stringResource(R.string.vault_manage_action)
                            } else {
                                stringResource(R.string.vault_add_action)
                            },
                            color = if (isInVault) ext.hiResGold else MaterialTheme.colorScheme.onSurface
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (isInVault) Icons.Filled.BookmarkAdded else Icons.Outlined.BookmarkAdd,
                            contentDescription = null,
                            tint = if (isInVault) ext.hiResGold else MaterialTheme.colorScheme.primary
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onToggleVaultClick()
                    }
                )
                DropdownMenuItem(
                    text = { Text(if (track.isFavorite) "Remove from Favorites" else "Add to Favorites") },
                    leadingIcon = {
                        Icon(
                            imageVector = if (track.isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                            contentDescription = null,
                            tint = if (track.isFavorite) ext.hiResGold else MaterialTheme.colorScheme.onSurface
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onFavoriteClick()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Add to Playlist") },
                    onClick = {
                        menuExpanded = false
                        onAddToPlaylistClick()
                    }
                )
                if (track.sourceType == TrackOrigin.CLOUD && !item.isOfflineReady) {
                    DropdownMenuItem(
                        text = { Text("Download Offline") },
                        onClick = {
                            menuExpanded = false
                            onDownloadClick()
                        }
                    )
                }
                if (onAnalyzeReplayGainClick != null) {
                    HorizontalDivider(color = ext.hairlineBorder)
                    val rgSource = track.replayGainSourceEnum
                    val rgSubtitle = buildReplayGainMenuSubtitle(
                        source = rgSource,
                        isOfflineReady = item.isOfflineReady
                    )
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(
                                    text = stringResource(
                                        if (rgSource == ReplayGainSource.NONE) {
                                            R.string.rg_analyze_track_action
                                        } else {
                                            R.string.rg_reanalyze_track_action
                                        }
                                    )
                                )
                                if (rgSubtitle != null) {
                                    Text(
                                        text = rgSubtitle,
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
                                tint = if (item.isOfflineReady) ext.hiResGold else ext.mutedText
                            )
                        },
                        enabled = item.isOfflineReady,
                        onClick = {
                            menuExpanded = false
                            onAnalyzeReplayGainClick()
                        },
                        modifier = Modifier.testTag("track_menu_analyze_rg_${track.id}")
                    )
                }
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "Remove from Library",
                            color = MaterialTheme.colorScheme.error
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onDeleteTrackClick()
                    }
                )
            }
        }
    }
}

fun formatDuration(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSeconds = ms / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
        else -> "$bytes B"
    }
}
