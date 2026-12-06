package me.egigoka.pomodorough.widget

import android.app.Application
import androidx.glance.action.actionStartActivity
import androidx.glance.appwidget.action.actionRunCallback
import androidx.test.core.app.ApplicationProvider
import me.egigoka.pomodorough.MainActivity
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.timer.TimerSurfaceTiming
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en")
class WidgetTextTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun runningStatusShowsWallClockEnd() {
        val status = WidgetText.status(
            context,
            TimerSurfaceTiming.Running(endsAtMs = 1_767_225_600_000L),
            wallClock = { "14:25" },
        )

        assertEquals("Ends 14:25", status)
        assertEquals("Pause", WidgetText.toggleLabel(context, TimerSurfaceTiming.Running(0)))
    }

    @Test
    fun pausedStatusShowsRemainingClock() {
        val status = WidgetText.status(context, TimerSurfaceTiming.Paused(remainingMs = 754_000))

        assertEquals("Paused · 12:34 left", status)
        assertEquals("Resume", WidgetText.toggleLabel(context, TimerSurfaceTiming.Paused(0)))
    }

    @Test
    fun idleStatusIsReady() {
        assertEquals("Ready", WidgetText.status(context, TimerSurfaceTiming.Idle))
        assertEquals("Start", WidgetText.toggleLabel(context, TimerSurfaceTiming.Idle))
    }

    // R55-AV11: a render from stored state alone after the planned end. The Core has not
    // completed the timer, so the widget names the planned end it passed and opens the app.
    @Test
    fun storedRunningTimerPastItsEndNeitherClaimsAnEndNorOffersPause() {
        val anchorMs = 1_767_225_600_000L // 2026-01-01T00:00:00Z
        val timer = CanonicalTimer(
            id = "t1",
            phase = TimerPhase.ShortBreak,
            status = TimerStatus.Running,
            plannedDurationMs = 300_000,
            elapsedAtAnchorMs = 0,
            anchorAt = "2026-01-01T00:00:00Z",
        )
        val timing = WidgetSnapshot.from(AppState(timer = timer), nowMs = anchorMs + 360_000).timing

        val status = WidgetText.status(context, timing) { if (it == anchorMs + 300_000) "21:24" else "$it" }

        assertEquals("Was due 21:24", status)
        assertEquals("Open", WidgetText.toggleLabel(context, timing))
    }

    @Test
    fun plannedEndPassedButtonOpensTheAppInsteadOfToggling() {
        val passed = widgetButtonAction(TimerSurfaceTiming.PlannedEndPassed(plannedEndMs = 0))
        val running = widgetButtonAction(TimerSurfaceTiming.Running(endsAtMs = 0))

        assertEquals(actionStartActivity<MainActivity>().javaClass, passed.javaClass)
        assertEquals(actionRunCallback<ToggleTimerAction>().javaClass, running.javaClass)
        assertEquals(running.javaClass, widgetButtonAction(TimerSurfaceTiming.Paused(0)).javaClass)
        assertEquals(running.javaClass, widgetButtonAction(TimerSurfaceTiming.Idle).javaClass)
    }

    @Test
    fun phaseAndTaskLabelsUseProductStrings() {
        assertEquals("Focus", WidgetText.phaseLabel(context, TimerPhase.Focus))
        assertEquals("Short break", WidgetText.phaseLabel(context, TimerPhase.ShortBreak))
        assertEquals("Long break", WidgetText.phaseLabel(context, TimerPhase.LongBreak))
        val snapshot = WidgetSnapshot(TimerPhase.Focus, taskTitle = null, timing = TimerSurfaceTiming.Idle)
        assertEquals("No task", WidgetText.taskTitle(context, snapshot))
        assertEquals("Review", WidgetText.taskTitle(context, snapshot.copy(taskTitle = "Review")))
    }
}
