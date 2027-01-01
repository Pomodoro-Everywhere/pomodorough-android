package me.egigoka.pomodorough.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import me.egigoka.pomodorough.data.TimerPhase
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sqrt

// The dial's own coordinate system from core DIAL.md: a 100-unit square
// whose disc has its centre at 50, 50 and a radius of 50.
internal const val DialUnits = 100f
internal const val DialDiscCenter = 50f
internal const val DialDiscRadius = 50f

// Lower dark mountain silhouette band (in dial units) that hosts the active task title.
internal const val DialTaskBandCenterFraction = 0.835f
internal const val DialTaskBandBottomFraction = 0.868f
private const val DialTaskChordClearanceUnits = 2f

internal val DialTaskTextColor = DialSpec.brandPorcelain

internal fun dialTaskBandChordFraction(bottomFraction: Float = DialTaskBandBottomFraction): Float {
    val innerRadius = DialSpec.ticksOuterRadius - DialSpec.ticksMajorLength - DialSpec.ticksWidth / 2f
    val dy = (bottomFraction * DialUnits - DialDiscCenter).coerceAtLeast(0f)
    val halfChord = sqrt((innerRadius * innerRadius - dy * dy).coerceAtLeast(0f))
    return ((halfChord * 2f - DialTaskChordClearanceUnits).coerceAtLeast(0f)) / DialUnits
}

internal val Midnight = DialSpec.brandPlatformDeep
internal val MoonMint = DialSpec.brandMint
internal val SunIvory = DialSpec.lightSunTop

internal const val FlowDuskPhase = "dusk"

internal fun dialTheme(phase: String): DialTheme = when (phase) {
    TimerPhase.ShortBreak -> DialSpec.shortBreak
    TimerPhase.LongBreak -> DialSpec.longBreak
    FlowDuskPhase -> DialSpec.dusk
    else -> DialSpec.focus
}

// A tick whose middle lies over the land, in dial units.
internal fun dialTickOnLand(x: Float, y: Float) =
    y >= DialSpec.ticksLandFromY || (x > DialDiscCenter && y >= DialSpec.ticksEastLandFromY)

internal fun dialTickColor(phase: String, xFraction: Float, yFraction: Float): Color {
    val theme = dialTheme(phase)
    val onLand = dialTickOnLand(xFraction * DialUnits, yFraction * DialUnits)
    return (if (onLand) theme.tickOnLand else theme.tick).copy(alpha = DialSpec.ticksOpacity)
}

internal fun DialTheme.skyBrush(diameter: Float): Brush =
    Brush.verticalGradient(*sky.toTypedArray(), startY = 0f, endY = diameter)

// Clip sky and land to the centerline of the opaque outer ring track so anti-aliased
// backdrop pixels never fringe outside the ring edge on hardware-accelerated canvases.
internal fun dialDisc(diameter: Float) = Path().apply {
    val inset = (DialDiscRadius - DialSpec.ringRadius) * (diameter / DialUnits)
    addOval(Rect(inset, inset, diameter - inset, diameter - inset))
}

private fun dialPolygon(points: List<List<Float>>, unit: Float) = Path().apply {
    moveTo(points.first()[0] * unit, points.first()[1] * unit)
    for (point in points) lineTo(point[0] * unit, point[1] * unit)
    close()
}

internal fun dialPath(segments: List<DialSegment>, unit: Float) = Path().apply {
    for (segment in segments) {
        val p = segment.points.map { it * unit }
        when (segment.verb) {
            'M' -> moveTo(p[0], p[1])
            'L' -> lineTo(p[0], p[1])
            'Q' -> quadraticTo(p[0], p[1], p[2], p[3])
            'C' -> cubicTo(p[0], p[1], p[2], p[3], p[4], p[5])
            'Z' -> close()
            else -> error("Unsupported dial path verb ${segment.verb}")
        }
    }
}

// Cache the landscape with the dial geometry. Only the symbol and arc follow the clock.
// The sky and the land paint separately so the sun and moon pass behind the peaks.
internal class AlpineDial(diameter: Float, phase: String) {
    private val theme = dialTheme(phase)
    private val unit = diameter / DialUnits
    private val sky = theme.skyBrush(diameter)
    private val disc = dialDisc(diameter)
    private val peaks = dialPolygon(DialSpec.landPeaks, unit)
    private val iceField = dialPolygon(DialSpec.landIceField, unit)
    private val summit = dialPolygon(DialSpec.landSummit, unit)
    private val valley = dialPolygon(DialSpec.landValley, unit)
    private val foothills = dialPolygon(DialSpec.landFoothills, unit)

