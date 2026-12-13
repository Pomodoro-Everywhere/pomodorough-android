package me.egigoka.pomodorough.data

import android.app.Application
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV24: task edits tapped while the workspace lock is busy (a sync, an Iroh capture or an
 * earlier tap holds it) queue behind it. Each edit must decide from the state its own lock entry
 * sees, so a burst ends where the same taps made one after the other end: no second upsert for
 * a title added twice, no selection moved back by a rename that read it too early, and no second
 * delete for a task deleted twice.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV24TaskEditRaceTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val workspace = CoreThreadWorkspace()
    private val sequential = CoreThreadWorkspace()

    @After
    fun tearDown() {
        workspace.close()
        sequential.close()
    }

    @Test
    fun queuedTaskStartsCannotRetargetTheFirstRun() = runBlocking {
        val repository = workspace.startProcess("Write", "Plan")
        repository.selectPhase(TimerPhase.ShortBreak)
        val target = repository.taskId("Write")
        val next = repository.taskId("Plan")

        burstBehindBusyLock({ repository.startFocusTask(target) }, { repository.startFocusTask(next) })

        val timer = repository.state.value.timer
        assertEquals(TimerStatus.Running, timer?.status)
        assertEquals(TimerPhase.Focus, timer?.phase)
        assertEquals(target, timer?.taskId)
    }

    @Test
    fun theSameTitleAddedTwiceWhileTheLockIsBusyQueuesOneUpsert() = runBlocking {
        val repository = workspace.startProcess("Plan")
        val oneByOne = sequential.startProcess("Plan")

        burstBehindBusyLock({ repository.addTask("Write") }, { repository.addTask("Write") })
        oneByOne.addTask("Write")
        oneByOne.addTask("Write")

        assertSameEnd(oneByOne, repository)
        assertEquals(listOf("Plan", "Write"), repository.state.value.tasks.map { it.title }.sorted())
        assertEquals(repository.taskId("Write"), repository.state.value.selectedTaskId)
    }

    // The rename reads whether its task is selected; the selection tapped right after it must
    // stay, as it does when the taps run one after the other.
    @Test
    fun aRenameRacingASelectionKeepsTheLaterSelection() = runBlocking {
        val repository = workspace.startProcess("Write", "Plan")
        val oneByOne = sequential.startProcess("Write", "Plan")
        repository.selectTask(repository.taskId("Write"))
        oneByOne.selectTask(oneByOne.taskId("Write"))

        burstBehindBusyLock(
            { repository.renameTask(repository.taskId("Write"), "Edit") },
            { repository.selectTask(repository.taskId("Plan")) },
        )
        oneByOne.renameTask(oneByOne.taskId("Write"), "Edit")
        oneByOne.selectTask(oneByOne.taskId("Plan"))

        assertSameEnd(oneByOne, repository)
        assertEquals(repository.taskId("Plan"), repository.state.value.selectedTaskId)
        assertEquals(listOf("Edit", "Plan"), repository.state.value.tasks.map { it.title }.sorted())
    }

    // The selection tapped just before the rename must stay: a rename that read the selection
    // when it was tapped, not in its own lock entry, would move it back to the renamed task.
    @Test
    fun aSelectionQueuedBeforeARenameStays() = runBlocking {
        val repository = workspace.startProcess("Write", "Plan")
        val oneByOne = sequential.startProcess("Write", "Plan")
        repository.selectTask(repository.taskId("Write"))
        oneByOne.selectTask(oneByOne.taskId("Write"))
        val writeId = repository.taskId("Write")
        val planId = repository.taskId("Plan")

        burstBehindBusyLock(
            { repository.selectTask(planId) },
            { repository.renameTask(writeId, "Edit") },
        )
        oneByOne.selectTask(oneByOne.taskId("Plan"))
        oneByOne.renameTask(oneByOne.taskId("Write"), "Edit")

        assertSameEnd(oneByOne, repository)
        assertEquals(planId, repository.state.value.selectedTaskId)
        assertEquals(listOf("Edit", "Plan"), repository.state.value.tasks.map { it.title }.sorted())
    }

    @Test
    fun aTaskDeletedTwiceWhileTheLockIsBusyQueuesOneDelete() = runBlocking {
        val repository = workspace.startProcess("Write", "Plan")
        val oneByOne = sequential.startProcess("Write", "Plan")
        val writeId = repository.taskId("Write")

        burstBehindBusyLock({ repository.deleteTask(writeId) }, { repository.deleteTask(writeId) })
        oneByOne.taskId("Write").let { id ->
            oneByOne.deleteTask(id)
            oneByOne.deleteTask(id)
        }

        assertSameEnd(oneByOne, repository)
        assertEquals(listOf("Plan"), repository.state.value.tasks.map { it.title })
        assertEquals(null, repository.state.value.notice)
    }

    // Another holder keeps the workspace lock while the taps start, so each tap queues on it in
    // the order made; the holder then lets them run.
    private suspend fun CoroutineScope.burstBehindBusyLock(vararg taps: suspend () -> Unit) {
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.IO) {
            workspace.coordinator.withLock {
                holding.complete(Unit)
                release.await()
            }
        }
        holding.await()
        val started = taps.map { tap -> launch(start = CoroutineStart.UNDISPATCHED) { tap() } }
        release.complete(Unit)
        (started + holder).joinAll()
    }

    private suspend fun assertSameEnd(oneByOne: TimerRepository, repository: TimerRepository) {
        assertEquals(sequential.outcome(oneByOne), workspace.outcome(repository))
        assertEquals(sequential.queuedTaskOperations(), workspace.queuedTaskOperations())
    }
}
