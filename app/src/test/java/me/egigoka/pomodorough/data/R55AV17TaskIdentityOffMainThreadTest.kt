package me.egigoka.pomodorough.data

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV17: add and rename derive the task identity from the typed title inside the workspace
 * lock that commits them, off the main thread. Rapid taps keep the order the user made them,
 * and the identity and the stored records stay as before.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV17TaskIdentityOffMainThreadTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val workspace = CoreThreadWorkspace()
    private val sequential = CoreThreadWorkspace()

    @After
    fun tearDown() {
        workspace.close()
        sequential.close()
    }

    @Test
    fun addDerivesTheIdentityOffTheMainThread() = runBlocking {
        val repository = workspace.startProcess()

        assertTrue(repository.addTask("Write report"))

        assertTrue("the add must reach Core", IdentityOperation in workspace.operations)
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
        assertEquals("Write report", repository.state.value.tasks.single { it.id == selectedId(repository) }.title)
    }

    @Test
    fun renameDerivesTheIdentityOffTheMainThread() = runBlocking {
        val repository = workspace.startProcess("Write report")
        repository.selectTask(repository.taskId("Write report"))
        workspace.mainThreadOperations.clear()
        workspace.operations.clear()

        repository.renameTask(repository.taskId("Write report"), "Write summary")

        assertTrue("the rename must reach Core", IdentityOperation in workspace.operations)
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
        assertEquals(listOf("Write summary"), repository.state.value.tasks.map { it.title })
        assertEquals(repository.taskId("Write summary"), selectedId(repository))
    }

    // An add of a title that names an existing task selects that task and keeps its identity.
    @Test
    fun addingAnExistingTitleSelectsTheExistingTask() = runBlocking {
        val repository = workspace.startProcess("Write", "Plan")
        val writeId = repository.taskId("Write")

        assertTrue(repository.addTask("Write"))

        assertEquals(listOf("Plan", "Write"), repository.state.value.tasks.map { it.title }.sorted())
        assertEquals(writeId, selectedId(repository))
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
    }

    @Test
    fun anInvalidTitleIsRefusedWithoutAQueuedOperation() = runBlocking {
        val repository = workspace.startProcess()

        assertEquals(false, repository.addTask("   "))

        assertEquals(emptyList<String>(), repository.state.value.tasks.map { it.title })
        assertEquals(emptyList<Pair<String, String?>>(), workspace.queuedTaskOperations())
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
    }

    // The rename saves the new record and then moves the selection to it. When the selection is
    // refused, the rename stops there: the old record stays selected, under a running timer it
    // may be the timer's task, so no rename operation may remove it.
    @Test
    fun aRenameWhoseSelectionIsRefusedKeepsTheSelectedTask() = runBlocking {
        val repository = workspace.startProcess("Write")
        repository.selectTask(repository.taskId("Write"))
        // After the identity, the first projection plans the new record and the second plans the
        // selection; Core refuses the second.
        workspace.refuseProjectionAfter(IdentityOperation, passing = 1)

        repository.renameTask(repository.taskId("Write"), "Edit")

        assertEquals("Core must refuse the selection", 1, workspace.refusals.get())
        assertEquals(listOf("Edit", "Write"), repository.state.value.tasks.map { it.title }.sorted())
        assertEquals(repository.taskId("Write"), selectedId(repository))
        assertEquals(
            listOf(TaskOperationType.Upsert to "Write", TaskOperationType.Upsert to "Edit"),
            workspace.queuedTaskOperations(),
        )
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
    }

    // The add selects the new task; the clear tapped right after it must win, as it does when
    // the taps run one after the other.
    @Test
    fun anAddFollowedByAQuickClearOfTheSelectionKeepsTapOrder() = runBlocking {
        val repository = workspace.startProcess("Plan")
        val oneByOne = sequential.startProcess("Plan")

        burst({ repository.addTask("Write") }, { repository.selectTask(null) })
        oneByOne.addTask("Write")
        oneByOne.selectTask(null)

        assertEquals(sequential.outcome(oneByOne), workspace.outcome(repository))
        assertEquals(null, repository.state.value.selectedTaskId)
        assertEquals(oneByOne.taskId("Write"), repository.taskId("Write"))
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
    }

    // A rename moves the selection to the renamed task; a selection tapped right after it must
    // win, as it does when the taps run one after the other.
    @Test
    fun aRenameFollowedByAQuickSelectionKeepsTapOrder() = runBlocking {
        val repository = workspace.startProcess("Write", "Plan")
        val oneByOne = sequential.startProcess("Write", "Plan")
        repository.selectTask(repository.taskId("Write"))
        oneByOne.selectTask(oneByOne.taskId("Write"))

        burst(
            { repository.renameTask(repository.taskId("Write"), "Edit") },
            { repository.selectTask(repository.taskId("Plan")) },
        )
        oneByOne.renameTask(oneByOne.taskId("Write"), "Edit")
        oneByOne.selectTask(oneByOne.taskId("Plan"))

        assertEquals(sequential.outcome(oneByOne), workspace.outcome(repository))
        assertEquals(repository.taskId("Plan"), selectedId(repository))
        assertEquals(oneByOne.taskId("Edit"), repository.taskId("Edit"))
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
    }

    private suspend fun CoroutineScope.burst(vararg taps: suspend () -> Unit) =
        taps.map { tap -> launch(start = CoroutineStart.UNDISPATCHED) { tap() } }.joinAll()

    private fun selectedId(repository: TimerRepository) = repository.state.value.selectedTaskId

    private companion object {
        const val IdentityOperation = "task.identity.v1"
    }
}
