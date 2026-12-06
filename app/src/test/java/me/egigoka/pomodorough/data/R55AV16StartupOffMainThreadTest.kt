package me.egigoka.pomodorough.data

import android.app.Application
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV16: startup loads and projects the workspace off the main thread, inside the workspace
 * lock, and publishes a ready state only after the first projection. Under Robolectric the test
 * thread is the main looper's thread, so startup is called from the main thread, as the view
 * model's Main.immediate scope calls it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV16StartupOffMainThreadTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val workspace = CoreThreadWorkspace()
    private val sequential = CoreThreadWorkspace()

    @After
    fun tearDown() {
        workspace.close()
        sequential.close()
    }

    @Test
    fun startupRunsCoreOffTheMainThreadAndIsReadyOnlyAfterTheFirstProjection() = runBlocking {
        val repository = workspace.newProcess()
        workspace.blockNext(ProjectionOperation)

        val startup = launch(start = CoroutineStart.UNDISPATCHED) { repository.initialize() }

        assertTrue("startup must reach Core", withContext(Dispatchers.IO) { workspace.awaitBlocked() })
        assertFalse("startup must not be ready before the first projection", repository.state.value.ready)
        workspace.releaseBlocked()
        withTimeout(TimeoutMs) { startup.join() }
        assertTrue("startup must be ready after the first projection", repository.state.value.ready)
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
    }

    @Test
    fun startupOfAWorkspaceWithTasksAndQueuedCommandsRunsCoreOffTheMainThread() = runBlocking {
        workspace.startProcess("Write", "Plan").apply {
            selectTask(taskId("Write"))
            toggleTimer()
            toggleTimer()
            shutdownForTest()
        }
        workspace.mainThreadOperations.clear()

        val repository = workspace.newProcess()
        repository.initialize()

        assertTrue(repository.state.value.ready)
        assertEquals(listOf("Plan", "Write"), repository.state.value.tasks.map { it.title }.sorted())
        assertEquals(listOf("start", "pause"), workspace.queuedCommandTypes())
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
    }

    // The loading state ends with the first projection: no state that leaves the loading screen
    // may show a workspace without its stored tasks and timer.
    @Test
    fun noReadyStateIsPublishedBeforeTheFirstProjection() = runBlocking {
        workspace.startProcess("Write").apply {
            selectTask(taskId("Write"))
            toggleTimer()
            shutdownForTest()
        }
        val repository = workspace.newProcess()
        val readyStates = CopyOnWriteArrayList<AppState>()
        val collector = launch(Dispatchers.Unconfined) {
            repository.state.collect { if (it.ready) readyStates += it }
        }

        repository.initialize()
        collector.cancel()

        assertTrue("startup must publish a ready state", readyStates.isNotEmpty())
        readyStates.forEach { state ->
            assertEquals(listOf("Write"), state.tasks.map { it.title })
            assertEquals(TimerStatus.Running, state.timer?.status)
        }
    }

    // An Iroh capture holds the same workspace lock. It must not read or write the workspace
    // between startup's load and its first projection, and a tap made while startup projects
    // is applied after it, not lost.
    @Test
    fun aWorkspaceCaptureAndATapDuringStartupWaitForTheFirstProjection() = runBlocking {
        val repository = workspace.newProcess()
        workspace.blockNext(ProjectionOperation)
        val startup = launch(start = CoroutineStart.UNDISPATCHED) { repository.initialize() }
        assertTrue(withContext(Dispatchers.IO) { workspace.awaitBlocked() })

        // Both contenders start undispatched, so each has reached its first suspension when its
        // launch returns. One that got the lock has been handed to the workspace dispatcher by
        // then; one that waits for the lock has not.
        val handoffsBefore = workspace.workspaceHandoffs.count()
        val readyAtCapture = CompletableDeferred<Boolean>()
        val capture = launch(start = CoroutineStart.UNDISPATCHED) {
            workspace.coordinator.withLock { readyAtCapture.complete(repository.state.value.ready) }
        }
        val tap = launch(start = CoroutineStart.UNDISPATCHED) { repository.toggleTimer() }
        assertEquals("the capture and the tap must wait for the lock", handoffsBefore, workspace.workspaceHandoffs.count())
        assertFalse("the capture must wait for the first projection", readyAtCapture.isCompleted)

        workspace.releaseBlocked()
        withTimeout(TimeoutMs) { joinAll(startup, capture, tap) }
        assertTrue("the capture must see the projected workspace", readyAtCapture.await())
        assertEquals(listOf("start"), workspace.queuedCommandTypes())
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
    }

    // Lock order: the workspace lock, then the initialization lock. A holder of the workspace
    // lock that starts the repository re-enters the workspace lock, while a second startup waits
    // for the workspace lock without holding the initialization lock. The opposite order deadlocks.
    @Test
    fun startupFromInsideTheWorkspaceLockWhileAnotherStartupWaitsDoesNotDeadlock() = runBlocking {
        val repository = workspace.newProcess()
        val holding = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.IO) {
            workspace.coordinator.withLock {
                holding.complete(Unit)
                proceed.await()
                repository.initialize()
            }
        }
        holding.await()
        // Undispatched, the second startup is parked at the workspace lock when launch returns.
        val handoffsBefore = workspace.workspaceHandoffs.count()
        val startup = launch(start = CoroutineStart.UNDISPATCHED) { repository.initialize() }
        assertEquals("the second startup must wait for the lock", handoffsBefore, workspace.workspaceHandoffs.count())

        proceed.complete(Unit)
        withTimeout(TimeoutMs) { joinAll(holder, startup) }
        assertTrue(repository.state.value.ready)
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
    }

    // A startup that waited for the workspace lock while another one loaded the workspace finds it
    // started inside the lock. It must not load and project the workspace a second time, so the
    // pair dispatches what one startup followed by a started call dispatches.
    @Test
    fun aStartupThatWaitedForTheLockDoesNotLoadTheWorkspaceAgain() = runBlocking {
        sequential.newProcess().apply {
            initialize()
            initialize()
        }
        val repository = workspace.newProcess()
        workspace.blockNext(ProjectionOperation)
        val first = launch(start = CoroutineStart.UNDISPATCHED) { repository.initialize() }
        assertTrue("the first startup must reach Core", withContext(Dispatchers.IO) { workspace.awaitBlocked() })
        val handoffsBefore = workspace.workspaceHandoffs.count()
        val second = launch(start = CoroutineStart.UNDISPATCHED) { repository.initialize() }
        assertEquals("the second startup must wait for the lock", handoffsBefore, workspace.workspaceHandoffs.count())

        workspace.releaseBlocked()
        withTimeout(TimeoutMs) { joinAll(first, second) }
        assertTrue(repository.state.value.ready)
        assertEquals(sequential.operations.sorted(), workspace.operations.sorted())
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
    }

    // Many startups at once, for example the activity, a widget and a tile in one process,
    // all finish ready and none of them runs Core on the main thread.
    @Test
    fun concurrentStartupsAllFinishOffTheMainThread() = runBlocking {
        val repository = workspace.newProcess()

        val startups = List(StartupCount) { index ->
            if (index % 2 == 0) {
                launch(start = CoroutineStart.UNDISPATCHED) { repository.initialize() }
            } else {
                launch(Dispatchers.IO) { repository.initialize() }
            }
        }
        withTimeout(TimeoutMs) { startups.joinAll() }

        assertTrue(repository.state.value.ready)
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
    }

    private companion object {
        const val ProjectionOperation = "projection.apply.v2"
        const val TimeoutMs = 30_000L
        const val StartupCount = 8
    }
}
