package me.egigoka.pomodorough.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.domain.TimerPresentation
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus

internal fun AppState.hasActiveTimer() = timer?.status == TimerStatus.Running || timer?.status == TimerStatus.Paused

internal fun AppState.displayedTaskId(): String? =
    if (hasActiveTimer() && timer?.phase == TimerPhase.Focus) timer.taskId else selectedTaskId

private data class FocusChoice(val title: String, val submit: (Boolean) -> Unit, val cancel: () -> Unit = {})

@Composable
internal fun focusChoices(state: AppState, actions: TimerScreenActions): TimerScreenActions {
    var choice by remember { mutableStateOf<FocusChoice?>(null) }
    val active = state.timer?.takeIf { state.hasActiveTimer() && it.phase == TimerPhase.Focus }
    val unassigned = stringResource(R.string.no_task)
    LaunchedEffect(active?.id, state.taskWorkspace) {
        choice?.cancel?.invoke()
        choice = null
    }
    choice?.let { request ->
        FocusChoiceDialog(request.title, state) { next ->
            choice = null
            if (next == null) request.cancel() else request.submit(next)
        }
    }
    if (active == null) return actions
    val add = actions.taskEditing.onAddDuringFocus
    return actions.copy(
        onSelectTask = { id ->
            if (active.taskId == id) {
                actions.onSelectTask(id)
            } else {
                val title = taskSelectorTitle(state.tasks, id, unassigned)
                choice = FocusChoice(title, { next ->
                    if (next) actions.taskEditing.onSelectNextTask(id) else actions.onSelectTask(id)
                })
            }
        },
        onAddTask = if (add == null) actions.onAddTask else { title, result ->
            choice = FocusChoice(title, { next -> add(title, next, result) }, { result(false) })
        },
    )
}

@Composable
private fun FocusChoiceDialog(title: String, state: AppState, choose: (Boolean?) -> Unit) {
    val old = taskSelectorTitle(state.tasks, state.timer?.taskId, stringResource(R.string.no_task))
    val elapsed = creditedDuration(TimerPresentation.elapsedAt(state.timer))
    AlertDialog(
        onDismissRequest = { choose(null) },
        title = { Text(title) },
        text = { Text(catalogStringResource(R.string.move_time_explanation, elapsed, old, title)) },
        confirmButton = {
            TextButton(onClick = { choose(false) }) { Text(stringResource(R.string.switch_current_session)) }
        },
        dismissButton = {
            TextButton(onClick = { choose(true) }) { Text(stringResource(R.string.use_next_session)) }
        },
    )
}

internal fun AppState.continuation(): FocusTask? {
    if (hasActiveTimer() || selectedTaskId != null) return null
    val available = tasks.filterNot { it.id in completedTaskIds }.associateBy { it.id }
    val latest = history.filter { it.phase == TimerPhase.Focus && it.taskId?.let(available::containsKey) == true }
        .maxByOrNull(::historyEpoch)
    return latest?.taskId?.let(available::get)
}

@Composable
internal fun ContinueWorkOffer(
    state: AppState, ui: TimerScreenUiState, actions: TimerScreenActions, enabled: Boolean,
) {
    var considered by rememberSaveable { mutableStateOf(false) }
    val eligible = state.ready && enabled && !state.hasActiveTimer() && state.selectedTaskId == null
    val task = remember(state.history, state.tasks, state.completedTaskIds, eligible) {
        if (eligible) state.continuation() else null
    }
    val message = catalogStringResource(R.string.continue_work, task?.title.orEmpty())
    val label = stringResource(R.string.select)
    LaunchedEffect(state.ready, enabled, ui.navigation.activeTab, task, state.taskWorkspace) {
        if (considered || !state.ready || !enabled) return@LaunchedEffect
        considered = true
        if (ui.navigation.activeTab != MainTab.Timer || task == null) return@LaunchedEffect
        val result = ui.snackbarHost.showSnackbar(message, label, duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) actions.taskEditing.onSelectNextTask(task.id)
    }
}
