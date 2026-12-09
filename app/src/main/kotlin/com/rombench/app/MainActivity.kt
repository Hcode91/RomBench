package com.rombench.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Color
import com.rombench.app.ui.home.HomeScreen
import com.rombench.app.ui.home.SettingsScreen
import com.rombench.app.ui.home.ToolId
import com.rombench.app.ui.home.ToolsScreen
import com.rombench.app.ui.theme.VioletBright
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
import com.rombench.app.viewmodel.LibraryViewModel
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
    browserViewModel: BrowserViewModel = viewModel(),
    libraryViewModel: LibraryViewModel = viewModel()
) {
    val modLib by libraryViewModel.mods.collectAsState()
    val texLib by libraryViewModel.textures.collectAsState()
    val state by viewModel.uiState.collectAsState()
    val logLines by viewModel.logLines.collectAsState()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var selectedSystem by rememberSaveable { mutableIntStateOf(0) }
    var openTool by rememberSaveable { mutableStateOf<ToolId?>(null) }

    BackHandler(enabled = openTool != null || selectedTab != 0) {
        if (openTool != null) openTool = null else selectedTab = 0
    }

    val tabs = listOf(
        NavTab("Home", Icons.Default.Home),
        NavTab("Tools", Icons.Default.GridView),
        NavTab("Settings", Icons.Default.Settings)
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            val tool = openTool
            if (tool != null) {
                TopAppBar(
                    title = { Text(tool.title) },
                    navigationIcon = {
                        IconButton(onClick = { openTool = null }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
                )
            }
        },
        bottomBar = {
            NavigationBar(containerColor = Color(0xFF101122)) {
                tabs.forEachIndexed { index, tab ->
                    NavigationBarItem(
                        selected = selectedTab == index && openTool == null,
                        onClick = { selectedTab = index; openTool = null },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = VioletBright,
                            selectedTextColor = VioletBright,
                            indicatorColor = VioletBright.copy(alpha = 0.18f)
                        )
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
                val tool = openTool
                if (tool != null) {
                            when (tool) {
                            ToolId.INSPECT -> InspectorScreen(
                                state = state,
                                onInspectUri = viewModel::inspectUri,
                                onNavigateTab = { n -> openTool = when (n) { 1 -> ToolId.CONVERT; 2 -> ToolId.ROMFS; else -> ToolId.MODS } }
                            )
                            ToolId.CONVERT -> ConverterScreen(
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
                            ToolId.ROMFS -> TexturesScreen(
                                state = state,
                                onLoadRomFs = viewModel::loadRomFs,
                                onExtractRomFsToTree = viewModel::extractCurrentRomFsToTree,
                                onRepackRomFsFromTree = viewModel::repackRomFsFromTree,
                                onExportOutput = viewModel::exportPendingOutput,
                                libraryState = texLib,
                                libraryVm = libraryViewModel,
                                prefillTitleId = state.inspectedRom?.titleId,
                                onConvertExtractedAssets = viewModel::convertExtractedRomFsAssets,
                                onConvertAssetsInTree = viewModel::convertAssetsInTree
                            )
                            ToolId.BROWSE -> BrowseScreen(browserViewModel)
                            ToolId.MODS -> ModsScreen(
                                state = state,
                                onPickBaseRom = viewModel::setBaseRomForPatch,
                                onPickPatchFile = viewModel::setPatchFile,
                                onApplyPatch = viewModel::applySelectedPatch,
                                onExportOutput = viewModel::exportPendingOutput,
                                libraryState = modLib,
                                libraryVm = libraryViewModel,
                                prefillTitleId = state.inspectedRom?.titleId
                            )

                            }
                } else {
                    when (selectedTab) {
                        0 -> HomeScreen(
                            selectedSystem = selectedSystem,
                            onSelectSystem = { selectedSystem = it },
                            onOpenUtility = { u ->
                                u.converterId?.let(viewModel::selectConverter)
                                openTool = u.tool
                            },
                            onOpenTool = { openTool = it },
                            onOpenSettings = { selectedTab = 2 }
                        )
                        1 -> ToolsScreen(onOpenTool = { openTool = it })
                        else -> SettingsScreen(
                            state = state,
                            onImportAesKeys = viewModel::importAesKeys,
                            onImportSeedDb = viewModel::importSeedDb,
                            onClearCache = viewModel::clearTemporaryFiles
                        )
                    }
                }
            }
        }
    }
}
