package me.egigoka.pomodorough.data

import android.app.Application
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import me.egigoka.pomodorough.tile.toggleTimerFromTile
import me.egigoka.pomodorough.timer.CompletionNotificationAction
import me.egigoka.pomodorough.timer.CompletionNotificationActionHandler
import me.egigoka.pomodorough.timer.CompletionNotificationOutcome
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
 * R55-AV16: the tile and the notification buttons can be the first caller in a cold process.
 * Their tap starts the repository from the main thread; startup and the tap must both run Core
 * off it, and the tap must apply to the stored workspace. The widget reaches the repository only
 * through the application object and Glance, so the emulator check covers it instead.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV16EntryPointStartupTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val workspace = CoreThreadWorkspace()

    @After
    fun tearDown() = workspace.close()

    @Test
    fun aTileTapInAColdProcessStartsTheStoredWorkspaceOffTheMainThread() = runBlocking {
        val repository = coldProcessWithStoredTask("Write")

        toggleTimerFromTile(repository)

        assertStartedTheStoredTask(repository)
    }

    @Test
    fun aNotificationStartInAColdProcessStartsTheStoredWorkspaceOffTheMainThread() = runBlocking {
        val repository = coldProcessWithStoredTask("Write")
        val handler = CompletionNotificationActionHandler(repository, stopAlert = {}, cancelNotification = {})

        val outcome = handler.handle(CompletionNotificationAction.StartNext, timerId = null)

        assertEquals(CompletionNotificationOutcome.Started, outcome)
        assertStartedTheStoredTask(repository)
    }

    private suspend fun coldProcessWithStoredTask(title: String): TimerRepository {
        workspace.startProcess(title).shutdownForTest()
        return workspace.newProcess()
    }

    private suspend fun assertStartedTheStoredTask(repository: TimerRepository) {
        assertTrue(repository.state.value.ready)
        assertEquals(TimerStatus.Running, repository.state.value.timer?.status)
        assertEquals(repository.taskId("Write"), repository.state.value.timer?.taskId)
        assertEquals(listOf(CommandType.Start), workspace.queuedCommandTypes())
        assertTrue("the cold start must reach Core", workspace.operations.isNotEmpty())
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
    }
}
