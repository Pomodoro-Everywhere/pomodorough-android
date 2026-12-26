package me.egigoka.pomodorough.ui

import android.app.UiModeManager
import android.content.Context
import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus

/**
 * DESIGN §5: the break sky of the dial spec, painted over the whole screen.
 * [progress] runs from 0 (day) to 1 (night) over the dial's own transition.
 */
internal data class BreakNight(
    val page: Color,
    val surface: Color,
    val text: Color,
    val progress: Float,
    /** Whether the day under this night is the dark theme. */
    val dayDark: Boolean = false,
) {
    /** Content colours switch half way, when the page has turned dark enough to carry them. */
    val dark: Boolean get() = progress >= 0.5f
}

/** Null in daylight. Readers blend toward the night colours by [BreakNight.progress]. */
internal val LocalBreakNight = compositionLocalOf<BreakNight?> { null }

/** A break owns the screen from its start until focus starts or the timer is cleared. */
internal fun breakOwnsScreen(timer: CanonicalTimer?): Boolean =
    timer != null && isBreakPhase(timer.phase) && timer.status in BreakNightStatuses

private val BreakNightStatuses = setOf(TimerStatus.Running, TimerStatus.Paused, TimerStatus.Completed)

/**
 * The tree is wrapped the same way in day and night, so turning to night
 * never recreates the screen below and its scroll and dialog state survive.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BreakNightTheme(timer: CanonicalTimer?, content: @Composable () -> Unit) {
    val highContrast = rememberHighContrast()
    val breakPhase = timer?.phase?.takeIf { breakOwnsScreen(timer) && !highContrast }
    val lastBreak = remember { mutableStateOf(TimerPhase.ShortBreak) }
    SideEffect { if (breakPhase != null) lastBreak.value = breakPhase }
    val progress by animateFloatAsState(
        targetValue = if (breakPhase != null) 1f else 0f,
        animationSpec = tween(SkyDurationMillis, easing = SkyEasing),
        label = "break night",
    )
    val sky = dialTheme(breakPhase ?: lastBreak.value)
    val dayDark = LocalPomodoroughDarkTheme.current
    val night = BreakNight(sky.page, sky.surface, sky.text, progress, dayDark)
        .takeIf { progress > 0f }
    val day = MaterialTheme.colorScheme
    val scheme = night?.let { blendedScheme(day, it) } ?: day
    CompositionLocalProvider(
        LocalBreakNight provides night,
        LocalPomodoroughDarkTheme provides (dayDark || night?.dark == true),
    ) {
        BreakNightSystemBarIcons(active = night?.dark == true)
        MaterialExpressiveTheme(colorScheme = scheme, content = content)
    }
}

/** Surfaces blend smoothly; content colours come from whichever side is past half way. */
internal fun blendedScheme(day: ColorScheme, night: BreakNight): ColorScheme {
    val target = nightScheme(night)
    val base = if (night.dark) target else day
    val p = night.progress
    return base.copy(
        background = lerp(day.background, target.background, p),
        surface = lerp(day.surface, target.surface, p),
        surfaceVariant = lerp(day.surfaceVariant, target.surfaceVariant, p),
        surfaceContainerLowest = lerp(day.surfaceContainerLowest, target.surfaceContainerLowest, p),
        surfaceContainerLow = lerp(day.surfaceContainerLow, target.surfaceContainerLow, p),
        surfaceContainer = lerp(day.surfaceContainer, target.surfaceContainer, p),
        surfaceContainerHigh = lerp(day.surfaceContainerHigh, target.surfaceContainerHigh, p),
        surfaceContainerHighest = lerp(day.surfaceContainerHighest, target.surfaceContainerHighest, p),
    )
}

/** The dark scheme with its navy surfaces replaced by the break sky. */
internal fun nightScheme(night: BreakNight): ColorScheme = DarkColors.copy(
    background = night.page,
    onBackground = night.text,
    surface = night.page,
    onSurface = night.text,
    surfaceVariant = lerp(night.surface, night.text, NightRaisedStep * 2),
    onSurfaceVariant = night.text,
    surfaceContainerLowest = night.page,
    surfaceContainerLow = lerp(night.page, night.surface, 0.5f),
    surfaceContainer = night.surface,
    surfaceContainerHigh = lerp(night.surface, night.text, NightRaisedStep),
    surfaceContainerHighest = lerp(night.surface, night.text, NightRaisedStep * 2),
)

private const val NightRaisedStep = 0.06f

/** Android 14 reports the system contrast level; high contrast keeps the day colours. */
@Composable
private fun rememberHighContrast(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager }
        ?: return false
    val level = remember(manager) { mutableFloatStateOf(manager.contrast) }
    DisposableEffect(manager) {
        val listener = UiModeManager.ContrastChangeListener { level.value = it }
        manager.addContrastChangeListener(context.mainExecutor, listener)
        onDispose { manager.removeContrastChangeListener(listener) }
    }
    return level.value >= HighContrastLevel
}

private const val HighContrastLevel = 0.5f
