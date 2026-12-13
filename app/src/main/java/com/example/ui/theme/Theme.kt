package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

private val PhotonLeitzDarkColorScheme = darkColorScheme(
    primary = LeicaRed,
    onPrimary = TextPrimary,
    primaryContainer = LeicaRedDark,
    onPrimaryContainer = TextPrimary,
    secondary = AmberGold,
    onSecondary = ObsidianBlack,
    secondaryContainer = ElevatedSlate,
    onSecondaryContainer = AmberGold,
    tertiary = TelemetryCyan,
    onTertiary = ObsidianBlack,
    background = ObsidianBlack,
    onBackground = TextPrimary,
    surface = MachinedSurface,
    onSurface = TextPrimary,
    surfaceVariant = ElevatedSlate,
    onSurfaceVariant = TextSecondary,
    outline = BorderHairline,
    outlineVariant = BorderActive,
    error = LeicaRed,
    onError = TextPrimary
)

private val PhotonLeitzShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun PhotonLeitzTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PhotonLeitzDarkColorScheme,
        typography = PhotonLeitzTypography,
        shapes = PhotonLeitzShapes,
        content = content
    )
}
