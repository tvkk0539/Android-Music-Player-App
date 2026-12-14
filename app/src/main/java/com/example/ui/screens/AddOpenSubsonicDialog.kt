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
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.source.opensubsonic.OpenSubsonicAuthMode
import com.example.source.opensubsonic.OpenSubsonicAuthSigner
import com.example.source.opensubsonic.OpenSubsonicServerInfo
import com.example.ui.PureBitViewModel
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle

private sealed interface OpenSubsonicProbeUiState {
    data object Idle : OpenSubsonicProbeUiState
    data object Testing : OpenSubsonicProbeUiState
    data class Success(val info: OpenSubsonicServerInfo) : OpenSubsonicProbeUiState
    data class Failure(val message: String) : OpenSubsonicProbeUiState
}

/**
 * Editorial connection setup dialog for any OpenSubsonic / Subsonic 1.16.1 server
 * (Navidrome, Gonic, Airsonic-Advanced, LMS, Ampache, Funkwhale, or custom self-hosted).
 */
@Composable
fun AddOpenSubsonicDialog(
    viewModel: PureBitViewModel,
    onDismiss: () -> Unit
) {
    val ext = LocalPureBitColors.current
    var name by remember { mutableStateOf("") }
    var baseUrl by remember { mutableStateOf("") }
    var discoveryUrl by remember { mutableStateOf("") }
    var isFetchingDiscovery by remember { mutableStateOf(false) }
    var authMode by remember { mutableStateOf(OpenSubsonicAuthMode.SALTED_TOKEN) }
    var username by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var secretVisible by remember { mutableStateOf(false) }
    var probeState by remember { mutableStateOf<OpenSubsonicProbeUiState>(OpenSubsonicProbeUiState.Idle) }

    val canSubmit = baseUrl.isNotBlank() && when (authMode) {
        OpenSubsonicAuthMode.API_KEY -> secret.isNotBlank()
        OpenSubsonicAuthMode.SALTED_TOKEN,
        OpenSubsonicAuthMode.LEGACY_HEX_PASSWORD -> username.isNotBlank() && secret.isNotBlank()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Column {
                Text(
                    text = stringResource(R.string.opensubsonic_dialog_eyebrow),
                    style = MonoSpecStyle,
                    color = ext.hiResGold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.opensubsonic_dialog_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface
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
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.opensubsonic_label_name)) },
                    placeholder = { Text(stringResource(R.string.opensubsonic_placeholder_name)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("opensubsonic_name_input")
                )

                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = {
                        baseUrl = it
                        if (probeState !is OpenSubsonicProbeUiState.Idle) {
                            probeState = OpenSubsonicProbeUiState.Idle
                        }
                    },
                    label = { Text(stringResource(R.string.opensubsonic_label_url)) },
                    placeholder = { Text(stringResource(R.string.opensubsonic_placeholder_url)) },
                    supportingText = {
                        Text(
                            text = stringResource(R.string.opensubsonic_url_helper),
                            style = MaterialTheme.typography.labelSmall
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("opensubsonic_url_input")
                )

                OutlinedTextField(
                    value = discoveryUrl,
                    onValueChange = { discoveryUrl = it },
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
                        .testTag("opensubsonic_discovery_input")
                )

                AnimatedVisibility(visible = discoveryUrl.isNotBlank()) {
                    OutlinedButton(
                        enabled = !isFetchingDiscovery && probeState !is OpenSubsonicProbeUiState.Testing,
                        onClick = {
                            isFetchingDiscovery = true
                            viewModel.resolveOpenSubsonicDiscoveryUrl(discoveryUrl) { res ->
                                isFetchingDiscovery = false
                                res.onSuccess { resolved ->
                                    baseUrl = resolved
                                    probeState = OpenSubsonicProbeUiState.Idle
                                }.onFailure { err ->
                                    probeState = OpenSubsonicProbeUiState.Failure(
                                        OpenSubsonicAuthSigner.redactUrl(
                                            err.localizedMessage ?: "Failed to resolve Discovery JSON."
                                        )
                                    )
                                }
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("opensubsonic_fetch_discovery_btn")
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
                }

                // Auth Mode Selector
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.opensubsonic_auth_mode_label),
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AuthModeChip(
                            label = stringResource(R.string.opensubsonic_auth_salted),
                            selected = authMode == OpenSubsonicAuthMode.SALTED_TOKEN,
                            testTag = "opensubsonic_auth_salted",
                            modifier = Modifier.weight(1f),
                            onClick = {
                                authMode = OpenSubsonicAuthMode.SALTED_TOKEN
                                probeState = OpenSubsonicProbeUiState.Idle
                            }
                        )
                        AuthModeChip(
                            label = stringResource(R.string.opensubsonic_auth_apikey),
                            selected = authMode == OpenSubsonicAuthMode.API_KEY,
                            testTag = "opensubsonic_auth_apikey",
                            modifier = Modifier.weight(1f),
                            onClick = {
                                authMode = OpenSubsonicAuthMode.API_KEY
                                probeState = OpenSubsonicProbeUiState.Idle
                            }
                        )
                        AuthModeChip(
                            label = stringResource(R.string.opensubsonic_auth_legacy),
                            selected = authMode == OpenSubsonicAuthMode.LEGACY_HEX_PASSWORD,
                            testTag = "opensubsonic_auth_legacy",
                            modifier = Modifier.weight(1f),
                            onClick = {
                                authMode = OpenSubsonicAuthMode.LEGACY_HEX_PASSWORD
                                probeState = OpenSubsonicProbeUiState.Idle
                            }
                        )
                    }
                    Text(
                        text = when (authMode) {
                            OpenSubsonicAuthMode.SALTED_TOKEN ->
                                stringResource(R.string.opensubsonic_auth_salted_hint)
                            OpenSubsonicAuthMode.API_KEY ->
                                stringResource(R.string.opensubsonic_auth_apikey_hint)
                            OpenSubsonicAuthMode.LEGACY_HEX_PASSWORD ->
                                stringResource(R.string.opensubsonic_auth_legacy_hint)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (authMode != OpenSubsonicAuthMode.API_KEY) {
                    OutlinedTextField(
                        value = username,
                        onValueChange = {
                            username = it
                            if (probeState !is OpenSubsonicProbeUiState.Idle) {
                                probeState = OpenSubsonicProbeUiState.Idle
                            }
                        },
                        label = { Text(stringResource(R.string.opensubsonic_label_username)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("opensubsonic_username_input")
                    )
                }

                OutlinedTextField(
                    value = secret,
                    onValueChange = {
                        secret = it
                        if (probeState !is OpenSubsonicProbeUiState.Idle) {
                            probeState = OpenSubsonicProbeUiState.Idle
                        }
                    },
                    label = {
                        Text(
                            text = if (authMode == OpenSubsonicAuthMode.API_KEY) {
                                stringResource(R.string.opensubsonic_label_apikey)
                            } else {
                                stringResource(R.string.opensubsonic_label_password)
                            }
                        )
                    },
                    visualTransformation = if (secretVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = { secretVisible = !secretVisible },
                            modifier = Modifier.testTag("opensubsonic_toggle_secret_btn")
                        ) {
                            Icon(
                                imageVector = if (secretVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = stringResource(R.string.cd_toggle_secret_visibility)
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("opensubsonic_secret_input")
                )

                // Live Test Connection Button
                OutlinedButton(
                    enabled = canSubmit && probeState !is OpenSubsonicProbeUiState.Testing,
                    onClick = {
                        probeState = OpenSubsonicProbeUiState.Testing
                        viewModel.testOpenSubsonicConnection(
                            baseUrl = baseUrl,
                            username = username,
                            secret = secret,
                            authMode = authMode
                        ) { res ->
                            probeState = res.fold(
                                onSuccess = { info ->
                                    if (name.isBlank() && info.serverType.isNotBlank()) {
                                        name = info.serverType.replaceFirstChar { it.uppercase() }
                                    }
                                    OpenSubsonicProbeUiState.Success(info)
                                },
                                onFailure = { err ->
                                    val safeMessage = OpenSubsonicAuthSigner.redactUrl(
                                        err.localizedMessage ?: "Unable to reach OpenSubsonic server"
                                    )
                                    OpenSubsonicProbeUiState.Failure(safeMessage)
                                }
                            )
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("opensubsonic_test_btn")
                ) {
                    if (probeState is OpenSubsonicProbeUiState.Testing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.opensubsonic_testing))
                    } else {
                        Text(stringResource(R.string.opensubsonic_test_connection))
                    }
                }

                // Live Probe Feedback Banner
                AnimatedVisibility(visible = probeState is OpenSubsonicProbeUiState.Success || probeState is OpenSubsonicProbeUiState.Failure) {
                    when (val state = probeState) {
                        is OpenSubsonicProbeUiState.Success -> {
                            Surface(
                                color = ext.verifiedEmerald.copy(alpha = 0.12f),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, ext.verifiedEmerald.copy(alpha = 0.4f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("opensubsonic_probe_success")
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.CheckCircle,
                                        contentDescription = null,
                                        tint = ext.verifiedEmerald,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = state.info.displaySummary,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        val extNote = if (state.info.extensions.isNotEmpty()) {
                                            "Verified · ${state.info.extensions.size} OpenSubsonic extension${if (state.info.extensions.size == 1) "" else "s"} detected"
                                        } else {
                                            "Verified · Classic Subsonic API ready (raw lossless stream)"
                                        }
                                        Text(
                                            text = extNote,
                                            style = MonoSpecStyle,
                                            color = ext.verifiedEmerald
                                        )
                                    }
                                }
                            }
                        }
                        is OpenSubsonicProbeUiState.Failure -> {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("opensubsonic_probe_error")
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.ErrorOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = state.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                        else -> Unit
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = canSubmit && !isFetchingDiscovery && probeState !is OpenSubsonicProbeUiState.Testing,
                onClick = {
                    viewModel.saveAndSyncOpenSubsonic(
                        name = name,
                        baseUrl = baseUrl,
                        username = username,
                        secret = secret,
                        authMode = authMode,
                        discoveryUrl = discoveryUrl
                    )
                    onDismiss()
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("opensubsonic_save_btn")
            ) {
                Text(stringResource(R.string.opensubsonic_save_sync))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("opensubsonic_cancel_btn")
            ) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun AuthModeChip(
    label: String,
    selected: Boolean,
    testTag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val ext = LocalPureBitColors.current
    Surface(
        onClick = onClick,
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        },
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else ext.hairlineBorder
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
