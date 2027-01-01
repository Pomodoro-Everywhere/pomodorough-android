package me.egigoka.pomodorough.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.timer.TimerSurfaceTiming

/**
 * Builds the snapshot one widget render shows and keeps the planned-end redraw in step with it.
 * Every render follows the timing it shows, so a pause, reset, finish, or duration change
 * cancels or replaces the redraw the previous render scheduled.
 */
internal fun renderedWidgetSnapshot(context: Context, state: AppState, nowMs: Long): WidgetSnapshot =
    WidgetSnapshot.from(state, nowMs).also { WidgetEndRedraw(context).follow(it.timing) }

/**
 * The snapshot an open widget session shows. It renders again when the published state changes
 * and once more at the planned end it shows, because an open session ignores the redraw alarm's
 * update; the alarm covers the time after the session closes.
 *
 * The wait is monotonic but the snapshot reads the wall clock. When the wall clock is behind at
 * the wake-up, the new snapshot is still running toward the same end, so the wait starts again
 * until the snapshot no longer shows a running timer.
 */
@Composable
internal fun rememberWidgetSnapshot(
    context: Context,
    state: AppState,
    clock: () -> Long = System::currentTimeMillis,
): WidgetSnapshot {
    var plannedEndsReached by remember { mutableIntStateOf(0) }
    val snapshot = remember(state, plannedEndsReached) { renderedWidgetSnapshot(context, state, clock()) }
    LaunchedEffect(snapshot.timing, plannedEndsReached) {
        val redrawAtMs = redrawTargetMs(snapshot.timing) ?: return@LaunchedEffect
        delay(redrawAtMs - clock())
        plannedEndsReached++
    }
    return snapshot
}

/**
 * Redraws placed widgets at the planned end of the running timer they show, so the widget stops
 * offering Pause and "Ends <time>" even when no app process is left to publish a change.
 *
 * The redraw is a non-wakeup RTC alarm. A sleeping device shows no widget, so the alarm waits
 * for the next wake instead of waking the device; that costs no battery and is not held back by
 * Doze while the screen is on. It is exact when exact alarms are allowed. Without that
 * permission it uses the shortest window Android 12 and later allow for an inexact alarm, so
 * the redraw lands at most ten minutes after the planned end. A force-stop removes every alarm
 * of the app; nothing can redraw the widget until the app or the widget is used again.
 */
private fun redrawTargetMs(timing: TimerSurfaceTiming): Long? = when (timing) {
    is TimerSurfaceTiming.Running -> timing.endsAtMs
    is TimerSurfaceTiming.Flowing -> timing.limitAtMs
    else -> null
}

internal class WidgetEndRedraw(context: Context) {
    private val appContext = context.applicationContext
    private val alarmManager = appContext.getSystemService(AlarmManager::class.java)

    fun follow(timing: TimerSurfaceTiming) {
        val redrawAtMs = redrawTargetMs(timing)
        if (redrawAtMs == null) {
            cancel()
            return
        }
        if (Build.VERSION.SDK_INT < 31 || alarmManager.canScheduleExactAlarms()) {
            alarmManager.setExact(AlarmManager.RTC, redrawAtMs, pendingIntent())
        } else {
            alarmManager.setWindow(AlarmManager.RTC, redrawAtMs, InexactWindowMs, pendingIntent())
        }
    }

    fun cancel() {
        alarmManager.cancel(pendingIntent())
    }

    // The same request code, component, and action always match, so a new alarm replaces the
    // old one and a cancel finds it.
    private fun pendingIntent(): PendingIntent = PendingIntent.getBroadcast(
        appContext,
        RequestCode,
        Intent(appContext, WidgetRedrawReceiver::class.java).setAction(RedrawAction),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val RedrawAction = "me.egigoka.pomodorough.widget.action.PLANNED_END_REDRAW"
        private const val RequestCode = 22
        // Android 12 and later stretch shorter windows to ten minutes; this path runs only there.
        private const val InexactWindowMs = 10 * 60_000L
    }
}
