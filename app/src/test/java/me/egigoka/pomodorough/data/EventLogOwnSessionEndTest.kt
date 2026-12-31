package me.egigoka.pomodorough.data

import android.app.AlarmManager
import android.app.Application
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.jsonPrimitive
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The log completes a session that ran out. The device that started it must still record the end. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class EventLogOwnSessionEndTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    // The repository reads part of its time from the system clock, so the test runs in the past.
    @Volatile private var nowMs = System.currentTimeMillis() - 2 * 60 * 60_000L
    private val workspace = PendingDeletionWorkspace(
        account = User("user-1", "person@example.com", "Person", ""),
        clockMs = { nowMs },
    )

    @After
    fun tearDown() = workspace.close()

    @Test
    fun anEditAfterTheEndKeepsTheFinishAndTheBreak() = runBlocking {
        val repository = expiredFocusWithAutoBreaks()

        repository.markReportDone()

        repository.assertTheEndIsStillDue()
        assertTrue("the ended focus was not finished", repository.finishExpiredTimer())
        assertEquals(TimerPhase.ShortBreak, repository.state.value.timer?.phase)
        assertEquals(TimerStatus.Running, repository.state.value.timer?.status)
        assertEquals(listOf("timer.start", "timer.finish", "timer.start"), timerEvents())
    }

    @Test
    fun aRestartAfterSuchAnEditKeepsTheFinishAndTheBreak() = runBlocking {
        expiredFocusWithAutoBreaks().markReportDone()

        val restarted = workspace.startProcess()

        restarted.assertTheEndIsStillDue()
        assertTrue("the ended focus was not finished", restarted.finishExpiredTimer())
        assertEquals(TimerPhase.ShortBreak, restarted.state.value.timer?.phase)
        assertEquals(listOf("timer.start", "timer.finish", "timer.start"), timerEvents())
    }

    @Test
    fun aSessionThisDeviceNoLongerOwnsStaysEnded() = runBlocking {
        expiredFocusWithAutoBreaks()
        workspace.dropStoredTimerOwnership()
        workspace.startProcess().markReportDone()

        val restarted = workspace.startProcess()
        nowMs += 1_000L

        assertTrue("the ended focus blocks a new task", restarted.addTask("Plan week"))
        assertEquals(TimerStatus.Completed, restarted.state.value.history.single().status)
        assertEquals(listOf("timer.start"), timerEvents())
    }

    /** The in-app tick follows a running timer. The alarm fires when the app is closed. */
    private fun TimerRepository.assertTheEndIsStillDue() {
        assertEquals(TimerStatus.Running, state.value.timer?.status)
        val alarms = shadowOf(workspace.context.getSystemService(AlarmManager::class.java)).scheduledAlarms
        assertEquals(1, alarms.size)
    }

    private suspend fun expiredFocusWithAutoBreaks(): TimerRepository {
        workspace.activateEventLog()
        val repository = workspace.startProcess()
        repository.setAutoStart(true)
        assertTrue(repository.addTask("Write report"))
        nowMs += 1_000L
        repository.toggleTimer()
        assertEquals(TimerStatus.Running, repository.state.value.timer?.status)
        nowMs += requireNotNull(repository.state.value.timer).plannedDurationMs + 1_000L
        return repository
    }

    private suspend fun TimerRepository.markReportDone() {
        setTaskDone(state.value.tasks.single().id, true)
        assertEquals(1, eventTypes().count { it == "task.complete" })
    }

    private suspend fun timerEvents(): List<String> = eventTypes().filter { it.startsWith("timer.") }

    private suspend fun eventTypes(): List<String> =
        requireNotNull(EventLogRuntime.parseState(workspace.storedLocal())).pendingEvents.values
            .sortedBy { it.originSeq }
            .map { it.action.getValue("type").jsonPrimitive.content }
}
