package com.akat47.goldensnitch.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import com.akat47.goldensnitch.R
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.unit.sp

/** Colours with trading meaning, on top of the Material scheme. */
@Immutable
data class GsColors(
    val up: Color,
    val upContainer: Color,
    val down: Color,
    val downContainer: Color,
    val gold: Color,
    val goldContainer: Color,
    val info: Color,
    val infoContainer: Color,
    val muted: Color,
    val card: Color,
    val cardBorder: Color,
)

// Cool slate paper, deep navy ink, gold reserved for the score.
private val LightGs = GsColors(
    up = Color(0xFF07875A), upContainer = Color(0xFFE1F4EB),
    down = Color(0xFFD02E46), downContainer = Color(0xFFFCE7EA),
    gold = Color(0xFF9C6A00), goldContainer = Color(0xFFFFE9A8),
    info = Color(0xFF2F63D8), infoContainer = Color(0xFFE5EDFD),
    muted = Color(0xFF5F6B7D),
    card = Color(0xFFFFFFFF), cardBorder = Color(0xFFDCE2EA),
)

private val DarkGs = GsColors(
    up = Color(0xFF2FD08A), upContainer = Color(0xFF0E2E22),
    down = Color(0xFFFF6B7E), downContainer = Color(0xFF3A1720),
    gold = Color(0xFFF5BE2A), goldContainer = Color(0xFF3B2E08),
    info = Color(0xFF82A9FF), infoContainer = Color(0xFF152543),
    muted = Color(0xFF8D98A9),
    card = Color(0xFF141B25), cardBorder = Color(0xFF243041),
)

val LocalGs = staticCompositionLocalOf { LightGs }

/** The score tile's fill: the one loud colour in the app. */
val ScoreGold = Color(0xFFF4B400)
val Ink = Color(0xFF0F1B2D)

private val LightScheme = lightColorScheme(
    primary = Ink,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE5F1),
    onPrimaryContainer = Ink,
    secondary = Color(0xFF5F6B7D),
    secondaryContainer = Color(0xFFE6EBF2),
    onSecondaryContainer = Ink,
    tertiary = Color(0xFF2F63D8),
    background = Color(0xFFEEF1F5),
    onBackground = Ink,
    surface = Color(0xFFEEF1F5),
    onSurface = Ink,
    surfaceVariant = Color(0xFFE6EBF2),
    onSurfaceVariant = Color(0xFF5F6B7D),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF6F8FB),
    surfaceContainerHigh = Color(0xFFF6F8FB),
    surfaceContainerHighest = Color(0xFFE6EBF2),
    outline = Color(0xFFC7CFDA),
    outlineVariant = Color(0xFFDCE2EA),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFE8EDF4),
    onPrimary = Color(0xFF0B1119),
    primaryContainer = Color(0xFF23324A),
    onPrimaryContainer = Color(0xFFE8EDF4),
    secondary = Color(0xFF8D98A9),
    secondaryContainer = Color(0xFF1C2532),
    onSecondaryContainer = Color(0xFFE8EDF4),
    tertiary = Color(0xFF82A9FF),
    background = Color(0xFF0B1119),
    onBackground = Color(0xFFE8EDF4),
    surface = Color(0xFF0B1119),
    onSurface = Color(0xFFE8EDF4),
    surfaceVariant = Color(0xFF1C2532),
    onSurfaceVariant = Color(0xFF8D98A9),
    surfaceContainer = Color(0xFF141B25),
    surfaceContainerLow = Color(0xFF111821),
    surfaceContainerHigh = Color(0xFF19212D),
    surfaceContainerHighest = Color(0xFF1F2936),
    outline = Color(0xFF34404F),
    outlineVariant = Color(0xFF243041),
)

/** IBM Plex Sans: engineered, compact, and its digits are equal width. */
val Plex = FontFamily(
    Font(R.font.plex_regular, FontWeight.Normal),
    Font(R.font.plex_medium, FontWeight.Medium),
    Font(R.font.plex_semibold, FontWeight.SemiBold),
    Font(R.font.plex_bold, FontWeight.Bold),
)

private fun t(size: Int, line: Int, weight: FontWeight, tracking: Double = 0.0) = TextStyle(
    fontFamily = Plex, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = tracking.sp,
)

private val AppTypography = Typography(
    displaySmall = t(32, 38, FontWeight.SemiBold, -0.6),
    headlineMedium = t(28, 34, FontWeight.SemiBold, -0.5),
    headlineSmall = t(24, 30, FontWeight.SemiBold, -0.4),
    titleLarge = t(20, 26, FontWeight.SemiBold, -0.2),
    titleMedium = t(16, 22, FontWeight.SemiBold, -0.1),
    titleSmall = t(14, 20, FontWeight.SemiBold),
    bodyLarge = t(15, 22, FontWeight.Normal),
    bodyMedium = t(14, 20, FontWeight.Normal),
    bodySmall = t(12, 17, FontWeight.Normal),
    labelLarge = t(14, 18, FontWeight.Medium),
    labelMedium = t(12, 16, FontWeight.Medium),
    labelSmall = t(11, 14, FontWeight.Medium, 0.1),
)

/** Plex digits are already equal width; kept so number styles read as such. */
val Numbers = TextStyle(fontFeatureSettings = "tnum")

@Composable
fun GoldenSnitchTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    CompositionLocalProvider(LocalGs provides if (dark) DarkGs else LightGs) {
        MaterialTheme(
            colorScheme = if (dark) DarkScheme else LightScheme,
            typography = AppTypography,
            content = content,
        )
    }
}
