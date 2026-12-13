package me.egigoka.pomodorough.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect

/** Copies every pixel in [box] from [frame] with a single JNI call. */
internal fun boxPixels(frame: Bitmap, box: IntRect): IntArray {
    if (box.width <= 0 || box.height <= 0) return IntArray(0)
    return IntArray(box.width * box.height).also { pixels ->
        frame.getPixels(pixels, 0, box.width, box.left, box.top, box.width, box.height)
    }
}

/** Returns the most frequent ARGB pixel inside [pixels], using run-length accumulation. */
internal fun dominantColorInPixels(pixels: IntArray): Color {
    val counts = HashMap<Int, Int>()
    var index = 0
    while (index < pixels.size) {
        val argb = pixels[index]
        var run = 1
        while (index + run < pixels.size && pixels[index + run] == argb) run += 1
        counts.merge(argb, run, Int::plus)
        index += run
    }
    return Color(counts.maxBy { it.value }.key)
}

/** Returns the most frequent rendered pixel inside [box]. */
internal fun dominantColorInBox(frame: Bitmap, box: IntRect): Color =
    dominantColorInPixels(boxPixels(frame, box))

/** Returns the pixel in [box] with the highest WCAG contrast against [backdrop]. */
internal fun strongestPixelInBox(frame: Bitmap, box: IntRect, backdrop: Color): Color {
    val pixels = boxPixels(frame, box)
    val backdropArgb = backdrop.toArgb()
    val ratios = HashMap<Int, Double>()
    var strongest = backdrop
    var bestRatio = 1.0
    for (argb in pixels) {
        if (argb == backdropArgb) continue
        val ratio = ratios.getOrPut(argb) { contrastRatio(Color(argb), backdrop) }
        if (ratio > bestRatio) {
            bestRatio = ratio
            strongest = Color(argb)
        }
    }
    return strongest
}

/** Returns coordinates of pixels in [box] whose contrast against [backdrop] meets [minimum]. */
internal fun contrastingPixelsInBox(
    frame: Bitmap,
    box: IntRect,
    backdrop: Color,
    minimum: Double,
): List<IntOffset> {
    val pixels = boxPixels(frame, box)
    val backdropArgb = backdrop.toArgb()
    val matches = HashMap<Int, Boolean>()
    val result = mutableListOf<IntOffset>()
    for (row in 0 until box.height) {
        val rowOffset = row * box.width
        val y = box.top + row
        for (col in 0 until box.width) {
            val argb = pixels[rowOffset + col]
            if (argb == backdropArgb) continue
            val passes = matches.getOrPut(argb) { contrastRatio(Color(argb), backdrop) >= minimum }
            if (passes) result += IntOffset(box.left + col, y)
        }
    }
    return result
}