    fun paint(scope: DrawScope, opacity: Float = 1f) {
        paintSky(scope, opacity)
        paintLand(scope, opacity)
    }

    fun paintSky(scope: DrawScope, opacity: Float = 1f) = with(scope) {
        clipPath(disc) { drawRect(sky, alpha = opacity) }
    }

    fun paintLand(scope: DrawScope, opacity: Float = 1f) = with(scope) {
        clipPath(disc) {
            drawPath(peaks, theme.peaks, alpha = opacity)
            drawPath(iceField, theme.snow, alpha = theme.snowOpacity * opacity)
            drawPath(summit, theme.snow, alpha = theme.snowOpacity * opacity)
            drawPath(valley, theme.valley, alpha = opacity)
            drawPath(foothills, theme.foothills, alpha = opacity)
        }
    }
}

// Clouds or stars, then the sun or moon on its orbit.
internal class PhaseSky(diameter: Float, private val phase: String) {
    private val unit = diameter / DialUnits
    private val focus = phase == TimerPhase.Focus
    private val light = dialTheme(phase).light
    private val halo = Brush.radialGradient(
        listOf(light.copy(alpha = DialSpec.lightHaloOpacity), light.copy(alpha = 0f)),
        Offset.Zero, DialSpec.lightHaloRadius * unit,
    )
    private val inside = Path().apply {
        val inset = (DialDiscRadius - DialSpec.ringRadius + DialSpec.ringWidth / 2f) * unit
        addOval(Rect(inset, inset, diameter - inset, diameter - inset))
    }
    private val westCloud = dialPath(DialSpec.cloudsWest, unit)
    private val eastCloud = dialPath(DialSpec.cloudsEast, unit)
    private val radiance = Brush.radialGradient(
        listOf(light, light.copy(alpha = 0f)), Offset.Zero, DialSpec.lightRadianceRadius * unit,
    )
    private val sunRadius = DialSpec.lightSunRadius * unit
    private val sun = Brush.verticalGradient(
        listOf(DialSpec.lightSunTop, DialSpec.lightSunBottom), -sunRadius, sunRadius,
    )
    private val moon = dialPath(DialSpec.lightMoon, unit)

    fun paint(scope: DrawScope, progress: Float, visibility: Float = 1f, setting: Boolean = false) = with(scope) {
        if (visibility <= 0f || phase == FlowDuskPhase) return@with
        val symbol = skyLight(progress, visibility, setting)
        val position = 2f * progress - 1f
        val night = if (focus) 0f else 1f - DialSpec.lightNightFade * position * position
        val glow = if (focus) DialSpec.lightFocusGlowStart + DialSpec.lightFocusGlowGain * progress
            else DialSpec.lightBreakGlowStart + DialSpec.lightBreakGlowGain * night
        clipPath(inside) {
            if (focus) {
                drawPath(westCloud, Color.White, alpha = DialSpec.cloudsWestOpacity * visibility)
                drawPath(eastCloud, Color.White, alpha = DialSpec.cloudsEastOpacity * visibility)
            } else {
                drawStars(night * visibility, symbol.center)
            }
            translate(symbol.center.x * unit, symbol.center.y * unit) {
                drawCircle(radiance, DialSpec.lightRadianceRadius * unit, Offset.Zero, alpha = glow * symbol.opacity)
                drawCircle(halo, DialSpec.lightHaloRadius * unit, Offset.Zero, alpha = symbol.opacity)
                if (focus) drawCircle(sun, sunRadius, Offset.Zero, alpha = symbol.opacity)
                else drawPath(moon, light, alpha = symbol.opacity)
            }
        }
    }

    // Stars near the moon fade so the crescent keeps a clear patch of sky.
    // The clearance distances are shape styling, measured in dial units.
    private fun DrawScope.drawStars(night: Float, center: Offset) {
        for ((x, y, radius) in DialSpec.stars) {
            val distance = hypot(center.x - x, center.y - y)
            val clearance = ((distance - StarClearStart) / StarClearRamp).coerceIn(0f, 1f)
            val brightness = clearance * night.pow(0.5f / radius)
            drawCircle(DialSpec.brandPorcelain, unit * radius, Offset(x, y) * unit, alpha = brightness)
        }
    }

    private companion object {
        const val StarClearStart = 7f
        const val StarClearRamp = 6f
    }
}
