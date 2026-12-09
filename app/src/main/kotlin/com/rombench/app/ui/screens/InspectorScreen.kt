package com.rombench.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rombench.app.ui.theme.AmberWarning
import com.rombench.app.ui.theme.EmeraldSuccess
import com.rombench.app.viewmodel.RomBenchUiState
import com.rombench.core.inspector.RomInspector

@Composable
fun InspectorScreen(
    state: RomBenchUiState,
    onInspectUri: (Uri) -> Unit,
    onNavigateTab: (Int) -> Unit
) {
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onInspectUri(uri)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("ROM Inspector", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Inspect 3DS (.cia, .cci, .3ds, .cxi), GameCube/Wii (.iso, .rvz), PS1/PS2/PSP (.iso, .cso, .chd), and Switch (.nsp, .xci) headers.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Button(
            onClick = { filePicker.launch(arrayOf("*/*")) },
            enabled = !state.isBusy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.FolderOpen, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Pick ROM / Archive to Inspect")
        }

        val rom = state.inspectedRom
        if (rom == null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Default.Memory,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text("No file inspected yet", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Tap the button above to analyze any ROM header. RomBench detects console platform, Title ID, encryption status, and recommended conversion or modding actions.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        AssistChip(
                            onClick = {},
                            label = { Text(rom.platform.displayName) }
                        )
                        Text(
                            RomInspector.formatBytes(rom.fileSizeBytes),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Text(rom.fileName, style = MaterialTheme.typography.titleLarge)
                    Text(
                        rom.format.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                    rom.titleId?.let { InfoRow("Title / Game ID", it) }
                    rom.titleName?.let { InfoRow("Title Name", it) }
                    rom.productCode?.let { InfoRow("Product Code", it) }
                    rom.isEncrypted?.let { encrypted ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                Icons.Default.Shield,
                                contentDescription = null,
                                tint = if (encrypted) AmberWarning else EmeraldSuccess,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = if (encrypted) "Encrypted (requires decryption keys)" else "Decrypted (emulator-ready)",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (encrypted) AmberWarning else EmeraldSuccess,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    rom.details.forEach { (k, v) ->
                        InfoRow(k, v)
                    }

                    if (rom.recommendedActions.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                        Text("Quick Actions", style = MaterialTheme.typography.titleMedium)
                        rom.recommendedActions.forEach { action ->
                            OutlinedButton(
                                onClick = {
                                    when {
                                        action.contains("Convert", true) ||
                                            action.contains("Trim", true) ||
                                            action.contains("Compress", true) ||
                                            action.contains("Decompress", true) -> onNavigateTab(1)
                                        action.contains("Texture", true) ||
                                            action.contains("RomFS", true) -> onNavigateTab(2)
                                        else -> onNavigateTab(3)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(action)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            value,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
