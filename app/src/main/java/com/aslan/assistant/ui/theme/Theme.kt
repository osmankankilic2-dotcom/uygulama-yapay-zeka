package com.aslan.assistant.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF144552),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD0ECF4),
    onPrimaryContainer = Color(0xFF06252E),
    secondary = Color(0xFFB45309),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFE4C4),
    onSecondaryContainer = Color(0xFF3A1900),
    error = Color(0xFFB91C1C),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF450A0A),
    background = Color(0xFFF8FAFC),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF334155)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8AB4F8),
    onPrimary = Color(0xFF061E45),
    primaryContainer = Color(0xFF1A2946),
    onPrimaryContainer = Color(0xFFDCE8FF),
    secondary = Color(0xFF60A5FA),
    onSecondary = Color(0xFF071E3D),
    secondaryContainer = Color(0xFF1B2332),
    onSecondaryContainer = Color(0xFFE2E8F0),
    error = Color(0xFFFCA5A5),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF4C1111),
    onErrorContainer = Color(0xFFFEE2E2),
    background = Color(0xFF000000),
    onBackground = Color(0xFFF3F4F6),
    surface = Color(0xFF0C0D11),
    onSurface = Color(0xFFF3F4F6),
    surfaceVariant = Color(0xFF171920),
    onSurfaceVariant = Color(0xFFB4BAC6),
    outline = Color(0xFF2D313D),
    outlineVariant = Color(0xFF20232C)
)

@Composable
fun AslanTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}
