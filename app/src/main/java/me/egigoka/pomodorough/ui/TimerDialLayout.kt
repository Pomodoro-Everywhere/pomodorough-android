package me.egigoka.pomodorough.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

internal class TimerDialContent(
    val backdrop: @Composable () -> Unit,
    val sky: @Composable () -> Unit,
    val ring: @Composable () -> Unit,
    val countdown: @Composable () -> Unit,
    val phase: @Composable () -> Unit,
    val statusChip: @Composable () -> Unit,
    val progressBar: @Composable () -> Unit,
)

/**
 * UX round 2, B2 (AND-25): the ring holds the countdown, the phase and the
 * status chip only while they fit inside it. At the largest text on a small
 * phone they do not, so the dial stacks the countdown, the phase and a
 * straight progress bar instead. The status chip wraps below the phase
 * when they cannot share a row; the dial description always carries the status.
 */
@Composable
internal fun TimerDialLayout(
    ringSize: Dp,
    ringStroke: Dp,
    content: TimerDialContent,
    modifier: Modifier = Modifier,
    onStackedChanged: (Boolean) -> Unit = {},
) {
    Layout(
        contents = listOf(
            content.backdrop,
            content.sky,
            content.ring,
            content.countdown,
            content.phase,
            content.statusChip,
            content.progressBar,
        ),
        modifier = modifier,
    ) { slots, constraints ->
        val layers = DialLayers(slots[0].single(), slots[1].single(), slots[2].single())
        val labels = DialLabels(slots[3].single(), slots[4].single(), slots[5].single())
        val ringPx = ringSize.roundToPx()
        val phaseGapPx = DialPhaseGap.roundToPx()
        val chipGapPx = DialChipGap.roundToPx()
        val fits = ringHoldsLabels(ringPx, ringStroke.roundToPx(), labels.naturalSizes(), phaseGapPx, chipGapPx)
        onStackedChanged(!fits)
        if (fits) {
            ringDial(layers, labels, ringPx)
        } else {
            stackedDial(labels, slots[6].single(), constraints.maxWidth)
        }
    }
}

internal val DialPhaseGap = 4.dp
internal val DialChipGap = 8.dp
private val StackedRowGap = 6.dp
private const val SkyClearanceFraction = 0.26f

private class DialLayers(val backdrop: Measurable, val sky: Measurable, val ring: Measurable)

internal data class DialLabelSizes(
    val phase: IntSize,
    val countdown: IntSize,
    val statusChip: IntSize,
)

private class DialLabels(val countdown: Measurable, val phase: Measurable, val statusChip: Measurable) {
    // Each label on one line, measured as the ring stacks them.
    fun naturalSizes(): DialLabelSizes = DialLabelSizes(
        phase = phase.naturalSize(),
        countdown = countdown.naturalSize(),
        statusChip = statusChip.naturalSize(),
    )
}

private fun Measurable.naturalSize(): IntSize = IntSize(
    width = maxIntrinsicWidth(Constraints.Infinity),
    height = maxIntrinsicHeight(Constraints.Infinity),
)

// The labels sit centred in the ring, so a box fits only while all four
// corners stay inside the inscribed circle clear of the ring and ticks.
internal fun ringHoldsLabels(ringDiameter: Int, strokeWidth: Int, labels: IntSize): Boolean {
    val inner = ringDiameter - 2 * strokeWidth
    if (inner <= 0) return false
    return hypot(labels.width.toDouble(), labels.height.toDouble()) <= inner.toDouble()
}

// Each stacked label keeps its own corners inside the inscribed circle so
// neither the countdown nor the phase backdrop can cross the ticks or arc.
internal fun ringHoldsLabels(
    ringDiameter: Int,
    ringInset: Int,
    labels: DialLabelSizes,
    phaseGap: Int,
    chipGap: Int,
): Boolean {
    val inner = ringDiameter - 2 * ringInset
    if (inner <= 0) return false
    val effectivePhaseGap = if (labels.phase.height > 0 && labels.countdown.height > 0) phaseGap else 0
    val effectiveChipGap = if (labels.statusChip.height > 0) chipGap else 0
    val totalHeight = labels.phase.height + effectivePhaseGap +
        labels.countdown.height + effectiveChipGap + labels.statusChip.height
    val radius = inner / 2.0
    var top = -totalHeight / 2.0
    if (!boxFitsInCircle(labels.phase, top, radius)) return false
    top += labels.phase.height + effectivePhaseGap
    if (!boxFitsInCircle(labels.countdown, top, radius)) return false
    if (labels.statusChip.height > 0) {
        top += labels.countdown.height + effectiveChipGap
        if (!boxFitsInCircle(labels.statusChip, top, radius)) return false
    }
    return true
}

