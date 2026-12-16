package me.egigoka.pomodorough.ui

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.domain.countedElapsedMs

@Composable
internal fun rememberTaskBoard(state: AppState, tasks: LazyListState): TaskBoard {
    val context = LocalContext.current
    val day = rememberLocalDayKey().day
    val completed = rememberUpdatedState(state.completedTaskIds)
    return remember(context, tasks, state.taskWorkspace, day) {
        TaskBoard(context, tasks, state.taskWorkspace, day.toString(), completed)
    }
}

internal data class TaskPlan(val board: TaskBoard, val history: List<HistoryItem>)

@Composable
internal fun TaskPlanControls(plan: TaskPlan, task: FocusTask, enabled: Boolean, expanded: Boolean) {
    val (board, history) = plan
    var estimate by remember(board, task.id) { mutableIntStateOf(board.estimate(task.id)) }
    var editing by remember(board, task.id) { mutableStateOf(false) }
    if (!expanded && estimate == 0) return
    val progress = remember(history, task.id) {
        history.filter { it.taskId == task.id && it.phase == TimerPhase.Focus && it.status == TimerStatus.Completed }
    }
    if (!expanded) {
        Text(catalogStringResource(
            R.string.task_estimate_progress, progress.size, estimate, formatTaskDuration(progress.sumOf { it.countedElapsedMs() }),
        ))
        return
    }
    FlowRow(Modifier.fillMaxWidth()) {
        TextButton(enabled = enabled, onClick = { board.togglePin(task.id) }) {
            Text(stringResource(if (board.pinned(task.id)) R.string.unpin_today else R.string.pin_today))
        }
        TextButton(enabled = enabled, onClick = { editing = true }) {
            if (estimate == 0) Text(stringResource(R.string.set_estimate))
            else Text(catalogStringResource(
                R.string.task_estimate_progress, progress.size, estimate, formatTaskDuration(progress.sumOf { it.countedElapsedMs() }),
            ))
        }
    }
    if (editing) EstimateDialog(task.title, estimate) { result ->
        if (result != null) {
            estimate = result
            board.estimate(task.id, result)
        }
        editing = false
    }
}

@Composable
private fun EstimateDialog(title: String, estimate: Int, finish: (Int?) -> Unit) {
    var input by remember { mutableStateOf(estimate.takeIf { it > 0 }?.toString().orEmpty()) }
    val valid = input.isEmpty() || input.toIntOrNull()?.let { it > 0 } == true
    AlertDialog(
        onDismissRequest = { finish(null) },
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = input, onValueChange = { input = it }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                isError = !valid, label = { Text(stringResource(R.string.estimated_focus_sessions)) },
                supportingText = { Text(stringResource(R.string.estimate_hint)) },
            )
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = { finish(input.toIntOrNull() ?: 0) }) {
                Text(stringResource(R.string.done))
            }
        },
        dismissButton = { TextButton(onClick = { finish(null) }) { Text(stringResource(R.string.cancel)) } },
    )
}
