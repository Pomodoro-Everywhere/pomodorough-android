package me.egigoka.pomodorough.data

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import me.egigoka.pomodorough.data.local.LocalWorkspaceCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R55-AV20/AV23: the lock rules on their own, without Room or Shared Core. The repository tests in
 * [R55AV20AV23CancelledCommitTest] cover the same rules through real taps; these cover the cases a
 * tap cannot reach today: a nested lock entry, and a cancellation with nothing committed.
 */
class LocalMutationLockTest {
    private val followUps = AtomicInteger()
    private val lock = LocalMutationLock(LocalWorkspaceCoordinator()) { followUps.incrementAndGet() }
    private var tap: Job? = null

    @Test
    fun aCallerCancelledAfterItsCommitGetsOneFollowUp() = runBlocking {
        val cancelled = cancelledTap {
            lock.withLock {
                lock.commitAndInstall { Unit }
                cancelSelf()
            }
        }

        assertTrue(cancelled.isCancelled)
        assertEquals(1, followUps.get())
    }

    // The caller runs its own follow-up when nothing cancels it.
    @Test
    fun aCallerThatIsNotCancelledGetsNoHandOff() = runBlocking {
        lock.withLock { lock.commitAndInstall { Unit } }

        assertEquals(0, followUps.get())
    }

    @Test
    fun aCancellationWithNothingCommittedGetsNoFollowUp() = runBlocking {
        val cancelled = cancelledTap { lock.withLock { cancelSelf() } }

        assertTrue(cancelled.isCancelled)
        assertEquals(0, followUps.get())
    }

    // A nested entry passes through the held workspace lock; only the outermost entry hands off.
    @Test
    fun aNestedCommitCancelledInsideItsEntryGetsOneFollowUp() = runBlocking {
        val cancelled = cancelledTap {
            lock.withLock {
                lock.withLock {
                    lock.commitAndInstall { Unit }
                    cancelSelf()
                }
            }
        }

        assertTrue(cancelled.isCancelled)
        assertEquals(1, followUps.get())
    }

    @Test
    fun aCallerCancelledBeforeTheCommitCommitsNothing() = runBlocking {
        var committed = false
        val cancelled = cancelledTap {
            lock.withLock {
                tap?.cancel()
                lock.commitAndInstall { committed = true }
            }
        }

        assertTrue(cancelled.isCancelled)
        assertFalse(committed)
        assertEquals(0, followUps.get())
    }

    // Cancelled while it commits, the commit still finishes and counts as installed.
    @Test
    fun aCommitCancelledWhileItRunsFinishes() = runBlocking {
        var installed = false
        val cancelled = cancelledTap {
            lock.withLock {
                lock.commitAndInstall {
                    cancelSelf()
                    installed = true
                }
            }
        }

        assertTrue(cancelled.isCancelled)
        assertTrue(installed)
        assertEquals(1, followUps.get())
    }

    private suspend fun CoroutineScope.cancelledTap(action: suspend () -> Unit): Job {
        val started = launch(start = CoroutineStart.LAZY) { action() }
        tap = started
        started.start()
        started.join()
        return started
    }

    // Cancels the tap and reaches a suspension point, which throws where the tap is cancellable.
    private suspend fun cancelSelf() {
        checkNotNull(tap).cancel()
        yield()
    }
}
