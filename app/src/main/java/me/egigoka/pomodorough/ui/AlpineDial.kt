package me.egigoka.pomodorough.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import me.egigoka.pomodorough.data.TimerPhase
import kotlin.math.hypot
import kotlin.math.pow

internal val Midnight = Color(0xFF0C1B39)

private const val TickAlpha = 0.90f
private const val DarkSkyLuminanceThreshold = 0.16

private val FocusSkyStops = listOf(
    0f to Color(0xFF369FEF),
    0.42f to Color(0xFFA3E2FF),
    0.77f to Color(0xFFFFF5CD),
)

private val FocusSunsetStops = listOf(
    0f to Color(0xFF162554),
    0.18f to Color(0xFF54558B),
    0.31f to Color(0xFFFFADA2),
    0.48f to Color(0xFFFFD4A8),
    0.54f to Color(0x00FFD4A8),
)

internal fun focusVisibility(phase: String, progress: Float): Float =
    if (phase == TimerPhase.Focus) ((0.88f - progress) / 0.16f).coerceIn(0f, 1f) else 1f

internal fun focusSunsetAlpha(phase: String, progress: Float): Float =
    if (phase == TimerPhase.Focus) 1f - focusVisibility(phase, progress) else 0f

internal fun dialTickColor(phase: String, xFraction: Float, yFraction: Float, progress: Float): Color {
    if (phase != TimerPhase.Focus) return Cloud.copy(alpha = TickAlpha)
    val onDarkMountains = yFraction >= 0.65f || (xFraction > 0.5f && yFraction >= 0.62f)
    if (onDarkMountains) return Cloud.copy(alpha = TickAlpha)
    val skyColor = focusSkyColorAt(yFraction, focusSunsetAlpha(phase, progress))
    val base = if (relativeLuminance(skyColor) < DarkSkyLuminanceThreshold) Cloud else Midnight
    return base.copy(alpha = TickAlpha)
}

internal fun focusSkyColorAt(yFraction: Float, sunsetAlpha: Float): Color {
    val day = sampleVerticalGradient(FocusSkyStops, yFraction)
    if (sunsetAlpha <= 0f) return day
    val sunset = sampleVerticalGradient(FocusSunsetStops, yFraction)
    return sunset.copy(alpha = sunset.alpha * sunsetAlpha).compositeOver(day)
}

private fun sampleVerticalGradient(stops: List<Pair<Float, Color>>, fraction: Float): Color {
    if (fraction <= stops.first().first) return stops.first().second
    if (fraction >= stops.last().first) return stops.last().second
    for (index in 0 until stops.lastIndex) {
        val (startPos, startColor) = stops[index]
        val (endPos, endColor) = stops[index + 1]
        if (fraction <= endPos) {
            return lerpSrgb(startColor, endColor, (fraction - startPos) / (endPos - startPos))
        }
    }
    return stops.last().second
}

private fun lerpSrgb(start: Color, end: Color, fraction: Float): Color = Color(
    red = start.red + (end.red - start.red) * fraction,
    green = start.green + (end.green - start.green) * fraction,
    blue = start.blue + (end.blue - start.blue) * fraction,
    alpha = start.alpha + (end.alpha - start.alpha) * fraction,
)

