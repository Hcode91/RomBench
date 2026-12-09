package com.rombench.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val SlateBackground = Color(0xFF0B0F17)
val SlateSurface = Color(0xFF131A26)
val SlateSurfaceVariant = Color(0xFF1D2738)
val CyanAccent = Color(0xFF38BDF8)
val VioletAccent = Color(0xFF818CF8)
val EmeraldSuccess = Color(0xFF34D399)
val AmberWarning = Color(0xFFFBBF24)
val RoseError = Color(0xFFFB7185)
val TextPrimary = Color(0xFFF1F5F9)
val TextSecondary = Color(0xFF94A3B8)

private val RomBenchDarkColorScheme = darkColorScheme(
    primary = CyanAccent,
    onPrimary = Color(0xFF06131F),
    primaryContainer = Color(0xFF0E3A54),
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = VioletAccent,
    onSecondary = Color(0xFF12102E),
    secondaryContainer = Color(0xFF282A5C),
    onSecondaryContainer = Color(0xFFE0E7FF),
    tertiary = EmeraldSuccess,
    background = SlateBackground,
    onBackground = TextPrimary,
    surface = SlateSurface,
    onSurface = TextPrimary,
    surfaceVariant = SlateSurfaceVariant,
    onSurfaceVariant = TextSecondary,
    error = RoseError,
    outline = Color(0xFF2D3B52)
)

private val RomBenchTypography = Typography(
    headlineMedium = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        letterSpacing = (-0.3).sp
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp
    )
)

@Composable
fun RomBenchTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RomBenchDarkColorScheme,
        typography = RomBenchTypography,
        content = content
    )
}
