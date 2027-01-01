package me.egigoka.pomodorough.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.FocusTask

@Composable
internal fun RunningTaskTitle(state: TaskSelectorState, color: Color) {
    state.tasks.firstOrNull { it.id == state.selectedTaskId }?.let {
        Text(
            it.title,
            Modifier.fillMaxWidth().fadeOnChange(it.title),
            color = color,
            maxLines = 1,
            textAlign = TextAlign.Center,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun TaskSelector(
    state: TaskSelectorState,
    onSelectTask: (String?) -> Unit,
    onAddTask: AddTimerTask? = null,
) {
    if (LocalTimerImmersive.current) {
        RunningTaskTitle(state, LocalContentColor.current)
        return
    }
    var expanded by remember { mutableStateOf(false) }
    val presentation = taskSelectorPresentation(state)
    Box(Modifier.fillMaxWidth()) {
        TaskSelectorButton(presentation, onClick = { expanded = true })
        TaskSelectionMenu(state, expanded, onSelectTask, onAddTask) { expanded = false }
    }
}

internal data class TaskSelectorState(
    val tasks: List<FocusTask>,
    val selectedTaskId: String?,
    val mutationsEnabled: Boolean,
)

internal data class TaskSelectorPresentation(val title: String, val enabled: Boolean)

/** Single title source: the selected task. Applies to the running focus timer and the next timer. */
internal fun taskSelectorTitle(
    tasks: List<FocusTask>,
    selectedTaskId: String?,
    noTaskLabel: String,
): String = tasks.firstOrNull { it.id == selectedTaskId }?.title ?: noTaskLabel

@Composable
internal fun taskSelectorPresentation(state: TaskSelectorState): TaskSelectorPresentation =
    TaskSelectorPresentation(
        title = taskSelectorTitle(state.tasks, state.selectedTaskId, stringResource(R.string.no_task)),
        enabled = state.mutationsEnabled,
    )

@Composable
private fun TaskSelectorButton(state: TaskSelectorPresentation, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = state.enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = outlinedHeroButtonColors(),
        border = BorderStroke(1.dp, LocalContentColor.current.copy(alpha = ControlOutlineAlpha)),
    ) {
        Text(stringResource(R.string.focus_task), style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.width(10.dp))
        Text(
            state.title,
            modifier = Modifier.weight(1f).fadeOnChange(state.title),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
        )
    }
}

@Composable
internal fun TaskSelectionMenu(
    state: TaskSelectorState,
    expanded: Boolean,
    onSelectTask: (String?) -> Unit,
    onAddTask: AddTimerTask? = null,
    onDismiss: () -> Unit,
) {
    var creating by rememberSaveable { mutableStateOf(false) }
    if (creating && onAddTask != null) {
        TimerTaskDialog(state, onAddTask) { creating = false }
    }
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (onAddTask != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.new_task)) },
                enabled = state.mutationsEnabled,
                onClick = { onDismiss(); creating = true },
            )
        }
        TaskSelectionItem(stringResource(R.string.no_task), state.selectedTaskId == null) {
            onDismiss(); onSelectTask(null)
        }
        state.tasks.forEach { task ->
            TaskSelectionItem(task.title, state.selectedTaskId == task.id) {
                onDismiss(); onSelectTask(task.id)
            }
        }
    }
}

@Composable
private fun TaskSelectionItem(title: String, selected: Boolean, onClick: () -> Unit) {
    val selectionDescription = stringResource(if (selected) R.string.selected else R.string.not_selected)
    DropdownMenuItem(
        text = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        onClick = onClick,
        modifier = Modifier.semantics {
            this.selected = selected
            stateDescription = selectionDescription
        },
        trailingIcon = if (selected) {
            { RadioButton(selected = true, onClick = null) }
        } else null,
    )
}
