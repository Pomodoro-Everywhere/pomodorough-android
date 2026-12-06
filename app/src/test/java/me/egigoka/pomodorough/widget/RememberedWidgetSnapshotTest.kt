package me.egigoka.pomodorough.widget

import android.app.AlarmManager
import android.app.Application
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.timer.TimerSurfaceTiming
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * R55-AV11: an open Glance session ignores later updates, so the content it composes must follow
 * the published state and reach the planned end by itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RememberedWidgetSnapshotTest {
    @get:Rule val compose = createComposeRule()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
    private val anchorMs = 1_767_225_600_000L // 2026-01-01T00:00:00Z
    private var nowMs = anchorMs + 10_000
    private val published = MutableStateFlow(AppState(timer = null))
    private var shown: TimerSurfaceTiming? = null

    @Test
    fun openSessionShowsAPublishedStartAndSchedulesItsRedraw() {
        openSession()
        assertEquals(TimerSurfaceTiming.Idle, shown)

        published.value = running(plannedMs = 300_000)
        compose.waitForIdle()

        assertEquals(TimerSurfaceTiming.Running(endsAtMs = anchorMs + 300_000), shown)
        assertEquals(listOf(anchorMs + 300_000), alarms.scheduledAlarms.map { it.triggerAtMs })
    }

    @Test
    fun openSessionStopsOfferingTheEndOnceThePlannedEndArrives() {
        published.value = running(plannedMs = 300_000)
        compose.mainClock.autoAdvance = false
        openSession()
        assertEquals(TimerSurfaceTiming.Running(endsAtMs = anchorMs + 300_000), shown)

        nowMs = anchorMs + 299_000
        compose.mainClock.advanceTimeBy(289_000, ignoreFrameDuration = true)
        assertEquals(TimerSurfaceTiming.Running(endsAtMs = anchorMs + 300_000), shown)

        nowMs = anchorMs + 300_000
        compose.mainClock.advanceTimeBy(1_000)
        compose.mainClock.advanceTimeByFrame()

        assertEquals(TimerSurfaceTiming.PlannedEndPassed(plannedEndMs = anchorMs + 300_000), shown)
        assertEquals(emptyList<Any>(), alarms.scheduledAlarms)
    }

    /** R55-AV11 LV3: the wait is monotonic, so a wake-up while the wall clock is behind waits again. */
    @Test
    fun wakeUpBeforeTheWallClockReachesTheEndWaitsAgain() {
        published.value = running(plannedMs = 300_000)
        compose.mainClock.autoAdvance = false
        openSession()

        nowMs = anchorMs + 298_000
        compose.mainClock.advanceTimeBy(290_000, ignoreFrameDuration = true)
        compose.mainClock.advanceTimeByFrame()
        assertEquals(TimerSurfaceTiming.Running(endsAtMs = anchorMs + 300_000), shown)

        nowMs = anchorMs + 300_000
        compose.mainClock.advanceTimeBy(2_000)
        compose.mainClock.advanceTimeByFrame()

        assertEquals(TimerSurfaceTiming.PlannedEndPassed(plannedEndMs = anchorMs + 300_000), shown)
        assertEquals(emptyList<Any>(), alarms.scheduledAlarms)
    }

    private fun openSession() {
        compose.setContent {
            val state by published.collectAsState()
            shown = rememberWidgetSnapshot(context, state) { nowMs }.timing
        }
        compose.waitForIdle()
    }

    private fun running(plannedMs: Long) = AppState(
        timer = CanonicalTimer(
            id = "t1",
            phase = TimerPhase.ShortBreak,
            status = TimerStatus.Running,
            plannedDurationMs = plannedMs,
            elapsedAtAnchorMs = 0,
            anchorAt = "2026-01-01T00:00:00Z",
        ),
    )
}
