package me.egigoka.pomodorough.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Own posture model: androidx.window is not on the classpath
// (see app/build.gradle.kts), and this step adds no Gradle dependency.
// Map to androidx.window FoldingFeature.State at the call site later.
enum class FoldPosture {
    Flat,
    HalfOpen,
}

enum class TimerLayoutDecision {
    Portrait,
    Landscape,
    FoldHalfOpen,
}

// Material 3 window size class breakpoints. They classify the window; they
// do not size or place any view.
internal val MediumWindowWidthBreakpoint = 600.dp
internal val ExpandedWindowWidthBreakpoint = 840.dp
internal val MediumWindowHeightBreakpoint = 480.dp

internal enum class WindowPaneLayout {
    SinglePane,
    TwoPane,
}

internal fun windowPaneLayout(
    maxWidthDp: Dp,
    maxHeightDp: Dp,
    foldSplit: Boolean = false,
): WindowPaneLayout = when {
    foldSplit -> WindowPaneLayout.SinglePane
    maxHeightDp < MediumWindowHeightBreakpoint -> WindowPaneLayout.SinglePane
    maxWidthDp >= ExpandedWindowWidthBreakpoint -> WindowPaneLayout.TwoPane
    else -> WindowPaneLayout.SinglePane
}

// Half-open wins so tabletop keeps its split. Separating FLAT (two logical
// displays with a hinge gap) also splits: it is a fold layout even though
// the angle is flat.
internal fun shouldUseFoldSplit(
    posture: FoldPosture = FoldPosture.Flat,
    isSeparating: Boolean = false,
): Boolean = posture == FoldPosture.HalfOpen || isSeparating

// AND-29: the Timer picks its layout by the height class. Only a window that
// is both wider than high and of compact height (a landscape phone) gets the
// compact landscape readout. A wide window with enough height, such as a
// 1280x800 tablet, shows the dial.
internal fun timerLayoutDecision(
    maxWidthDp: Dp,
    maxHeightDp: Dp,
    posture: FoldPosture = FoldPosture.Flat,
    isSeparating: Boolean = false,
): TimerLayoutDecision {
    if (shouldUseFoldSplit(posture, isSeparating)) return TimerLayoutDecision.FoldHalfOpen
    val compactHeight = maxHeightDp < MediumWindowHeightBreakpoint
    return if (compactHeight && maxWidthDp > maxHeightDp) {
        TimerLayoutDecision.Landscape
    } else {
        TimerLayoutDecision.Portrait
    }
}
