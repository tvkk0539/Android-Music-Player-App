package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.vault.VaultPlaylistWithCount
import com.example.ui.PendingFavoriteRemoval
import com.example.ui.VaultTrackManageState
import com.example.ui.theme.LocalPureBitColors
import com.example.ui.theme.MonoSpecStyle

/**
 * Asymmetric Safety Shield for already-saved Lifetime Vault tracks:
 * - Tapping a saved track's gold Vault icon on Now Playing or Library NEVER deletes it immediately.
 * - Opens a clean management dialog where the user can file the track into Vault playlists
 *   (or create a new Vault playlist), dismiss safely, or step into an explicit confirmation
 *   prompt before removing from `purebit_vault.db`.
 */
@Composable
fun VaultTrackManageDialog(
    state: VaultTrackManageState,
    allVaultPlaylists: List<VaultPlaylistWithCount>,
    onTogglePlaylist: (playlistId: String, playlistName: String) -> Unit,
    onCreatePlaylistAndAdd: (name: String) -> Unit,
    onConfirmRemove: () -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalPureBitColors.current
    val track = state.vaultTrack

    var confirmingRemoval by remember(track.vaultId, state.openDirectlyToRemoveConfirm) {
        mutableStateOf(state.openDirectlyToRemoveConfirm)
    }
    var showCreatePlaylistRow by remember(track.vaultId) { mutableStateOf(false) }
    var newPlaylistName by remember(track.vaultId) { mutableStateOf("") }

    if (confirmingRemoval) {
        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = MaterialTheme.colorScheme.surface,
            icon = {
                Icon(
                    imageVector = Icons.Filled.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(32.dp)
                )
            },
            title = {
                Text(
                    text = "Remove from Lifetime Vault?",
                    style = MaterialTheme.typography.headlineSmall
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                                text = "${track.artist} — ${track.album}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (state.memberPlaylistNames.isNotEmpty()) {
                        Surface(
                            color = ext.hiResGoldContainer.copy(alpha = 0.55f),
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, ext.hiResGold.copy(alpha = 0.55f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "IN ${state.memberPlaylistNames.size} VAULT PLAYLIST${if (state.memberPlaylistNames.size == 1) "" else "S"}",
                                    style = MonoSpecStyle,
                                    color = ext.hiResGold
                                )
                                Text(
                                    text = "Removing this track will also remove it from: ${state.memberPlaylistNames.joinToString(", ")}.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }

                    Text(
                        text = "Your original audio file on this phone or cloud will NOT be deleted — only the curated record in purebit_vault.db.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = onConfirmRemove,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.testTag("vault_confirm_remove_btn")
                ) {
                    Text("Confirm Remove")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        if (state.openDirectlyToRemoveConfirm) {
                            onDismiss()
                        } else {
                            confirmingRemoval = false
                        }
                    },
                    modifier = Modifier.testTag("vault_cancel_remove_btn")
                ) {
                    Text("Keep in Vault")
                }
            }
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        icon = {
            Icon(
                imageVector = Icons.Filled.BookmarkAdded,
                contentDescription = null,
                tint = ext.hiResGold,
                modifier = Modifier.size(30.dp)
            )
        },
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "PROTECTED IN LIFETIME VAULT",
                    style = MonoSpecStyle,
                    color = ext.hiResGold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "${track.artist} — ${track.album}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Surface(
                    color = ext.verifiedEmerald.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, ext.verifiedEmerald.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Accidental-touch guard active — this song stays safely in your Vault unless you explicitly confirm removal below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(10.dp)
                    )
                }

                HorizontalDivider(color = ext.hairlineBorder)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "VAULT PLAYLISTS (${state.memberPlaylistIds.size} SELECTED)",
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(
                        onClick = { showCreatePlaylistRow = !showCreatePlaylistRow },
                        modifier = Modifier.testTag("vault_manage_new_playlist_btn")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (showCreatePlaylistRow) "Close" else "New")
                    }
                }

                if (showCreatePlaylistRow) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = newPlaylistName,
                            onValueChange = { newPlaylistName = it },
                            placeholder = { Text("New Vault playlist") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("vault_manage_new_playlist_input")
                        )
                        Button(
                            enabled = newPlaylistName.isNotBlank(),
                            onClick = {
                                onCreatePlaylistAndAdd(newPlaylistName)
                                newPlaylistName = ""
                                showCreatePlaylistRow = false
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ext.hiResGold,
                                contentColor = Color(0xFF14110A)
                            ),
                            modifier = Modifier.testTag("vault_manage_create_playlist_confirm_btn")
                        ) {
                            Text("Add")
                        }
                    }
                }

                if (allVaultPlaylists.isEmpty()) {
                    Text(
                        text = "No Vault playlists yet — tap 'New' above to file this song into a curated lifetime playlist.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(allVaultPlaylists, key = { it.playlist.id }) { item ->
                            val isMember = item.playlist.id in state.memberPlaylistIds
                            Surface(
                                color = if (isMember) {
                                    ext.verifiedEmerald.copy(alpha = 0.14f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                },
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (isMember) ext.verifiedEmerald.copy(alpha = 0.5f) else ext.hairlineBorder
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onTogglePlaylist(item.playlist.id, item.playlist.name)
                                    }
                                    .testTag("vault_manage_playlist_${item.playlist.id}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = if (isMember) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                                        contentDescription = null,
                                        tint = if (isMember) ext.verifiedEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.playlist.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${item.trackCount} track${if (item.trackCount == 1) "" else "s"}",
                                            style = MonoSpecStyle,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = ext.hairlineBorder)

                OutlinedButton(
                    onClick = { confirmingRemoval = true },
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("vault_manage_request_remove_btn")
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Remove from Lifetime Vault...",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ext.hiResGold,
                    contentColor = Color(0xFF14110A)
                ),
                modifier = Modifier.testTag("vault_manage_done_btn")
            ) {
                Text("Done")
            }
        }
    )
}

@Composable
fun ConfirmRemoveFavoriteDialog(
    pending: PendingFavoriteRemoval,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalPureBitColors.current

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        icon = {
            Icon(
                imageVector = Icons.Outlined.FavoriteBorder,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(30.dp)
            )
        },
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = if (pending.isVaultScope) "LIFETIME VAULT FAVORITES" else "ALL LIBRARY FAVORITES",
                    style = MonoSpecStyle,
                    color = if (pending.isVaultScope) ext.hiResGold else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (pending.isVaultScope) "Remove from Vault Favorites?" else "Remove from Favorites?",
                    style = MaterialTheme.typography.headlineSmall
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                            text = pending.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${pending.artist} — ${pending.album}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Text(
                    text = if (pending.isVaultScope) {
                        "This song stays safely saved in My Lifetime Vault and your Vault playlists — it will only be unmarked as a Vault Favorite."
                    } else {
                        "Your audio file and library entry stay untouched — it will only be unmarked as a Favorite."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier.testTag("favorite_confirm_remove_btn")
            ) {
                Text("Remove")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("favorite_cancel_remove_btn")
            ) {
                Text("Keep Favorite")
            }
        }
    )
}
