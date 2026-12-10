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
import com.rombench.app.ui.home.Section
import com.rombench.app.ui.home.ToolFilter
import com.rombench.app.viewmodel.LibraryKind
import com.rombench.app.viewmodel.LibraryUiState
import com.rombench.app.viewmodel.LibraryViewModel

@Composable
fun ModsScreen(
    state: RomBenchUiState,
    onPickBaseRom: (Uri) -> Unit,
    onPickPatchFile: (Uri) -> Unit,
    onApplyPatch: () -> Unit,
    onExportOutput: (Uri) -> Unit,
    libraryState: LibraryUiState,
    libraryVm: LibraryViewModel,
    prefillTitleId: String?,
    filter: ToolFilter = ToolFilter.ALL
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

        // Section 1: IPS & BPS Patcher
        if (filter.shows(Section.PATCHER)) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("ROM Patcher (IPS / BPS / xdelta)", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Apply .ips, .bps and .xdelta patches. BPS and xdelta patches check that you picked the right base file.",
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
        }

        if (filter.shows(Section.LAYEREDFS)) {
            LibraryCard(
                title = "LayeredFS Mod Manager",
                intro = "Install and switch 3DS / Switch mods right inside your emulator's mods folder. Turning a mod off renames its folder so the emulator skips it; nothing is deleted.",
                state = libraryState,
                vm = libraryVm,
                prefillId = prefillTitleId,
                kinds = filter.libraryKinds(LibraryKind.Group.MODS)
            )
        }
    }
}
