package com.rombench.app

/** Renders the main screens to app/build/screens so layout changes can be checked without a phone. */

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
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
}
