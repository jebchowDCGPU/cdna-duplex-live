package com.example.omnilive.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val OmniColors = darkColorScheme(
    primary = Sakura, onPrimary = Ink, primaryContainer = PanelLight, onPrimaryContainer = Sakura,
    secondary = Mint, onSecondary = Ink, secondaryContainer = PanelLight, onSecondaryContainer = Mint,
    tertiary = Violet, onTertiary = Ink,
    background = Ink, onBackground = TextPrimary,
    surface = InkSoft, onSurface = TextPrimary,
    surfaceVariant = Panel, onSurfaceVariant = TextSecondary,
    surfaceContainerLow = InkSoft, surfaceContainer = Panel, surfaceContainerHigh = PanelLight,
    outline = OutlineSoft, outlineVariant = OutlineSoft,
    error = Danger, onError = Ink,
)

@Composable
fun OmniLiveTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = OmniColors, typography = OmniTypography,
        shapes = androidx.compose.material3.Shapes(extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)),
        content = content)
}
