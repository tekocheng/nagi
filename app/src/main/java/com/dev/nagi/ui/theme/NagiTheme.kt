package com.dev.nagi.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Calm slate-blue accent (contrast verified >= 7.1:1 on buttons, >= 7.8:1 for muted body text).
private val NagiLightColors = lightColorScheme(
    primary = Color(0xFF2B5B84),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD6E6F4),
    onPrimaryContainer = Color(0xFF0E263B),
    secondary = Color(0xFF4B5C6B),
    onSecondary = Color(0xFFFFFFFF),
    background = Color(0xFFF3F5F7),
    onBackground = Color(0xFF12161B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF12161B),
    surfaceVariant = Color(0xFFE6EBF0),
    onSurfaceVariant = Color(0xFF47525E),
    surfaceContainerHigh = Color(0xFFEBEEF2),
    outline = Color(0xFF697685),
    outlineVariant = Color(0xFFCFD6DE),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
)

private val NagiDarkColors = darkColorScheme(
    primary = Color(0xFF80B4E0),
    onPrimary = Color(0xFF0C141C),
    primaryContainer = Color(0xFF1E3B56),
    onPrimaryContainer = Color(0xFFD0E4F5),
    secondary = Color(0xFFACBAC8),
    onSecondary = Color(0xFF141D26),
    background = Color(0xFF0E1115),
    onBackground = Color(0xFFEAF0F6),
    surface = Color(0xFF161B22),
    onSurface = Color(0xFFEAF0F6),
    surfaceVariant = Color(0xFF212832),
    onSurfaceVariant = Color(0xFFA3B0BE),
    surfaceContainerHigh = Color(0xFF1E242D),
    outline = Color(0xFF778594),
    outlineVariant = Color(0xFF2E3642),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF5A1D19),
    onErrorContainer = Color(0xFFF9DEDC),
)

@Composable
fun NagiTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) NagiDarkColors else NagiLightColors,
        content = content,
    )
}
