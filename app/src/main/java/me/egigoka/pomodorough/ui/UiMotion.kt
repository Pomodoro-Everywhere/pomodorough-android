package me.egigoka.pomodorough.ui

import android.animation.ValueAnimator
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer

private const val MotionMillis = 200

// Keep one live control tree so focus, semantics and taps follow the new state immediately.
@Composable
internal fun Modifier.fadeOnChange(value: Any?): Modifier {
    if (!ValueAnimator.areAnimatorsEnabled()) return this
    var previous by remember { mutableStateOf(value) }
    val opacity = remember { Animatable(1f) }
    LaunchedEffect(value) {
        if (previous == value) return@LaunchedEffect
        previous = value
        opacity.snapTo(0.6f)
        opacity.animateTo(1f, tween(MotionMillis))
    }
    return graphicsLayer { alpha = opacity.value }
}

internal fun Modifier.animateResize(): Modifier =
    if (ValueAnimator.areAnimatorsEnabled()) animateContentSize(tween(MotionMillis)) else this

@Composable
internal fun selectionColor(target: Color): Color {
    if (!ValueAnimator.areAnimatorsEnabled()) return target
    return animateColorAsState(target, tween(MotionMillis), label = "selection").value
}
