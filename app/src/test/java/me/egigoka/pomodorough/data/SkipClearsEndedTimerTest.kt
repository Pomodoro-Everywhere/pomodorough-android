package me.egigoka.pomodorough.data

import android.app.Application
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.jsonPrimitive
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A skip outside a room stores its clear and its phase together, in the queue or in the event log. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SkipClearsEndedTimerTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val workspaces = mutableListOf<PendingDeletionWorkspace>()

    @After
    fun tearDown() = workspaces.forEach(PendingDeletionWorkspace::close)

    private fun workspace(account: User? = null) = PendingDeletionWorkspace(account).also(workspaces::add)

    @Test
    fun skipQueuesOneClearAndSurvivesARestart() = runBlocking {
        val workspace = workspace()
        val repository = workspace.startProcess()
        repository.finishFocus()

        repository.skipPhase(TimerPhase.Focus, repository.state.value.skipTimerId)

        assertEquals(TimerPhase.Focus, repository.state.value.settings.selectedPhase)
        assertNull(repository.state.value.timer)
        assertNull(repository.state.value.notice)
        assertEquals(
            listOf(CommandType.Start, CommandType.Finish, CommandType.Clear), workspace.queuedCommandTypes(),
        )
        assertEquals(TimerPhase.Focus, workspace.startProcess().state.value.settings.selectedPhase)
    }

    @Test
    fun skipWithTheEventLogRecordsOneClear() = runBlocking {
        val workspace = workspace(account = User("user-1", "person@example.com", "Person", ""))
        workspace.activateEventLog()
        val repository = workspace.startProcess()
        repository.finishFocus()
        val noticeBefore = repository.state.value.notice

        repository.skipPhase(TimerPhase.Focus, repository.state.value.skipTimerId)

        assertEquals(TimerPhase.Focus, repository.state.value.settings.selectedPhase)
        assertNull(repository.state.value.timer)
        assertEquals(noticeBefore, repository.state.value.notice)
        val events = requireNotNull(EventLogRuntime.parseState(workspace.storedLocal())).pendingEvents.values
        val types = events.sortedBy { it.originSeq }.map { it.action.getValue("type").jsonPrimitive.content }
        assertEquals(listOf("timer.start", "timer.finish", "timer.clear"), types)
        assertEquals(TimerPhase.Focus, workspace.startProcess().state.value.settings.selectedPhase)
    }

    @Test
    fun skipDuringARunningSessionChangesNothing() = runBlocking {
        val workspace = workspace()
        val repository = workspace.startProcess()
        repository.toggleTimer()

        repository.skipPhase(TimerPhase.ShortBreak, repository.state.value.skipTimerId)

        assertEquals(TimerPhase.Focus, repository.state.value.settings.selectedPhase)
        assertEquals(listOf(CommandType.Start), workspace.queuedCommandTypes())
    }

    private suspend fun TimerRepository.finishFocus() {
        toggleTimer()
        finishTimer()
        assertEquals(TimerPhase.ShortBreak, state.value.settings.selectedPhase)
    }
}
