package com.rombench.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rombench.app.ui.screens.BrowseScreen
import com.rombench.app.ui.screens.ConverterScreen
import com.rombench.app.ui.screens.InspectorScreen
import com.rombench.app.ui.screens.ModsScreen
import com.rombench.app.ui.screens.TexturesScreen
import com.rombench.app.ui.theme.RomBenchTheme
import com.rombench.app.ui.theme.EmeraldSuccess
import com.rombench.app.viewmodel.BrowserViewModel
import com.rombench.app.viewmodel.RomBenchViewModel

private data class NavTab(val label: String, val icon: ImageVector)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RomBenchTheme {
                RomBenchApp()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RomBenchApp(
    viewModel: RomBenchViewModel = viewModel(),
    browserViewModel: BrowserViewModel = viewModel()
) {
    val state by viewModel.uiState.collectAsState()
    val logLines by viewModel.logLines.collectAsState()
    var selectedTab by remember { mutableIntStateOf(0) }

    val tabs = listOf(
        NavTab("Inspect", Icons.Default.Search),
        NavTab("Convert", Icons.Default.Build),
        NavTab("Textures", Icons.Default.Image),
        NavTab("Browse", Icons.Default.FolderOpen),
        NavTab("Mods", Icons.Default.Extension)
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("RomBench") },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                tabs.forEachIndexed { index, tab ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (state.isBusy) {
                LinearProgressIndicator(
                    progress = { state.progress },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = state.statusMessage,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }

            state.lastError?.let { err ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            err,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = viewModel::clearBanner) { Text("Dismiss") }
                    }
                }
            }

            state.lastSuccessMessage?.let { msg ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            msg,
                            color = EmeraldSuccess,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = viewModel::clearBanner) { Text("OK") }
                    }
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                when (selectedTab) {
                    0 -> InspectorScreen(
                        state = state,
                        onInspectUri = viewModel::inspectUri,
                        onNavigateTab = { selectedTab = it }
                    )
                    1 -> ConverterScreen(
                        state = state,
                        logLines = logLines,
                        onSelectConverter = viewModel::selectConverter,
                        onSelectOutputFormat3ds = viewModel::selectOutputFormat3ds,
                        onSetBatchGrouped = viewModel::setBatchGroupedSubfolder,
                        onRunConversion = viewModel::runConversion,
                        onRunBatchZip = viewModel::runBatchZipConversion,
                        onImportAesKeys = viewModel::importAesKeys,
                        onImportSeedDb = viewModel::importSeedDb,
                        onExportOutput = viewModel::exportPendingOutput,
                        onClearLogs = viewModel::clearLogs
                    )
                    2 -> TexturesScreen(
                        state = state,
                        onLoadRomFs = viewModel::loadRomFs,
                        onExtractRomFsToTree = viewModel::extractCurrentRomFsToTree,
                        onRepackRomFsFromTree = viewModel::repackRomFsFromTree,
                        onExportOutput = viewModel::exportPendingOutput,
                        onSelectProfile = viewModel::selectTextureProfile,
                        onImportTexturePackZip = viewModel::importTexturePackZip,
                        onConvertExtractedAssets = viewModel::convertExtractedRomFsAssets,
                        onConvertAssetsInTree = viewModel::convertAssetsInTree
                    )
                    3 -> BrowseScreen(browserViewModel)
                    4 -> ModsScreen(
                        state = state,
                        onPickBaseRom = viewModel::setBaseRomForPatch,
                        onPickPatchFile = viewModel::setPatchFile,
                        onApplyPatch = viewModel::applySelectedPatch,
                        onExportOutput = viewModel::exportPendingOutput,
                        onUpdateTitleId = viewModel::updateLayeredFsTitleId,
                        onToggleMod = viewModel::toggleLayeredFsMod
                    )
                }
            }
        }
    }
}
