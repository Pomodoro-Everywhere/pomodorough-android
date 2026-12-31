package me.egigoka.pomodorough.data.iroh

import android.app.Application
import kotlinx.coroutines.runBlocking
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class IrohAutoBreakAndPhaseAdvanceTest : OpenRoomTestCase() {
    @Test
    fun typedStartInIrohRoomAutoStartsShortBreakAtZeroEvenWhenNetworkSyncFails() = runBlocking {
        val (_, controller, repo) = createActiveIrohRepository()
        controller.syncFails = true

        repo.setAutoStart(true)
        assertTrue(repo.state.value.settings.autoStartBreaks)

        repo.submitStartText("1 AutoBreak Race", openEndedDefault = false)
        val runningFocus = repo.state.value.timer
        assertNotNull(runningFocus)
        assertEquals(TimerPhase.Focus, runningFocus!!.phase)
        assertEquals(TimerStatus.Running, runningFocus.status)
        assertEquals(60_000L, runningFocus.plannedDurationMs)

        // Advance clock to 00:00 and trigger expiry.
        nowMs += 60_500L
        assertTrue("Expired Iroh focus must finish cleanly", repo.finishExpiredTimer())

        val state = repo.state.value
        assertTrue(
            "Completed Focus must be recorded in history",
            state.history.any { it.timerId == runningFocus.id && it.status == TimerStatus.Completed },
        )
        assertEquals("Short break must auto-start at 00:00", TimerPhase.ShortBreak, state.timer?.phase)
        assertEquals(TimerStatus.Running, state.timer?.status)
        assertEquals(TimerPhase.ShortBreak, state.settings.selectedPhase)
        assertEquals(1, recordedActions("timer.finish").size)
        assertEquals(2, recordedActions("timer.start").size)
    }

    @Test
    fun aPeerEditAfterNaturalExpiryLeavesTheAutoBreakToTheTick() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()

        repo.setAutoStart(true)
        repo.submitStartText("1 AutoBreak Race", openEndedDefault = false)
        val runningFocus = requireNotNull(repo.state.value.timer)
        assertEquals(TimerStatus.Running, runningFocus.status)

        // The room syncs at 00:00, before finishExpiredTimer() ticks.
        nowMs += 60_500L
        val task = """{"type":"task.upsert","taskId":"36de63e9-1bc3-8f38-9d4c-db18ca594f7a","title":"Call dad"}"""
        peerEdits(store, nowMs to task)
        repo.reloadWorkspace(ReplicationMode.IROH)
        assertTrue(repo.state.value.tasks.any { it.title == "Call dad" })
        assertEquals("Only the tick ends the own session", runningFocus.id, repo.state.value.timer?.id)

        assertTrue(repo.finishExpiredTimer())

        val state = repo.state.value
        assertTrue(state.history.any { it.timerId == runningFocus.id && it.status == TimerStatus.Completed })
        assertEquals(
            "Auto-break must start even when the room synced after the expiry",
            TimerPhase.ShortBreak,
            state.timer?.phase,
        )
        assertEquals(TimerStatus.Running, state.timer?.status)
        assertEquals(TimerPhase.ShortBreak, state.settings.selectedPhase)
    }

    @Test
    fun naturalCompletionWithoutAutoStartAdvancesSelectedPhaseToShortBreakAndBackToFocus() = runBlocking {
        val (_, _, repo) = createActiveIrohRepository()
        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)

        repo.submitStartText("1 Focus Without AutoBreak", openEndedDefault = false)
        val focusId = requireNotNull(repo.state.value.timer?.id)
        nowMs += 60_500L
        assertTrue(repo.finishExpiredTimer())

        assertTrue(repo.state.value.history.any { it.timerId == focusId && it.status == TimerStatus.Completed })
        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)

        // Starting and completing the break advances selectedPhase back to Focus.
        repo.startSession(phase = TimerPhase.ShortBreak, plannedDurationMs = 60_000L, openEnded = false)
        nowMs += 60_500L
        assertTrue(repo.finishExpiredTimer())
        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)
    }

    @Test
    fun remotePeerFocusCompletionAdvancesSelectedPhaseToShortBreakAndLongBreakOnFourthFocus() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)

        // Remote Linux peer completes Focus #1 -> Android advances to ShortBreak.
        peerFinishesSession(store, "linux-focus-1", TimerPhase.Focus)
        repo.reloadWorkspace(ReplicationMode.IROH)
        assertEquals(1, repo.state.value.history.count { it.status == TimerStatus.Completed && it.phase == TimerPhase.Focus })
        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)

        // Remote Linux peer completes ShortBreak -> Android advances back to Focus.
        peerFinishesSession(store, "linux-break-1", TimerPhase.ShortBreak)
        repo.reloadWorkspace(ReplicationMode.IROH)
        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)

        // Remote Linux peer completes Focus #2, #3, #4 -> 4th focus of the day advances to LongBreak.
        peerFinishesSession(store, "linux-focus-2", TimerPhase.Focus)
        peerFinishesSession(store, "linux-focus-3", TimerPhase.Focus)
        peerFinishesSession(store, "linux-focus-4", TimerPhase.Focus)
        repo.reloadWorkspace(ReplicationMode.IROH)
        assertEquals(4, repo.state.value.history.count { it.status == TimerStatus.Completed && it.phase == TimerPhase.Focus })
        assertEquals(TimerPhase.LongBreak, repo.state.value.settings.selectedPhase)
    }

    @Test
    fun lateHistoricalCompletionDoesNotOverwriteNewerSelectedPhase() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        val olderStartMs = nowMs - 120_000L

        // Newer focus completes first -> advances to ShortBreak.
        peerFinishesSession(store, "linux-focus-new", TimerPhase.Focus)
        repo.reloadWorkspace(ReplicationMode.IROH)
        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)

        // Late-arriving older short_break completion must NOT overwrite ShortBreak back to Focus.
        peerFinishesSession(
            store, "old-break-1", TimerPhase.ShortBreak, startMs = olderStartMs, peerId = "device-offline",
            sawTheRoom = false,
        )
        repo.reloadWorkspace(ReplicationMode.IROH)
        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)
    }
}
