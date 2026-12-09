package com.rombench.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.rombench.app.ui.theme.AmberWarning
import com.rombench.app.ui.theme.EmeraldSuccess
import com.rombench.app.util.SafFileHelper
import com.rombench.app.viewmodel.LibraryKind
import com.rombench.app.viewmodel.LibrarySlot
import com.rombench.app.viewmodel.LibraryUiState
import com.rombench.app.viewmodel.LibraryViewModel

/** Shared card for LayeredFS mods and texture packs kept in an emulator's real folder. */
@Composable
fun LibraryCard(
    title: String,
    intro: String,
    state: LibraryUiState,
    vm: LibraryViewModel,
    prefillId: String?,
    kinds: List<LibraryKind> = LibraryKind.entries.filter { it.group == state.kind.group }
) {
    val group = state.kind.group
    // Opened for one platform: switch to an emulator that belongs to it.
    LaunchedEffect(kinds, state.kind) {
        if (kinds.isNotEmpty() && state.kind !in kinds) vm.selectKind(kinds.first())
    }
    val ctx = LocalContext.current
    var pendingZip by remember { mutableStateOf<Uri?>(null) }
    var pendingName by remember { mutableStateOf("") }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.setRoot(state.kind, uri)
    }
    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            pendingZip = uri
            pendingName = SafFileHelper.getDisplayName(ctx, uri).substringBeforeLast('.')
        }
    }

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(intro, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (kinds.size > 1) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    kinds.forEach { k ->
                        FilterChip(selected = state.kind == k, onClick = { vm.selectKind(k) }, label = { Text(k.label) })
                    }
                }
            } else {
                Text("Emulator: ${state.kind.label}", style = MaterialTheme.typography.titleSmall)
            }
            Text("Folder to pick: ${state.kind.folderHint}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { folderPicker.launch(null) }, enabled = !state.busy, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(state.rootName ?: "Pick folder", maxLines = 1)
                }
                if (state.rootUri != null) {
                    IconButton(onClick = { vm.refresh(group) }, enabled = !state.busy) { Icon(Icons.Default.Refresh, contentDescription = "Refresh") }
                }
            }

            if (state.rootUri != null) {
                Button(onClick = { zipPicker.launch(arrayOf("application/zip", "*/*")) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Unarchive, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Install from .zip")
                }
            }

            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = EmeraldSuccess) }
            state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }

            if (state.rootUri != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                if (state.slots.isEmpty()) {
                    Text(
                        "Nothing here yet. Install a .zip, or check you picked the right folder.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        "Only folders that are ON are loaded by the emulator. One per game.",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    state.slots.forEach { s -> SlotRow(state, s, vm) }
                }
            }
        }
    }

    val zip = pendingZip
    if (zip != null) {
        var id by remember(zip) { mutableStateOf(prefillId.orEmpty()) }
        AlertDialog(
            onDismissRequest = { pendingZip = null },
            title = { Text("Install ${SafFileHelper.getDisplayName(ctx, zip)}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = id, onValueChange = { id = it.trim() }, label = { Text(state.kind.idLabel) }, singleLine = true)
                    OutlinedTextField(value = pendingName, onValueChange = { pendingName = it }, label = { Text("Name (just for you)") }, singleLine = true)
                    Text("It will be turned on. Any other version for this game is turned off, not deleted.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(enabled = id.isNotBlank(), onClick = {
                    vm.installZip(group, zip, id, pendingName)
                    pendingZip = null
                }) { Text("Install") }
            },
            dismissButton = { TextButton(onClick = { pendingZip = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun SlotRow(state: LibraryUiState, s: LibrarySlot, vm: LibraryViewModel) {
    val root = state.rootUri ?: return
    val details by produceState<Pair<Int, Boolean>?>(null, s.slot.folderName, root) { value = vm.details(state.kind, root, s) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(s.slot.name, style = MaterialTheme.typography.titleMedium)
            Text(s.slot.id, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
            details?.let { (count, ok) ->
                Text(
                    if (count < 0) "Couldn't count files" else if (count >= 20000) "20000+ files" else "$count file(s)",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!ok) Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = AmberWarning, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("No romfs or exefs folder inside — the emulator may ignore it", style = MaterialTheme.typography.bodySmall, color = AmberWarning)
                }
            }
        }
        Switch(checked = s.slot.active, onCheckedChange = { vm.toggle(state.kind.group, s) }, enabled = !state.busy)
    }
}
