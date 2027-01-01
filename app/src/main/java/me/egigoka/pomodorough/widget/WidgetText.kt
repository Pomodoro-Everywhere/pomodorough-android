package me.egigoka.pomodorough.widget

import android.content.Context
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.locale.CatalogClock
import me.egigoka.pomodorough.timer.TimerSurfaceTiming
import me.egigoka.pomodorough.timer.phaseName

/** Localized widget strings. Wall-clock formatting is injectable so tests stay deterministic. */
internal object WidgetText {
    fun phaseLabel(context: Context, phase: String): String = phaseName(context, phase)

    fun taskTitle(context: Context, snapshot: WidgetSnapshot): String {
        val current = snapshot.taskTitle ?: context.getString(R.string.no_task)
        val queued = snapshot.queuedTaskTitle ?: return current
        return context.getString(R.string.widget_queued_task, current, queued)
    }

    fun status(
        context: Context,
        timing: TimerSurfaceTiming,
        wallClock: (Long) -> String = { CatalogClock.time(context, it) },
    ): String = when (timing) {
        is TimerSurfaceTiming.Running ->
            context.getString(R.string.widget_status_ends_at, wallClock(timing.endsAtMs))
        is TimerSurfaceTiming.Flowing ->
            context.getString(R.string.widget_status_flow, TimerSurfaceTiming.formatOvertimeClock(timing.overtimeMs))
        is TimerSurfaceTiming.PlannedEndPassed ->
            context.getString(R.string.widget_status_end_passed, wallClock(timing.plannedEndMs))
        is TimerSurfaceTiming.Paused -> context.getString(
            R.string.widget_status_paused,
            TimerSurfaceTiming.formatClock(timing.remainingMs),
        )
        is TimerSurfaceTiming.PausedFlow -> context.getString(
            R.string.widget_status_paused,
            TimerSurfaceTiming.formatOvertimeClock(timing.overtimeMs),
        )
        TimerSurfaceTiming.Idle -> context.getString(R.string.widget_status_ready)
    }

    fun toggleLabel(context: Context, timing: TimerSurfaceTiming): String = when (timing) {
        is TimerSurfaceTiming.Running, is TimerSurfaceTiming.Flowing -> context.getString(R.string.pause)
        is TimerSurfaceTiming.PlannedEndPassed -> context.getString(R.string.widget_open)
        is TimerSurfaceTiming.Paused, is TimerSurfaceTiming.PausedFlow -> context.getString(R.string.resume)
        TimerSurfaceTiming.Idle -> context.getString(R.string.widget_start)
    }
}
