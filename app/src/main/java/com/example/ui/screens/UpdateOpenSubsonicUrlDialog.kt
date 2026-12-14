package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.MediaSourceEntity
import com.example.source.opensubsonic.OpenSubsonicAuthSigner
import com.example.ui.PureBitViewModel
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle

/**
 * Editorial in-place URL rotation dialog for OpenSubsonic servers (e.g. rotating
 * `trycloudflare.com` tunnel URLs). Validates `/rest/ping` on the new URL first, then
 * updates `rootUri` + track stream/artwork URLs atomically while keeping `sourceId`,
 * `TrackEntity.id`, offline downloads, playlists, and Vault links 100% intact.
 */
@Composable
fun UpdateOpenSubsonicUrlDialog(
    source: MediaSourceEntity,
    initialDiscoveryUrl: String = "",
    viewModel: PureBitViewModel,
    onDismiss: () -> Unit
) {
    val ext = LocalPureBitColors.current
    var newBaseUrl by remember(source.id, source.rootUri) {
        mutableStateOf(OpenSubsonicAuthSigner.redactUrl(source.rootUri))
    }
    var discoveryUrl by remember(source.id, initialDiscoveryUrl) {
        mutableStateOf(initialDiscoveryUrl)
    }
    var isFetchingDiscovery by remember { mutableStateOf(false) }
    var isUpdating by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isErrorStatus by remember { mutableStateOf(false) }

    LaunchedEffect(source.id) {
        if (discoveryUrl.isBlank()) {
            viewModel.loadOpenSubsonicDiscoveryUrl(source) { saved ->
                if (saved.isNotBlank() && discoveryUrl.isBlank()) {
                    discoveryUrl = saved
                }
            }
        }
    }

    val isBusy = isFetchingDiscovery || isUpdating

    AlertDialog(
        onDismissRequest = { if (!isUpdating) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Column {
                Text(
                    text = stringResource(R.string.opensubsonic_update_url_eyebrow),
                    style = MonoSpecStyle,
                    color = ext.hiResGold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.opensubsonic_update_url_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = source.name,
                    style = MonoSpecStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.hairlineBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.opensubsonic_update_url_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp)
                    )
                }

                OutlinedTextField(
                    value = newBaseUrl,
                    onValueChange = {
                        newBaseUrl = it
                        statusMessage = null
                    },
                    enabled = !isBusy,
                    label = { Text(stringResource(R.string.opensubsonic_label_url)) },
                    placeholder = { Text(stringResource(R.string.opensubsonic_placeholder_url)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("update_opensubsonic_url_input")
                )

                OutlinedTextField(
                    value = discoveryUrl,
                    onValueChange = {
                        discoveryUrl = it
                        statusMessage = null
                    },
                    enabled = !isBusy,
                    label = { Text(stringResource(R.string.opensubsonic_label_discovery_url)) },
                    placeholder = { Text(stringResource(R.string.opensubsonic_placeholder_discovery_url)) },
                    supportingText = {
                        Text(
                            text = stringResource(R.string.opensubsonic_discovery_helper),
                            style = MaterialTheme.typography.labelSmall
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("update_opensubsonic_discovery_input")
                )

                OutlinedButton(
                    enabled = discoveryUrl.isNotBlank() && !isBusy,
                    onClick = {
                        isFetchingDiscovery = true
                        statusMessage = null
                        isErrorStatus = false
                        viewModel.resolveOpenSubsonicDiscoveryUrl(discoveryUrl) { res ->
                            isFetchingDiscovery = false
                            res.onSuccess { resolvedUrl ->
                                newBaseUrl = resolvedUrl
                                statusMessage = "Resolved web_url: ${OpenSubsonicAuthSigner.redactUrl(resolvedUrl)}"
                                isErrorStatus = false
                            }.onFailure { err ->
                                statusMessage = OpenSubsonicAuthSigner.redactUrl(
                                    err.localizedMessage ?: "Failed to resolve Discovery JSON."
                                )
                                isErrorStatus = true
                            }
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("update_opensubsonic_fetch_discovery_btn")
                ) {
                    if (isFetchingDiscovery) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.opensubsonic_fetching_discovery))
                    } else {
                        Icon(
                            imageVector = Icons.Filled.CloudSync,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.opensubsonic_fetch_discovery_action))
                    }
                }

                AnimatedVisibility(visible = !statusMessage.isNullOrBlank()) {
                    val msg = statusMessage.orEmpty()
                    Surface(
                        color = if (isErrorStatus) {
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
                        } else {
                            ext.verifiedEmerald.copy(alpha = 0.12f)
                        },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isErrorStatus) {
                                MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
                            } else {
                                ext.verifiedEmerald.copy(alpha = 0.45f)
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("update_opensubsonic_status_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (isErrorStatus) Icons.Filled.ErrorOutline else Icons.Filled.CheckCircle,
                                contentDescription = null,
                                tint = if (isErrorStatus) MaterialTheme.colorScheme.error else ext.verifiedEmerald,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isErrorStatus) MaterialTheme.colorScheme.error else ext.verifiedEmerald,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = newBaseUrl.isNotBlank() && !isBusy,
                onClick = {
                    isUpdating = true
                    statusMessage = null
                    isErrorStatus = false
                    viewModel.updateOpenSubsonicServerUrl(
                        source = source,
                        newBaseUrl = newBaseUrl,
                        discoveryUrl = discoveryUrl
                    ) { res ->
                        isUpdating = false
                        res.onSuccess {
                            onDismiss()
                        }.onFailure { err ->
                            statusMessage = OpenSubsonicAuthSigner.redactUrl(
                                err.localizedMessage ?: "Unable to verify new server URL."
                            )
                            isErrorStatus = true
                        }
                    }
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("update_opensubsonic_confirm_btn")
            ) {
                if (isUpdating) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.opensubsonic_verifying_update))
                } else {
                    Text(stringResource(R.string.opensubsonic_verify_update_action))
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isUpdating,
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("update_opensubsonic_cancel_btn")
            ) {
                Text("Cancel")
            }
        }
    )
}
