@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package me.egigoka.pomodorough.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val PaleSky = Color(0xFFD7EFFF)
val Ink = Color(0xFF111923)
val Violet = Color(0xFF142C5C)
val Butter = Color(0xFFF5D05B)
val Lavender = Color(0xFF8FA8B8)
val Cloud = Color(0xFFE8F0F1)
val Danger = Color(0xFFFF604F)
val DangerAccent = Color(0xFF8F2424)
val DangerText = Color(0xFF681515)

// Railway signage face. Android ships Roboto Condensed as the
// "sans-serif-condensed" system family, so headings get the narrow
// station-board look without bundled font assets. A device without
// the family falls through to the default sans face.
internal val Signage = FontFamily(
    Font(DeviceFontFamilyName("sans-serif-condensed"), weight = FontWeight.Normal),
    Font(DeviceFontFamilyName("sans-serif-condensed"), weight = FontWeight.Bold),
)

internal val LocalPomodoroughDarkTheme = staticCompositionLocalOf { false }

@Composable
internal fun panelSurface(dark: Color = Ink): Color =
    if (LocalPomodoroughDarkTheme.current) dark else PaleSky

@Composable
internal fun panelInk(dark: Color = Color.White): Color =
    if (LocalPomodoroughDarkTheme.current) dark else Violet

private val lightColors = lightColorScheme(
    primary = Violet,
    onPrimary = Cloud,
    primaryContainer = Lavender,
    onPrimaryContainer = Ink,
    secondary = Danger,
    onSecondary = Ink,
    secondaryContainer = Cloud,
    onSecondaryContainer = Ink,
    tertiary = Butter,
    onTertiary = Ink,
    tertiaryContainer = Butter,
    onTertiaryContainer = Ink,
    background = Cloud,
    onBackground = Ink,
    surface = Cloud,
    onSurface = Ink,
    surfaceVariant = Lavender,
    onSurfaceVariant = Ink,
    // AND-12: dialogs, menus and switch tracks paint the surface container roles. Left unset
    // they fall back to the Material baseline purple-greys, so they step from Cloud instead.
    surfaceContainerLowest = Color(0xFFF6FAFA),
    surfaceContainerLow = Color(0xFFEFF5F6),
    surfaceContainer = Cloud,
    surfaceContainerHigh = Color(0xFFDCE7E9),
    surfaceContainerHighest = Color(0xFFD0DEE1),
    outline = Violet,
    outlineVariant = Lavender,
    error = DangerText,
    onError = Cloud,
    errorContainer = Danger,
    onErrorContainer = Ink,
    // Snackbars paint the inverse roles. Left unset they fall back to
    // the Material baseline purple-greys, which are not app colours.
    inverseSurface = Ink,
    inverseOnSurface = Cloud,
    inversePrimary = Butter,
)

private val darkColors = darkColorScheme(
    // Dark primary is a light blue, so content on it is Ink (9.0:1).
    // White on it is 2.0:1.
    primary = Color(0xFF9CB8FF),
    onPrimary = Ink,
    primaryContainer = Color(0xFF243F73),
    onPrimaryContainer = Color.White,
    secondary = Color(0xFFFFB4AA),
    onSecondary = Color.White,
    secondaryContainer = DangerAccent,
    onSecondaryContainer = Color.White,
    tertiary = Butter,
    onTertiary = Color.White,
    // Dark focus cards sit on platform navy, the same station wall
    // the web and Apple clients paint behind the timer.
    tertiaryContainer = Violet,
    onTertiaryContainer = Color.White,
    background = Color(0xFF0D1722),
    onBackground = Color.White,
    surface = Color(0xFF0D1722),
    onSurface = Color.White,
    surfaceVariant = Color(0xFF23313D),
    onSurfaceVariant = Color.White,
    // AND-12: the containers step up from the navy surface to surfaceVariant, so dialogs and
    // menus stay on the app's navy instead of the Material baseline #2B2930.
    surfaceContainerLowest = Color(0xFF09111A),
    surfaceContainerLow = Color(0xFF121E2A),
    surfaceContainer = Color(0xFF162330),
    surfaceContainerHigh = Color(0xFF1C2A37),
    surfaceContainerHighest = Color(0xFF23313D),
    outline = Color(0xFF91A7B5),
    outlineVariant = Color(0xFF41515E),
    error = Color(0xFFFFB4AB),
    onError = Color.White,
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color.White,
    inverseSurface = Cloud,
    inverseOnSurface = Ink,
    inversePrimary = Violet,
)

private val typography = Typography(
    displayLarge = TextStyle(
        fontFamily = Signage,
        fontWeight = FontWeight.Black,
        fontSize = 58.sp,
        lineHeight = 56.sp,
        letterSpacing = (-2.2).sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = Signage,
        fontWeight = FontWeight.Black,
        fontSize = 40.sp,
        lineHeight = 40.sp,
        letterSpacing = (-1.2).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = Signage,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 28.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.5).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = Signage,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 22.sp,
        lineHeight = 26.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 16.sp,
        lineHeight = 23.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 14.sp,
        letterSpacing = 0.2.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 12.sp,
        letterSpacing = 0.8.sp,
    ),
)

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(22.dp),
    large = RoundedCornerShape(30.dp),
    extraLarge = RoundedCornerShape(42.dp),
    largeIncreased = RoundedCornerShape(36.dp),
    extraLargeIncreased = RoundedCornerShape(50.dp),
    extraExtraLarge = RoundedCornerShape(64.dp),
)

@Composable
fun PomodoroughTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalPomodoroughDarkTheme provides darkTheme) {
        CatalogLayoutDirection {
            MaterialExpressiveTheme(
                colorScheme = if (darkTheme) darkColors else lightColors,
                // Styles carry no colour: text takes the content colour of the
                // surface it sits on, so one typography serves both themes.
                typography = typography,
                shapes = shapes,
                content = content,
            )
        }
    }
}

// R56-A07: Material's default disabled filled-button colours use onSurface at
// 12% and 38% alpha, which collapses to Ink on Ink (1.00:1) or Ink on Violet
// (1.10:1) on dark timer hero surfaces in light theme, and 1.38:1 on Lavender
// in dark theme. Opaque theme-matched fills stay distinct from enabled states
// and keep labels above WCAG AA (4.5:1) over every hero surface in both themes.
@Composable
internal fun disabledFilledContainerColor(): Color =
    if (LocalPomodoroughDarkTheme.current) {
        MaterialTheme.colorScheme.outlineVariant
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }

@Composable
internal fun disabledFilledContentColor(): Color {
    val container = disabledFilledContainerColor()
    return MaterialTheme.colorScheme.onSurface
        .copy(alpha = DisabledFilledContentAlpha)
        .compositeOver(container)
}

private const val DisabledFilledContentAlpha = 0.75f
