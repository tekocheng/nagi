package com.dev.nagi.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

// Aizome-slate palette (WCAG AA verified >= 8.06:1 buttons, >= 7.98:1 muted copy).
private val NagiLightColors = lightColorScheme(
    primary = Color(0xFF23537D),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD4E4F2),
    onPrimaryContainer = Color(0xFF0E253A),
    secondary = Color(0xFF465B6E),
    onSecondary = Color(0xFFFFFFFF),
    background = Color(0xFFF3F6F9),
    onBackground = Color(0xFF12161B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF12161B),
    surfaceVariant = Color(0xFFE5ECF2),
    onSurfaceVariant = Color(0xFF46525F),
    surfaceContainerHigh = Color(0xFFE9EEF4),
    outline = Color(0xFF667483),
    outlineVariant = Color(0xFFCFD7E0),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
)

private val NagiDarkColors = darkColorScheme(
    primary = Color(0xFF84B8E4),
    onPrimary = Color(0xFF0A141D),
    primaryContainer = Color(0xFF1C3852),
    onPrimaryContainer = Color(0xFFD2E6F7),
    secondary = Color(0xFFA8B9C9),
    onSecondary = Color(0xFF131D27),
    background = Color(0xFF0D1116),
    onBackground = Color(0xFFECF1F6),
    surface = Color(0xFF141A21),
    onSurface = Color(0xFFECF1F6),
    surfaceVariant = Color(0xFF1F2731),
    onSurfaceVariant = Color(0xFFA5B2C0),
    surfaceContainerHigh = Color(0xFF1C232C),
    outline = Color(0xFF758495),
    outlineVariant = Color(0xFF2B3440),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF5A1D19),
    onErrorContainer = Color(0xFFF9DEDC),
)

private val NagiShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
)

@Composable
fun NagiTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> NagiDarkColors
        else -> NagiLightColors
    }
    MaterialTheme(
        colorScheme = colorScheme,
        shapes = NagiShapes,
        content = content,
    )
}
