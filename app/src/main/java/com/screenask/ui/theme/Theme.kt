package com.screenask.ui.theme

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

private val LightColors = lightColorScheme(
    primary = Color(0xFF1A65F6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE7FF),
    onPrimaryContainer = Color(0xFF001C55),
    secondary = Color(0xFF475C85),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE5FA),
    onSecondaryContainer = Color(0xFF142442),
    surface = Color(0xFFFAFBFD),
    onSurface = Color(0xFF171C24),
    surfaceVariant = Color(0xFFE7ECF5),
    onSurfaceVariant = Color(0xFF444B59),
    outlineVariant = Color(0xFFC8D0DE)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8AB4FF),
    onPrimary = Color(0xFF002E7D),
    primaryContainer = Color(0xFF0A43B2),
    onPrimaryContainer = Color(0xFFDCE7FF),
    secondary = Color(0xFFB5C7EC),
    onSecondary = Color(0xFF1E3052),
    secondaryContainer = Color(0xFF33466A),
    onSecondaryContainer = Color(0xFFDCE5FA),
    surface = Color(0xFF161A22),
    onSurface = Color(0xFFE6EAF2),
    surfaceVariant = Color(0xFF232936),
    onSurfaceVariant = Color(0xFFB7C0D1),
    outlineVariant = Color(0xFF384052)
)

@Composable
fun ScreenAskTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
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
        content = content
    )
}
