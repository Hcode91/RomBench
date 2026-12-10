package com.rombench.app

/** Renders the main screens to app/build/screens so layout changes can be checked without a phone. */

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.rombench.app.ui.home.*
import com.rombench.app.ui.theme.RomBenchTheme
import com.rombench.app.viewmodel.RomBenchUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h2000dp-xxhdpi")
class ShotTest {
    @get:Rule val rule = createComposeRule()
    @Test fun home3ds() = shot(0, "home_3ds")
    @Test fun homePsp() = shot(1, "home_psp")
    private fun shot(sys: Int, name: String) {
        rule.setContent { RomBenchTheme { Surface(color = MaterialTheme.colorScheme.background) {
            HomeScreen(sys, {}, {}, {}, {}) } } }
        rule.onRoot().captureRoboImage("build/screens/$name.png")
    }
    @Test fun tools() { rule.setContent { RomBenchTheme { Surface(color = MaterialTheme.colorScheme.background) { ToolsScreen {} } } }; rule.onRoot().captureRoboImage("build/screens/tools.png") }
    @Test fun settings() { rule.setContent { RomBenchTheme { Surface(color = MaterialTheme.colorScheme.background) { SettingsScreen(RomBenchUiState(), {}, {}, {}) } } }; rule.onRoot().captureRoboImage("build/screens/settings.png") }

    @Test fun modsLibrary() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val vm = com.rombench.app.viewmodel.LibraryViewModel(app)
        val tid = "0004000000055D00"
        val st = com.rombench.app.viewmodel.LibraryUiState(
            kind = com.rombench.app.viewmodel.LibraryKind.MODS_AZAHAR,
            rootUri = android.net.Uri.parse("content://x/tree/mods"), rootName = "mods",
            slots = listOf(
                com.rombench.app.viewmodel.LibrarySlot(com.rombench.core.library.SlotFolders.parse(tid, mapOf(tid to "Translation"))!!, "a"),
                com.rombench.app.viewmodel.LibrarySlot(com.rombench.core.library.SlotFolders.parse("$tid.HD_Pack.disabled")!!, "b")
            ),
            message = "Turned on Translation for $tid"
        )
        rule.setContent { RomBenchTheme { Surface(color = MaterialTheme.colorScheme.background) {
            Column(Modifier.padding(16.dp)) { com.rombench.app.ui.screens.LibraryCard("LayeredFS Mod Manager", "Install and switch mods in your emulator's mods folder.", st, vm, tid) }
        } } }
        rule.onRoot().captureRoboImage("build/screens/mods_library.png")
    }

    private fun app() = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()

    private fun tool(name: String, content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent { RomBenchTheme { Surface(color = MaterialTheme.colorScheme.background) { content() } } }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/screens/$name.png")
    }

    @Test fun converterPsp() = tool("converter_psp") {
        com.rombench.app.ui.screens.ConverterScreen(RomBenchUiState(), emptyList(), {}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {},
            filter = filterFor(Systems[1], Systems[1].utilities[0]))
    }

    @Test fun texturesGc() {
        val vm = com.rombench.app.viewmodel.LibraryViewModel(app())
        tool("textures_gc") {
            val lib by vm.textures.collectAsState()
            com.rombench.app.ui.screens.TexturesScreen(RomBenchUiState(), {}, {}, {}, {}, lib, vm, null, {}, {},
                filter = filterFor(Systems[3], Systems[3].utilities[1]))
        }
    }

    @Test fun texturesArchive3ds() {
        val vm = com.rombench.app.viewmodel.LibraryViewModel(app())
        tool("textures_3ds_archive") {
            val lib by vm.textures.collectAsState()
            com.rombench.app.ui.screens.TexturesScreen(RomBenchUiState(), {}, {}, {}, {}, lib, vm, null, {}, {},
                filter = filterFor(Systems[0], Systems[0].utilities[4]))
        }
    }

    @Test fun modsSwitch() {
        val vm = com.rombench.app.viewmodel.LibraryViewModel(app())
        tool("mods_switch") {
            val lib by vm.mods.collectAsState()
            com.rombench.app.ui.screens.ModsScreen(RomBenchUiState(), {}, {}, {}, {}, lib, vm, null,
                filter = filterFor(Systems[4], Systems[4].utilities[1]))
        }
    }

    @Test fun inspectorIdentity() {
        val icon = IntArray(48 * 48) { i -> (0xFF shl 24) or ((i % 48) * 5 shl 16) or ((i / 48) * 5 shl 8) or 0xC0 }
        val info = com.rombench.core.inspector.RomInfo("Checkpoint.cia", 2_600_000, com.rombench.core.inspector.ConsolePlatform.NINTENDO_3DS,
            com.rombench.core.inspector.RomFormat.CIA, titleId = "000400000BCFFF00", isEncrypted = false)
        val st = RomBenchUiState(
            inspectedRom = info, inspectedFile = java.io.File("x"),
            gameIdentity = com.rombench.core.inspector.GameIdentity(title = "Checkpoint: save manager", publisher = "Bernardo Giordano, FlagBrew", iconArgb = icon, iconWidth = 48, iconHeight = 48),
            dats = listOf(com.rombench.core.inspector.DumpVerifier.DatInfo(java.io.File("a"), "Nintendo - Nintendo 3DS", 2064)),
            verifyOk = true, verifyMessage = "Verified good dump: Checkpoint (World)\nMatches Nintendo - Nintendo 3DS\nSHA-1 3c1c5228fcb32bca630cc405825c4199f4d2e367"
        )
        tool("inspector_identity") { com.rombench.app.ui.screens.InspectorScreen(st, {}, {}) }
    }

    @Test fun settingsDats() = tool("settings_dats") {
        SettingsScreen(RomBenchUiState(dats = listOf(com.rombench.core.inspector.DumpVerifier.DatInfo(java.io.File("a"), "Nintendo - Nintendo 3DS", 2064),
            com.rombench.core.inspector.DumpVerifier.DatInfo(java.io.File("b"), "Sony - PlayStation Portable", 4185))), {}, {}, {})
    }
}
