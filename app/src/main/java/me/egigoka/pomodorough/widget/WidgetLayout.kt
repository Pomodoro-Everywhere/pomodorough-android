package me.egigoka.pomodorough.widget

import kotlin.math.max
import kotlin.math.min

/** One line of widget text as the host will draw it, in dp. */
internal data class TextExtent(val width: Float, val height: Float)

/** Measured single-line extents of every text the widget can show, in dp. */
internal data class WidgetLines(
    val phase: TextExtent,
    val task: TextExtent,
    val status: TextExtent,
    val toggleLabel: TextExtent,
)

/** Where the timer status line goes relative to the toggle control. */
internal enum class StatusPlacement { BesideToggle, AboveToggle, Hidden }

/** How the Start/Pause/Resume control is drawn. */
internal sealed interface ToggleStyle {
    /** Text button; [horizontalPadding] dp on each side of the label. */
    data class Labeled(val horizontalPadding: Float) : ToggleStyle

    /** Icon button, used only when the label cannot fit the widget width. */
    data object Icon : ToggleStyle
}

/** The widget arrangement chosen for one host-reported size. All lengths in dp. */
internal data class WidgetLayout(
    val horizontalPadding: Float,
    val verticalPadding: Float,
    val showPhase: Boolean,
    val showTask: Boolean,
    val status: StatusPlacement,
    val toggle: ToggleStyle,
    val toggleHeight: Float,
    val showTaskSwitch: Boolean = false,
)

/**
 * Picks what the widget shows from its measured size and text extents. Glance cannot measure
 * text, so every line is either given its full measured extent or dropped: the toggle always
 * stays, then the status line, then the phase, and the task title is dropped first.
 */
internal object WidgetLayoutRule {
    /** Platform minimum touch target. */
    const val MinTouchTarget = 48f

    /** Glance's own button padding, applied around the label. */
    const val ToggleVerticalPadding = 8f
    const val ToggleHorizontalPadding = 16f

    /** Horizontal inset, as a share of the widget width. */
    private const val GutterFraction = 0.05f

    fun choose(width: Float, height: Float, lines: WidgetLines, canSwitchTask: Boolean = false): WidgetLayout {
        val gutter = width * GutterFraction
        val contentWidth = width - 2 * gutter
        val showTaskSwitch = canSwitchTask && contentWidth >= MinTouchTarget * 2 && height >= MinTouchTarget
        val controlsWidth = contentWidth - if (showTaskSwitch) MinTouchTarget else 0f
        val toggle = toggleStyle(controlsWidth, lines.toggleLabel)
        val toggleHeight = toggleHeight(toggle, lines.toggleLabel).coerceAtMost(height)
        // Lines may use the vertical insets: they shrink, down to none, before a line drops.
        var spareHeight = height - toggleHeight
        val toggleWidth = toggleWidth(toggle, lines.toggleLabel)
        val status = when {
            lines.status.width + gutter + toggleWidth <= controlsWidth &&
                lines.status.height <= toggleHeight -> StatusPlacement.BesideToggle
            lines.status.fits(contentWidth, spareHeight) -> StatusPlacement.AboveToggle
            else -> StatusPlacement.Hidden
        }
        if (status == StatusPlacement.AboveToggle) spareHeight -= lines.status.height
        // A line shows only while every line ranked above it shows, so a short task title
        // never takes the place of a dropped phase or status.
        val showPhase = status != StatusPlacement.Hidden && lines.phase.fits(contentWidth, spareHeight)
        if (showPhase) spareHeight -= lines.phase.height
        // The task title is free text, so a long one may end in an ellipsis; it only needs height.
        val showTask = showPhase && lines.task.height <= spareHeight
        if (showTask) spareHeight -= lines.task.height
        // The room left is split above and below, which centres the content. The text column
        // takes the height between the insets, so they are set here rather than by centring.
        val verticalPadding = spareHeight / 2
        return WidgetLayout(gutter, verticalPadding, showPhase, showTask, status, toggle, toggleHeight, showTaskSwitch)
    }

    private fun toggleStyle(contentWidth: Float, label: TextExtent): ToggleStyle {
        if (label.width > contentWidth) return ToggleStyle.Icon
        val padding = min(ToggleHorizontalPadding, (contentWidth - label.width) / 2)
        return ToggleStyle.Labeled(padding)
    }

    private fun toggleHeight(toggle: ToggleStyle, label: TextExtent): Float = when (toggle) {
        is ToggleStyle.Labeled -> max(MinTouchTarget, label.height + 2 * ToggleVerticalPadding)
        ToggleStyle.Icon -> MinTouchTarget
    }

    private fun toggleWidth(toggle: ToggleStyle, label: TextExtent): Float = when (toggle) {
        is ToggleStyle.Labeled -> label.width + 2 * toggle.horizontalPadding
        ToggleStyle.Icon -> MinTouchTarget
    }

    private fun TextExtent.fits(width: Float, height: Float): Boolean =
        this.width <= width && this.height <= height
}