// Cache the landscape with the dial geometry. The sky symbol and arc follow the same clock.
internal class AlpineDial(diameter: Float, private val phase: String) {
    private val unit = diameter / 100f
    private val horizon = when (phase) {
        TimerPhase.ShortBreak -> Color(0xFF198B94)
        TimerPhase.LongBreak -> Color(0xFF674DA6)
        else -> Color(0xFF986680)
    }
    private val focus = phase == TimerPhase.Focus
    private val sky = if (focus) {
        Brush.verticalGradient(*FocusSkyStops.toTypedArray())
    } else {
        Brush.verticalGradient(listOf(Midnight, Color(0xFF142C5C), horizon))
    }
    private val sunset = Brush.verticalGradient(*FocusSunsetStops.toTypedArray())
    private val rim = Path().apply {
        addOval(androidx.compose.ui.geometry.Rect(0f, 0f, diameter, diameter))
    }
    private val distant = ridge(listOf(
        Offset(0f, 67f), Offset(10f, 55f), Offset(18f, 64f), Offset(24f, 61f),
        Offset(37f, 78f), Offset(41f, 77f), Offset(50f, 80f), Offset(61f, 76f),
        Offset(66f, 77f), Offset(76f, 60f), Offset(80f, 62f), Offset(89f, 53f),
        Offset(100f, 68f), Offset(100f, 100f), Offset(0f, 100f),
    ))
    private val ice = ridge(listOf(
        Offset(10f, 55f), Offset(18f, 64f), Offset(12f, 60f), Offset(12f, 62f),
        Offset(9f, 58f), Offset(6f, 60f),
    ))
    private val summit = ridge(listOf(
        Offset(89f, 53f), Offset(94f, 60f), Offset(89f, 56f), Offset(87f, 61f),
        Offset(86f, 59f), Offset(80f, 62f),
    ))
    private val valley = ridge(listOf(
        Offset(0f, 75f), Offset(17f, 62f), Offset(21f, 67f), Offset(25f, 66f),
        Offset(40f, 78f), Offset(54f, 80f), Offset(69f, 73f), Offset(80f, 65f),
        Offset(84f, 67f), Offset(93f, 60f), Offset(100f, 64f), Offset(100f, 100f),
        Offset(0f, 100f),
    ))
    private val foothills = ridge(listOf(
        Offset(0f, 71f), Offset(9f, 66f), Offset(21f, 73f), Offset(25f, 72f),
        Offset(37f, 80f), Offset(49f, 83f), Offset(63f, 79f), Offset(68f, 80f),
        Offset(84f, 70f), Offset(89f, 71f), Offset(100f, 64f), Offset(100f, 100f),
        Offset(0f, 100f),
    ))
    private val snow = if (focus) Color.White.copy(alpha = 0.94f) else phaseLight(phase).copy(alpha = 0.65f)

    private fun ridge(points: List<Offset>) = Path().apply {
        moveTo(points.first().x * unit, points.first().y * unit)
        for (point in points) lineTo(point.x * unit, point.y * unit)
        close()
    }

    fun paint(scope: DrawScope, progress: Float = 0.5f) = with(scope) {
        val sunsetAlpha = focusSunsetAlpha(phase, progress)
        clipPath(rim) {
            drawRect(sky)
            if (sunsetAlpha > 0f) drawRect(sunset, alpha = sunsetAlpha)
            drawPath(distant, if (focus) Color(0xFF6798B7) else Color(0xFF30496A))
            drawPath(ice, snow)
            drawPath(summit, snow)
            drawPath(valley, if (focus) Color(0xFF317786) else Color(0xFF1E3556))
            drawPath(foothills, if (focus) Color(0xFF174562) else Midnight)
        }
    }
}

private fun phaseLight(phase: String) = when (phase) {
    TimerPhase.ShortBreak -> Color(0xFFA8E7D7)
    TimerPhase.LongBreak -> Butter
    else -> Color(0xFFFFF6B0)
}

