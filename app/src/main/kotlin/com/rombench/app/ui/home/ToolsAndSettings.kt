package com.rombench.app.ui.home

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import com.rombench.core.inspector.DumpVerifier
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rombench.app.ui.theme.*
import com.rombench.app.viewmodel.RomBenchUiState

private val toolColors = mapOf(
    ToolId.INSPECT to CardCyan, ToolId.CONVERT to CardBlue, ToolId.ROMFS to CardPurple,
    ToolId.BROWSE to CardGreen, ToolId.MODS to CardTeal
)

@Composable
fun ToolsScreen(onOpenTool: (ToolId) -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("All Tools", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
        Text("Every tool in the app, whatever system you picked on Home.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        ToolId.entries.forEach { t ->
            val c = toolColors[t] ?: VioletBright
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .border(1.5.dp, c.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
                    .background(Color(0xFF12131F))
                    .clickable { onOpenTool(t) }
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(t.icon, contentDescription = null, tint = c, modifier = Modifier.size(30.dp))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.title, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = TextPrimary)
                    Text(t.summary, fontSize = 13.sp, lineHeight = 18.sp, color = TextSecondary)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = TextSecondary)
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    state: RomBenchUiState,
    onImportAesKeys: (Uri) -> Unit,
    onImportSeedDb: (Uri) -> Unit,
    onClearCache: () -> Unit,
    onImportDat: (Uri) -> Unit = {},
    onDownloadDat: (DumpVerifier.DatPreset) -> Unit = {},
    onRemoveDat: (DumpVerifier.DatInfo) -> Unit = {}
) {
    val datPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) onImportDat(it) }
    val ctx = LocalContext.current
    val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"
    val aesPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) onImportAesKeys(it) }
    val seedPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) onImportSeedDb(it) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Settings", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TextPrimary)

        SettingsCard("3DS Decryption Keys", Icons.Default.Key) {
            Text(
                "Only needed to convert encrypted CIA files. Keys stay on your phone; none are built in.",
                style = MaterialTheme.typography.bodyMedium, color = TextSecondary
            )
            StatusLine("aes_keys.txt", if (state.hasUserAesKeys) "${state.aesKeyCount} keys loaded" else "not loaded", state.hasUserAesKeys)
            StatusLine("seeddb.bin", if (state.hasUserSeedDb) "${state.seedCount} seeds loaded" else "not loaded (only for 9.6+ titles)", state.hasUserSeedDb)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { aesPicker.launch(arrayOf("text/plain", "*/*")) }, enabled = !state.isBusy, modifier = Modifier.weight(1f)) {
                    Text(if (state.hasUserAesKeys) "Replace keys" else "Load keys")
                }
                OutlinedButton(onClick = { seedPicker.launch(arrayOf("*/*")) }, enabled = !state.isBusy, modifier = Modifier.weight(1f)) {
                    Text(if (state.hasUserSeedDb) "Replace seeddb" else "Load seeddb")
                }
            }
        }

        SettingsCard("Dump Check Databases", Icons.Default.Verified) {
            Text(
                "Lists of known-good dumps from No-Intro (cartridges, eShop) and Redump (discs). The Inspector uses them to check dumps and to name games. Tap a system to download it (copies kept by libretro), or import your own .dat / .zip.",
                style = MaterialTheme.typography.bodyMedium, color = TextSecondary
            )
            val have = state.dats.map { it.name }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                DumpVerifier.presets.forEach { p ->
                    val datName = p.path.substringAfterLast('/')
                    val got = have.any { it.equals(datName, ignoreCase = true) }
                    FilterChip(selected = got, onClick = { if (!got) onDownloadDat(p) }, enabled = !state.isBusy,
                        label = { Text(p.label) },
                        leadingIcon = if (got) ({ Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }) else null)
                }
            }
            OutlinedButton(onClick = { datPicker.launch(arrayOf("*/*")) }, enabled = !state.isBusy, modifier = Modifier.fillMaxWidth()) {
                Text("Import .dat / .zip")
            }
            state.dats.forEach { d ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(d.name, color = TextPrimary, style = MaterialTheme.typography.bodyMedium)
                        Text("${d.entries} entries", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                    }
                    IconButton(onClick = { onRemoveDat(d) }, enabled = !state.isBusy) {
                        Icon(Icons.Default.Delete, contentDescription = "Remove ${d.name}", tint = TextSecondary)
                    }
                }
            }
        }

        SettingsCard("Storage", Icons.Default.DeleteSweep) {
            Text(
                "Clears temporary copies RomBench makes while working (it can grow after big conversions). Your own files are never touched.",
                style = MaterialTheme.typography.bodyMedium, color = TextSecondary
            )
            OutlinedButton(onClick = onClearCache, enabled = !state.isBusy, modifier = Modifier.fillMaxWidth()) { Text("Clear temporary files") }
        }

        SettingsCard("About", Icons.Default.Info) {
            Text("RomBench $version", color = TextPrimary, fontWeight = FontWeight.SemiBold)
            Text(
                "Extract, convert, unpack and mod game files on your phone. Works on your own dumps; no keys or game data are included.",
                style = MaterialTheme.typography.bodyMedium, color = TextSecondary
            )
        }
    }
}

@Composable
private fun SettingsCard(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .border(1.dp, Color(0xFF2E2B52), RoundedCornerShape(16.dp))
            .background(Color(0xFF12131F))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = VioletBright)
            Spacer(Modifier.width(10.dp))
            Text(title, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = TextPrimary)
        }
        content()
    }
}

@Composable
private fun StatusLine(name: String, status: String, ok: Boolean) {
    Row {
        Text(name, style = MaterialTheme.typography.labelMedium, color = TextPrimary, modifier = Modifier.width(110.dp))
        Text(status, style = MaterialTheme.typography.labelMedium, color = if (ok) EmeraldSuccess else AmberWarning)
    }
}
