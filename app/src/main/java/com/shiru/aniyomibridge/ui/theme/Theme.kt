package com.shiru.aniyomibridge.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB69DF8),
    onPrimary = Color(0xFF22005D),
    primaryContainer = Color(0xFF3A1D85),
    onPrimaryContainer = Color(0xFFE9DDFF),
    secondary = Color(0xFF8CD3CB),
    onSecondary = Color(0xFF003733),
    surface = Color(0xFF121318),
    surfaceVariant = Color(0xFF1E2028),
    background = Color(0xFF0E0F14),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF6246EA),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE8E0FF),
    onPrimaryContainer = Color(0xFF1D0061),
    secondary = Color(0xFF006A63),
    surface = Color(0xFFFAF9FD),
    surfaceVariant = Color(0xFFEDEBF4),
    background = Color(0xFFF6F5FA),
)

@Composable
fun ShiruBridgeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content,
    )
}
