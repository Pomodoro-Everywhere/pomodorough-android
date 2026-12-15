package me.egigoka.pomodorough.widget

import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.timer.TimerSurfaceTiming

/** Everything the home-screen widget renders, derived from published repository state. */
internal data class WidgetSnapshot(
    val phase: String,
    val taskTitle: String?,
    val timing: TimerSurfaceTiming,
    val nextTask: FocusTask? = null,
    val queuedTaskTitle: String? = null,
) {
    companion object {
        fun from(state: AppState, nowMs: Long): WidgetSnapshot {
            val timer = state.timer
            val activeTimer = timer?.takeIf {
                it.status == TimerStatus.Running || it.status == TimerStatus.Paused
            }
            val taskId = if (activeTimer?.phase == TimerPhase.Focus) activeTimer.taskId
                else activeTimer?.taskId ?: state.selectedTaskId
            return WidgetSnapshot(
                phase = activeTimer?.phase ?: state.settings.selectedPhase,
                taskTitle = taskId?.let { id ->
                    (state.tasks + state.knownTasks).firstOrNull { it.id == id }?.title
                },
                timing = TimerSurfaceTiming.from(timer, nowMs),
                nextTask = nextWidgetTask(state),
                queuedTaskTitle = state.tasks.firstOrNull {
                    it.id == state.selectedTaskId && it.id != taskId
                }?.title,
            )
        }
    }
}

internal fun nextWidgetTask(state: AppState): FocusTask? {
    if (state.historyResolution != null || state.accountSwitch != null || state.localAccountResetRequired) return null
    val tasks = state.tasks.filterNot { it.id in state.completedTaskIds }
    if (tasks.isEmpty()) return null
    val current = tasks.indexOfFirst { it.id == state.selectedTaskId }
    return tasks[(current + 1) % tasks.size].takeUnless { it.id == state.selectedTaskId }
}
