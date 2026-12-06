package me.egigoka.pomodorough.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp

// R55-AV15: the landscape timer parts (readout card, actions, task selector)
// space themselves by one unit, a share of the shorter side of a box their
// layout measured, so the spacing grows and shrinks with the screen instead of
// staying fixed. Each layout that shows the parts measures its own box:
// phone landscape the hero surface (landscapeHeroSpacing), a half-open fold
// its content box (foldTimerSpacing). The parts keep the proportions they had
// when their spacing was fixed dp; one unit stood for 10 dp.
@Immutable
internal data class LandscapeTimerSpacing(val unit: Dp) {
    // Between the hero's parts and between wrapped action buttons.
    val gap: Dp get() = unit

    val readoutHorizontalPadding: Dp get() = unit * 2f

    val readoutVerticalPadding: Dp get() = unit * 0.8f

    // Between the task selector's label and the task title beside it.
    val selectorLabelGap: Dp get() = unit * 1.2f

    // Phone landscape only: the hero parts' inset from the timer surface edge.
    // The fold panes inset their surface by FoldSurfaceInsetShare instead.
    val heroSurfaceInset: Dp get() = unit * 1.4f
}

// The phone hero surface is about 395 dp high on a 923 x 411 dp landscape
// phone, so the unit stays about 10 dp there.
internal fun landscapeHeroSpacing(surfaceWidth: Dp, surfaceHeight: Dp) =
    LandscapeTimerSpacing(minOf(surfaceWidth, surfaceHeight) * LandscapeHeroSpacingShare)

// Both halves of a half-open fold share one unit, so the parts space alike in
// book and tabletop posture. The content box of a 673 x 841 dp fold is 673 dp
// wide, so the unit stays about 10 dp there.
internal fun foldTimerSpacing(contentWidth: Dp, contentHeight: Dp) =
    LandscapeTimerSpacing(minOf(contentWidth, contentHeight) * FoldTimerSpacingShare)

internal const val LandscapeHeroSpacingShare = 0.025f
internal const val FoldTimerSpacingShare = 0.015f

// Portrait active action buttons sit in a ~359 dp container on a 411 dp phone,
// so 2.8% of the measured container width stays about 10 dp there.
internal const val PortraitActionsGapShare = 0.028f
