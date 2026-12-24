package me.egigoka.pomodorough.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus

/** DESIGN §5: the break suggestions, in table order. */
internal enum class BreakSuggestion(@StringRes val text: Int) {
    Stand(R.string.break_idea_stand),
    Drink(R.string.break_idea_drink),
    LookFar(R.string.break_idea_look_far),
}

/**
 * Sum of the timer ID's UTF-8 bytes, read unsigned, modulo the table size, so
 * every device shows the same suggestion for the same break.
 */
internal fun breakSuggestion(timerId: String): BreakSuggestion {
    val sum = timerId.toByteArray(Charsets.UTF_8).sumOf { (it.toInt() and 0xFF).toLong() }
    return BreakSuggestion.entries[(sum % BreakSuggestion.entries.size).toInt()]
}

internal fun isBreakPhase(phase: String?): Boolean =
    phase == TimerPhase.ShortBreak || phase == TimerPhase.LongBreak

/** A break that runs or is paused: the screen shows its suggestion. */
internal fun activeBreak(timer: CanonicalTimer?): Boolean =
    timer != null && isBreakPhase(timer.phase) &&
        (timer.status == TimerStatus.Running || timer.status == TimerStatus.Paused)

/** A break that has just ended: the screen asks before the next focus. */
internal fun breakJustEnded(timer: CanonicalTimer?): Boolean =
    timer != null && isBreakPhase(timer.phase) && timer.status == TimerStatus.Completed

internal const val BreakSuggestionTag = "breakSuggestion"
internal const val BackToItTag = "backToIt"

@Composable
internal fun BreakSuggestionText(timer: CanonicalTimer?, color: Color, modifier: Modifier = Modifier) {
    if (timer == null || !activeBreak(timer)) return
    Text(
        stringResource(breakSuggestion(timer.id).text),
        modifier = modifier.fillMaxWidth().testTag(BreakSuggestionTag),
        color = color,
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
    )
}

/**
 * DESIGN §5: after a break the screen asks instead of offering "Start focus".
 * Nothing starts until a button is pressed, and the rest of the app stays usable.
 */
@Composable
internal fun BackToItQuestion(
    state: TimerHeroState,
    actions: TimerHeroActions,
    outline: Color,
    surface: BackToItSurface = BackToItSurface.HeroCard,
) {
    Column(
        Modifier.fillMaxWidth().testTag(BackToItTag),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.back_to_it),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        ContinueFocusButton(state, actions.onContinueFocus, surface)
        SwitchTaskButton(state, actions.onContinueFocus, outline, surface)
        TextButton(
            onClick = actions.onStopForNow,
            enabled = state.ready,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.stop_for_now), color = outline) }
    }
}

@Composable
private fun ContinueFocusButton(state: TimerHeroState, onContinueFocus: (String?) -> Unit, surface: BackToItSurface) {
    val selector = state.taskSelectorState
    val task = selector.tasks.firstOrNull { it.id == selector.selectedTaskId }
    Button(
        onClick = { onContinueFocus(task?.id) },
        enabled = state.ready,
        modifier = Modifier.marksPrimaryTimerControlBottom().fillMaxWidth().heightIn(min = 48.dp),
        colors = when (surface) {
            BackToItSurface.InkPanel -> landscapePrimaryTimerButtonColors()
            BackToItSurface.HeroCard -> primaryTimerButtonColors()
        },
    ) {
        Text(task?.let { stringResource(R.string.continue_task, it.title) } ?: stringResource(R.string.continue_label))
    }
}

@Composable
private fun SwitchTaskButton(
    state: TimerHeroState,
    onContinueFocus: (String?) -> Unit,
    outline: Color,
    surface: BackToItSurface,
) {
    var choosing by remember { mutableStateOf(false) }
    val enabled = state.ready && state.taskSelectorState.mutationsEnabled
    val border = BorderStroke(1.5.dp, outline.copy(alpha = ControlOutlineAlpha))
    val modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    Box(Modifier.fillMaxWidth()) {
        if (surface == BackToItSurface.InkPanel) {
            InkSurfaceOutlinedButton({ choosing = true }, enabled, border, modifier) {
                Text(stringResource(R.string.switch_task))
            }
        } else {
            OutlinedButton(
                onClick = { choosing = true },
                enabled = enabled,
                modifier = modifier,
                colors = outlinedHeroButtonColors(),
                border = border,
            ) { Text(stringResource(R.string.switch_task)) }
        }
        TaskSelectionMenu(
            state.taskSelectorState,
            expanded = choosing,
            onSelectTask = onContinueFocus,
            onDismiss = { choosing = false },
        )
    }
}

/**
 * Where the question sits. The landscape panel paints its own pressed state,
 * because a ripple on it barely changes the surface (see [InkSurfaceOutlinedButton]).
 */
internal enum class BackToItSurface { HeroCard, InkPanel }

/** DESIGN §5: lists stay reachable during a break, one step quieter (mock `.hush`). */
internal const val BreakHushAlpha = 0.86f

@Composable
internal fun breakHushAlpha(): Float =
    LocalBreakNight.current?.let { lerp(1f, BreakHushAlpha, it.progress) } ?: 1f

internal fun hushedDuringBreak(tab: MainTab): Boolean = tab == MainTab.Tasks || tab == MainTab.Arrivals
