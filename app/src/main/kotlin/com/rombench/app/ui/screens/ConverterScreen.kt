package com.rombench.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.rombench.app.ui.theme.AmberWarning
import com.rombench.app.ui.theme.EmeraldSuccess
import com.rombench.app.viewmodel.RomBenchUiState
import com.rombench.core.converter.ToolBackend
import com.rombench.core.inspector.OutputFormat3ds

@Composable
fun ConverterScreen(
    state: RomBenchUiState,
    logLines: List<String>,
    onSelectConverter: (String) -> Unit,
    onSelectOutputFormat3ds: (OutputFormat3ds) -> Unit,
    onSetBatchGrouped: (Boolean) -> Unit,
    onRunConversion: (Uri) -> Unit,
    onRunBatchZip: (Uri, Uri) -> Unit,
    onImportAesKeys: (Uri) -> Unit,
    onImportSeedDb: (Uri) -> Unit,
    onExportOutput: (Uri) -> Unit,
    onClearLogs: () -> Unit,
    filter: com.rombench.app.ui.home.ToolFilter = com.rombench.app.ui.home.ToolFilter.ALL
) {
    val shownCaps = state.capabilities.filter { filter.converterAllowed(it.platform) }
    LaunchedEffect(shownCaps, state.selectedConverterId) {
        if (shownCaps.isNotEmpty() && shownCaps.none { it.id == state.selectedConverterId }) onSelectConverter(shownCaps.first().id)
    }
    var showLogs by remember { mutableStateOf(false) }

    val inputPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onRunConversion(uri)
    }

    var batchZip by remember { mutableStateOf<Uri?>(null) }
    val batchFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val zip = batchZip
        if (tree != null && zip != null) onRunBatchZip(zip, tree)
        batchZip = null
    }
    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            batchZip = uri
            batchFolderPicker.launch(null)
        }
    }

    val aesKeysPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportAesKeys(uri)
    }

    val seedDbPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportSeedDb(uri)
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
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            "Convert single ROMs or lazily batch-convert .zip archives in a background foreground service.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        state.spaceWarning?.let { warning ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = AmberWarning)
                    Text(warning, style = MaterialTheme.typography.bodyMedium, color = AmberWarning)
                }
            }
        }

        shownCaps.forEach { cap ->
            val selected = cap.id == state.selectedConverterId
            Card(
                onClick = { onSelectConverter(cap.id) },
                colors = CardDefaults.cardColors(
                    containerColor = if (selected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface
                ),
                border = if (selected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(cap.name, style = MaterialTheme.typography.titleMedium)
                        val badgeColor = if (cap.isAvailable) EmeraldSuccess else AmberWarning
                        val badgeText = when {
                            cap.backend == ToolBackend.BUILT_IN_KOTLIN -> "BUILT-IN"
                            cap.isAvailable -> "NDK READY"
                            else -> "NDK PLUGIN"
                        }
                        Text(
                            badgeText,
                            style = MaterialTheme.typography.labelMedium,
                            color = badgeColor
                        )
                    }
                    Text(
                        cap.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "${cap.platform}  •  .${cap.inputExtensions.joinToString("/.")} → .${cap.outputExtension}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // 3DS Output Format & cia3ds-android NDK Decryptor Card
        if (state.selectedConverterId == "cia_to_cci" && shownCaps.any { it.id == "cia_to_cci" }) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("3DS Output Format & Decryption Bridge", style = MaterialTheme.typography.titleMedium)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutputFormat3ds.entries.forEach { fmt ->
                            FilterChip(
                                selected = state.selectedOutputFormat3ds == fmt,
                                onClick = { onSelectOutputFormat3ds(fmt) },
                                label = { Text(fmt.label) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val statusText = when {
                            state.hasUserAesKeys && state.hasUserSeedDb ->
                                "Built-in 3DS Decryptor: Ready (${state.aesKeyCount} keys + ${state.seedCount} seeds)"
                            state.hasUserAesKeys ->
                                "Built-in 3DS Decryptor: Ready (${state.aesKeyCount} keys; add seeddb.bin for 9.6+ seed titles)"
                            else ->
                                "Built-in 3DS Decryptor: Load aes_keys.txt for encrypted CIAs (decrypted CIAs work without keys)"
                        }
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (state.hasUserAesKeys) EmeraldSuccess else AmberWarning,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    OutlinedButton(
                        onClick = { aesKeysPicker.launch(arrayOf("text/plain", "*/*")) },
                        enabled = !state.isBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Key, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (state.hasUserAesKeys) {
                                "Replace User aes_keys.txt (${state.aesKeyCount} keys loaded)"
                            } else {
                                "Load User aes_keys.txt (For Encrypted CIAs)"
                            }
                        )
                    }

                    OutlinedButton(
                        onClick = { seedDbPicker.launch(arrayOf("*/*")) },
                        enabled = !state.isBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Key, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (state.hasUserSeedDb) {
                                "Replace User seeddb.bin (${state.seedCount} seeds loaded)"
                            } else {
                                "Load User seeddb.bin (For 9.6+ Seed Titles)"
                            }
                        )
                    }
                }
            }
        }

        val activeCap = state.capabilities.find { it.id == state.selectedConverterId }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { inputPicker.launch(arrayOf("*/*")) },
                enabled = !state.isBusy && (activeCap?.isAvailable == true),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Single File")
            }

            FilledTonalButton(
                onClick = { zipPicker.launch(arrayOf("application/zip", "*/*")) },
                enabled = !state.isBusy && (activeCap?.isAvailable == true),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.FolderZip, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Batch .zip")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Batch: pick the .zip, then the folder to save results in. Put each result in its own subfolder:",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Switch(
                checked = state.batchGroupedSubfolder,
                onCheckedChange = onSetBatchGrouped
            )
        }

        if (state.pendingOutputFile != null && state.pendingOutputSuggestedName != null) {
            FilledTonalButton(
                onClick = { outputCreator.launch(state.pendingOutputSuggestedName) },
                enabled = !state.isBusy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Download, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Save ${state.pendingOutputSuggestedName} to Device")
            }
        }

        if (activeCap?.isAvailable == false) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Build, contentDescription = null, tint = AmberWarning, modifier = Modifier.size(18.dp))
                Text(
                    "${activeCap.name} isn't included in this version of RomBench yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AmberWarning
                )
            }
        }

        // Collapsible Live Log Panel (inspired by cia3ds-android LogPanel)
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.Terminal, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("Live Log (${logLines.size})", style = MaterialTheme.typography.titleMedium)
                    }
                    Row {
                        if (logLines.isNotEmpty()) {
                            TextButton(onClick = onClearLogs) { Text("Clear") }
                        }
                        TextButton(onClick = { showLogs = !showLogs }) {
                            Text(if (showLogs) "Hide" else "Show")
                        }
                    }
                }
                if (showLogs) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                    if (logLines.isEmpty()) {
                        Text(
                            "No log entries yet.",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        logLines.takeLast(25).forEach { line ->
                            Text(
                                line,
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
