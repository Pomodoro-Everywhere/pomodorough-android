package me.egigoka.pomodorough.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// The halo glow, the sky and the land. The sky layer above repaints the land
// after the sun or moon, so the dial keeps DIAL.md's order even when the
// layout leaves the sky layer out.
@Composable
internal fun TimerDialBackdrop(sky: DialSkyTransition) {
    Box(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val diameter = size.minDimension
                val day = sky.day?.let { AlpineDial(diameter, it.phase) }
                val night = sky.night?.let { AlpineDial(diameter, it.phase) }
                val twilightSky = twilightSkyBrush(diameter)
                val disc = dialDisc(diameter)
                onDrawBehind {
                    val darkness = sky.darkness.value
                    drawCircle(
                        brush = sky.haloGlow(diameter),
                        radius = diameter * HaloGlowExtent,
                        center = haloGlowCenter(diameter),
                    )
                    if (darkness < 1f) day?.paintSky(this)
                    if (darkness > 0f) night?.paintSky(this, opacity = darkness)
                    val twilight = sky.twilight()
                    if (twilight > 0f) clipPath(disc) { drawRect(twilightSky, alpha = twilight) }
                    if (darkness < 1f) day?.paintLand(this)
                    if (darkness > 0f) night?.paintLand(this, opacity = darkness)
                }
            },
    )
}

@Composable
internal fun TimerDialSky(sky: DialSkyTransition, completionAlertTimerId: String?) {
    val light = completionSunrise(completionAlertTimerId)
    Box(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val diameter = size.minDimension
                val disc = dialDisc(diameter)
                val day = sky.day?.let { PhaseSky(diameter, it.phase) to AlpineDial(diameter, it.phase) }
                val night = sky.night?.let { PhaseSky(diameter, it.phase) to AlpineDial(diameter, it.phase) }
                onDrawBehind {
                    val darkness = sky.darkness.value
                    val dayOrbit = sky.day?.orbit()
                    val nightOrbit = sky.night?.orbit()
                    if (darkness < 1f && dayOrbit != null) {
                        day?.first?.paint(this, dayOrbit, 1f - darkness, setting = sky.settingSun)
                    }
                    if (darkness > 0f && nightOrbit != null) {
                        night?.first?.paint(this, nightOrbit, darkness, setting = !sky.settingSun)
                    }
                    if (darkness < 1f) day?.second?.paintLand(this)
                    if (darkness > 0f) night?.second?.paintLand(this, opacity = darkness)
                    if (light.value > 0f) clipPath(disc) { drawCompletionSunrise(light.value) }
                }
            },
    )
}

// A brief warm wash over the valley when a timer completes (shape styling).
private fun DrawScope.drawCompletionSunrise(alpha: Float) = drawRect(
    Brush.radialGradient(
        listOf(DialSpec.brandTicket.copy(alpha = alpha), Color.Transparent),
        center = Offset(size.width / 2, size.height * 0.74f),
        radius = size.height * 0.48f,
    ),
)

@Composable
private fun completionSunrise(alert: String?): Animatable<Float, AnimationVector1D> {
    val light = remember { Animatable(0f) }
    LaunchedEffect(alert) {
        light.snapTo(0f)
        if (alert != null && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            light.animateTo(0.42f, tween(450))
            light.animateTo(0f, tween(900))
        }
    }
    return light
}

// Radial distance from the dial rim to the inner tips of the major ticks,
// from the spec's tick geometry, so labels inside the ring clear the ticks.
internal fun orbitRingClearInset(ringDiameter: Float): Float {
    if (ringDiameter <= 0f) return 0f
    val units = DialDiscRadius - DialSpec.ticksOuterRadius + DialSpec.ticksMajorLength + DialSpec.ticksWidth / 2f
    return ringDiameter * units / DialUnits
}

internal fun orbitRingClearInset(ringDiameter: Dp): Dp = orbitRingClearInset(ringDiameter.value).dp

// Rim, ticks, session progress dots, ring track and ring, in that order, all in spec units.
@Composable
internal fun TimerOrbitCanvas(
    progressState: State<Float>,
    animationLabel: String,
    sky: DialSkyTransition,
    longBreakProgress: Int = 0,
) {
    val animatedProgress = animateFloatAsState(
        targetValue = progressState.value,
        animationSpec = tween(durationMillis = 250, easing = LinearEasing),
        label = animationLabel,
    )
    Box(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val ring = OrbitRingGeometry(size)
                val day = sky.day?.let { buildOrbitTicks(it.tickCount, size) }.orEmpty()
                val night = sky.night?.let { buildOrbitTicks(it.tickCount, size) }.orEmpty()
                onDrawBehind {
                    val time = sky.darkness.value
                    drawCircle(sky.rim(), ring.rimRadius, ring.center, style = Stroke(ring.rimWidth))
                    if (time < 1f) drawOrbitTicks(day, ring.tickWidth, sky, 1f - time)
                    if (time > 0f) drawOrbitTicks(night, ring.tickWidth, sky, time)
                    drawDialProgressDots(ring, longBreakProgress.coerceIn(0, DialSessionDotCount), sky)
                    drawOrbitRing(ring, sky, animatedProgress.value)
                }
            },
    )
}

