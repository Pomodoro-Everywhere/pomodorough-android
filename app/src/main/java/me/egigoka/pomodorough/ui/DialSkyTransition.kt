package me.egigoka.pomodorough.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import me.egigoka.pomodorough.data.TimerPhase
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

internal data class SkyPosition(
    val phase: String,
    val status: String,
    val progress: State<Float>,
    val tickCount: Int = 1,
) {
    fun orbit() = dialSkyProgress(status, progress.value)
}

internal class DialSkyTransition(
    val day: SkyPosition?,
    val night: SkyPosition?,
    val darkness: State<Float>,
    val settingSun: Boolean,
) {
    val longBreak get() = night?.phase == TimerPhase.LongBreak
}

internal data class SkyLight(val center: Offset, val opacity: Float)

// Use the same 100-unit drawing space as the dial. Keep the light upright
// while its center follows a circle through the timer's current position.
internal fun skyLight(phase: String, progress: Float, visibility: Float, setting: Boolean): SkyLight {
    val position = 2f * progress - 1f
    val dx = 16f * position
    val y = when (phase) {
        TimerPhase.Focus -> 16f - 4f * position + 2f * position * position
        TimerPhase.ShortBreak -> 18f + 4f * position
        else -> 16f + 4f * position * position
    }
    if (visibility >= 1f) return SkyLight(Offset(50f + dx, y), 1f)

    // Overlap the arcs briefly, fading only near the sides of the dial.
    val travel = ((1f - visibility) / 0.62f).coerceAtMost(1f)
    val edge = Math.toRadians(if (setting) 70.0 else -70.0).toFloat()
    val radius = Offset(dx, 50f - y).getDistance()
    val rest = atan2(dx, 50f - y)
    val angle = rest + (edge - rest) * travel
    val center = Offset(50f + radius * sin(angle), 50f - radius * cos(angle))
    val fade = (travel * 2f - 1f).coerceAtLeast(0f)
    return SkyLight(center, 1f - fade * fade * (3f - 2f * fade))
}

internal val SkyEasing = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)
internal const val SkyDurationMillis = 1200

@Composable
internal fun rememberDialSky(
    current: SkyPosition,
    motion: Boolean = ValueAnimator.areAnimatorsEnabled(),
): DialSkyTransition {
    // Keep the old clock's orbit until its symbol has set. The new timer can
    // already be running, with its own independent position and countdown.
    val last = remember { mutableStateOf(current) }
    val focus = current.phase == TimerPhase.Focus
    val outgoing = remember(focus) { last.value }
    SideEffect { last.value = current }
    val target = if (focus) 0f else 1f
    // Switching back mid-transition retraces the current arcs without swapping sides.
    val settingSun = remember(motion) { mutableStateOf(focus) }
    val darkness = if (motion) {
        animateFloatAsState(
            target,
            tween(SkyDurationMillis, easing = SkyEasing),
            label = "Dial twilight",
            finishedListener = { settingSun.value = it == 0f },
        )
    } else {
        rememberUpdatedState(target)
    }
    return DialSkyTransition(
        day = if (focus) current else outgoing.takeIf { it.phase == TimerPhase.Focus },
        night = if (!focus) current else outgoing.takeUnless { it.phase == TimerPhase.Focus },
        darkness = darkness,
        settingSun = settingSun.value,
    )
}