internal class PhaseSky(diameter: Float, private val phase: String) {
    private val unit = diameter / 100f
    private val light = phaseLight(phase)
    private val phaseCenter = Offset(50f, 18f) * unit
    private val halo = Brush.radialGradient(
        listOf(light.copy(alpha = 0.38f), light.copy(alpha = 0f)), phaseCenter, 13f * unit,
    )
    private val rim = Path().apply {
        val stroke = diameter * 0.023f
        addOval(androidx.compose.ui.geometry.Rect(stroke, stroke, diameter - stroke, diameter - stroke))
    }
    private val westCloud = Path().apply {
        moveTo(7f * unit, 29f * unit)
        quadraticTo(8f * unit, 26f * unit, 13f * unit, 26f * unit)
        cubicTo(14f * unit, 20f * unit, 22f * unit, 20f * unit, 23f * unit, 26f * unit)
        quadraticTo(28f * unit, 25f * unit, 30f * unit, 29f * unit)
        close()
    }
    private val eastCloud = Path().apply {
        moveTo(72f * unit, 33f * unit)
        quadraticTo(74f * unit, 29f * unit, 78f * unit, 30f * unit)
        cubicTo(80f * unit, 22f * unit, 89f * unit, 24f * unit, 90f * unit, 30f * unit)
        quadraticTo(95f * unit, 29f * unit, 97f * unit, 33f * unit)
        close()
    }
    private val radiance = Brush.radialGradient(listOf(light, light.copy(alpha = 0f)), phaseCenter, 30f * unit)
    private val sun = Brush.verticalGradient(listOf(Color(0xFFFFFBD2), Color(0xFFFFB121)), 13f * unit, 23f * unit)
    private val stars = listOf(
        Triple(26f, 20f, 0.43f), Triple(34f, 15f, 0.32f), Triple(38f, 18f, 0.5f), Triple(47f, 12f, 0.27f),
        Triple(59f, 16f, 0.26f), Triple(67f, 21f, 0.5f), Triple(74f, 18f, 0.35f), Triple(55f, 22f, 0.25f),
    )
    private val moon = Path().apply {
        moveTo(51f * unit, 14f * unit)
        cubicTo(44f * unit, 13f * unit, 44f * unit, 23f * unit, 51f * unit, 22f * unit)
        quadraticTo(54f * unit, 21f * unit, 54f * unit, 19f * unit)
        cubicTo(51f * unit, 21f * unit, 48f * unit, 17f * unit, 51f * unit, 14f * unit)
    }

    fun paint(scope: DrawScope, progress: Float) = with(scope) {
        val position = 2f * progress - 1f
        val dx = 16f * position
        val dy = 4f * position * position - 2f
        val focus = phase == TimerPhase.Focus
        val visibility = focusVisibility(phase, progress)
        val night = if (focus) ((progress - 0.88f) / 0.12f).coerceIn(0f, 1f) else 1f - 0.45f * position * position
        val glow = if (focus) 0.28f + 0.32f * progress else 0.22f + 0.14f * night
        clipPath(rim) {
            if (focus) {
                drawPath(westCloud, Color.White, alpha = 0.85f * visibility)
                drawPath(eastCloud, Color.White, alpha = 0.70f * visibility)
            }
            if (night > 0f) drawStars(night, dx, dy)
            translate(unit * dx, unit * dy) {
                drawCircle(radiance, 30f * unit, phaseCenter, alpha = glow * visibility)
                drawCircle(halo, 13f * unit, phaseCenter, alpha = visibility)
                drawSymbol(visibility)
            }
        }
    }

    private fun DrawScope.drawStars(night: Float, dx: Float, dy: Float) {
        for ((x, y, radius) in stars) {
            val distance = hypot(50f + dx - x, 18f + dy - y)
            val clearance = if (phase == TimerPhase.Focus) 1f else ((distance - 7f) / 6f).coerceIn(0f, 1f)
            val brightness = clearance * night.pow(0.5f / radius) * 0.9f
            drawCircle(Cloud, unit * radius, Offset(x, y) * unit, alpha = brightness)
        }
    }

    private fun DrawScope.drawSymbol(visibility: Float) {
        when (phase) {
            TimerPhase.LongBreak -> drawPath(moon, light)
            TimerPhase.ShortBreak -> {
                drawCircle(light, unit * 3.2f, phaseCenter)
                rotate(-20f, phaseCenter) {
                    drawOval(light, Offset(44f, 16.7f) * unit, Size(12f, 2.6f) * unit, style = Stroke(unit * 0.5f))
                }
            }
            else -> drawCircle(sun, unit * 4.6f, phaseCenter, alpha = visibility)
        }
    }
}