private class OrbitRingGeometry(size: Size) {
    val unit = size.minDimension / DialUnits
    val center = Offset(size.width / 2, size.height / 2)
    val radius = DialSpec.ringRadius * unit
    val stroke = Stroke(DialSpec.ringWidth * unit, cap = StrokeCap.Round)
    val topLeft = center - Offset(radius, radius)
    val arcSize = Size(radius * 2, radius * 2)
    val tipRadius = DialSpec.ringTipRadius * unit
    val rimWidth = DialSpec.ringRimWidth * unit

    // The rim sits just inside the ring track, where the track cannot hide it.
    val rimRadius = radius - stroke.width / 2 - rimWidth / 2
    val tickWidth = DialSpec.ticksWidth * unit
}

private fun DrawScope.drawOrbitRing(ring: OrbitRingGeometry, sky: DialSkyTransition, progress: Float) {
    drawCircle(sky.track(), ring.radius, ring.center, style = Stroke(ring.stroke.width))
    if (progress <= 0f) return
    drawArc(sky.accent(), -90f, 360f * progress, false, ring.topLeft, ring.arcSize, style = ring.stroke)
    val angle = (360f * progress - 90f) * (PI.toFloat() / 180f)
    drawCircle(
        color = lerp(DialSpec.brandTicket, DialSpec.brandPorcelain, sky.darkness.value),
        radius = ring.tipRadius,
        center = ring.center + Offset(cos(angle) * ring.radius, sin(angle) * ring.radius),
    )
}

private fun DrawScope.drawDialProgressDots(
    ring: OrbitRingGeometry,
    completedInCycle: Int,
    sky: DialSkyTransition,
) {
    val radius = DialSessionDotRadiusUnits * ring.unit
    val spacing = DialSessionDotSpacingUnits * ring.unit
    val centerY = DialSessionDotYUnits * ring.unit
    val filledColor = lerp(DialSpec.brandPorcelain, DialSpec.brandTicket, sky.darkness.value)
    val hollowColor = DialSpec.brandPorcelain.copy(alpha = 0.78f)
    val stroke = Stroke(radius * 0.34f)
    val direction = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) 1f else -1f
    for (index in 1..DialSessionDotCount) {
        val x = ring.center.x + (index - 2.5f) * spacing * direction
        val dotCenter = Offset(x, centerY)
        if (index <= completedInCycle) {
            drawCircle(filledColor, radius, dotCenter)
        } else {
            drawCircle(hollowColor, radius * 0.86f, dotCenter, style = stroke)
        }
    }
}

private const val DialSessionDotCount = 4
private const val DialSessionDotRadiusUnits = 1.35f
private const val DialSessionDotSpacingUnits = 4.8f
internal const val DialSessionDotYUnits = 89.6f

private class OrbitTickLine(val start: Offset, val end: Offset, val onLand: Boolean)

private fun buildOrbitTicks(tickCount: Int, size: Size): List<OrbitTickLine> {
    val total = maxOf(1, tickCount)
    val unit = size.minDimension.coerceAtLeast(1f) / DialUnits
    val center = Offset(size.width / 2, size.height / 2)
    val majorEvery = DialSpec.ticksMajorEvery.toInt()
    val outer = DialSpec.ticksOuterRadius
    return List(total) { index ->
        val angle = index * 2 * PI / total - PI / 2
        val inner = outer - if (index % majorEvery == 0) DialSpec.ticksMajorLength else DialSpec.ticksMinorLength
        val direction = Offset(cos(angle).toFloat(), sin(angle).toFloat())
        val mid = Offset(DialDiscCenter, DialDiscCenter) + direction * ((inner + outer) / 2f)
        val onLand = dialTickOnLand(mid.x, mid.y)
        OrbitTickLine(center + direction * (inner * unit), center + direction * (outer * unit), onLand)
    }
}

private fun DrawScope.drawOrbitTicks(
    ticks: List<OrbitTickLine>,
    strokeWidth: Float,
    sky: DialSkyTransition,
    visibility: Float,
) {
    if (visibility == 0f) return
    val overSky = sky.tickColor(onLand = false)
    val overLand = sky.tickColor(onLand = true)
    for (tick in ticks) {
        drawLine(
            color = if (tick.onLand) overLand else overSky,
            start = tick.start,
            end = tick.end,
            strokeWidth = strokeWidth,
            cap = StrokeCap.Round,
            alpha = visibility,
        )
    }
}
