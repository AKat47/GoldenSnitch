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

private val LightGs = GsColors(
    up = Color(0xFF0E7C45), upContainer = Color(0xFFE2F4EA),
    down = Color(0xFFC0362F), downContainer = Color(0xFFFBE6E4),
    gold = Color(0xFF9A6B00), goldContainer = Color(0xFFFBEFCB),
    info = Color(0xFF2257B5), infoContainer = Color(0xFFE5EDFB),
    muted = Color(0xFF6B6E76),
    card = Color(0xFFFFFFFF), cardBorder = Color(0xFFE7E4DC),
)

private val DarkGs = GsColors(
    up = Color(0xFF3DD68C), upContainer = Color(0xFF123526),
    down = Color(0xFFFF7A70), downContainer = Color(0xFF3D1A18),
    gold = Color(0xFFF2B632), goldContainer = Color(0xFF3A2D0A),
    info = Color(0xFF8AB4FF), infoContainer = Color(0xFF172742),
    muted = Color(0xFFA2A6AF),
    card = Color(0xFF181B21), cardBorder = Color(0xFF272B33),
)

val LocalGs = staticCompositionLocalOf { LightGs }

private val LightScheme = lightColorScheme(
    primary = Color(0xFF9A6B00),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFBEFCB),
    onPrimaryContainer = Color(0xFF3A2800),
    secondary = Color(0xFF5D5F66),
    secondaryContainer = Color(0xFFEFEDE6),
    onSecondaryContainer = Color(0xFF1B1C1F),
    tertiary = Color(0xFF2257B5),
    background = Color(0xFFF7F6F2),
    onBackground = Color(0xFF1B1C1F),
    surface = Color(0xFFF7F6F2),
    onSurface = Color(0xFF1B1C1F),
    surfaceVariant = Color(0xFFEFEDE6),
    onSurfaceVariant = Color(0xFF5D5F66),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFF1EFE9),
    outline = Color(0xFFD9D5CB),
    outlineVariant = Color(0xFFE7E4DC),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFF2B632),
    onPrimary = Color(0xFF241A00),
    primaryContainer = Color(0xFF3A2D0A),
    onPrimaryContainer = Color(0xFFFBE3A3),
    secondary = Color(0xFFA2A6AF),
    secondaryContainer = Color(0xFF20242C),
    onSecondaryContainer = Color(0xFFECEDEF),
    tertiary = Color(0xFF8AB4FF),
    background = Color(0xFF0F1115),
    onBackground = Color(0xFFECEDEF),
    surface = Color(0xFF0F1115),
    onSurface = Color(0xFFECEDEF),
    surfaceVariant = Color(0xFF20242C),
    onSurfaceVariant = Color(0xFFA2A6AF),
    surfaceContainer = Color(0xFF171A20),
    surfaceContainerHigh = Color(0xFF1E2229),
    outline = Color(0xFF3A3F49),
    outlineVariant = Color(0xFF272B33),
)

private val base = Typography()

/** Slightly larger than Material defaults for legibility on cards. */
private val AppTypography = Typography(
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.Bold, fontSize = 26.sp),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 22.sp),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 17.sp),
    titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
    bodyLarge = base.bodyLarge.copy(fontSize = 16.sp, lineHeight = 23.sp),
    bodyMedium = base.bodyMedium.copy(fontSize = 15.sp, lineHeight = 21.sp),
    bodySmall = base.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
    labelMedium = base.labelMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
    labelSmall = base.labelSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 12.sp, letterSpacing = 0.4.sp),
)

/** Tabular figures so prices line up in columns. */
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
