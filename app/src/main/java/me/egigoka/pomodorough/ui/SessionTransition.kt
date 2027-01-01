package me.egigoka.pomodorough.ui

import androidx.compose.material3.SnackbarDuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus

@Composable
internal fun SessionTransition(state: AppState, ui: TimerScreenUiState, deleting: Boolean) {
    val active = state.timer?.takeIf { state.hasActiveTimer() }?.id
    var previous by remember(state.taskWorkspace) { mutableStateOf(active) }
    var pending by remember(state.taskWorkspace) { mutableStateOf(state.completionAlertTimerId) }
    // History and the active timer can arrive in different state updates.
    LaunchedEffect(active, deleting, state.taskWorkspace) {
        if (deleting || active != previous) pending = previous.takeUnless { deleting }
        previous = active
    }
    val id = pending ?: return
    if (deleting || id == active) return
    val item = state.history.firstOrNull { it.timerId == id && it.status == TimerStatus.Completed } ?: return
    val summary = sessionSummary(item, state)
    LaunchedEffect(item.id) {
        ui.snackbarHost.showSnackbar(summary, withDismissAction = true, duration = SnackbarDuration.Long)
        pending = null
    }
}

@Composable
internal fun creditedDuration(elapsedMs: Long): String =
    spokenRemainingTime(elapsedMs / 60_000, elapsedMs / 1000 % 60)

@Composable
private fun sessionSummary(item: HistoryItem, state: AppState): String {
    val time = item.elapsedMs?.let { creditedDuration(it) } ?: stringResource(R.string.duration_unrecorded)
    val progress = if (item.phase == TimerPhase.Focus && item.taskId != null) {
        val title = state.knownTasks.find { it.id == item.taskId }?.title ?: stringResource(R.string.deleted_task)
        val count = state.history.count {
            it.taskId == item.taskId && it.status == TimerStatus.Completed && it.phase == TimerPhase.Focus
        }
        val total = state.todayPlan.firstOrNull { it.taskId == item.taskId }?.estimate
            ?: state.laterPlan.firstOrNull { it.taskId == item.taskId }?.estimate
            ?: 0
        val sessions = if (total > 0) {
            catalogPluralStringResource(R.plurals.completed_of_estimate, total, count, total)
        } else catalogPluralStringResource(R.plurals.arrivals_count, count, count)
        catalogStringResource(R.string.task_session_credit, time, title, sessions)
    } else catalogStringResource(R.string.weekly_task, phaseLabel(item.phase), time)
    val phase = phaseLabel(displayPhase(state.timer, state.settings))
    val duration = formatTaskDuration(displayPlannedDurationMs(state.timer, state.settings))
    val next = if (state.hasActiveTimer()) R.string.phase_started else R.string.phase_ready
    return catalogStringResource(next, progress, phase, duration)
}
