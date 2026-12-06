package me.egigoka.pomodorough.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth

// R55-AV19: the landscape task selector shows its label and the task title on
// one row while the whole title fits beside the label. Otherwise the title
// moves below the label and may wrap, so it is never cut down to a few letters
// ("No ta…" at the largest text in a book pane). Both lines stay inside the
// width the button measured; the button grows in height instead.
// `content` emits the label, then the title.
@Composable
internal fun LandscapeTaskSelectorLabels(labelGap: Dp, modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val (label, title) = measurables
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val labelPlaceable = label.measure(loose)
        val gap = labelGap.roundToPx()
        val besideWidth = constraints.maxWidth - labelPlaceable.width - gap
        if (besideWidth >= 0 && title.maxIntrinsicWidth(loose.maxHeight) <= besideWidth) {
            placeBeside(labelPlaceable, gap, title.measure(loose.copy(maxWidth = besideWidth)), constraints)
        } else {
            placeBelow(labelPlaceable, title, loose, constraints)
        }
    }
}

// Label at the start, title at the end, both centred on the row. The row
// fills the width the button gives it (minimum = maximum under a weight).
private fun MeasureScope.placeBeside(
    label: Placeable,
    gap: Int,
    title: Placeable,
    constraints: Constraints,
): MeasureResult {
    val width = constraints.constrainWidth(label.width + gap + title.width)
    val height = constraints.constrainHeight(maxOf(label.height, title.height))
    return layout(width, height) {
        label.placeRelative(0, (height - label.height) / 2)
        title.placeRelative(width - title.width, (height - title.height) / 2)
    }
}

// Label on its own line, the title below it at the start, wrapping in the full width.
private fun MeasureScope.placeBelow(
    label: Placeable,
    title: Measurable,
    loose: Constraints,
    constraints: Constraints,
): MeasureResult {
    val titlePlaceable = title.measure(loose)
    val width = constraints.constrainWidth(maxOf(label.width, titlePlaceable.width))
    val height = constraints.constrainHeight(label.height + titlePlaceable.height)
    return layout(width, height) {
        label.placeRelative(0, 0)
        titlePlaceable.placeRelative(0, label.height)
    }
}
