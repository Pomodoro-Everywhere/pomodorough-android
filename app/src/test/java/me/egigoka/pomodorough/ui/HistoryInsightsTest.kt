package me.egigoka.pomodorough.ui

import java.time.LocalDate
import java.time.ZoneId
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.firstLocalFocus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryInsightsTest {
    private val day = LocalDate.of(2026, 3, 8)
    private val zone = ZoneId.of("America/New_York")
    private val start = day.atStartOfDay(zone)
    private val a = FocusTask("a", "Draft")
    private val b = FocusTask("b", "Publish")

    @Test
    fun timelineClipsOvernightBlocksAndUsesTheRealLengthOfASpringClockChangeDay() {
        val crossing = session("a", 1).copy(elapsedMs = 7_200_000L)
        val interrupted = session("b", 11).copy(status = TimerStatus.Cancelled)
        val old = session("old", 2).copy(elapsedMs = null)
        val blocks = dayBlocks(listOf(session("later", 25), interrupted, crossing, old, session("prev", 0)), day, zone)
        assertEquals(listOf(crossing, old, interrupted), blocks.map { it.item })
        assertEquals(0f, blocks.first().left, 0f)
        assertEquals(1f / 23f, blocks.first().right, 0.001f)
        assertNull(blocks[1].start)
        assertEquals(10f / 23f, blocks.last().left, 0.001f)
    }

    @Test
    fun weeklySummaryIncludesOnlyCompletionsInSevenLocalCalendarDays() {
        val rows = listOf(
            session("before", -145), session("first", -144), session("today", 22), session("tomorrow", 23),
            session("cancelled", 2).copy(status = TimerStatus.Cancelled),
            session("rest", 4).copy(phase = TimerPhase.ShortBreak),
        )
        assertEquals(listOf("first", "today"), weeklyFocus(rows, day, zone).map { it.id })
    }

    @Test
    fun continueRespectsCurrentSelectionActiveTimerAndCompletedOrUnavailableTasks() {
        val state = AppState(
            tasks = listOf(a, b), completedTaskIds = setOf(b.id),
            history = listOf(session("missing", 5), session(a.id, 1), session(b.id, 4)),
        )
        assertEquals(a, state.continuation())
        assertNull(state.copy(selectedTaskId = b.id).continuation())
        val paused = CanonicalTimer(
            id = "timer", phase = TimerPhase.Focus, status = TimerStatus.Paused, taskId = a.id,
            plannedDurationMs = 60_000, elapsedAtAnchorMs = 30_000, anchorAt = start.toInstant().toString(),
        )
        assertNull(state.copy(timer = paused).continuation())
        assertEquals(a.id, state.copy(timer = paused, selectedTaskId = b.id).displayedTaskId())
        assertNull(state.copy(timer = paused.copy(taskId = null), selectedTaskId = b.id).displayedTaskId())
    }

    @Test
    fun onlyTheFirstLocalFocusDefersAlertSetup() {
        val fresh = AppState(authStatus = AuthStatus.SignedOut)
        assertTrue(fresh.firstLocalFocus())
        assertFalse(fresh.copy(history = listOf(session("a", 1))).firstLocalFocus())
        assertFalse(fresh.copy(authStatus = AuthStatus.SignedIn).firstLocalFocus())
        assertFalse(fresh.copy(settings = TimerSettings(selectedPhase = TimerPhase.ShortBreak)).firstLocalFocus())
    }

    @Test
    fun activeWindowMagnifiesRecentWorkWithoutChangingTheDayOrHidingShortSessions() {
        val blocks = dayBlocks(listOf(session("a", 9), session("b", 10).copy(elapsedMs = null)), day, zone)
        val active = timelineWindow(blocks, day, zone, false)
        val full = timelineWindow(blocks, day, zone, true)
        assertEquals(blocks, full.blocks)
        assertEquals(23 * 3_600_000L, full.end - full.start)
        assertTrue(active.start < requireNotNull(blocks.first().start))
        assertTrue(active.end > blocks.last().end)
        assertTrue(active.blocks.first().right - active.blocks.first().left > 0.4f)
        assertEquals(active.blocks.last().left, active.blocks.last().right)
        val midnight = dayBlocks(listOf(session("old", 0).copy(elapsedMs = null)), day, zone)
        assertEquals(full.start, timelineWindow(midnight, day, zone, false).start)
    }

    @Test
    fun trendPreservesEmptyDaysAndCountsOnlyCompletedFocus() {
        val rows = listOf(session("a", -144), session("b", 22), session("c", 10).copy(status = TimerStatus.Cancelled))
        val days = focusByDay(weeklyFocus(rows, day, zone), day, zone)
        assertEquals(7, days.size)
        assertEquals(day.minusDays(6), days.keys.first())
        assertEquals(day, days.keys.last())
        assertEquals(listOf(rows.first(), rows[1]), days.values.flatten())
        assertEquals(5, days.values.count { it.isEmpty() })
    }

    private fun session(task: String, hours: Long) = HistoryItem(
        id = task, timerId = task, phase = TimerPhase.Focus, status = TimerStatus.Completed,
        plannedDurationMs = 7_200_000, elapsedMs = 3_600_000, taskId = task,
        endedAt = start.plusHours(hours).toInstant().toString(),
    )
}
