package me.egigoka.pomodorough.data

import android.app.AlarmManager
import android.app.Application
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    private val user = User("user-1", "person@example.com", "Person", "")
    private val workspace = PendingDeletionWorkspace(
        account = user,
        online = true,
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

    @Test
    fun aFocusFinishedLateStartsItsBreakWhenItEnded() = runBlocking {
        val repository = expiredFocusWithAutoBreaks()
        val focusEndMs = requireNotNull(repository.state.value.timer).let { it.startedAtMs() + it.plannedDurationMs }
        nowMs += 60_000L

        assertTrue("the ended focus was not finished", repository.finishExpiredTimer())

        val state = repository.state.value
        assertEquals(TimerPhase.ShortBreak, state.timer?.phase)
        assertEquals(TimerStatus.Running, state.timer?.status)
        assertEquals(focusEndMs + 1, state.timer?.startedAtMs())
        assertEquals(focusEndMs, Instant.parse(state.history.single().endedAt).toEpochMilli())
        assertEquals(1, scheduledAlarms().size)
    }

    @Test
    fun aBreakThatRanOutBeforeTheAppWasOpenedIsOnlyRecorded() = runBlocking {
        val repository = expiredFocusWithAutoBreaks()
        val focusEndMs = requireNotNull(repository.state.value.timer).let { it.startedAtMs() + it.plannedDurationMs }
        nowMs += 30 * 60_000L

        assertTrue("the ended focus was not finished", repository.finishExpiredTimer())

        for (process in listOf(repository, workspace.startProcess())) {
            val state = process.state.value
            assertFalse("the break still runs", state.timer?.status == TimerStatus.Running)
            assertEquals(TimerPhase.Focus, state.settings.selectedPhase)
            assertEquals(
                listOf(focusEndMs + 1 + 5 * 60_000L, focusEndMs),
                state.history.map { Instant.parse(it.endedAt).toEpochMilli() },
            )
            assertFalse("the break ended again", process.finishExpiredTimer())
            assertEquals(0, scheduledAlarms().size)
        }
        assertEquals(listOf("timer.start", "timer.finish", "timer.start"), timerEvents())
    }

    @Test
    fun aServerThatCompactedPastTheEndKeepsTheFinishAndTheBreak() = runBlocking {
        val repository = expiredFocusWithAutoBreaks()
        workspace.service.account = user
        workspace.service.eventLog = CompactingServer()

        repository.performBackgroundSync()

        assertEquals("the server did not take the session", emptyList<String>(), timerEvents())
        repository.assertTheEndIsStillDue()
        // An automatic upload would take the finish and the break out of the pending events.
        workspace.service.eventLog = null
        assertTrue("the ended focus was not finished", repository.finishExpiredTimer())
        assertEquals(TimerPhase.ShortBreak, repository.state.value.timer?.phase)
        assertEquals(TimerStatus.Running, repository.state.value.timer?.status)
        assertEquals(listOf("timer.finish", "timer.start"), timerEvents())
    }

    /** Accepts every push, adds an edit of another device and reports the whole log as compacted. */
    private inner class CompactingServer : PendingDeletionWorkspace.EventLogServer {
        private var edits = 0L

        override suspend fun sync(request: SyncV2Request): SyncV2Response {
            val accepted = request.push.mapIndexed { index, event -> event.copy(seq = request.afterSeq + index + 1) }
            val headSeq = request.afterSeq + accepted.size + 1
            val edit = SyncV2Event(headSeq, "peer-$headSeq", "peer", ++edits, nowMs, buildJsonObject {
                put("type", "pref.autoStart"); put("enabled", true)
            })
            return SyncV2Response(
                serverTimeMs = nowMs,
                logEpoch = request.expectedLogEpoch,
                headSeq = headSeq,
                baseSeq = request.afterSeq,
                compactedSeq = headSeq,
                acks = accepted.map { SyncV2Ack(it.id, "accepted", it.seq) },
                events = accepted + edit,
            )
        }

        override suspend fun segment(segmentId: String): JsonObject = throw IOException("offline")
    }

    private fun CanonicalTimer.startedAtMs() = Instant.parse(anchorAt).toEpochMilli()

    private fun scheduledAlarms() =
        shadowOf(workspace.context.getSystemService(AlarmManager::class.java)).scheduledAlarms

    /** The in-app tick follows a running timer. The alarm fires when the app is closed. */
    private fun TimerRepository.assertTheEndIsStillDue() {
        assertEquals(TimerStatus.Running, state.value.timer?.status)
        assertEquals(1, scheduledAlarms().size)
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
