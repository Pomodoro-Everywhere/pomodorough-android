package me.egigoka.pomodorough.widget

import android.app.AlarmManager
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.timer.TimerSurfaceTiming
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/** R55-AV11: every widget render keeps one redraw alarm at the planned end it shows, or none. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WidgetEndRedrawTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
    private val anchorMs = 1_767_225_600_000L // 2026-01-01T00:00:00Z

    @After
    fun restoreExactAlarms() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @Test
    fun runningRenderSchedulesOneExactNonWakeupRedrawAtThePlannedEnd() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)

        renderedWidgetSnapshot(context, running(plannedMs = 300_000), nowMs = anchorMs + 10_000)

        val alarm = alarms.scheduledAlarms.single()
        assertEquals(AlarmManager.RTC, alarm.type)
        assertEquals(anchorMs + 300_000, alarm.triggerAtMs)
        assertEquals(ShadowAlarmManager.WINDOW_EXACT, alarm.windowLengthMs)
        assertTrue(!alarm.isAllowWhileIdle)
        val intent = shadowOf(alarm.operation).savedIntent
        assertEquals(WidgetRedrawReceiver::class.java.name, intent.component?.className)
        assertEquals(WidgetEndRedraw.RedrawAction, intent.action)
        assertTrue(shadowOf(alarm.operation).isBroadcast)
    }

    @Test
    fun withoutExactAlarmsTheRedrawUsesTheShortestInexactWindow() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)

        renderedWidgetSnapshot(context, running(plannedMs = 300_000), nowMs = anchorMs + 10_000)

        val alarm = alarms.scheduledAlarms.single()
        assertEquals(AlarmManager.RTC, alarm.type)
        assertEquals(anchorMs + 300_000, alarm.triggerAtMs)
        assertEquals(10 * 60_000L, alarm.windowLengthMs)
    }

    @Test
    fun pauseResetAndFinishCancelTheRedraw() {
        val stops = listOf(
            AppState(timer = timer(TimerStatus.Paused, plannedMs = 300_000)),
            AppState(timer = null),
            AppState(timer = timer(TimerStatus.Cancelled, plannedMs = 300_000)),
            AppState(timer = timer(TimerStatus.Completed, plannedMs = 300_000)),
        )
        for (stop in stops) {
            renderedWidgetSnapshot(context, running(plannedMs = 300_000), nowMs = anchorMs + 10_000)
            assertEquals(1, alarms.scheduledAlarms.size)

            renderedWidgetSnapshot(context, stop, nowMs = anchorMs + 20_000)

            assertEquals("after ${stop.timer?.status}", emptyList<Any>(), alarms.scheduledAlarms)
        }
    }

    @Test
    fun durationChangeReplacesTheRedraw() {
        renderedWidgetSnapshot(context, running(plannedMs = 300_000), nowMs = anchorMs + 10_000)

        renderedWidgetSnapshot(context, running(plannedMs = 900_000), nowMs = anchorMs + 20_000)

        assertEquals(listOf(anchorMs + 900_000), alarms.scheduledAlarms.map { it.triggerAtMs })
    }

    @Test
    fun renderPastThePlannedEndLeavesNoRedraw() {
        renderedWidgetSnapshot(context, running(plannedMs = 300_000), nowMs = anchorMs + 10_000)

        val snapshot = renderedWidgetSnapshot(context, running(plannedMs = 300_000), nowMs = anchorMs + 300_000)

        assertEquals(TimerSurfaceTiming.PlannedEndPassed(plannedEndMs = anchorMs + 300_000), snapshot.timing)
        assertEquals(emptyList<Any>(), alarms.scheduledAlarms)
    }

    /** R55-AV11 LV4: elapsed time past the plan ends the timer at its anchor, never earlier. */
    @Test
    fun elapsedBeyondThePlanRendersThePlannedEndAtTheAnchorWithoutARedraw() {
        val overrun = AppState(timer = timer(TimerStatus.Running, plannedMs = 60_000, elapsedMs = 90_000))

        val snapshot = renderedWidgetSnapshot(context, overrun, nowMs = anchorMs + 1_000)

        assertEquals(TimerSurfaceTiming.PlannedEndPassed(plannedEndMs = anchorMs), snapshot.timing)
        assertEquals(emptyList<Any>(), alarms.scheduledAlarms)
    }

    @Test
    fun removingTheLastWidgetCancelsTheRedraw() {
        renderedWidgetSnapshot(context, running(plannedMs = 300_000), nowMs = anchorMs + 10_000)

        PomodoroughWidgetReceiver().onDisabled(context)

        assertEquals(emptyList<Any>(), alarms.scheduledAlarms)
    }

    private fun running(plannedMs: Long) = AppState(timer = timer(TimerStatus.Running, plannedMs))

    private fun timer(status: String, plannedMs: Long, elapsedMs: Long = 0) = CanonicalTimer(
        id = "t1",
        phase = TimerPhase.ShortBreak,
        status = status,
        plannedDurationMs = plannedMs,
        elapsedAtAnchorMs = elapsedMs,
        anchorAt = "2026-01-01T00:00:00Z",
    )
}
