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
import kotlin.math.roundToInt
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
    val dusk get() = night?.phase == FlowDuskPhase
    val dayTheme: DialTheme get() = DialSpec.focus
    val nightTheme: DialTheme get() = when {
        dusk -> DialSpec.dusk
        longBreak -> DialSpec.longBreak
        else -> DialSpec.shortBreak
    }
}

internal data class SkyLight(val center: Offset, val opacity: Float)

private val OrbitPivot = Offset(DialSpec.orbitCenterX, DialSpec.orbitCenterY)

// Use the same 100-unit drawing space as the dial. Keep the light upright
// while its center follows one orbit through the timer's current position.
internal fun skyLight(progress: Float, visibility: Float, setting: Boolean): SkyLight {
    val position = 2f * progress - 1f
    val rest = Offset(
        DialSpec.orbitCenterX + DialSpec.orbitReachX * position,
        DialSpec.orbitCenterY - DialSpec.orbitTopRise + DialSpec.orbitSideDrop * position * position,
    )
    if (visibility >= 1f) return SkyLight(rest, 1f)

    // Overlap the arcs briefly, fading only near the sides of the dial.
    val travel = ((1f - visibility) / DialSpec.orbitSetShare).coerceAtMost(1f)
    val edge = Math.toRadians((if (setting) 1.0 else -1.0) * DialSpec.orbitSetDegrees).toFloat()
    val arm = rest - OrbitPivot
    val radius = arm.getDistance()
    val restAngle = atan2(arm.x, -arm.y)
    val angle = restAngle + (edge - restAngle) * travel
    val center = OrbitPivot + Offset(radius * sin(angle), -radius * cos(angle))
    val fade = (travel * 2f - 1f).coerceAtLeast(0f)
    return SkyLight(center, 1f - fade * fade * (3f - 2f * fade))
}

internal val SkyEasing = DialSpec.transitionEasing.let { CubicBezierEasing(it[0], it[1], it[2], it[3]) }
internal val SkyDurationMillis = (DialSpec.transitionSeconds * 1000f).roundToInt()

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
