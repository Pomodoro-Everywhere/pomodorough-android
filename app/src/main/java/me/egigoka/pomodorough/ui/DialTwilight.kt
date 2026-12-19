package me.egigoka.pomodorough.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import me.egigoka.pomodorough.data.TimerPhase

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

// Bound the contrast even when large type moves the labels onto the surrounding card.
internal fun dialBackdrop(phase: String) = if (phase == TimerPhase.Focus) Color(0xD9E6F6FF) else Midnight

internal fun dialLabelColor(phase: String) = if (phase == TimerPhase.Focus) Midnight else Cloud

private val TwilightMist = Color(0xFF36556E)
private val TwilightDayMist = Color(0xFF7AB0D9)

private fun haloBrush(color: Color, radius: Float, center: Offset) = Brush.radialGradient(
    0f to color,
    0.45f to color,
    0.66f to color.copy(alpha = color.alpha * 0.72f),
    0.83f to color.copy(alpha = color.alpha * 0.30f),
    1f to color.copy(alpha = 0f),
    center = center,
    radius = radius,
)

// Sweep the change of ink across each label with the halo. Fading the whole
// label from dark to light at once would hide the time halfway through dusk.
internal fun Modifier.dialHalo(phase: String, sky: DialSkyTransition?, nightInk: Color = Cloud) = drawWithCache {
    if (size.isEmpty()) return@drawWithCache onDrawBehind {}
    val radius = size.height * 0.68f
    val width = size.width / 2 + size.height * 0.36f
    val middle = Offset(size.width / 2, size.height / 2)
    val bounds = Rect(middle - Offset(width, radius), Size(width * 2, radius * 2))
    val halo = haloBrush(dialBackdrop(phase), radius, middle)
    val mask = haloBrush(Color.White, radius, middle)
    val layer = Paint()
    onDrawWithContent {
        val time = sky?.darkness?.value
        if (time == null || time == (if (phase == TimerPhase.Focus) 0f else 1f)) {
            scale(width / radius, 1f) { drawCircle(halo, radius) }
            drawContent()
        } else {
            val sweep = if (sky.settingSun) time else 1f - time
            val x = middle.x + width * (sweep - 0.5f) * 4f
            val span = if (sky.settingSun) width else -width
            val gradient = Brush.horizontalGradient(
                0f to Color.Transparent,
                0.28f to TwilightMist.copy(alpha = 0.72f),
                0.49f to TwilightMist.copy(alpha = 0.78f),
                0.51f to TwilightDayMist.copy(alpha = 0.50f),
                0.72f to TwilightDayMist.copy(alpha = 0.28f),
                1f to Color.Transparent,
                startX = x - span, endX = x + span,
            )
            val ink = Brush.horizontalGradient(
                0f to nightInk, 0.40f to Color.White, 0.49f to Color.White,
                0.51f to Color.Black, 0.60f to Color.Black, 1f to Midnight,
                startX = x - span, endX = x + span,
            )
            tintLayer(bounds, gradient, layer) { scale(width / radius, 1f) { drawCircle(mask, radius) } }
            tintLayer(bounds, ink, layer) { drawContent() }
        }
    }
}

private inline fun DrawScope.tintLayer(bounds: Rect, tint: Brush, paint: Paint, draw: () -> Unit) {
    val canvas = drawContext.canvas
    canvas.saveLayer(bounds, paint)
    draw()
    drawRect(tint, bounds.topLeft, bounds.size, blendMode = BlendMode.SrcIn)
    canvas.restore()
}
