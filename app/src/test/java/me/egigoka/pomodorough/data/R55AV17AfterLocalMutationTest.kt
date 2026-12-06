package me.egigoka.pomodorough.data

import android.app.Application
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import me.egigoka.pomodorough.data.iroh.IrohNetworkState
import me.egigoka.pomodorough.data.iroh.IrohReplicationController
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV17: add and rename commit every step inside one workspace lock and then hand the room
 * one follow-up, once, when any step was saved. A refused edit hands it none. Two follow-ups
 * capture the room twice; none leaves the saved edit out of the room.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV17AfterLocalMutationTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val workspace = CoreThreadWorkspace()
    private val room = CountingRoom()

    @After
    fun tearDown() = workspace.close()

    @Test
    fun anAddThatSavesHandsTheRoomOneFollowUp() = runBlocking {
        val repository = roomProcess()

        assertEquals(1, room.followUpsOf { repository.addTask("Write") })
        assertEquals(1, room.followUpsOf { repository.addTask("Plan") })
        assertEquals(listOf("Plan", "Write"), repository.state.value.tasks.map { it.title }.sorted())
    }

    // An add of an existing title only selects that task: one follow-up when the selection
    // moved, none when the task was already selected.
    @Test
    fun anAddOfAnExistingTitleHandsTheRoomAFollowUpOnlyWhenTheSelectionMoves() = runBlocking {
        val repository = roomProcess("Write", "Plan")

        assertEquals(1, room.followUpsOf { repository.addTask("Write") })
        assertEquals(0, room.followUpsOf { repository.addTask("Write") })
        assertEquals(repository.taskId("Write"), repository.state.value.selectedTaskId)
    }

    // The selected task's rename saves the new record, the selection and the rename: still one
    // follow-up. The unselected task's rename saves two steps: one follow-up.
    @Test
    fun aRenameThatSavesHandsTheRoomOneFollowUp() = runBlocking {
        val repository = roomProcess("Plan", "Write")

        assertEquals(1, room.followUpsOf { repository.renameTask(repository.taskId("Write"), "Write 2") })
        assertEquals(1, room.followUpsOf { repository.renameTask(repository.taskId("Plan"), "Plan 2") })
        assertEquals(listOf("Plan 2", "Write 2"), repository.state.value.tasks.map { it.title }.sorted())
        assertEquals(repository.taskId("Write 2"), repository.state.value.selectedTaskId)
    }

    @Test
    fun aRefusedRenameHandsTheRoomNoFollowUp() = runBlocking {
        val repository = roomProcess("Plan")

        assertEquals(0, room.followUpsOf { repository.renameTask(repository.taskId("Plan"), "  ") })
        assertEquals(0, room.followUpsOf { repository.renameTask(repository.taskId("Plan"), "Plan") })
        assertEquals(listOf("Plan"), repository.state.value.tasks.map { it.title })
    }

    // The tasks are added before counting starts; the last one added is selected.
    private suspend fun roomProcess(vararg titles: String): TimerRepository =
        workspace.newProcess(replication = room).apply {
            initialize()
            titles.forEach { addTask(it) }
        }

    /** An Iroh room that only counts the follow-ups the repository hands it. */
    private class CountingRoom : IrohReplicationController {
        private val route = MutableStateFlow(IrohNetworkState(mode = ReplicationMode.IROH))
        private val followUps = AtomicInteger()
        override val state: StateFlow<IrohNetworkState> = route

        suspend fun followUpsOf(edit: suspend () -> Unit): Int {
            val before = followUps.get()
            edit()
            return followUps.get() - before
        }

        override suspend fun initialize() = Unit
        override suspend fun setMode(mode: ReplicationMode) {
            route.value = IrohNetworkState(mode = mode)
        }
        override suspend fun createRoom(name: String) = Unit
        override suspend fun joinRoom(invite: String) = Unit
        override suspend fun leaveRoom() = Unit
        override suspend fun refreshInvite() = Unit
        override suspend fun syncNow() = Unit
        override suspend fun afterLocalMutation() {
            followUps.incrementAndGet()
        }
        override suspend fun clearAccountData() = Unit
        override fun onForeground() = Unit
    }
}
