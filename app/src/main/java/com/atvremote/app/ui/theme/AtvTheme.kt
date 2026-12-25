package com.atvremote.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val AtvDarkColorScheme = darkColorScheme(
    primary = AtvColors.Blue,
    onPrimary = AtvColors.TextPrimary,
    primaryContainer = AtvColors.ButtonFill,
    onPrimaryContainer = AtvColors.TextPrimary,
    secondary = AtvColors.Cyan,
    onSecondary = AtvColors.Background,
    secondaryContainer = AtvColors.SurfaceElevated,
    onSecondaryContainer = AtvColors.TextPrimary,
    tertiary = AtvColors.Green,
    onTertiary = AtvColors.Background,
    background = AtvColors.Background,
    onBackground = AtvColors.TextPrimary,
    surface = AtvColors.Surface,
    onSurface = AtvColors.TextPrimary,
    surfaceVariant = AtvColors.SurfaceElevated,
    onSurfaceVariant = AtvColors.TextSecondary,
    surfaceContainerLowest = AtvColors.Background,
    surfaceContainerLow = AtvColors.Surface,
    surfaceContainer = AtvColors.Surface,
    surfaceContainerHigh = AtvColors.SurfaceElevated,
    surfaceContainerHighest = AtvColors.ButtonFill,
    outline = AtvColors.Hairline,
    outlineVariant = AtvColors.TouchpadBorder,
    error = AtvColors.Red,
    onError = AtvColors.TextPrimary,
    scrim = AtvColors.Scrim,
)

@Composable
fun AtvRemoteTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = AtvDarkColorScheme,
        typography = AtvTypography,
        content = content,
    )
}
