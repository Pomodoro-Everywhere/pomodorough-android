package me.egigoka.pomodorough.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import me.egigoka.pomodorough.data.TimerPhase
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

internal fun DialSkyTransition.track() = lerp(dayTheme.ringTrack, nightTheme.ringTrack, darkness.value)

internal fun DialSkyTransition.accent(): Color {
    val time = darkness.value
    // Pass through warm sunlight so the red-to-mint path never turns muddy.
    return if (time < 0.5f) lerp(dayTheme.ring, DialSpec.brandTicket, time * 2f)
    else lerp(DialSpec.brandTicket, nightTheme.ring, time * 2f - 1f)
}

internal fun DialSkyTransition.rim() = lerp(dayTheme.rim, nightTheme.rim, darkness.value)

internal fun DialSkyTransition.tickColor(onLand: Boolean): Color {
    val day = if (onLand) dayTheme.tickOnLand else dayTheme.tick
    val night = if (onLand) nightTheme.tickOnLand else nightTheme.tick
    return lerp(day, night, darkness.value).copy(alpha = DialSpec.ticksOpacity)
}

// How far the scene is from either rest: 0 by day and by night, 1 halfway.
internal fun DialSkyTransition.twilight() = 1f - abs(2f * darkness.value - 1f)

internal fun twilightSkyBrush(diameter: Float): Brush =
    Brush.verticalGradient(*DialSpec.transitionTwilightSky.toTypedArray(), startY = 0f, endY = diameter)

// The soft glow just outside the dial in the theme's halo colour. The stops
// and the radius are shape styling relative to the diameter.
internal fun haloGlowCenter(diameter: Float): Offset = Offset(diameter / 2f, diameter * 0.515f)

internal fun DialSkyTransition.haloGlow(diameter: Float): Brush {
    val color = lerp(dayTheme.halo, nightTheme.halo, darkness.value)
    return Brush.radialGradient(
        0f to color.copy(alpha = 0.56f),
        0.83f to color.copy(alpha = 0.56f),
        0.91f to color.copy(alpha = 0.18f),
        1f to color.copy(alpha = 0f),
        center = haloGlowCenter(diameter),
        radius = diameter * HaloGlowRadius,
    )
}

internal const val HaloGlowRadius = 0.59f
internal const val HaloGlowExtent = 0.59f

internal fun dialLabelColor(phase: String) = dialTheme(phase).label

internal fun twilightShadowAlpha(night: Float): Float {
    val clamped = night.coerceIn(0f, 1f)
    if (clamped <= 0f || clamped >= 1f) return 0f
    return DialSpec.transitionShadowOpacity * sin(clamped * PI.toFloat()).pow(DialSpec.transitionShadowPower)
}

internal fun twilightShadowColor(night: Float): Color =
    DialSpec.transitionShadow.copy(alpha = twilightShadowAlpha(night))

private fun softBlurBrush(color: Color, radius: Float, center: Offset) = Brush.radialGradient(
    0f to color,
    0.35f to color.copy(alpha = color.alpha * 0.90f),
    0.60f to color.copy(alpha = color.alpha * 0.58f),
    0.80f to color.copy(alpha = color.alpha * 0.22f),
    1f to color.copy(alpha = 0f),
    center = center,
    radius = radius,
)

// Ink leans to black or white at twilight so labels stay legible on the
// changing sky, and switches side at the spec's ink switch point.
private fun transitionInk(night: Float, dayInk: Color, nightInk: Color): Color {
    val twilight = 1f - abs(2f * night - 1f)
    return if (night < DialSpec.transitionInkSwitch) lerp(dayInk, Color.Black, twilight)
    else lerp(nightInk, Color.White, twilight)
}

// Steady day and night draw no shadow behind dial labels. During twilight,
// paint a soft per-element blurred cushion and switch ink cleanly at 0.5.
internal fun Modifier.dialHalo(
    phase: String,
    sky: DialSkyTransition?,
    dialSize: Dp,
    dayInk: Color = DialSpec.focus.label,
    nightInk: Color = DialSpec.shortBreak.label,
) = drawWithCache {
    if (size.isEmpty()) return@drawWithCache onDrawBehind {}
    val blur = dialSize.toPx().coerceAtLeast(0f) * DialSpec.transitionShadowBlur / DialUnits
    // The cushion reaches past the blur so its edge has faded out (shape styling).
    val rx = size.width * DialSpec.transitionShadowSpreadX * 0.5f + blur * 1.6f
    val ry = size.height * DialSpec.transitionShadowSpreadY * 0.5f + blur * 1.6f
    val middle = Offset(size.width / 2f, size.height / 2f)
    val contentBounds = Rect(Offset.Zero, size)
    val layer = Paint()
    onDrawWithContent {
        val time = sky?.darkness?.value
        val resting = time == null || time == (if (phase == TimerPhase.Focus) 0f else 1f)
        if (resting) {
            drawContent()
            return@onDrawWithContent
        }
        val alpha = twilightShadowAlpha(time)
        if (alpha > 0.001f) {
            val brush = softBlurBrush(twilightShadowColor(time), ry, middle)
            scale(rx / ry, 1f, pivot = middle) { drawCircle(brush, ry, center = middle) }
        }
        tintLayer(contentBounds, transitionInk(time, dayInk, nightInk), layer) { drawContent() }
    }
}

private inline fun DrawScope.tintLayer(bounds: Rect, tint: Color, paint: Paint, draw: () -> Unit) {
    val canvas = drawContext.canvas
    canvas.saveLayer(bounds, paint)
    draw()
    drawRect(tint, bounds.topLeft, bounds.size, blendMode = BlendMode.SrcIn)
    canvas.restore()
}
