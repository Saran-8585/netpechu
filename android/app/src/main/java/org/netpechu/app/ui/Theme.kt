package org.netpechu.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Tokens from the design's Foundations page. Status colours live outside Material's scheme. */
@Immutable
data class NetpechuColors(
    val bubbleMine: Color,
    val verified: Color,
    val warning: Color,
)

private val Light = lightColorScheme(
    background = Color(0xFFF7F8FA),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFEEF0F4),
    outline = Color(0xFFE1E4EA),
    onBackground = Color(0xFF171A21),
    onSurface = Color(0xFF171A21),
    onSurfaceVariant = Color(0xFF5B6170),
    primary = Color(0xFF46598A),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE6EAF3),
    error = Color(0xFFB3261E),
)

private val Dark = darkColorScheme(
    background = Color(0xFF0F1116),
    surface = Color(0xFF171A21),
    surfaceVariant = Color(0xFF22262F),
    outline = Color(0xFF2C313C),
    onBackground = Color(0xFFE8EAEF),
    onSurface = Color(0xFFE8EAEF),
    onSurfaceVariant = Color(0xFFA0A6B4),
    primary = Color(0xFF8DA0D4),
    onPrimary = Color(0xFF0F1116),
    primaryContainer = Color(0xFF273352),
    error = Color(0xFFF08A80),
)

private val LightExtra = NetpechuColors(Color(0xFF46598A), Color(0xFF1F7A4D), Color(0xFF9A5B00))
private val DarkExtra = NetpechuColors(Color(0xFF3A4C7A), Color(0xFF5FC28E), Color(0xFFE8AE55))

val LocalNetpechuColors = staticCompositionLocalOf { LightExtra }

// shortcut: system sans (Roboto + the phone's Noto Sans Tamil fallback); bundle Noto Sans if the look must match exactly.
private val Type = Typography(
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun NetpechuTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    androidx.compose.runtime.CompositionLocalProvider(LocalNetpechuColors provides if (dark) DarkExtra else LightExtra) {
        MaterialTheme(colorScheme = if (dark) Dark else Light, typography = Type, content = content)
    }
}
