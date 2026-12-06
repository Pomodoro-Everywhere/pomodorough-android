package me.egigoka.pomodorough.data.local

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R55-AV13: a locked workspace action runs on the coordinator's dispatcher, never on the caller's
 * thread, and the lock still admits actions one at a time in call order.
 */
class LocalWorkspaceCoordinatorTest {
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "workspace-test").apply { isDaemon = true }
    }
    private val workspaceDispatcher = executor.asCoroutineDispatcher()
    private val callerExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "caller-test").apply { isDaemon = true }
    }
    private val callerDispatcher = callerExecutor.asCoroutineDispatcher()

    @After
    fun stopExecutor() {
        executor.shutdownNow()
        callerExecutor.shutdownNow()
    }

    @Test
    fun actionRunsOnTheWorkspaceDispatcherAndNotOnTheCallerThread() {
        val coordinator = LocalWorkspaceCoordinator(workspaceDispatcher)
        val caller = Thread.currentThread()
        val actionThread = runBlocking { coordinator.withLock { Thread.currentThread() } }
        assertNotSame("the action must leave the caller's thread", caller, actionThread)
        val name = actionThread.name
        // Coroutine debug mode can still append " @coroutine#..." until the worker restores its name.
        assertTrue(
            "the action must run on workspace-test, got $name",
            name == "workspace-test" || name.startsWith("workspace-test ")
        )
    }

    @Test
    fun productionDefaultLeavesTheCallerThread() {
        val caller = Thread.currentThread()
        val actionThread = runBlocking { LocalWorkspaceCoordinator().withLock { Thread.currentThread() } }
        assertNotSame("the default dispatcher must not run the action inline", caller, actionThread)
    }

    // A dispatcher that runs its newest task first. If the lock were taken after the switch,
    // the last caller would win the lock; taken before it, the callers keep their order.
    @Test
    fun actionsEnterInCallOrderEvenWhenTheDispatcherReordersTasks() = runBlocking {
        val dispatcher = NewestFirstDispatcher()
        val coordinator = LocalWorkspaceCoordinator(dispatcher)
        val entered = mutableListOf<Int>()
        val callers = (1..4).map { index ->
            launch(start = CoroutineStart.UNDISPATCHED) { coordinator.withLock { entered += index } }
        }
        while (callers.any { !it.isCompleted }) {
            dispatcher.runNewest()
            yield()
        }
        assertEquals(listOf(1, 2, 3, 4), entered)
    }

    @Test
    fun aSecondActionWaitsWhileTheFirstIsSuspended() = runBlocking {
        val coordinator = LocalWorkspaceCoordinator(workspaceDispatcher)
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val events = CopyOnWriteArrayList<String>()
        val first = launch {
            coordinator.withLock {
                events += "first-start"
                firstEntered.complete(Unit)
                releaseFirst.await()
                events += "first-end"
            }
        }
        firstEntered.await()
        val second = launch { coordinator.withLock { events += "second" } }
        repeat(20) { yield() }
        assertEquals(listOf("first-start"), events.toList())
        releaseFirst.complete(Unit)
        withTimeout(5_000) { first.join(); second.join() }
        assertEquals(listOf("first-start", "first-end", "second"), events.toList())
    }

    @Test
    fun aNestedLockOnTheSameCoordinatorRunsInline() = runBlocking {
        val coordinator = LocalWorkspaceCoordinator(workspaceDispatcher)
        val threads = withTimeout(5_000) {
            coordinator.withLock {
                val outer = Thread.currentThread()
                outer to coordinator.withLock { Thread.currentThread() }
            }
        }
        assertSame(threads.first, threads.second)
    }

    // The nested call is recognised by the coroutine context, not by the thread, so a nested call
    // made after the action moved to another thread still runs inline instead of deadlocking.
    @Test
    fun aNestedLockAfterAThreadHopRunsInline() = runBlocking {
        val coordinator = LocalWorkspaceCoordinator(workspaceDispatcher)
        val nested = withTimeoutOrNull(5_000) {
            coordinator.withLock { withContext(callerDispatcher) { coordinator.withLock { Thread.currentThread().name } } }
        }
        // Coroutine debug mode appends the coroutine name to the thread name.
        assertTrue("the nested action must run inline on the hopped-to thread, got $nested",
            nested?.startsWith("caller-test") == true)
    }

    @Test
    fun aNestedCallOnAnotherCoordinatorWaitsForThatCoordinatorsLock() = runBlocking {
        val outer = LocalWorkspaceCoordinator(workspaceDispatcher)
        val other = LocalWorkspaceCoordinator()
        val otherHeld = CompletableDeferred<Unit>()
        val releaseOther = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.IO) {
            other.withLock {
                otherHeld.complete(Unit)
                releaseOther.await()
            }
        }
        otherHeld.await()
        val nested = async(Dispatchers.IO) { outer.withLock { withTimeoutOrNull(500) { other.withLock { "entered" } } } }
        val entered = nested.await()
        releaseOther.complete(Unit)
        holder.join()
        assertNull("another coordinator's lock must not be skipped", entered)
    }

    // The lock is released on the caller's thread when the caller resumes, so the caller's code
    // right after the lock runs before the next action starts, as it did when actions ran on the
    // caller's thread. A busy caller thread therefore delays the next action (see the KDoc).
    @Test
    fun theLockIsReleasedWhenTheCallerThreadRunsAgain() = runBlocking {
        val coordinator = LocalWorkspaceCoordinator(workspaceDispatcher)
        val actionEntered = CountDownLatch(1)
        val finishAction = CountDownLatch(1)
        val callerBusy = CountDownLatch(1)
        val first = launch(callerDispatcher) {
            coordinator.withLock {
                actionEntered.countDown()
                finishAction.await(5, TimeUnit.SECONDS)
            }
        }
        assertTrue(withContext(Dispatchers.IO) { actionEntered.await(5, TimeUnit.SECONDS) })
        callerExecutor.execute { callerBusy.await(10, TimeUnit.SECONDS) }
        finishAction.countDown()
        val whileCallerBusy = withContext(Dispatchers.IO) { withTimeoutOrNull(1_000) { coordinator.withLock { "entered" } } }
        callerBusy.countDown()
        val afterCallerRan = withContext(Dispatchers.IO) { withTimeout(5_000) { coordinator.withLock { "entered" } } }
        first.join()
        assertNull("the next action must wait until the caller has resumed", whileCallerBusy)
        assertEquals("entered", afterCallerRan)
    }

    // R55-AV20 and R55-AV23 own what a cancelled tap leaves behind. This pins only that a
    // cancelled caller never leaves the lock held.
    @Test
    fun aCallerCancelledDuringItsActionReleasesTheLock() = runBlocking {
        val coordinator = LocalWorkspaceCoordinator(workspaceDispatcher)
        val actionEntered = CountDownLatch(1)
        val finishAction = CountDownLatch(1)
        val caller = launch(Dispatchers.IO) {
            coordinator.withLock {
                actionEntered.countDown()
                finishAction.await(5, TimeUnit.SECONDS)
            }
        }
        assertTrue(withContext(Dispatchers.IO) { actionEntered.await(5, TimeUnit.SECONDS) })
        caller.cancel()
        finishAction.countDown()
        caller.join()
        assertTrue(caller.isCancelled)
        assertEquals("entered", withTimeoutOrNull(5_000) { coordinator.withLock { "entered" } })
    }

    @Test
    fun anActionFailureReachesTheCallerAndReleasesTheLock() = runBlocking {
        val coordinator = LocalWorkspaceCoordinator(workspaceDispatcher)
        val failure = IOException("workspace write refused")
        val thrown = runCatching { coordinator.withLock<Unit> { throw failure } }.exceptionOrNull()
        // With JVM assertions on, coroutines rethrow a copy with a recovered stack trace whose
        // cause is the original; without them (release builds) the original itself arrives.
        assertTrue("the caller must receive the action's failure", thrown === failure || thrown?.cause === failure)
        assertEquals(failure.message, thrown?.message)
        assertTrue(withTimeout(5_000) { coordinator.withLock { true } })
    }

    private class NewestFirstDispatcher : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(tasks) { tasks.addLast(block) }
        }

        fun runNewest() {
            val task = synchronized(tasks) { tasks.removeLastOrNull() } ?: return
            task.run()
        }
    }
}
