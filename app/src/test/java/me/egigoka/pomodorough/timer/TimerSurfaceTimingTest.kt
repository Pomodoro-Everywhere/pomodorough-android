package me.egigoka.pomodorough.timer

import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class TimerSurfaceTimingTest {
    private val anchorMs = 1_767_225_600_000L // 2026-01-01T00:00:00Z

    @Test
    fun runningTimerEndsAtAnchorPlusRemainingPlan() {
        val timer = timer(TimerStatus.Running, plannedMs = 1_500_000, elapsedAtAnchorMs = 300_000)

        val timing = TimerSurfaceTiming.from(timer, nowMs = anchorMs + 120_000)

        assertEquals(TimerSurfaceTiming.Running(endsAtMs = anchorMs + 1_200_000), timing)
    }

    @Test
    fun pausedTimerKeepsRemainingIndependentOfClock() {
        val timer = timer(TimerStatus.Paused, plannedMs = 1_500_000, elapsedAtAnchorMs = 400_000)

        val timing = TimerSurfaceTiming.from(timer, nowMs = anchorMs + 999_999)

        assertEquals(TimerSurfaceTiming.Paused(remainingMs = 1_100_000), timing)
    }

    @Test
    fun completedOrMissingTimerIsIdle() {
        assertEquals(TimerSurfaceTiming.Idle, TimerSurfaceTiming.from(null, anchorMs))
        assertEquals(
            TimerSurfaceTiming.Idle,
            TimerSurfaceTiming.from(timer(TimerStatus.Completed, 60_000, 60_000), anchorMs),
        )
        assertEquals(
            TimerSurfaceTiming.Idle,
            TimerSurfaceTiming.from(timer(TimerStatus.Cancelled, 60_000, 0), anchorMs),
        )
    }

    // R55-AV11: past the planned end the timer is still running in stored state; the surface
    // keeps the planned end instead of moving the end to now.
    @Test
    fun expiredRunningTimerReportsItsPlannedEndPassed() {
        val timer = timer(TimerStatus.Running, plannedMs = 60_000, elapsedAtAnchorMs = 0)
        val nowMs = anchorMs + 90_000

        assertEquals(
            TimerSurfaceTiming.PlannedEndPassed(plannedEndMs = anchorMs + 60_000),
            TimerSurfaceTiming.from(timer, nowMs),
        )
    }

    @Test
    fun resumedTimerPlannedEndCountsTimeElapsedBeforeTheAnchor() {
        val timer = timer(TimerStatus.Running, plannedMs = 1_500_000, elapsedAtAnchorMs = 300_000)

        assertEquals(
            TimerSurfaceTiming.PlannedEndPassed(plannedEndMs = anchorMs + 1_200_000),
            TimerSurfaceTiming.from(timer, nowMs = anchorMs + 5_000_000),
        )
    }

    @Test
    fun plannedEndPassesExactlyAtTheEndAndNotAMillisecondBefore() {
        val timer = timer(TimerStatus.Running, plannedMs = 60_000, elapsedAtAnchorMs = 0)

        assertEquals(
            TimerSurfaceTiming.Running(endsAtMs = anchorMs + 60_000),
            TimerSurfaceTiming.from(timer, nowMs = anchorMs + 59_999),
        )
        assertEquals(
            TimerSurfaceTiming.PlannedEndPassed(plannedEndMs = anchorMs + 60_000),
            TimerSurfaceTiming.from(timer, nowMs = anchorMs + 60_000),
        )
    }

    @Test
    fun pausedTimerPastItsEndStaysPaused() {
        val timer = timer(TimerStatus.Paused, plannedMs = 60_000, elapsedAtAnchorMs = 60_000)

        assertEquals(TimerSurfaceTiming.Paused(remainingMs = 0), TimerSurfaceTiming.from(timer, anchorMs + 90_000))
    }

    @Test
    fun clockFormatRoundsUpLikeTheInAppCountdown() {
        assertEquals("25:00", TimerSurfaceTiming.formatClock(1_500_000))
        assertEquals("04:59", TimerSurfaceTiming.formatClock(298_200))
        assertEquals("00:01", TimerSurfaceTiming.formatClock(1))
        assertEquals("00:00", TimerSurfaceTiming.formatClock(0))
        assertEquals("00:00", TimerSurfaceTiming.formatClock(-5))
    }

    private fun timer(status: String, plannedMs: Long, elapsedAtAnchorMs: Long) = CanonicalTimer(
        id = "t1",
        phase = TimerPhase.Focus,
        status = status,
        plannedDurationMs = plannedMs,
        elapsedAtAnchorMs = elapsedAtAnchorMs,
        anchorAt = "2026-01-01T00:00:00Z",
    )
}
