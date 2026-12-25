package me.egigoka.pomodorough.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * AND-29: the Timer card of the expanded two-pane layout. It fills its pane:
 * the controls keep their own height and the dial takes the
 * rest, so the countdown and the controls share the first viewport of the
 * pane. The task picker is not here; it heads the task board pane.
 */
@Composable
internal fun TimerPaneHero(
    state: TimerHeroState,
    actions: TimerHeroActions,
    viewportHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val card = timerHeroCardStyle(state)
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = card.containerColor,
        contentColor = card.textColor,
        shape = card.shape,
    ) {
        TimerPaneHeroLayout(
            viewportHeight = (viewportHeight - PortraitHeroPadding * 2).coerceAtLeast(0.dp),
            modifier = Modifier.padding(PortraitHeroPadding),
            dial = { diameter -> TimerOrbitDial(state, card.palette, diameter) },
            controls = { TimerPaneControls(state, actions, card) },
        )
    }
}

private enum class TimerPaneSlot { Dial, Controls }

// The dial is composed after the controls are measured, with
// the diameter their heights leave.
@Composable
private fun TimerPaneHeroLayout(
    viewportHeight: Dp,
    modifier: Modifier,
    dial: @Composable (Dp) -> Unit,
    controls: @Composable () -> Unit,
) {
    SubcomposeLayout(modifier) { constraints ->
        val width = constraints.maxWidth
        val loose = Constraints(maxWidth = width)
        val controlsPlaceable = subcompose(TimerPaneSlot.Controls, controls).single().measure(loose)
        val chromeHeight = controlsPlaceable.height
        val diameter = timerPaneDialDiameter(width, viewportHeight.roundToPx(), chromeHeight)
        val dialPlaceable = subcompose(TimerPaneSlot.Dial) { dial(diameter.toDp()) }.single().measure(loose)
        layout(width, chromeHeight + dialPlaceable.height) {
            dialPlaceable.placeRelative((width - dialPlaceable.width) / 2, 0)
            controlsPlaceable.placeRelative(0, dialPlaceable.height)
        }
    }
}

/**
 * The dial diameter of the expanded Timer pane, in pixels. The dial takes the
 * height the controls (the chrome) leave in the viewport, and
 * never more than the pane width. When the chrome is tall (large text), the
 * dial keeps half of the shorter pane side and the pane scrolls.
 */
internal fun timerPaneDialDiameter(paneWidth: Int, viewportHeight: Int, chromeHeight: Int): Int {
    val safeWidth = paneWidth.coerceAtLeast(0)
    val safeViewport = viewportHeight.coerceAtLeast(0)
    val safeChrome = chromeHeight.coerceAtLeast(0)
    val smallest = minOf(safeWidth, safeViewport) / 2
    return minOf(safeWidth, maxOf(safeViewport - safeChrome, smallest)).coerceAtLeast(0)
}

@Composable
private fun TimerPaneControls(state: TimerHeroState, actions: TimerHeroActions, card: TimerHeroCardStyle) {
    Column {
        Spacer(Modifier.height(6.dp))
        TimerEndHint(state, card.textColor)
        BreakSuggestionText(state.timer, card.textColor, Modifier.padding(vertical = 8.dp))
        if (breakJustEnded(state.timer)) {
            BackToItQuestion(state, actions, card.palette.onContainer)
        } else {
            val flowing = rememberIsFlowPastPlan(state.timer)
            PrimaryTimerButton(
                state = state,
                onClick = if (flowing) actions.onFinishTimer else actions.onToggleTimer,
                flowing = flowing,
            )
        }
        Spacer(Modifier.height(6.dp))
        PortraitTimerActions(state, actions, card.palette)
        Spacer(Modifier.height(6.dp))
        LongBreakProgress(state.longBreakProgress, card.textColor, state.firework)
        if (timerOutcomeMessage(state.timer?.status) != null) {
            Spacer(Modifier.height(8.dp))
            TimerOutcome(state.timer?.status, card.textColor)
        }
    }
}
