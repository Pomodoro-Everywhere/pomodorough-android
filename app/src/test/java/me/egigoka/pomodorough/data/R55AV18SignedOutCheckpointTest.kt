package me.egigoka.pomodorough.data

import android.app.Application
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.crash.CrashReportingRuntime
import me.egigoka.pomodorough.data.PendingDeletionWorkspace.CredentialProvider
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV18: a signed-out queue folds into a projection checkpoint that changes no projected
 * state, no stored row and no bootstrap upload. A signed-in queue and a room never fold.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV18SignedOutCheckpointTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val workspaces = mutableListOf<CheckpointWorkspace>()

    @After
    fun tearDown() = workspaces.forEach { runCatching { it.close() } }

    private fun workspace(name: String, account: User? = null, seedState: Boolean = true) =
        CheckpointWorkspace(name, account, seedState).also(workspaces::add)

    @Test
    fun foldedCheckpointSurvivesRestartAndProjectsTheSameState() = runBlocking {
        val live = workspace("fold-restart")
        val repository = live.startProcess()
        repository.runCycles(CYCLES)
        live.awaitFoldStartedByTaps()
        repository.drainProjectionCheckpointForTest()
        val expected = repository.state.value.projectedView()
        assertNotNull("the signed-out queue folded", live.dao.projectionCheckpoint())
        assertEquals("every pending row stays", CYCLES * 3, live.dao.pendingCommandCount())

        val reference = live.closeAndCopy("fold-restart-reference", dropCheckpoint = true).also(workspaces::add)
        val reopened = workspace("fold-restart", seedState = false)

        assertEquals(expected, reference.startProcess().state.value.projectedView())
        assertTrue("the reference replays every command", reference.projectedCommandCounts.max() >= CYCLES * 3)
        assertEquals(expected, reopened.startProcess().state.value.projectedView())
        assertTrue(
            "the reopened process used the checkpoint: ${reopened.projectedCommandCounts}",
            reopened.projectedCommandCounts.max() <= MAX_REPLAYED_COMMANDS,
        )
    }

    @Test
    fun onDeviceRouteFoldsTheSignedOutQueue() = runBlocking {
        val live = workspace("on-device")
        val repository = live.startProcess(WorkspaceSwapReplication(live.dao, ReplicationMode.OFFLINE))
        repository.runCycles(CYCLES)
        live.awaitFoldStartedByTaps()
        repository.drainProjectionCheckpointForTest()
        live.projectedCommandCounts.clear()

        repository.toggleTimer()

        assertNotNull(live.dao.projectionCheckpoint())
        assertTrue("${live.projectedCommandCounts}", live.projectedCommandCounts.max() <= MAX_REPLAYED_COMMANDS)
    }

    @Test
    fun signedInQueueNeverFolds() = runBlocking {
        val live = workspace("signed-in", account = AccountA)
        val repository = live.startProcess()
        repository.runCycles(CYCLES)
        repository.drainProjectionCheckpointForTest()
        live.projectedCommandCounts.clear()

        repository.toggleTimer()

        assertNull(live.dao.projectionCheckpoint())
        assertTrue("${live.projectedCommandCounts}", live.projectedCommandCounts.max() > CYCLES * 3)
        assertEquals(CYCLES * 3 + 1, live.dao.pendingCommandCount())
    }

    @Test
    fun roomRouteNeverFolds() = runBlocking {
        val live = workspace("room")
        val repository = live.startProcess(WorkspaceSwapReplication(live.dao, ReplicationMode.IROH))
        repository.runCycles(CYCLES)
        repository.drainProjectionCheckpointForTest()

        assertNull(live.dao.projectionCheckpoint())
    }

    @Test
    fun signInUploadsTheSameBootstrapRequestWithAndWithoutTheCheckpoint() = runBlocking {
        val live = workspace("sign-in")
        live.startProcess().apply {
            runCycles(CYCLES)
            drainProjectionCheckpointForTest()
        }
        assertNotNull(live.dao.projectionCheckpoint())
        val reference = live.closeAndCopy("sign-in-reference", dropCheckpoint = true).also(workspaces::add)
        val reopened = workspace("sign-in", seedState = false)

        val withCheckpoint = signIn(reopened)
        val withoutCheckpoint = signIn(reference)

        assertEquals(wireJson.encodeToString(withoutCheckpoint.first), wireJson.encodeToString(withCheckpoint.first))
        assertEquals(CYCLES * 3, withCheckpoint.first.commands.size)
        assertEquals(withoutCheckpoint.second, withCheckpoint.second)
        assertNull("sign-in deleted the checkpoint", reopened.dao.projectionCheckpoint())
    }

    /**
     * The bootstrap request with its random id cleared, and the projected state after sign-in.
     * The fake server does not model timer commands, so the upload fails offline after the
     * request is recorded and the queue stays for the next attempt.
     */
    private suspend fun signIn(workspace: CheckpointWorkspace): Pair<BootstrapResolutionRequest, ProjectedView> {
        val repository = workspace.startProcess()
        workspace.service.account = AccountA
        workspace.service.resolutionOffline = true
        repository.signIn(CredentialProvider)
        val request = workspace.service.resolutionRequests.single()
        return request.copy(requestId = "") to repository.state.value.projectedView()
    }

    @Test
    fun signOutScrubsTheSignedInQueueBeforeAnyFold() = runBlocking {
        val live = workspace("sign-out", account = AccountA)
        val repository = live.startProcess()
        repository.runCycles(CYCLES)
        val signedInIds = live.dao.pendingCommands().map { it.id }.toSet()

        repository.logout()
        assertEquals(AuthStatus.SignedOut, repository.state.value.authStatus)
        repository.runCycles(CYCLES)
        repository.drainProjectionCheckpointForTest()

        val stored = checkNotNull(live.dao.projectionCheckpoint())
        assertTrue(live.dao.pendingCommands().none { it.id in signedInIds })
        assertTrue(signedInIds.none { stored.itemIdsJson.contains(it) })
        assertMatchesFullReplay(live, repository, "sign-out-reference")
    }

    @Test
    fun coreCheckpointFailureIsReportedAndKeepsTheFullReplay() = runBlocking {
        val reported = CopyOnWriteArrayList<Throwable>()
        val previousDelegate = CrashReporter.delegate
        val previousEnabled = CrashReportingRuntime.reportingEnabled
        CrashReporter.delegate = { reported += it }
        CrashReportingRuntime.reportingEnabled = true
        try {
            val live = workspace("core-failure")
            live.checkpointFailure = IOException("checkpoint refused")
            val repository = live.startProcess()
            repository.runCycles(CYCLES)
            repository.drainProjectionCheckpointForTest()

            assertNull(live.dao.projectionCheckpoint())
            assertTrue("$reported", reported.any { it.message?.contains("checkpoint refused") == true })
            live.checkpointFailure = null
            repository.runCycles(3)
            repository.drainProjectionCheckpointForTest()
            assertNotNull("a later fold succeeds", live.dao.projectionCheckpoint())
            assertMatchesFullReplay(live, repository, "core-failure-reference")
        } finally {
            CrashReporter.delegate = previousDelegate
            CrashReportingRuntime.reportingEnabled = previousEnabled
        }
    }

    @Test
    fun randomSignedOutUseProjectsTheSameStateAsTheFullReplay() = runBlocking {
        for (seed in 1..2) {
            val live = workspace("random-$seed")
            val repository = live.startProcess()
            val random = Random(seed)
            repeat(RANDOM_STEPS) {
                repository.randomStep(random)
                if (random.nextInt(4) == 0) repository.drainProjectionCheckpointForTest()
            }
            repository.drainProjectionCheckpointForTest()
            assertNotNull("seed $seed folded", live.dao.projectionCheckpoint())
            assertMatchesFullReplay(live, repository, "random-$seed-reference")
        }
    }

    private suspend fun TimerRepository.randomStep(random: Random) {
        val tasks = state.value.tasks
        when (random.nextInt(11)) {
            0, 1, 2 -> toggleTimer()
            3 -> finishTimer()
            4 -> clearTimer()
            5 -> selectPhase(listOf(TimerPhase.Focus, TimerPhase.ShortBreak, TimerPhase.LongBreak).random(random))
            6 -> changeDuration(TimerPhase.Focus, if (random.nextBoolean()) 1 else -1)
            7 -> setAutoStart(random.nextBoolean())
            8 -> addTask("Task ${random.nextInt(1_000)}")
            9 -> tasks.randomOrNull(random)?.let { renameTask(it.id, "Renamed ${random.nextInt(1_000)}") }
            else -> selectTask(tasks.randomOrNull(random)?.id)
        }
    }

    // Taps alone start the fold: this waits for its first row without the test hook.
    private suspend fun CheckpointWorkspace.awaitFoldStartedByTaps() = withTimeout(FOLD_TIMEOUT_MS) {
        while (dao.projectionCheckpoint() == null) delay(POLL_MS)
    }

    // Restarts the workspace with and without its checkpoint row; both must show the live state.
    private suspend fun assertMatchesFullReplay(
        live: CheckpointWorkspace,
        repository: TimerRepository,
        referenceName: String,
    ) {
        val expected = repository.state.value.projectedView()
        val reference = live.closeAndCopy(referenceName, dropCheckpoint = true).also(workspaces::add)
        val reopened = workspace(live.name, seedState = false)
        assertEquals("full replay", expected, reference.startProcess().state.value.projectedView())
        assertEquals("checkpoint replay", expected, reopened.startProcess().state.value.projectedView())
    }

    private companion object {
        const val CYCLES = 40
        const val RANDOM_STEPS = 90
        const val MAX_REPLAYED_COMMANDS = 64
        const val FOLD_TIMEOUT_MS = 120_000L
        const val POLL_MS = 20L
        val AccountA = User("account-a", "a@example.test", "A", "")
        val wireJson = Json { encodeDefaults = true }
    }
}