private fun boxFitsInCircle(size: IntSize, topFromCenter: Double, radius: Double): Boolean {
    if (size.width <= 0 || size.height <= 0) return true
    val halfWidth = size.width / 2.0
    val maxY = max(abs(topFromCenter), abs(topFromCenter + size.height))
    return hypot(halfWidth, maxY) <= radius
}

internal fun skyFitsAboveLabels(ringDiameter: Int, labelTop: Int): Boolean =
    labelTop >= ringDiameter * SkyClearanceFraction

private fun MeasureScope.ringDial(layers: DialLayers, labels: DialLabels, ringPx: Int): MeasureResult {
    val inRing = Constraints(maxWidth = ringPx, maxHeight = ringPx)
    val fixed = Constraints.fixed(ringPx, ringPx)
    val backdropPlaceable = layers.backdrop.measure(fixed)
    val ringPlaceable = layers.ring.measure(fixed)
    val countdown = labels.countdown.measure(inRing)
    val phase = labels.phase.measure(inRing)
    val chip = labels.statusChip.measure(inRing)
    val phaseGap = if (phase.height > 0 && countdown.height > 0) DialPhaseGap.roundToPx() else 0
    val chipGap = if (chip.height > 0) DialChipGap.roundToPx() else 0
    val blockHeight = phase.height + phaseGap + countdown.height + chipGap + chip.height
    val labelTop = (ringPx - blockHeight) / 2
    // Keep the symbol and its halo clear of the measured phase label at large font scales.
    val skyLayer = if (skyFitsAboveLabels(ringPx, labelTop)) layers.sky.measure(fixed) else null
    return layout(ringPx, ringPx) {
        backdropPlaceable.placeRelative(0, 0)
        skyLayer?.placeRelative(0, 0)
        ringPlaceable.placeRelative(0, 0)
        var top = labelTop
        phase.placeRelative((ringPx - phase.width) / 2, top)
        top += phase.height + phaseGap
        countdown.placeRelative((ringPx - countdown.width) / 2, top)
        if (chip.height > 0) {
            top += countdown.height + chipGap
            chip.placeRelative((ringPx - chip.width) / 2, top)
        }
    }
}

private fun MeasureScope.stackedDial(labels: DialLabels, progressBar: Measurable, width: Int): MeasureResult {
    val inWidth = Constraints(maxWidth = width)
    val countdown = labels.countdown.measure(inWidth)
    val phase = labels.phase.measure(inWidth)
    val chipGap = DialChipGap.roundToPx()
    val hasChip = labels.statusChip.maxIntrinsicHeight(Constraints.Infinity) > 0
    val chipFits = hasChip && phase.width + chipGap + labels.statusChip.maxIntrinsicWidth(Constraints.Infinity) <= width
    val chip = if (hasChip) labels.statusChip.measure(inWidth).takeIf { it.height > 0 } else null
    val bar = progressBar.measure(Constraints.fixedWidth(width))
    val rowGap = StackedRowGap.roundToPx()
    val captionWidth = phase.width + if (chipFits && chip != null) chipGap + chip.width else 0
    val captionHeight = if (chipFits) max(phase.height, chip?.height ?: 0) else phase.height + (chip?.height ?: 0)
    return layout(width, countdown.height + rowGap + captionHeight + rowGap + bar.height) {
        countdown.placeRelative((width - countdown.width) / 2, 0)
        val captionTop = countdown.height + rowGap
        val captionLeft = (width - captionWidth) / 2
        if (chipFits && chip != null) {
            phase.placeRelative(captionLeft, captionTop + (captionHeight - phase.height) / 2)
            chip.placeRelative(captionLeft + phase.width + chipGap, captionTop + (captionHeight - chip.height) / 2)
        } else {
            phase.placeRelative(captionLeft, captionTop)
            chip?.placeRelative((width - chip.width) / 2, captionTop + phase.height)
        }
        bar.placeRelative(0, captionTop + captionHeight + rowGap)
    }
}
