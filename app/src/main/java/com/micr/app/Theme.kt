package com.micr.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Navy950 = Color(0xFF06171F)
val Navy900 = Color(0xFF0A202A)
val Navy800 = Color(0xFF102E3A)
val Navy700 = Color(0xFF173D49)
val Teal400 = Color(0xFF38D6C5)
val Teal300 = Color(0xFF6DE6D9)
val Mist = Color(0xFFE4F3F3)
val Muted = Color(0xFF99B5BA)
val Warning = Color(0xFFFFC56E)

private val MicrColors = darkColorScheme(
    primary = Teal400,
    onPrimary = Navy950,
    primaryContainer = Color(0xFF114C51),
    onPrimaryContainer = Color(0xFFB2FFF6),
    secondary = Color(0xFF83CAD4),
    background = Navy950,
    onBackground = Mist,
    surface = Navy900,
    onSurface = Mist,
    surfaceVariant = Navy800,
    onSurfaceVariant = Color(0xFFBED1D3),
    outline = Color(0xFF42616A),
    error = Color(0xFFFFB4AB),
)

@Composable
fun MicrTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = MicrColors, content = content)
}
