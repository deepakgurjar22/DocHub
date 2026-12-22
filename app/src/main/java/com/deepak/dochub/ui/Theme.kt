package com.deepak.dochub.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object DocColors {
    val Primary = Color(0xFF3B5BDB)
    val PrimarySoft = Color(0xFFEEF2FF)
    val Background = Color(0xFFF6F7FB)
    val Surface = Color(0xFFFFFFFF)
    val Ink = Color(0xFF18213A)
    val Muted = Color(0xFF64748B)
    val Border = Color(0xFFE2E8F0)

    val Word = Color(0xFF2563EB)
    val Excel = Color(0xFF16A34A)
    val PowerPoint = Color(0xFFEA580C)
    val Pdf = Color(0xFFDC2626)
}

private val LightColors = lightColorScheme(
    primary = DocColors.Primary,
    onPrimary = Color.White,
    primaryContainer = DocColors.PrimarySoft,
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = Color(0xFF475569),
    background = DocColors.Background,
    onBackground = DocColors.Ink,
    surface = DocColors.Surface,
    onSurface = DocColors.Ink,
    surfaceVariant = Color(0xFFF1F5F9),
    onSurfaceVariant = DocColors.Muted,
    outline = DocColors.Border
)

private val AppTypography = Typography(
    headlineLarge = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold, color = DocColors.Ink),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = DocColors.Ink),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = DocColors.Ink),
    bodyMedium = TextStyle(fontSize = 14.sp, color = DocColors.Ink),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, color = DocColors.Muted)
)

@Composable
fun DocHubTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightColors,
        typography = AppTypography,
        content = content
    )
}

fun parseHexColor(hex: String?, fallback: Color = DocColors.Ink): Color {
    return try {
        val clean = hex?.trim()?.removePrefix("#").orEmpty()
        if (clean.length == 6) {
            Color(android.graphics.Color.parseColor("#$clean"))
        } else fallback
    } catch (_: Exception) {
        fallback
    }
}

fun colorToHex(color: Color): String {
    val r = (color.red * 255).toInt().coerceIn(0, 255)
    val g = (color.green * 255).toInt().coerceIn(0, 255)
    val b = (color.blue * 255).toInt().coerceIn(0, 255)
    return String.format("%02X%02X%02X", r, g, b)
}
