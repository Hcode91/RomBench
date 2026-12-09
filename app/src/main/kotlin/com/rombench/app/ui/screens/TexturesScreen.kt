package com.rombench.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.rombench.app.viewmodel.RomBenchUiState
import com.rombench.core.inspector.RomInspector
import com.rombench.core.textures.EmulatorTextureProfile

@Composable
fun TexturesScreen(
    state: RomBenchUiState,
    onLoadRomFs: (Uri) -> Unit,
    onExtractRomFsToTree: (Uri) -> Unit,
    onRepackRomFsFromTree: (Uri?) -> Unit,
    onExportOutput: (Uri) -> Unit,
    onSelectProfile: (EmulatorTextureProfile) -> Unit,
    onImportTexturePackZip: (Uri, String) -> Unit,
    onConvertExtractedAssets: () -> Unit = {},
    onConvertAssetsInTree: (Uri) -> Unit = {}
) {
    var titleIdInput by remember { mutableStateOf(state.layeredFsTitleId) }

    val romFsPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onLoadRomFs(uri)
    }

    val extractFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) onExtractRomFsToTree(uri)
    }

    val repackFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) onRepackRomFsFromTree(uri)
    }

    val convertFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) onConvertAssetsInTree(uri)
    }

    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportTexturePackZip(uri, titleIdInput)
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
        Text("Textures & RomFS", style = MaterialTheme.typography.headlineMedium)

        // Section 1: 3DS RomFS Extract & Repack
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("3DS RomFS Extractor & Repacker", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Load a decrypted .cci / .3ds / .cxi or standalone .romfs, extract to any folder on your device to edit files, then repack straight back into a bootable .cci or .romfs.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                state.romFsLocation?.let { loc ->
                    Text(
                        "Source: ${loc.kind.label} • ${loc.sourceFile.name}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                state.extractedRomFsDisplayPath?.let { path ->
                    Text(
                        "Extracted to: $path",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { romFsPicker.launch(arrayOf("*/*")) },
                        enabled = !state.isBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Unarchive, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Load .cci / .romfs")
                    }
                    OutlinedButton(
                        onClick = { extractFolderPicker.launch(null) },
                        enabled = !state.isBusy && state.romFsLocation != null,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Extract to Folder")
                    }
                }

                if (state.romFsLocation != null) {
                    val isCciSource = state.romFsLocation.kind == com.rombench.core.textures.RomFsSourceKind.NCSD_CCI
                    val targetLabel = if (isCciSource) ".cci" else ".romfs"

                    if (state.extractedRomFsTreeUri != null) {
                        FilledTonalButton(
                            onClick = { onRepackRomFsFromTree(null) },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Archive, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Repack Extracted Folder → $targetLabel")
                        }
                    }

                    OutlinedButton(
                        onClick = { repackFolderPicker.launch(null) },
                        enabled = !state.isBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Archive, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Pick Modified Folder → $targetLabel")
                    }
                }

                val pendingExt = state.pendingOutputFile?.extension?.lowercase()
                if (pendingExt == "romfs" || (pendingExt == "cci" && state.pendingOutputSuggestedName?.contains("_repacked") == true)) {
                    OutlinedButton(
                        onClick = { outputCreator.launch(state.pendingOutputSuggestedName ?: "repacked.$pendingExt") },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Save ${state.pendingOutputSuggestedName ?: "Repacked .$pendingExt"}")
                    }
                }

                if (state.romFsEntries.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                    Text(
                        "Archive Entries (${state.romFsEntries.size} files — showing first 12)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    state.romFsEntries.take(12).forEach { entry ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                entry.path,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                RomInspector.formatBytes(entry.dataSize),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Section 2: Game asset converter
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Game Asset Converter", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Turns extracted game files into things you can open: textures → PNG, CWAV sound → WAV, binary XML → XML, sprite atlases → individual sprite PNGs, level/config files → TXT. Output is saved as a new folder; originals are never changed.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (state.extractedRomFsTreeUri != null) {
                    FilledTonalButton(
                        onClick = onConvertExtractedAssets,
                        enabled = !state.isBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Transform, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Convert Extracted RomFS")
                    }
                }
                OutlinedButton(
                    onClick = { convertFolderPicker.launch(null) },
                    enabled = !state.isBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Transform, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Pick Folder to Convert")
                }
                state.convertedAssetsDisplayPath?.let { path ->
                    Text("Saved to: $path", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                }
                state.convertedAssetsSummary?.let { summary ->
                    Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        // Section 3: Multi-Emulator Custom Texture Packs
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Emulator Custom Texture Packs", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Import, validate, and organize HD texture packs for Azahar/Citra, Dolphin, PPSSPP, and PCSX2/DuckStation.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    EmulatorTextureProfile.entries.forEach { profile ->
                        FilterChip(
                            selected = state.selectedTextureProfile == profile,
                            onClick = { onSelectProfile(profile) },
                            label = { Text(profile.displayName) }
                        )
                    }
                }

                Text(
                    "Target path: ${state.selectedTextureProfile.relativePathHint}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )

                OutlinedTextField(
                    value = titleIdInput,
                    onValueChange = { titleIdInput = it },
                    label = { Text("Title / Game ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Button(
                    onClick = { zipPicker.launch(arrayOf("application/zip", "*/*")) },
                    enabled = !state.isBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.FolderZip, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Import Texture Pack (.zip)")
                }

                if (state.texturePacks.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                    state.texturePacks.forEach { pack ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(pack.titleId, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "${pack.textureFileCount} textures • ${RomInspector.formatBytes(pack.totalSizeBytes)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (pack.hasTexturesIni) {
                                AssistChip(onClick = {}, label = { Text("textures.ini") })
                            }
                        }
                    }
                }
            }
        }
    }
}
