package com.rombench.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BuildCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.rombench.app.ui.theme.AmberWarning
import com.rombench.app.viewmodel.RomBenchUiState
import com.rombench.core.patcher.LayeredFsMod

@Composable
fun ModsScreen(
    state: RomBenchUiState,
    onPickBaseRom: (Uri) -> Unit,
    onPickPatchFile: (Uri) -> Unit,
    onApplyPatch: () -> Unit,
    onExportOutput: (Uri) -> Unit,
    onUpdateTitleId: (String) -> Unit,
    onToggleMod: (LayeredFsMod) -> Unit
) {
    val baseRomPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPickBaseRom(uri)
    }
    val patchPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPickPatchFile(uri)
    }
    val outputCreator = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) onExportOutput(uri)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Mods & Patches", style = MaterialTheme.typography.headlineMedium)

        // Section 1: IPS & BPS Patcher
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("IPS / BPS ROM Patcher", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Apply .ips (with RLE + truncation) and .bps (with CRC32 verification) patches directly on Android.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { baseRomPicker.launch(arrayOf("*/*")) },
                        enabled = !state.isBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(state.baseRomFile?.name ?: "1. Base ROM")
                    }
                    OutlinedButton(
                        onClick = { patchPicker.launch(arrayOf("*/*")) },
                        enabled = !state.isBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(state.patchFile?.name ?: "2. Patch (.ips/.bps)")
                    }
                }

                Button(
                    onClick = onApplyPatch,
                    enabled = !state.isBusy && state.baseRomFile != null && state.patchFile != null,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.BuildCircle, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Apply Patch")
                }

                if (state.pendingOutputFile != null && state.pendingOutputSuggestedName?.contains("_patched") == true) {
                    FilledTonalButton(
                        onClick = { outputCreator.launch(state.pendingOutputSuggestedName) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Save ${state.pendingOutputSuggestedName}")
                    }
                }
            }
        }

        // Section 2: LayeredFS Mod Manager
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("LayeredFS Mod Manager (3DS & Switch)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Toggle LayeredFS mods per Title ID and automatically detect overlapping file conflicts.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = state.layeredFsTitleId,
                    onValueChange = onUpdateTitleId,
                    label = { Text("Title ID (e.g. 0004000000123400)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (state.modConflicts.isNotEmpty()) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Default.Warning, contentDescription = null, tint = AmberWarning, modifier = Modifier.size(18.dp))
                                Text("${state.modConflicts.size} File Conflict(s) Detected", color = AmberWarning, style = MaterialTheme.typography.titleMedium)
                            }
                            state.modConflicts.take(5).forEach { conflict ->
                                Text(
                                    "${conflict.relativePath} → ${conflict.modNames.joinToString(" vs ")}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                if (state.layeredFsMods.isEmpty()) {
                    Text(
                        "No LayeredFS mod folders found for ${state.layeredFsTitleId}. Place mod folders inside app storage under layeredfs_mods/<TitleID>/<ModName>/romfs/.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    state.layeredFsMods.forEach { mod ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(mod.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "${mod.fileCount} file(s)",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = mod.enabled,
                                onCheckedChange = { onToggleMod(mod) }
                            )
                        }
                    }
                }
            }
        }
    }
}
