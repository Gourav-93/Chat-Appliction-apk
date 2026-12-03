package com.example.sandesh.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF93C5FD), onPrimary = Color(0xFF102348),
    primaryContainer = Color(0xFF203D68), onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = Color(0xFFCBD5E1), secondaryContainer = Color(0xFF293854),
    tertiary = Color(0xFF93C5FD),
    background = Color(0xFF080E1C), onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF111D31), onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF1B2B43), onSurfaceVariant = Color(0xFFCBD5E1),
    outline = Color(0xFF65758E), outlineVariant = Color(0xFF293854),
    surfaceTint = Color(0xFF93C5FD), error = Color(0xFFFCA5A5)
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF2563EB), onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE), onPrimaryContainer = Color(0xFF1E40AF),
    secondary = Color(0xFF475569), secondaryContainer = Color(0xFFE2E8F0),
    tertiary = Color(0xFF1D4ED8),
    background = Color(0xFFF8FAFC), onBackground = Color(0xFF0F172A),
    surface = Color.White, onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFF1F5F9), onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFF64748B), outlineVariant = Color(0xFFE2E8F0),
    surfaceTint = Color(0xFF2563EB), error = Color(0xFFB91C1C)
)

@Composable
fun SandeshTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // Dynamic color is available on Android 12+
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}