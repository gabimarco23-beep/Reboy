package com.reboy.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Identité ReBoy : noir et blanc uniquement. */
object ReBoyColors {
    val Black = Color(0xFF000000)
    val Surface = Color(0xFF0D0D0D)
    val SurfaceHigh = Color(0xFF1A1A1A)
    val Line = Color(0xFF333333)
    val Muted = Color(0xFF9E9E9E)
    val White = Color(0xFFFFFFFF)
}

private val scheme = darkColorScheme(
    primary = ReBoyColors.White,
    onPrimary = ReBoyColors.Black,
    primaryContainer = ReBoyColors.SurfaceHigh,
    onPrimaryContainer = ReBoyColors.White,
    secondary = ReBoyColors.Muted,
    onSecondary = ReBoyColors.Black,
    secondaryContainer = ReBoyColors.SurfaceHigh,
    onSecondaryContainer = ReBoyColors.White,
    tertiary = ReBoyColors.White,
    background = ReBoyColors.Black,
    onBackground = ReBoyColors.White,
    surface = ReBoyColors.Surface,
    onSurface = ReBoyColors.White,
    surfaceVariant = ReBoyColors.SurfaceHigh,
    onSurfaceVariant = ReBoyColors.Muted,
    surfaceContainer = ReBoyColors.Surface,
    surfaceContainerHigh = ReBoyColors.SurfaceHigh,
    surfaceContainerHighest = ReBoyColors.SurfaceHigh,
    outline = ReBoyColors.Line,
    outlineVariant = ReBoyColors.Line,
    error = ReBoyColors.White,
    onError = ReBoyColors.Black,
)

private val base = Typography()
private val typography = Typography(
    displaySmall = base.displaySmall.copy(fontWeight = FontWeight.Black, letterSpacing = 2.sp),
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.Bold),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp),
)

/** Police « pixel » de secours pour les titres courts (monospace en gras). */
val PixelTitle = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black, letterSpacing = 3.sp)

@Composable
fun ReBoyTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography, content = content)
}
