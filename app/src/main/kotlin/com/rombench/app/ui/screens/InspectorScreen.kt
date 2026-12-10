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
import androidx.compose.material.icons.filled.Verified
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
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
    onNavigateTab: (Int) -> Unit,
    onCheckDump: () -> Unit = {},
    onOpenDatSettings: () -> Unit = {}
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
            IdentityCard(state)
            DumpCheckCard(state, onCheckDump, onOpenDatSettings)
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
                                        else -> onNavigateTab(4)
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

@Composable
private fun IdentityCard(state: RomBenchUiState) {
    val id = state.gameIdentity ?: return
    val rom = state.inspectedRom ?: return
    val icon = remember(id) {
        when {
            id.iconArgb != null -> android.graphics.Bitmap.createBitmap(id.iconArgb!!, id.iconWidth, id.iconHeight, android.graphics.Bitmap.Config.ARGB_8888)
            id.iconPng != null -> android.graphics.BitmapFactory.decodeByteArray(id.iconPng, 0, id.iconPng!!.size)
            else -> null
        }
    }
    val title = id.title ?: state.knownAs.firstOrNull() ?: rom.titleName
    if (title == null && icon == null && id.serial == null && id.note == null) return
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                val wide = icon.width > icon.height * 3 / 2
                androidx.compose.foundation.Image(
                    icon.asImageBitmap(), contentDescription = "Game icon",
                    filterQuality = androidx.compose.ui.graphics.FilterQuality.None,
                    modifier = Modifier.width(if (wide) 144.dp else 72.dp).height(if (wide) 48.dp else 72.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
                Spacer(Modifier.width(14.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title ?: "Unknown title", style = MaterialTheme.typography.titleLarge)
                id.publisher?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                id.serial?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary) }
                val known = state.knownAs.firstOrNull()
                if (known != null && known != title) {
                    Text("DAT name: $known" + if (state.knownAs.size > 1) " (+${state.knownAs.size - 1} other versions)" else "",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                id.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

@Composable
private fun DumpCheckCard(state: RomBenchUiState, onCheckDump: () -> Unit, onOpenDatSettings: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Dump Check", style = MaterialTheme.typography.titleMedium)
            if (state.dats.isEmpty()) {
                Text("Compare this file with the No-Intro / Redump lists of known-good dumps. Add a list for this system first.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = onOpenDatSettings, modifier = Modifier.fillMaxWidth()) { Text("Add dump lists in Settings") }
            } else {
                Text("Checks the file against ${state.dats.size} dump list(s). Big files take a little while.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = onCheckDump, enabled = !state.isBusy && state.inspectedFile != null, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Verified, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Check Dump")
                }
            }
            state.verifyMessage?.let { msg ->
                val color = when (state.verifyOk) { true -> EmeraldSuccess; false -> MaterialTheme.colorScheme.error; null -> AmberWarning }
                Text(msg, style = MaterialTheme.typography.bodySmall, color = color)
            }
        }
    }
}
