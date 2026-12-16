package me.egigoka.pomodorough.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import me.egigoka.pomodorough.data.TimerPhase
import kotlin.math.hypot
import kotlin.math.pow

internal val Midnight = Color(0xFF0C1B39)

private const val TickAlpha = 0.90f

internal fun dialTickColor(phase: String, xFraction: Float, yFraction: Float): Color {
    val onMountains = yFraction >= 0.65f || (xFraction > 0.5f && yFraction >= 0.62f)
    val base = if (phase == TimerPhase.Focus && !onMountains) Midnight else Cloud
    return base.copy(alpha = TickAlpha)
}

private fun dialSky(phase: String, dusk: Boolean): Brush = when (phase) {
    TimerPhase.ShortBreak -> Brush.verticalGradient(
        if (dusk) listOf(Midnight, Color(0xFF483461), Color(0xFFAD667B))
        else listOf(Midnight, Color(0xFF164664), Color(0xFF41867D)),
    )
    TimerPhase.LongBreak -> Brush.verticalGradient(
        listOf(Midnight, if (dusk) Color(0xFF543D79) else Color(0xFF142C5C), Color(0xFF674DA6)),
    )
    else -> Brush.verticalGradient(
        0f to if (dusk) Color(0xFFB6B9FF) else Color(0xFF4DAFF9),
        0.42f to if (dusk) Color(0xFFFFCDD4) else Color(0xFFA3E2FF),
        0.77f to Color(0xFFFFF5CD),
    )
}

// Cache the landscape with the dial geometry. Only the symbol and arc follow the clock.
internal class AlpineDial(diameter: Float, phase: String, private val dusk: Boolean) {
    private val unit = diameter / 100f
    private val focus = phase == TimerPhase.Focus
    private val sky = dialSky(phase, dusk)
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

    fun paint(scope: DrawScope, opacity: Float = 1f) = with(scope) {
        clipPath(rim) {
            drawRect(sky, alpha = opacity)
            val peaks = if (dusk) Color(0xFF605186) else if (focus) Color(0xFF6798B7) else Color(0xFF30496A)
            drawPath(distant, peaks, alpha = opacity)
            drawPath(ice, snow, alpha = opacity)
            drawPath(summit, snow, alpha = opacity)
            drawPath(valley, if (focus && !dusk) Color(0xFF317786) else Color(0xFF1E3556), alpha = opacity)
            drawPath(foothills, if (focus && !dusk) Color(0xFF174562) else Midnight, alpha = opacity)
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

    fun paint(scope: DrawScope, progress: Float, visibility: Float = 1f) = with(scope) {
        if (visibility <= 0f) return@with
        // The departing light sets before the next one rises. Clouds and
        // stars linger through twilight, keeping the horizon continuous.
        val lightAlpha = (2f * visibility - 1f).coerceAtLeast(0f)
        val drop = 1f - lightAlpha
        val position = 2f * progress - 1f
        val dx = 16f * position + if (phase == TimerPhase.Focus) 3f * drop else -3f * drop
        val dy = 10f * drop * drop + when (phase) {
            TimerPhase.Focus -> -4f * position + 2f * position * position - 2f
            TimerPhase.ShortBreak -> 4f * position
            else -> 4f * position * position - 2f
        }
        val focus = phase == TimerPhase.Focus
        val night = if (focus) 0f else 1f - 0.45f * position * position
        val glow = if (focus) 0.28f + 0.32f * progress else 0.22f + 0.14f * night
        clipPath(rim) {
            if (focus) {
                drawPath(westCloud, Color.White, alpha = 0.85f * visibility)
                drawPath(eastCloud, Color.White, alpha = 0.70f * visibility)
            } else {
                drawStars(night * visibility, dx, dy)
            }
            translate(unit * dx, unit * dy) {
                drawCircle(radiance, 30f * unit, phaseCenter, alpha = glow * visibility)
                drawCircle(halo, 13f * unit, phaseCenter, alpha = lightAlpha)
                if (focus) drawCircle(sun, unit * 4.6f, phaseCenter, alpha = lightAlpha)
                else drawPath(moon, light, alpha = lightAlpha)
            }
        }
    }

    private fun DrawScope.drawStars(night: Float, dx: Float, dy: Float) {
        for ((x, y, radius) in stars) {
            val distance = hypot(50f + dx - x, 18f + dy - y)
            val clearance = ((distance - 7f) / 6f).coerceIn(0f, 1f)
            val brightness = clearance * night.pow(0.5f / radius) * 0.9f
            drawCircle(Cloud, unit * radius, Offset(x, y) * unit, alpha = brightness)
        }
    }
}
