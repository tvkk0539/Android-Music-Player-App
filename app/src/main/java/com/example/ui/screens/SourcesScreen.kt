package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.MediaSourceEntity
import com.example.data.local.SourceType
import com.example.source.ScanProgress
import com.example.source.opensubsonic.OpenSubsonicAuthSigner
import com.example.ui.OpenSubsonicInspectorUiState
import com.example.ui.PureBitViewModel
import com.example.ui.WebDavBrowserState
import com.example.ui.components.formatFileSize
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourcesScreen(
    viewModel: PureBitViewModel,
    sources: List<MediaSourceEntity>,
    scanProgress: ScanProgress,
    webDavBrowser: WebDavBrowserState,
    openSubsonicInspector: OpenSubsonicInspectorUiState,
    onPickLocalFolder: () -> Unit,
    bottomContentPadding: Dp
) {
    val ext = LocalPureBitColors.current
    var showOpenSubsonicDialog by remember { mutableStateOf(false) }
    var showWebDavDialog by remember { mutableStateOf(false) }
    var showDirectUrlDialog by remember { mutableStateOf(false) }
    var sourcePendingUrlUpdate by remember { mutableStateOf<MediaSourceEntity?>(null) }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 840.dp)
                .fillMaxSize()
                .testTag("sources_list"),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 14.dp,
                bottom = bottomContentPadding
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text(
                    text = stringResource(R.string.sources_intro_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

        if (scanProgress.isScanning) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "Scanning ${scanProgress.sourceName} · ${scanProgress.scannedFiles} audio files",
                            style = MaterialTheme.typography.titleSmall
                        )
                        if (scanProgress.currentFileName.isNotBlank()) {
                            Text(
                                text = scanProgress.currentFileName,
                                style = MonoSpecStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }

        // Quick Add Source Cards
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AddSourceActionCard(
                    icon = Icons.Outlined.CreateNewFolder,
                    badge = "SAF LOCAL",
                    title = "Add Local Lossless Folder",
                    subtitle = "Pick a device or SD card folder via Android Storage Access Framework (FLAC, WAV, ALAC, AIFF).",
                    testTag = "add_local_folder_btn",
                    onClick = onPickLocalFolder
                )
                AddSourceActionCard(
                    icon = Icons.Outlined.Dns,
                    badge = stringResource(R.string.opensubsonic_card_badge),
                    title = stringResource(R.string.opensubsonic_card_title),
                    subtitle = stringResource(R.string.opensubsonic_card_subtitle),
                    testTag = "add_opensubsonic_btn",
                    onClick = { showOpenSubsonicDialog = true }
                )
                AddSourceActionCard(
                    icon = Icons.Outlined.CloudUpload,
                    badge = "WEBDAV HTTPS",
                    title = "Connect WebDAV Personal Cloud",
                    subtitle = "Nextcloud, Synology/QNAP NAS, Koofr, rclone WebDAV, or Caddy/Nginx with raw byte-range streaming.",
                    testTag = "add_webdav_btn",
                    onClick = { showWebDavDialog = true }
                )
                AddSourceActionCard(
                    icon = Icons.Outlined.Language,
                    badge = "DIRECT HTTPS / M3U / JSON",
                    title = "Add Direct HTTPS Stream or Catalog",
                    subtitle = "Paste a direct lossless audio HTTPS URL, .m3u/.m3u8 playlist, or hosted JSON catalog.",
                    testTag = "add_direct_url_btn",
                    onClick = { showDirectUrlDialog = true }
                )
            }
        }

        item {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "CONFIGURED SOURCES (${sources.size})",
                style = MonoSpecStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (sources.isEmpty()) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, ext.hairlineBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "No folders or cloud servers added yet. Choose any option above to start building your local Room index.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(18.dp)
                    )
                }
            }
        } else {
            items(sources, key = { it.id }) { source ->
                ConfiguredSourceCard(
                    source = source,
                    onRescan = { viewModel.rescanSource(source) },
                    onBrowseWebDav = { viewModel.openWebDavBrowser(source) },
                    onInspectOpenSubsonic = { viewModel.openOpenSubsonicInspector(source) },
                    onUpdateOpenSubsonicUrl = { sourcePendingUrlUpdate = source },
                    onDelete = { viewModel.deleteSource(source) }
                )
            }
        }
        }
    }

    if (showOpenSubsonicDialog) {
        AddOpenSubsonicDialog(
            viewModel = viewModel,
            onDismiss = { showOpenSubsonicDialog = false }
        )
    }

    if (showWebDavDialog) {
        AddWebDavDialog(
            viewModel = viewModel,
            onDismiss = { showWebDavDialog = false }
        )
    }

    if (showDirectUrlDialog) {
        AddDirectUrlDialog(
            onDismiss = { showDirectUrlDialog = false },
            onImport = { url, title, artist, album ->
                viewModel.importDirectUrlOrCatalog(url, title, artist, album)
                showDirectUrlDialog = false
            }
        )
    }

    if (openSubsonicInspector.isOpen) {
        OpenSubsonicInspectorSheet(
            state = openSubsonicInspector,
            onDismiss = { viewModel.closeOpenSubsonicInspector() },
            onRefresh = { viewModel.refreshOpenSubsonicInspector() },
            onRescanCatalog = {
                openSubsonicInspector.source?.let { viewModel.rescanSource(it) }
            },
            onUpdateServerUrl = {
                openSubsonicInspector.source?.let { sourcePendingUrlUpdate = it }
            },
            onToggleTwoWayStarSync = { enabled ->
                viewModel.setOpenSubsonicTwoWayStarSync(enabled)
            },
            onToggleScrobbleSync = { enabled ->
                viewModel.setOpenSubsonicScrobbleSync(enabled)
            },
            onImportPlaylist = { playlist ->
                viewModel.importOpenSubsonicServerPlaylist(playlist)
            }
        )
    }

    sourcePendingUrlUpdate?.let { targetSource ->
        val savedDiscovery = if (openSubsonicInspector.source?.id == targetSource.id) {
            openSubsonicInspector.inspection?.discoveryUrl.orEmpty()
        } else {
            ""
        }
        UpdateOpenSubsonicUrlDialog(
            source = targetSource,
            initialDiscoveryUrl = savedDiscovery,
            viewModel = viewModel,
            onDismiss = { sourcePendingUrlUpdate = null }
        )
    }

    if (webDavBrowser.isOpen) {
        ModalBottomSheet(
            onDismissRequest = { viewModel.closeWebDavBrowser() },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (webDavBrowser.pathStack.size > 1) {
                        IconButton(onClick = { viewModel.navigateWebDavUp() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Up directory")
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = webDavBrowser.source?.name ?: "WebDAV Explorer",
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            text = webDavBrowser.currentUrl,
                            style = MonoSpecStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                when {
                    webDavBrowser.isLoading -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalArrangement = Arrangement.Center
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                    webDavBrowser.errorMessage != null -> {
                        Text(
                            text = webDavBrowser.errorMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                    webDavBrowser.items.isEmpty() -> {
                        Text(
                            text = "This remote folder is empty.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(340.dp)
                        ) {
                            items(webDavBrowser.items, key = { it.absoluteUrl }) { item ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            if (item.isDirectory) {
                                                viewModel.navigateWebDavDirectory(item.absoluteUrl)
                                            }
                                        }
                                        .padding(vertical = 10.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = if (item.isDirectory) Icons.Filled.Folder else Icons.Outlined.AudioFile,
                                        contentDescription = null,
                                        tint = if (item.isDirectory) ext.hiResGold else MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (!item.isDirectory && item.contentLength > 0L) {
                                            Text(
                                                text = formatFileSize(item.contentLength),
                                                style = MonoSpecStyle,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                                HorizontalDivider(color = ext.hairlineBorder.copy(alpha = 0.5f))
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun AddSourceActionCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    badge: String,
    title: String,
    subtitle: String,
    testTag: String,
    onClick: () -> Unit
) {
    val ext = LocalPureBitColors.current
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, ext.hairlineBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(10.dp)
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = badge, style = MonoSpecStyle, color = ext.hiResGold)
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
        }
    }
}

@Composable
private fun ConfiguredSourceCard(
    source: MediaSourceEntity,
    onRescan: () -> Unit,
    onBrowseWebDav: () -> Unit,
    onInspectOpenSubsonic: () -> Unit,
    onUpdateOpenSubsonicUrl: () -> Unit,
    onDelete: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val (icon, label) = when (source.type) {
        SourceType.LOCAL_FOLDER -> Icons.Filled.FolderOpen to "LOCAL FOLDER"
        SourceType.OPENSUBSONIC -> Icons.Filled.Dns to stringResource(R.string.opensubsonic_source_eyebrow)
        SourceType.WEBDAV -> Icons.Filled.Cloud to "WEBDAV CLOUD"
        else -> Icons.Filled.Link to "DIRECT HTTPS"
    }
    val displayRootUri = remember(source.rootUri, source.type) {
        if (source.type == SourceType.OPENSUBSONIC) {
            OpenSubsonicAuthSigner.redactUrl(source.rootUri)
        } else {
            source.rootUri
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, ext.hairlineBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("source_card_${source.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (source.type == SourceType.OPENSUBSONIC) {
                            Modifier.clickable(onClick = onInspectOpenSubsonic)
                        } else {
                            Modifier
                        }
                    )
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (source.type == SourceType.WEBDAV || source.type == SourceType.OPENSUBSONIC) {
                            ext.hiResGold
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (source.type == SourceType.OPENSUBSONIC && !source.username.isNullOrBlank()) {
                                "$label · ${source.username}"
                            } else {
                                label
                            },
                            style = MonoSpecStyle,
                            color = if (source.type == SourceType.OPENSUBSONIC) {
                                ext.hiResGold
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = source.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(
                            text = "${source.trackCount} TRK",
                            style = MonoSpecStyle,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = displayRootUri,
                    style = MonoSpecStyle,
                    color = ext.mutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onRescan,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("source_sync_${source.id}")
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Sync", style = MaterialTheme.typography.labelLarge)
                }
                if (source.type == SourceType.OPENSUBSONIC) {
                    OutlinedButton(
                        onClick = onInspectOpenSubsonic,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("source_inspect_${source.id}")
                    ) {
                        Icon(Icons.Filled.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.opensubsonic_inspect_action),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                    IconButton(
                        onClick = onUpdateOpenSubsonicUrl,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("source_update_url_${source.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Link,
                            contentDescription = stringResource(R.string.cd_update_server_url),
                            tint = ext.hiResGold
                        )
                    }
                }
                if (source.type == SourceType.WEBDAV) {
                    OutlinedButton(
                        onClick = onBrowseWebDav,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("source_browse_${source.id}")
                    ) {
                        Text("Browse", style = MaterialTheme.typography.labelLarge)
                    }
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("source_delete_${source.id}")
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = stringResource(R.string.cd_remove_source),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
private fun AddWebDavDialog(
    viewModel: PureBitViewModel,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var baseUrl by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var testStatus by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text("Connect WebDAV Server", style = MaterialTheme.typography.headlineMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Server Label (e.g. Home NAS)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("HTTPS WebDAV Base URL") },
                    placeholder = { Text("https://cloud.example.com/dav/Music/") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("webdav_url_input")
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Username (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password / App Token (optional)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        enabled = baseUrl.isNotBlank() && !testing,
                        onClick = {
                            testing = true
                            testStatus = null
                            viewModel.testWebDavConnection(baseUrl, username, password) { res ->
                                testing = false
                                testStatus = res.fold(
                                    onSuccess = { count -> "Connected cleanly ($count items found)" },
                                    onFailure = { err -> "Failed: ${err.localizedMessage ?: "Connection refused"}" }
                                )
                            }
                        },
                        modifier = Modifier.testTag("webdav_test_btn")
                    ) {
                        if (testing) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text("Test Connection")
                        }
                    }
                }
                if (testStatus != null) {
                    Text(
                        text = testStatus!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (testStatus!!.startsWith("Connected")) {
                            LocalPureBitColors.current.verifiedEmerald
                        } else {
                            MaterialTheme.colorScheme.error
                        }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = baseUrl.isNotBlank(),
                onClick = {
                    viewModel.saveAndIndexWebDav(name, baseUrl, username, password)
                    onDismiss()
                },
                modifier = Modifier.testTag("webdav_save_btn")
            ) {
                Text("Save & Index")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun AddDirectUrlDialog(
    onDismiss: () -> Unit,
    onImport: (url: String, title: String, artist: String, album: String) -> Unit
) {
    var url by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var artist by remember { mutableStateOf("") }
    var album by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text("Direct HTTPS / Catalog", style = MaterialTheme.typography.headlineMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Paste a direct HTTPS FLAC/WAV/ALAC/MP3 link, or a hosted .m3u / .json track catalog.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Audio / M3U / JSON URL") },
                    placeholder = { Text("https://server.example.com/track.flac") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("direct_url_input")
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title (optional for single URL)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = artist,
                    onValueChange = { artist = it },
                    label = { Text("Artist (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = album,
                    onValueChange = { album = it },
                    label = { Text("Album / Catalog Name (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = url.isNotBlank(),
                onClick = { onImport(url, title, artist, album) },
                modifier = Modifier.testTag("direct_url_import_btn")
            ) {
                Text("Probe & Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
