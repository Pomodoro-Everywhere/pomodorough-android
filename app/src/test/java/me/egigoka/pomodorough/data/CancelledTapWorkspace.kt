package me.egigoka.pomodorough.data

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import me.egigoka.pomodorough.data.api.PomodoroughService
import me.egigoka.pomodorough.data.iroh.IrohNetworkState
import me.egigoka.pomodorough.data.iroh.IrohReplicationController
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** The three ways a workspace replicates its local changes. */
internal enum class TapMode {
    // Signed out and offline: the change stays on the device.
    Local,

    // Signed in and online: the follow-up asks the centralized sync to send the change.
    Cloud,

    // An Iroh room: the follow-up asks the room to capture the change.
    Iroh,
}

/**
 * R55-AV20/AV23 harness: one workspace in [mode] with real Room and the real Shared Core. A tap
 * can be cancelled before its commit (inside Core), at a commit step ([CommitCancellation]), or
 * as its follow-up starts. A process restarted over the same storage, offline, is the reference
 * for what storage holds.
 */
internal class CancelledTapWorkspace(val mode: TapMode) {
    val workspace = CoreThreadWorkspace(account = CloudAccount.takeIf { mode == TapMode.Cloud })
    val commits = workspace.cancellableCommits()
    val room = CaptureCountingRoom()
    val server = CountingSyncServer(CloudAccount)
    lateinit var repository: TimerRepository
        private set

    /**
     * Starts the process, adds [taskTitles], and lets the startup sync finish. The server holds
     * the first sync that sends operations, so a cloud workspace starts with no task.
     */
    suspend fun start(vararg taskTitles: String): TimerRepository {
        check(mode != TapMode.Cloud || taskTitles.isEmpty()) { "a cloud workspace starts with no task" }
        repository = workspace.newProcess(
            replication = room.takeIf { mode == TapMode.Iroh },
            dao = commits,
            api = server,
            online = mode == TapMode.Cloud,
        )
        repository.initialize()
        taskTitles.forEach { repository.addTask(it) }
        if (mode == TapMode.Cloud) {
            assertEquals(AuthStatus.SignedIn, repository.state.value.authStatus)
            awaitCondition { repository.state.value.syncStatus == SyncStatus.Synced }
            check(server.operationSyncs.get() == 0) { "the startup sync must send no operation" }
        }
        room.attempts.set(0)
        room.captures.set(0)
        return repository
    }

    /** Cancels [action] at [step] of its next commit. */
    suspend fun CoroutineScope.cancelAtCommit(step: CommitCancellation, action: suspend () -> Unit) {
        commits.cancellation = step
        val tap = launch(start = CoroutineStart.LAZY) { action() }
        commits.tap = tap
        tap.start()
        tap.join()
        assertTrue("the tap must be cancelled", tap.isCancelled)
        assertEquals("the commit must reach the cancellation step", 1, commits.cancelledCommits)
    }

    /**
     * Cancels [action] while Shared Core decides its change, before anything is committed. The tap
     * is held as it reserves its hybrid clock inside the workspace lock. A projection never ticks
     * the clock, and a sync ticks it only on an answer, after [start] waited for the startup sync,
     * so nothing in the background can take the block. The wait for the tap to reach Core runs off
     * this thread, which the tap may still need on its way.
     */
    suspend fun CoroutineScope.cancelBeforeCommit(action: suspend () -> Unit) {
        workspace.blockNext("hlc.tick.v1")
        val tap = launch(start = CoroutineStart.UNDISPATCHED) { action() }
        assertTrue("the tap must reach Core", withContext(Dispatchers.IO) { workspace.awaitBlocked() })
        tap.cancel()
        workspace.releaseBlocked()
        tap.join()
        assertTrue("the tap must be cancelled", tap.isCancelled)
    }

    /**
     * Cancels [action] after its change is installed, as its follow-up starts: the room's capture
     * then reaches its first suspension point in a cancelled caller.
     */
    suspend fun CoroutineScope.cancelAtFollowUp(action: suspend () -> Unit) {
        check(mode == TapMode.Iroh) { "only the room capture suspends in the follow-up" }
        val tap = launch(start = CoroutineStart.LAZY) { action() }
        room.cancelAtNextCapture = tap
        tap.start()
        tap.join()
        assertTrue("the tap must be cancelled", tap.isCancelled)
        assertEquals("the follow-up must start once in the tap", null, room.cancelAtNextCapture)
    }

