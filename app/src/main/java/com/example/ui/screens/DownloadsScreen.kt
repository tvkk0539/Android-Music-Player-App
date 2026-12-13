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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.data.local.DownloadStatus
import com.example.data.local.DownloadWithTrack
import com.example.data.local.TrackWithDownload
import com.example.ui.PureBitViewModel
import com.example.ui.components.AlbumArtwork
import com.example.ui.components.AudioSpecBadge
import com.example.ui.components.formatFileSize
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle

@Composable
fun DownloadsScreen(
    viewModel: PureBitViewModel,
    downloads: List<DownloadWithTrack>,
    offlineStorageBytes: Long,
    bottomContentPadding: Dp
) {
    val ext = LocalPureBitColors.current
    val active = downloads.filter { it.download.status != DownloadStatus.COMPLETED }
    val completed = downloads.filter { it.download.status == DownloadStatus.COMPLETED }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 14.dp,
            bottom = bottomContentPadding
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column {
                Text(
                    text = "APP-PRIVATE OFFLINE VAULT",
                    style = MonoSpecStyle,
                    color = ext.hiResGold
                )
                Text(
                    text = "Downloads",
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        // Storage Summary Card
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, ext.hairlineBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "OFFLINE STORAGE FOOTPRINT",
                            style = MonoSpecStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = formatFileSize(offlineStorageBytes),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${completed.size} offline lossless track${if (completed.size == 1) "" else "s"} ready",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (completed.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { viewModel.clearAllCompletedDownloads() },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.testTag("clear_downloads_btn")
                        ) {
                            Text("Clear All")
                        }
                    }
                }
            }
        }

        if (active.isNotEmpty()) {
            item {
                Text(
                    text = "ACTIVE QUEUE (${active.size})",
                    style = MonoSpecStyle,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            items(active, key = { it.download.trackId }) { item ->
                DownloadItemCard(
                    item = item,
                    onPlay = null,
                    onPause = { viewModel.pauseDownload(item.download.trackId) },
                    onResume = { viewModel.resumeDownload(item.download.trackId) },
                    onDelete = { viewModel.deleteDownload(item.download.trackId, item.track.title) }
                )
            }
        }

        if (completed.isNotEmpty()) {
            item {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "SAVED FOR OFFLINE PLAYBACK (${completed.size})",
                    style = MonoSpecStyle,
                    color = ext.verifiedEmerald
                )
            }
            items(completed, key = { it.download.trackId }) { item ->
                DownloadItemCard(
                    item = item,
                    onPlay = {
                        val queue = completed.map { TrackWithDownload(it.track, it.download) }
                        val idx = completed.indexOfFirst { it.track.id == item.track.id }.coerceAtLeast(0)
                        viewModel.playQueue(queue, idx)
                    },
                    onPause = null,
                    onResume = null,
                    onDelete = { viewModel.deleteDownload(item.download.trackId, item.track.title) }
                )
            }
        }

        if (downloads.isEmpty()) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, ext.hairlineBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CloudDownload,
                            contentDescription = null,
                            tint = ext.hiResGold,
                            modifier = Modifier.size(38.dp)
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "No Offline Downloads Yet",
                            style = MaterialTheme.typography.titleLarge
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Tap the download icon next to any cloud track in your Library to save an exact, bit-identical local copy inside PureBit.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadItemCard(
    item: DownloadWithTrack,
    onPlay: (() -> Unit)?,
    onPause: (() -> Unit)?,
    onResume: (() -> Unit)?,
    onDelete: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val dl = item.download
    val track = item.track

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, ext.hairlineBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = onPlay != null) { onPlay?.invoke() }
            .testTag("download_card_${track.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AlbumArtwork(
                    artworkPath = track.artworkPath,
                    modifier = Modifier.size(46.dp),
                    cornerRadius = 6.dp
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.titleMedium,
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
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AudioSpecBadge(
                            label = track.technicalBadge,
                            isHiRes = track.isHiRes,
                            isLossless = track.isLossless
                        )
                        if (dl.totalBytes > 0L) {
                            Text(
                                text = if (dl.status == DownloadStatus.COMPLETED) {
                                    formatFileSize(dl.totalBytes)
                                } else {
                                    "${formatFileSize(dl.bytesDownloaded)} / ${formatFileSize(dl.totalBytes)}"
                                },
                                style = MonoSpecStyle,
                                color = ext.mutedText
                            )
                        }
                    }
                }

                when (dl.status) {
                    DownloadStatus.DOWNLOADING -> {
                        IconButton(onClick = { onPause?.invoke() }) {
                            Icon(Icons.Filled.Pause, contentDescription = "Pause download")
                        }
                        IconButton(onClick = onDelete) {
                            Icon(Icons.Filled.Close, contentDescription = "Cancel download")
                        }
                    }
                    DownloadStatus.QUEUED -> {
                        IconButton(onClick = onDelete) {
                            Icon(Icons.Filled.Close, contentDescription = "Cancel download")
                        }
                    }
                    DownloadStatus.PAUSED, DownloadStatus.FAILED -> {
                        IconButton(onClick = { onResume?.invoke() }) {
                            Icon(
                                imageVector = if (dl.status == DownloadStatus.FAILED) Icons.Filled.Refresh else Icons.Filled.PlayArrow,
                                contentDescription = "Resume download",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(onClick = onDelete) {
                            Icon(Icons.Filled.DeleteOutline, contentDescription = "Remove download")
                        }
                    }
                    DownloadStatus.COMPLETED -> {
                        Icon(
                            imageVector = Icons.Filled.DownloadDone,
                            contentDescription = "Offline ready",
                            tint = ext.verifiedEmerald,
                            modifier = Modifier.padding(end = 4.dp)
                        )
                        IconButton(onClick = onDelete) {
                            Icon(
                                imageVector = Icons.Filled.DeleteOutline,
                                contentDescription = "Delete offline copy",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (dl.status == DownloadStatus.DOWNLOADING || dl.status == DownloadStatus.QUEUED || dl.status == DownloadStatus.PAUSED) {
                Spacer(modifier = Modifier.height(10.dp))
                if (dl.totalBytes > 0L) {
                    LinearProgressIndicator(
                        progress = { dl.progress },
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.primary
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            if (dl.status == DownloadStatus.FAILED && !dl.errorMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = dl.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}
