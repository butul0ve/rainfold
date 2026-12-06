package com.rainfold.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

@Composable
internal fun RainfoldTheme(
    atmosphere: SceneAtmosphere,
    amoled: Boolean,
    content: @Composable () -> Unit,
) {
    val surface = if (amoled) Color.Black else atmosphere.surface
    fun container(depth: Float, gray: Long) =
        if (amoled) Color(gray) else lerp(surface, atmosphere.sky, depth)
    val colors = darkColorScheme(
        primary = atmosphere.accent,
        onPrimary = atmosphere.surface,
        primaryContainer = atmosphere.sky,
        onPrimaryContainer = NightWindowInk,
        secondary = atmosphere.accent,
        onSecondary = atmosphere.surface,
        secondaryContainer = atmosphere.sky,
        onSecondaryContainer = NightWindowInk,
        tertiary = atmosphere.accent,
        onTertiary = atmosphere.surface,
        background = surface,
        onBackground = NightWindowInk,
        surface = surface,
        surfaceTint = atmosphere.accent,
        onSurface = NightWindowInk,
        surfaceVariant = atmosphere.sky,
        onSurfaceVariant = NightWindowQuietInk,
        outline = NightWindowQuietInk.copy(alpha = .64f),
        outlineVariant = NightWindowQuietInk.copy(alpha = .30f),
        surfaceContainerLow = container(.20f, 0xFF080808),
        surfaceContainer = container(.38f, 0xFF101010),
        surfaceContainerHigh = container(.53f, 0xFF181818),
        surfaceContainerHighest = container(.68f, 0xFF202020),
    )
    MaterialTheme(colorScheme = colors, content = content)
}