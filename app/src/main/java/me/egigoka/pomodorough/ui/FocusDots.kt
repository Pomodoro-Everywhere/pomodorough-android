package me.egigoka.pomodorough.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.LayoutDirection
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private data class FocusCredit(val timerId: String, val count: Int)

@Composable
internal fun rememberFocusFirework(
    state: AppState,
    completed: List<String>,
    motion: Boolean = ValueAnimator.areAnimatorsEnabled(),
): State<Float>? {
    // Arm only while watching a live focus. Its history row can precede or follow
    // the next timer, and a pending row can change ID when the server confirms it.
    var watching by remember(state.taskWorkspace) { mutableStateOf<String?>(null) }
    var celebrated by remember(state.taskWorkspace) { mutableStateOf<FocusCredit?>(null) }
    val timer = state.timer
    val active = timer?.takeIf { state.hasActiveTimer() && it.phase == TimerPhase.Focus }?.id
    val cancelled = timer?.status == TimerStatus.Cancelled || timer?.status == TimerStatus.Superseded
    val earned = watching?.takeIf { it in completed && !(cancelled && it == timer.id) }
        ?.let { FocusCredit(it, completed.size) }
    val latest = earned ?: celebrated
    SideEffect {
        celebrated = latest
        if (earned != null || (cancelled && timer.id == watching)) watching = null
        if (active != null && active != latest?.timerId && active !in completed) watching = active
    }

    // Start at zero in the same frame as the credit. A later snapTo would
    // show a solid dot for one frame before its charge.
    val burst = remember(latest, state.taskWorkspace) {
        if (motion && latest != null) Animatable(0f) else null
    } ?: return null
    LaunchedEffect(burst, motion) {
        if (motion) burst.animateTo(1f, tween(1480, easing = LinearEasing)) else burst.snapTo(1f)
    }
    return burst.asState().takeIf { motion && latest?.count == completed.size && latest.timerId in completed }
}

@Composable
internal fun FocusDots(progress: Int, color: Color, firework: State<Float>?, modifier: Modifier) {
    val textSize = MaterialTheme.typography.labelMedium.fontSize
    val height = with(LocalDensity.current) { textSize.toDp() * 2.5f }
    Canvas(modifier.height(height)) {
        val radius = minOf(size.height / 6f, size.width / 30f)
        if (radius <= 0f) return@Canvas
        val step = radius * if (layoutDirection == LayoutDirection.Ltr) 4.6f else -4.6f
        val time = firework?.value ?: 1f
        // The fourth sends a second, wider crown behind the whole row.
        if (progress == 4 && time > 0.43f && time < 1f) {
            drawSparks(center + Offset(1.5f * step, 0f), radius, (time - 0.43f) / 0.57f, finale = true)
        }
        for (index in 1..4) {
            val point = center + Offset((index - 2.5f) * step, 0f)
            when {
                index == progress && time < 1f -> drawChargingDot(point, radius, color, time)
                index <= progress -> drawCircle(color, radius, point)
                else -> drawCircle(color, radius * 0.86f, point, style = Stroke(radius * 0.28f))
            }
        }
    }
}

private fun DrawScope.drawChargingDot(point: Offset, radius: Float, color: Color, time: Float) {
    val charge = (time / 0.31f).coerceAtMost(1f)
    val pulse = sin(PI * ((time - 0.14f) / 0.4f).coerceIn(0f, 1f)).toFloat()
    val size = radius * (1f + 0.26f * pulse)
    val flight = ((time - 0.29f) / 0.71f).coerceAtLeast(0f)
    if (pulse > 0f) {
        val light = Brush.radialGradient(listOf(Butter, Butter.copy(alpha = 0f)), point, radius * 3.4f)
        drawCircle(light, radius * 3.4f, point, alpha = 0.62f * pulse)
    }
    if (flight > 0f) {
        drawCircle(Butter, radius * (1.3f + 1.8f * flight), point,
            alpha = (1f - flight) * (1f - flight), style = Stroke(radius * 0.13f))
        drawSparks(point, radius, flight)
    }
    drawCircle(color, size, point, alpha = 0.13f + 0.87f * charge)
    drawCircle(color, size * 0.86f, point, style = Stroke(size * 0.28f))
}

private fun DrawScope.drawSparks(point: Offset, radius: Float, flight: Float, finale: Boolean = false) {
    val trail = Path()
    val count = if (finale) 24 else 14
    repeat(count) { index ->
        val time = (flight * 1.22f - (index % 3) * 0.09f).coerceIn(0f, 1f)
        if (time == 0f || time == 1f) return@repeat
        val angle = (index + 0.5) * 2 * PI / count
        val unit = Offset(cos(angle).toFloat(), sin(angle).toFloat())
        val direction = if (finale) Offset(unit.x * 2.55f, unit.y * 1.42f) else unit
        val reach = radius * (if (index % 2 == 0) 2.45f else 1.7f)
        val bend = Offset(-direction.y, direction.x) * (if (index % 2 == 0) 0.55f else -0.35f)
        val start = point + unit * radius
        val velocity = direction * reach * 2f
        val curve = (bend + Offset(0f, 0.56f)) * radius - direction * reach
        val tail = (time - 0.32f).coerceAtLeast(0f)
        val from = start + velocity * tail + curve * tail * tail
        val head = start + velocity * time + curve * time * time
        val control = from + (velocity + curve * 2f * tail) * ((time - tail) * 0.5f)
        trail.rewind()
        trail.moveTo(from.x, from.y)
        trail.quadraticTo(control.x, control.y, head.x, head.y)
        val tint = if (index % 3 == 0 || finale && index % 2 == 0) MoonMint else Butter
        val opacity = (time * 6f).coerceAtMost(1f) * (1f - time * time)
        drawPath(trail, Midnight, alpha = opacity * 0.6f, style = Stroke(radius * 0.36f, cap = StrokeCap.Round))
        drawPath(trail, tint, alpha = opacity, style = Stroke(radius * 0.21f, cap = StrokeCap.Round))
        drawCircle(SunIvory, radius * 0.17f, head, alpha = opacity)
    }
}