    /**
     * Runs [action] while every room capture times out with its own cancellation; [action]'s
     * caller is never cancelled. Returns the capture attempts seen by the end of
     * [RetryWindowMs] after the tap, or as soon as a second attempt starts. Without a hand-off
     * nothing can start another attempt, so the count stays 1 for the whole window; a retry,
     * looping or spaced by a back-off shorter than the window, shows as a second attempt.
     */
    suspend fun CoroutineScope.captureAttemptsWhileTimingOut(action: suspend () -> Unit): Int {
        check(mode == TapMode.Iroh) { "only a room capture can time out" }
        room.timingOut = true
        val tap = launch { action() }
        tap.join()
        withTimeoutOrNull(RetryWindowMs) {
            while (room.attempts.get() <= 1) delay(20)
        }
        room.timingOut = false
        return room.attempts.get()
    }

    /**
     * Memory shows what storage holds: a restarted offline process loads the same state. Returns
     * that stored state. A signed-in process restarted offline shows nothing until its account
     * answers, so a cloud workspace compares with [uncancelled]: what the same tap shows, and
     * stores, when nothing cancels it.
     */
    suspend fun assertMemoryMatchesStorage(uncancelled: suspend () -> List<Any?>): List<Any?> {
        if (mode == TapMode.Cloud) {
            val expected = uncancelled()
            assertEquals(expected, shown())
            return expected
        }
        val restarted = workspace.newProcess(replication = CaptureCountingRoom().takeIf { mode == TapMode.Iroh })
        restarted.initialize()
        val stored = shown(restarted)
        assertEquals(stored, shown())
        return stored
    }

    /** What [process] shows, and what waits to sync: timer, selection, queues, settings and tasks. */
    suspend fun shown(process: TimerRepository = repository): List<Any?> =
        workspace.outcome(process) + listOf(process.state.value.settings, process.state.value.tasks.map { it.title })

    /**
     * The follow-ups the change got. A cancelled tap's follow-up runs on the repository scope, so
     * the count waits for [expected] first. In a room, one uncancelled tap then runs with its own
     * follow-up in line: a second hand-off of the cancelled tap would show by then.
     */
    suspend fun followUps(expected: Int): Int {
        if (mode == TapMode.Cloud) {
            awaitCondition { server.operationSyncs.get() >= expected }
            return server.operationSyncs.get()
        }
        awaitCondition { room.captures.get() >= expected }
        repository.setAutoStart(!repository.state.value.settings.autoStartBreaks)
        return room.captures.get() - 1
    }

    fun close() = workspace.close()

    companion object {
        val CloudAccount = User("account-a", "a@example.test", "A", "")

        // Longer than any plausible retry back-off: a retry 1 s after a timeout still shows.
        const val RetryWindowMs = 2_500L
    }
}

/**
 * An Iroh room with no peer that counts the captures that started ([attempts]) and the ones that
 * finished ([captures]). [cancelAtNextCapture] is cancelled as the next capture starts, which then
 * suspends as the real capture does. While [timingOut] is set, every capture ends with a
 * cancellation of its own, as a transport timeout does, and the caller stays active.
 */
internal class CaptureCountingRoom : IrohReplicationController {
    private val route = MutableStateFlow(IrohNetworkState(mode = ReplicationMode.IROH))
    val attempts = AtomicInteger()
    val captures = AtomicInteger()
    @Volatile var cancelAtNextCapture: Job? = null
    @Volatile var timingOut = false
    override val state: StateFlow<IrohNetworkState> = route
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
        attempts.incrementAndGet()
        cancelAtNextCapture?.let {
            cancelAtNextCapture = null
            it.cancel()
        }
        yield()
        if (timingOut) throw CancellationException("the room capture timed out")
        captures.incrementAndGet()
    }
    override suspend fun clearAccountData() = Unit
    override fun onForeground() = Unit
}

/**
 * The server of [account]. A sync with no operation answers the server state; the first sync that
 * sends operations is counted and then waits until the process shuts down, so the sync loop sends
 * nothing more.
 */
internal class CountingSyncServer private constructor(
    private val server: PendingDeletionWorkspace.AccountService,
) : PomodoroughService by server {
    constructor(account: User) : this(PendingDeletionWorkspace.AccountService().apply { this.account = account })

    val operationSyncs = AtomicInteger()

    override suspend fun sync(accessToken: String, request: SyncRequest): SyncResponse {
        val sendsNothing = request.commands.isEmpty() && request.durationOperations.isEmpty() &&
            request.taskOperations.isEmpty() && request.autoStartOperations.isEmpty() &&
            request.selectedTaskOperations.isEmpty()
        if (sendsNothing) return server.bootstrap(accessToken)
        operationSyncs.incrementAndGet()
        awaitCancellation()
    }
}
