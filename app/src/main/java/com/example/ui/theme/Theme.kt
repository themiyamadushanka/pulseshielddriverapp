package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val PulseShieldLightColorScheme = lightColorScheme(
    primary = AppleBlue,
    onPrimary = Color.White,
    primaryContainer = AppleBlueSoft,
    onPrimaryContainer = AppleBlue,
    secondary = EmeraldAvailable,
    onSecondary = Color.White,
    secondaryContainer = EmeraldSoft,
    onSecondaryContainer = EmeraldDeep,
    tertiary = CriticalRed,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFEE2E2),
    onTertiaryContainer = CriticalRedDeep,
    background = AppleOffWhite,
    onBackground = InkPrimary,
    surface = AppleSurfaceElevated,
    onSurface = InkPrimary,
    surfaceVariant = AppleSurfaceSubtle,
    onSurfaceVariant = InkSecondary,
    outline = DividerHairline,
    error = CriticalRed,
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = CriticalRedDeep
)

private val PulseShieldShapes = Shapes(
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun PulseShieldTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = PulseShieldLightColorScheme,
        typography = PulseShieldTypography,
        shapes = PulseShieldShapes,
        content = content
    )
}
