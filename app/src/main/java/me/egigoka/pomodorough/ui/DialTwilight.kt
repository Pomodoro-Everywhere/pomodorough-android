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

private val TwilightBlue = Color(0xFF234F82)

internal fun DialSkyTransition.track() =
    lerp(Color(0xFF273C5D), if (longBreak) Violet else Color(0xFF174562), darkness.value)

internal fun DialSkyTransition.accent(): Color {
    val time = darkness.value
    val end = if (longBreak) Butter else MoonMint
    // Pass through warm sunlight so the red-to-mint path never turns muddy.
    return if (time < 0.5f) lerp(Danger, Butter, time * 2f) else lerp(Butter, end, time * 2f - 1f)
}

internal fun DialSkyTransition.rimGlow(diameter: Float): Brush {
    val radius = diameter * 0.59f
    val end = if (longBreak) Violet else Color(0xFF164664)
    val time = darkness.value
    val color = if (time < 0.5f) lerp(Color(0xFF4DAFF9), TwilightBlue, time * 2f)
        else lerp(TwilightBlue, end, time * 2f - 1f)
    return Brush.radialGradient(
        0.83f to color.copy(alpha = 0.56f),
        0.91f to color.copy(alpha = 0.18f),
        1f to color.copy(alpha = 0f),
        center = Offset(diameter / 2, diameter * 0.515f),
        radius = radius,
    )
}

// User shadow preset: day alpha 0, night alpha 0, twilight per-element soft blur
// (#3a5a73 @ 0.59, power 4.5, inkSwitch 0.5, blur 5.5%, spread 1.03 x 1.09).
private val DayShadowColor = Color(0x00EEF9FF)
private val TwilightShadowColor = Color(0xFF3A5A73)
private val NightShadowColor = Color(0x000C1B39)
private const val TwilightShadowPeakAlpha = 0.59f
private const val TwilightShadowPower = 4.5
private const val TwilightInkSwitch = 0.5f

internal fun dialBackdrop(phase: String) = if (phase == TimerPhase.Focus) DayShadowColor else NightShadowColor

internal fun dialLabelColor(phase: String) = if (phase == TimerPhase.Focus) Midnight else Cloud

internal fun twilightShadowAlpha(night: Float): Float {
    val clamped = night.coerceIn(0f, 1f)
    if (clamped <= 0f || clamped >= 1f) return 0f
    return (TwilightShadowPeakAlpha * sin(clamped * PI).pow(TwilightShadowPower)).toFloat()
}

internal fun twilightShadowColor(night: Float): Color {
    val clamped = night.coerceIn(0f, 1f)
    val day = DayShadowColor.copy(alpha = 1f)
    val nightRgb = NightShadowColor.copy(alpha = 1f)
    return if (clamped <= 0.5f) lerp(day, TwilightShadowColor, clamped * 2f)
    else lerp(TwilightShadowColor, nightRgb, (clamped - 0.5f) * 2f)
}

private fun softBlurBrush(color: Color, radius: Float, center: Offset) = Brush.radialGradient(
    0f to color,
    0.35f to color.copy(alpha = color.alpha * 0.90f),
    0.60f to color.copy(alpha = color.alpha * 0.58f),
    0.80f to color.copy(alpha = color.alpha * 0.22f),
    1f to color.copy(alpha = 0f),
    center = center,
    radius = radius,
)

private fun transitionInk(night: Float, nightInk: Color): Color {
    val twilight = 1f - abs(2f * night - 1f)
    return if (night < TwilightInkSwitch) lerp(Midnight, Color.Black, twilight)
    else lerp(nightInk, Color.White, twilight)
}

// Steady day and night draw no shadow behind dial labels. During twilight,
// paint a soft per-element blurred cushion and switch ink cleanly at 0.5.
internal fun Modifier.dialHalo(
    phase: String,
    sky: DialSkyTransition?,
    dialSize: Dp,
    nightInk: Color = Cloud,
) = drawWithCache {
    if (size.isEmpty()) return@drawWithCache onDrawBehind {}
    val blur = dialSize.toPx().coerceAtLeast(0f) * 0.055f
    val rx = size.width * 1.03f * 0.5f + blur * 1.6f
    val ry = size.height * 1.09f * 0.5f + blur * 1.6f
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
            val brush = softBlurBrush(twilightShadowColor(time).copy(alpha = alpha), ry, middle)
            scale(rx / ry, 1f, pivot = middle) { drawCircle(brush, ry, center = middle) }
        }
        tintLayer(contentBounds, transitionInk(time, nightInk), layer) { drawContent() }
    }
}

private inline fun DrawScope.tintLayer(bounds: Rect, tint: Color, paint: Paint, draw: () -> Unit) {
    val canvas = drawContext.canvas
    canvas.saveLayer(bounds, paint)
    draw()
    drawRect(tint, bounds.topLeft, bounds.size, blendMode = BlendMode.SrcIn)
    canvas.restore()
}
