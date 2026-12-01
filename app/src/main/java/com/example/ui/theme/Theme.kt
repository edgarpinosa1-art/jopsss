package com.example.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

enum class ThemeMode(val label: String) {
    DARK("Night"),
    LIGHT("Daylight"),
    SYSTEM("System")
}

private val DarkColorScheme = darkColorScheme(
    primary = AmberGlow,
    onPrimary = OnAmberGlow,
    primaryContainer = AmberGlowContainer,
    onPrimaryContainer = AmberGlow,
    secondary = CyanHiRes,
    onSecondary = OnCyanHiRes,
    secondaryContainer = CyanHiResContainer,
    onSecondaryContainer = CyanHiRes,
    tertiary = CoralLimiter,
    onTertiary = Color.White,
    tertiaryContainer = CoralLimiterContainer,
    onTertiaryContainer = CoralLimiter,
    background = NocturneBackground,
    onBackground = NocturneOnSurface,
    surface = NocturneSurface,
    onSurface = NocturneOnSurface,
    surfaceVariant = NocturneSurfaceContainer,
    onSurfaceVariant = NocturneOnSurfaceVariant,
    surfaceContainerLowest = NocturneBackground,
    surfaceContainerLow = NocturneSurface,
    surfaceContainer = NocturneSurfaceContainer,
    surfaceContainerHigh = NocturneSurfaceContainerHigh,
    outline = NocturneOutline,
    outlineVariant = NocturneOutline.copy(alpha = 0.5f)
)

private val LightColorScheme = lightColorScheme(
    primary = CopperAmber,
    onPrimary = Color.White,
    primaryContainer = CopperAmberContainer,
    onPrimaryContainer = Color(0xFF451A03),
    secondary = DeepTeal,
    onSecondary = Color.White,
    secondaryContainer = DeepTealContainer,
    onSecondaryContainer = Color(0xFF042F2E),
    tertiary = CoralLimiter,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE4E6),
    onTertiaryContainer = Color(0xFF881337),
    background = DaylightBackground,
    onBackground = DaylightOnSurface,
    surface = DaylightSurface,
    onSurface = DaylightOnSurface,
    surfaceVariant = DaylightSurfaceContainer,
    onSurfaceVariant = DaylightOnSurfaceVariant,
    surfaceContainerLowest = DaylightSurface,
    surfaceContainerLow = DaylightBackground,
    surfaceContainer = DaylightSurfaceContainer,
    surfaceContainerHigh = DaylightSurfaceContainerHigh,
    outline = DaylightOutline,
    outlineVariant = DaylightOutline.copy(alpha = 0.6f)
)

val AmpWaveShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun AmpWaveTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val useDarkTheme = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    val colorScheme = if (useDarkTheme) DarkColorScheme else LightColorScheme

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !useDarkTheme
                    isAppearanceLightNavigationBars = !useDarkTheme
                }
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = AmpWaveShapes,
        content = content
    )
}
