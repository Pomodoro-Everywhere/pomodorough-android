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
import me.egigoka.pomodorough.data.TimerPhase

internal data class SkyPosition(val phase: String, val status: String, val progress: State<Float>) {
    fun orbit() = dialSkyProgress(status, progress.value)
}

internal class DialSkyTransition(
    val day: SkyPosition?,
    val night: SkyPosition?,
    val darkness: State<Float>,
) {
    val tickPhase get() = if (darkness.value < 0.4f) TimerPhase.Focus else night?.phase ?: TimerPhase.Focus
}

private val SkyEasing = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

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
    val darkness = if (motion) {
        animateFloatAsState(target, tween(1200, easing = SkyEasing), label = "Dial twilight")
    } else {
        rememberUpdatedState(target)
    }
    return DialSkyTransition(
        day = if (focus) current else outgoing.takeIf { it.phase == TimerPhase.Focus },
        night = if (!focus) current else outgoing.takeUnless { it.phase == TimerPhase.Focus },
        darkness = darkness,
    )
}
