package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.source.opensubsonic.OpenSubsonicAuthMode
import com.example.source.opensubsonic.OpenSubsonicAuthSigner
import com.example.source.opensubsonic.OpenSubsonicPlaylistBadge
import com.example.source.opensubsonic.OpenSubsonicPlaylistSummary
import com.example.source.opensubsonic.OpenSubsonicServerInspection
import com.example.ui.OpenSubsonicInspectorUiState
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun OpenSubsonicInspectorSheet(
    state: OpenSubsonicInspectorUiState,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onRescanCatalog: () -> Unit,
    onUpdateServerUrl: () -> Unit,
    onToggleTwoWayStarSync: (Boolean) -> Unit,
    onToggleScrobbleSync: (Boolean) -> Unit,
    onImportPlaylist: (OpenSubsonicPlaylistSummary) -> Unit
) {
    val source = state.source ?: return
    val ext = LocalPureBitColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val redactedUrl = remember(source.rootUri) {
        OpenSubsonicAuthSigner.redactUrl(source.rootUri)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.testTag("opensubsonic_inspector_sheet")
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.opensubsonic_inspector_eyebrow),
                                style = MonoSpecStyle,
                                color = ext.hiResGold
                            )
                            val inspection = state.inspection
                            if (inspection != null) {
                                Surface(
                                    color = if (inspection.serverInfo.isOpenSubsonic) {
                                        ext.hiResGold.copy(alpha = 0.14f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    },
                                    shape = RoundedCornerShape(999.dp),
                                    border = BorderStroke(
                                        1.dp,
                                        if (inspection.serverInfo.isOpenSubsonic) {
                                            ext.hiResGold.copy(alpha = 0.45f)
                                        } else {
                                            ext.hairlineBorder
                                        }
                                    )
                                ) {
                                    Text(
                                        text = if (inspection.serverInfo.isOpenSubsonic) {
                                            "OPENSUBSONIC"
                                        } else {
                                            "SUBSONIC ${inspection.serverInfo.apiVersion.ifBlank { "1.16.1" }}"
                                        },
                                        style = MonoSpecStyle,
                                        color = if (inspection.serverInfo.isOpenSubsonic) {
                                            ext.hiResGold
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = source.name,
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = redactedUrl,
                            style = MonoSpecStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = onRefresh,
                        enabled = !state.isLoading,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("inspector_refresh_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.cd_refresh_inspector),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                HorizontalDivider(color = ext.hairlineBorder)

                when {
                    state.isLoading && state.inspection == null -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                color = ext.hiResGold,
                                strokeWidth = 2.5.dp
                            )
                            Text(
                                text = stringResource(R.string.opensubsonic_inspector_probing),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    state.errorMessage != null && state.inspection == null -> {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.ErrorOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                    Text(
                                        text = state.errorMessage,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = onRefresh,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("inspector_retry_btn")
                                    ) {
                                        Text(stringResource(R.string.opensubsonic_inspector_retry))
                                    }
                                    OutlinedButton(
                                        onClick = onUpdateServerUrl,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("inspector_error_update_url_btn")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Link,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.opensubsonic_update_url_action))
                                    }
                                }
                            }
                        }
                    }

                    state.inspection != null -> {
                        InspectorContentBody(
                            inspection = state.inspection,
                            isUpdatingStarSync = state.isUpdatingStarSync,
                            isUpdatingScrobbleSync = state.isUpdatingScrobbleSync,
                            importingPlaylistIds = state.importingPlaylistIds,
                            importedPlaylistIds = state.importedPlaylistIds,
                            onToggleTwoWayStarSync = onToggleTwoWayStarSync,
                            onToggleScrobbleSync = onToggleScrobbleSync,
                            onImportPlaylist = onImportPlaylist
                        )
                    }
                }

                // Footer Actions: Update Server URL + Rescan Full Catalog
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onUpdateServerUrl,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("inspector_update_url_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Link,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.opensubsonic_update_url_action),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            onRescanCatalog()
                            onDismiss()
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("inspector_rescan_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.opensubsonic_inspector_rescan_catalog),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InspectorContentBody(
    inspection: OpenSubsonicServerInspection,
    isUpdatingStarSync: Boolean,
    isUpdatingScrobbleSync: Boolean,
    importingPlaylistIds: Set<String>,
    importedPlaylistIds: Set<String>,
    onToggleTwoWayStarSync: (Boolean) -> Unit,
    onToggleScrobbleSync: (Boolean) -> Unit,
    onImportPlaylist: (OpenSubsonicPlaylistSummary) -> Unit
) {
    val ext = LocalPureBitColors.current
    val info = inspection.serverInfo

    val serverTitle = remember(info) {
        val type = info.serverType
            .takeIf { it.isNotBlank() }
            ?.replaceFirstChar { it.uppercase(Locale.US) }
            ?: if (info.isOpenSubsonic) "OpenSubsonic" else "Subsonic"
        if (info.serverVersion.isNotBlank()) "$type ${info.serverVersion}" else type
    }
    val apiSubtitle = remember(info) {
        "API ${info.apiVersion.ifBlank { "1.16.1" }} · RAW LOSSLESS"
    }
    val authLabel = when (inspection.authMode) {
        OpenSubsonicAuthMode.SALTED_TOKEN -> stringResource(R.string.opensubsonic_auth_salted)
        OpenSubsonicAuthMode.API_KEY -> stringResource(R.string.opensubsonic_auth_apikey)
        OpenSubsonicAuthMode.LEGACY_HEX_PASSWORD -> stringResource(R.string.opensubsonic_auth_legacy)
    }

    // 2x2 Telemetry Grid
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            InspectorTelemetryTile(
                label = stringResource(R.string.opensubsonic_inspector_server_tile),
                value = serverTitle,
                subtitle = apiSubtitle,
                modifier = Modifier.weight(1f)
            )
            InspectorTelemetryTile(
                label = stringResource(R.string.opensubsonic_inspector_auth_tile),
                value = authLabel,
                subtitle = inspection.source.username?.takeIf { it.isNotBlank() } ?: "DataStore Isolated",
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            InspectorTelemetryTile(
                label = stringResource(R.string.opensubsonic_inspector_tracks_tile),
                value = "${inspection.indexedTrackCount}",
                subtitle = buildString {
                    append("${inspection.losslessTrackCount} lossless")
                    if (inspection.hiResTrackCount > 0) {
                        append(" · ${inspection.hiResTrackCount} Hi-Res")
                    }
                },
                highlightValue = inspection.hiResTrackCount > 0,
                modifier = Modifier.weight(1f)
            )
            InspectorTelemetryTile(
                label = stringResource(R.string.opensubsonic_inspector_catalog_tile),
                value = "${inspection.indexedAlbumCount} albums",
                subtitle = "${inspection.indexedArtistCount} artists indexed",
                modifier = Modifier.weight(1f)
            )
        }
    }

    // OpenSubsonic Extensions
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "${stringResource(R.string.opensubsonic_inspector_extensions_section)} (${info.extensions.size})",
            style = MonoSpecStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (info.extensions.isEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, ext.hairlineBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.opensubsonic_inspector_extensions_none),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp)
                )
            }
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                info.extensions.forEach { extension ->
                    val isKeyFeature = extension.name.equals("songLyrics", ignoreCase = true) ||
                        extension.name.equals("apiKeyAuthentication", ignoreCase = true) ||
                        extension.name.equals("transcodeOffset", ignoreCase = true)
                    val versionSuffix = extension.versions.maxOrNull()?.let { " v$it" } ?: ""
                    Surface(
                        color = if (isKeyFeature) {
                            ext.hiResGold.copy(alpha = 0.12f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                        },
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isKeyFeature) ext.hiResGold.copy(alpha = 0.45f) else ext.hairlineBorder
                        )
                    ) {
                        Text(
                            text = "${extension.name}$versionSuffix",
                            style = MonoSpecStyle,
                            color = if (isKeyFeature) ext.hiResGold else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }

    // Opt-In Two-Way Star Sync Toggle (Default OFF)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.opensubsonic_inspector_star_sync_section),
            style = MonoSpecStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Surface(
            color = if (inspection.twoWayStarSyncEnabled) {
                ext.hiResGold.copy(alpha = 0.10f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.40f)
            },
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(
                1.dp,
                if (inspection.twoWayStarSyncEnabled) {
                    ext.hiResGold.copy(alpha = 0.45f)
                } else {
                    ext.hairlineBorder
                }
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("inspector_two_way_star_sync_card")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = if (inspection.twoWayStarSyncEnabled) {
                        Icons.Filled.Star
                    } else {
                        Icons.Outlined.StarOutline
                    },
                    contentDescription = null,
                    tint = if (inspection.twoWayStarSyncEnabled) {
                        ext.hiResGold
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(22.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.opensubsonic_inspector_star_sync_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.opensubsonic_inspector_star_sync_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (inspection.twoWayStarSyncEnabled && inspection.pendingStarOutboxCount > 0) {
                        Surface(
                            color = ext.hiResGoldContainer,
                            shape = RoundedCornerShape(4.dp),
                            border = BorderStroke(0.75.dp, ext.hiResGold.copy(alpha = 0.50f)),
                            modifier = Modifier.testTag("inspector_pending_stars_badge")
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.opensubsonic_inspector_star_sync_pending,
                                    inspection.pendingStarOutboxCount
                                ),
                                style = MonoSpecStyle,
                                color = ext.hiResGold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Switch(
                    checked = inspection.twoWayStarSyncEnabled,
                    onCheckedChange = onToggleTwoWayStarSync,
                    enabled = !isUpdatingStarSync,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.background,
                        checkedTrackColor = ext.hiResGold
                    ),
                    modifier = Modifier.testTag("inspector_two_way_star_sync_switch")
                )
            }
        }
    }

    // Opt-In Play History Scrobble Sync Toggle (Default OFF, separate from local Room history)
    val scrobbleSwitchCd = stringResource(R.string.cd_scrobble_sync_switch)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.opensubsonic_inspector_scrobble_sync_section),
            style = MonoSpecStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Surface(
            color = if (inspection.scrobbleSyncEnabled) {
                ext.hiResGold.copy(alpha = 0.10f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.40f)
            },
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(
                1.dp,
                if (inspection.scrobbleSyncEnabled) {
                    ext.hiResGold.copy(alpha = 0.45f)
                } else {
                    ext.hairlineBorder
                }
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("inspector_scrobble_sync_card")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = if (inspection.scrobbleSyncEnabled) {
                        Icons.Filled.History
                    } else {
                        Icons.Outlined.History
                    },
                    contentDescription = null,
                    tint = if (inspection.scrobbleSyncEnabled) {
                        ext.hiResGold
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(22.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.opensubsonic_inspector_scrobble_sync_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.opensubsonic_inspector_scrobble_sync_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (inspection.pendingScrobbleOutboxCount > 0) {
                        Surface(
                            color = ext.hiResGoldContainer,
                            shape = RoundedCornerShape(4.dp),
                            border = BorderStroke(0.75.dp, ext.hiResGold.copy(alpha = 0.50f)),
                            modifier = Modifier.testTag("inspector_scrobble_pending_badge")
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.opensubsonic_inspector_scrobble_sync_pending,
                                    inspection.pendingScrobbleOutboxCount
                                ),
                                style = MonoSpecStyle,
                                color = ext.hiResGold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Switch(
                    checked = inspection.scrobbleSyncEnabled,
                    onCheckedChange = onToggleScrobbleSync,
                    enabled = !isUpdatingScrobbleSync,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.background,
                        checkedTrackColor = ext.hiResGold
                    ),
                    modifier = Modifier
                        .semantics { contentDescription = scrobbleSwitchCd }
                        .testTag("switch_scrobble_sync")
                )
            }
        }
    }

    // Server Playlists & [Collection] Distinction
    val collectionCount = remember(inspection.playlists) {
        inspection.playlists.count { OpenSubsonicPlaylistBadge.classify(it.name).first }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = buildString {
                append(stringResource(R.string.opensubsonic_inspector_playlists_section))
                append(" (${inspection.playlists.size}")
                if (collectionCount > 0) {
                    append(" · $collectionCount COLLECTION${if (collectionCount == 1) "" else "S"}")
                }
                append(")")
            },
            style = MonoSpecStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!inspection.playlistFetchWarning.isNullOrBlank()) {
            Text(
                text = inspection.playlistFetchWarning,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        if (inspection.playlists.isEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, ext.hairlineBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.opensubsonic_inspector_playlists_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(14.dp)
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                inspection.playlists.forEach { playlist ->
                    ServerPlaylistImportRow(
                        playlist = playlist,
                        isImporting = importingPlaylistIds.contains(playlist.id),
                        isImported = importedPlaylistIds.contains(playlist.id),
                        onImport = { onImportPlaylist(playlist) }
                    )
                }
            }
        }
    }
}

@Composable
private fun InspectorTelemetryTile(
    label: String,
    value: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    highlightValue: Boolean = false
) {
    val ext = LocalPureBitColors.current
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, ext.hairlineBorder),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MonoSpecStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                color = if (highlightValue) ext.hiResGold else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MonoSpecStyle,
                color = ext.mutedText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ServerPlaylistImportRow(
    playlist: OpenSubsonicPlaylistSummary,
    isImporting: Boolean,
    isImported: Boolean,
    onImport: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val (isCollection, displayName) = remember(playlist.name) {
        OpenSubsonicPlaylistBadge.classify(playlist.name)
    }
    val durationLabel = remember(playlist.durationSec) {
        formatPlaylistDuration(playlist.durationSec)
    }

    Surface(
        color = if (isCollection) {
            ext.hiResGold.copy(alpha = 0.08f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        },
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(
            1.dp,
            when {
                isImported -> ext.verifiedEmerald.copy(alpha = 0.45f)
                isCollection -> ext.hiResGold.copy(alpha = 0.40f)
                else -> ext.hairlineBorder
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("inspector_playlist_row_${playlist.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (isCollection) {
                    Icons.Filled.CollectionsBookmark
                } else {
                    Icons.AutoMirrored.Filled.QueueMusic
                },
                contentDescription = null,
                tint = if (isImported) ext.verifiedEmerald else ext.hiResGold,
                modifier = Modifier.size(22.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (isCollection) {
                    Surface(
                        color = ext.hiResGoldContainer,
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(0.75.dp, ext.hiResGold.copy(alpha = 0.50f)),
                        modifier = Modifier.testTag("inspector_collection_badge_${playlist.id}")
                    ) {
                        Text(
                            text = stringResource(R.string.opensubsonic_inspector_collection_badge),
                            style = MonoSpecStyle,
                            color = ext.hiResGold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                        )
                    }
                }
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append("${playlist.songCount} track${if (playlist.songCount == 1) "" else "s"}")
                        if (durationLabel.isNotBlank()) {
                            append(" · $durationLabel")
                        }
                    },
                    style = MonoSpecStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = onImport,
                enabled = !isImporting && !isImported,
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                border = BorderStroke(
                    1.dp,
                    if (isImported) ext.verifiedEmerald.copy(alpha = 0.55f) else ext.hairlineBorder
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("inspector_import_playlist_${playlist.id}")
            ) {
                when {
                    isImporting -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.opensubsonic_inspector_importing),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    isImported -> {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            tint = ext.verifiedEmerald,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.opensubsonic_inspector_imported),
                            style = MaterialTheme.typography.labelMedium,
                            color = ext.verifiedEmerald
                        )
                    }
                    else -> {
                        Icon(
                            imageVector = Icons.Filled.DownloadDone,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.opensubsonic_inspector_import_playlist),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        }
    }
}

private fun formatPlaylistDuration(durationSec: Int): String {
    if (durationSec <= 0) return ""
    val hours = durationSec / 3600
    val minutes = (durationSec % 3600) / 60
    return if (hours > 0) {
        "${hours}h ${minutes}m"
    } else {
        "${minutes.coerceAtLeast(1)}m"
    }
}
