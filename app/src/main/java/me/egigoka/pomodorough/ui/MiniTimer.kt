package me.egigoka.pomodorough.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus

@Composable
internal fun MiniTimer(state: AppState, mutationsEnabled: Boolean, onToggle: () -> Unit, onOpen: () -> Unit) {
    val current by rememberUpdatedState(state.timer)
    val timer = state.timer ?: return
    val paused = timer.status == TimerStatus.Paused
    if (!paused && timer.status != TimerStatus.Running) return
    val title = if (timer.phase == TimerPhase.Focus && timer.taskId != null) {
        state.tasks.find { it.id == timer.taskId }?.title ?: state.knownTasks.find { it.id == timer.taskId }?.title
    } else null
    val clock = rememberTimerClock(timer, timer.plannedDurationMs)
    val seconds by clock.totalSecondsState
    val flowing by clock.flowingState
    val openTimer = stringResource(R.string.timer)
    Surface(
        modifier = Modifier.fadeOnChange(paused to title),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = onOpen,
                modifier = Modifier.weight(1f).testTag("miniTimer.clock").semantics {
                    onClick(label = openTimer, action = null)
                },
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        timerTimeText(
                            seconds / 60,
                            seconds % 60,
                            paused,
                            MaterialTheme.colorScheme.primary,
                            prefix = if (flowing) "+" else "",
                        ),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        title ?: phaseLabel(if (flowing) FlowDuskPhase else timer.phase),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Button(
                onClick = { if (current == timer) onToggle() },
                enabled = state.ready && mutationsEnabled,
                modifier = Modifier.padding(ButtonDefaults.TextButtonContentPadding).testTag("miniTimer.toggle"),
                colors = primaryTimerButtonColors(),
            ) { Text(stringResource(if (paused) R.string.resume else R.string.pause)) }
        }
    }
}
