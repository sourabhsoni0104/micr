package com.micr.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Ink = Color(0xFF15161A)
val Paper = Color(0xFFFFFFFF)
val Fog = Color(0xFFE9ECF1)
val Slate = Color(0xFF555B66)
val Marigold = Color(0xFFFFC21A)
val Cobalt = Color(0xFF1D3FD8)
val Signal = Color(0xFFD5281B)

@OptIn(ExperimentalTextApi::class)
private fun face(weight: Int) = Font(
    R.font.bricolage,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val Bricolage = FontFamily(face(400), face(600), face(800))

private fun style(size: Int, line: Int, weight: Int = 400) =
    TextStyle(fontFamily = Bricolage, fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight(weight))

private val MicrType = Typography(
    displaySmall = style(38, 40, 800),
    headlineSmall = style(28, 31, 800),
    titleLarge = style(21, 26, 600),
    bodyLarge = style(17, 24),
    bodyMedium = style(16, 22),
    bodySmall = style(14, 20),
    labelLarge = style(17, 22, 600),
)

@Composable
fun MicrTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(primary = Ink, onPrimary = Paper, background = Paper, onBackground = Ink, surface = Paper, onSurface = Ink, error = Signal),
        typography = MicrType,
        content = content,
    )
}
