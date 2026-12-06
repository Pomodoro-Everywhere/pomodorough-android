package me.egigoka.pomodorough.data

import android.app.Application
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import me.egigoka.pomodorough.data.CommitCancellation.AfterCommitReturned
import me.egigoka.pomodorough.data.CommitCancellation.BetweenCommitAndInstall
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
 * R55-AV20: a tap cancelled after its Room transaction committed still installs the committed
 * change in memory, so memory always shows what storage holds. R55-AV23: the change then still
 * gets its follow-up (the centralized sync request or the room capture), once.
 *
 * Each test cancels the tap at one step: while Shared Core decides (before the commit), inside
 * the transaction, between the commit and the install, after the commit returned, and as the
 * follow-up starts. Signed out, cloud (signed in and online) and Iroh room workspaces each run.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV20AV23CancelledCommitTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val workspaces = mutableListOf<CancelledTapWorkspace>()

    @After
    fun tearDown() = workspaces.forEach(CancelledTapWorkspace::close)

    // Before the commit: nothing is saved, nothing is shown, and nothing follows up.
    @Test fun localTapCancelledBeforeCommit() = assertCancelledBeforeCommitSavesNothing(TapMode.Local)

    @Test fun cloudTapCancelledBeforeCommit() = assertCancelledBeforeCommitSavesNothing(TapMode.Cloud)

    @Test fun roomTapCancelledBeforeCommit() = assertCancelledBeforeCommitSavesNothing(TapMode.Iroh)

    // Inside the transaction: the commit finishes and is installed, or neither happens.
    @Test fun localTapCancelledInsideTransaction() = assertStartIsWholeOrAbsent(TapMode.Local)

    @Test fun cloudTapCancelledInsideTransaction() = assertStartIsWholeOrAbsent(TapMode.Cloud)

    @Test fun roomTapCancelledInsideTransaction() = assertStartIsWholeOrAbsent(TapMode.Iroh)

    // Between the commit and the install: Room committed and then threw.
    @Test fun localStartCancelledBetweenCommitAndInstall() =
        assertCommittedTapIsInstalled(TapMode.Local, BetweenCommitAndInstall) { it.toggleTimer() }

    @Test fun localTaskAddCancelledBetweenCommitAndInstall() =
        assertCommittedTapIsInstalled(TapMode.Local, BetweenCommitAndInstall) { it.addTask("Write") }

    @Test fun localDurationCancelledBetweenCommitAndInstall() =
        assertCommittedTapIsInstalled(TapMode.Local, BetweenCommitAndInstall) {
            it.changeDuration(TimerPhase.Focus, 1)
        }

    @Test fun localPhaseCancelledBetweenCommitAndInstall() =
        assertCommittedTapIsInstalled(TapMode.Local, BetweenCommitAndInstall) {
            it.selectPhase(TimerPhase.ShortBreak)
        }

    @Test fun localAutoStartCancelledBetweenCommitAndInstall() =
        assertCommittedTapIsInstalled(TapMode.Local, BetweenCommitAndInstall) { it.setAutoStart(true) }

    @Test fun localSelectionCancelledBetweenCommitAndInstall() =
        assertCommittedTapIsInstalled(TapMode.Local, BetweenCommitAndInstall, TapSetup("Plan", "Write")) {
            it.selectTask(it.taskId("Plan"))
        }

    // A running timer moves to the newly selected task in the same commit.
    @Test fun localRetargetCancelledBetweenCommitAndInstall() =
        assertCommittedTapIsInstalled(
            TapMode.Local,
            BetweenCommitAndInstall,
            TapSetup("Plan", "Write", timerRunning = true),
        ) { it.selectTask(it.taskId("Plan")) }

    @Test fun cloudStartCancelledBetweenCommitAndInstall() =
        assertCommittedTapIsInstalled(TapMode.Cloud, BetweenCommitAndInstall) { it.toggleTimer() }

    @Test fun cloudTaskAddCancelledBetweenCommitAndInstall() =
        assertCommittedTapIsInstalled(TapMode.Cloud, BetweenCommitAndInstall) { it.addTask("Write") }

    @Test fun cloudDurationCancelledBetweenCommitAndInstall() =
        assertCommittedTapIsInstalled(TapMode.Cloud, BetweenCommitAndInstall) {
            it.changeDuration(TimerPhase.Focus, 1)
        }

    @Test fun roomStartCancelledBetweenCommitAndInstall() =
        assertCommittedTapIsInstalled(TapMode.Iroh, BetweenCommitAndInstall) { it.toggleTimer() }

    @Test fun roomTaskRenameCancelledBetweenCommitAndInstall() =
        assertCommittedTapIsInstalled(TapMode.Iroh, BetweenCommitAndInstall, TapSetup("Plan")) {
            it.renameTask(it.taskId("Plan"), "Plan 2")
        }

    @Test fun roomTaskDeleteCancelledBetweenCommitAndInstall() =
        assertCommittedTapIsInstalled(TapMode.Iroh, BetweenCommitAndInstall, TapSetup("Plan", "Write")) {
            it.deleteTask(it.taskId("Plan"))
        }

    @Test fun roomAutoStartCancelledBetweenCommitAndInstall() =
        assertCommittedTapIsInstalled(TapMode.Iroh, BetweenCommitAndInstall) { it.setAutoStart(true) }

    // After the commit returned: memory already holds the change; only the follow-up is at stake.
    @Test fun localStartCancelledAfterCommitReturned() =
        assertCommittedTapIsInstalled(TapMode.Local, AfterCommitReturned) { it.toggleTimer() }

    @Test fun cloudStartCancelledAfterCommitReturned() =
        assertCommittedTapIsInstalled(TapMode.Cloud, AfterCommitReturned) { it.toggleTimer() }

    @Test fun roomStartCancelledAfterCommitReturned() =
        assertCommittedTapIsInstalled(TapMode.Iroh, AfterCommitReturned) { it.toggleTimer() }

    @Test fun roomTaskAddCancelledAfterCommitReturned() =
        assertCommittedTapIsInstalled(TapMode.Iroh, AfterCommitReturned) { it.addTask("Write") }

    // Between the install and the follow-up: the room capture starts in a cancelled tap. The
    // centralized follow-up only signals the sync loop and cannot be cancelled after the install.
    @Test fun roomStartCancelledAsItsCaptureStarts() = assertCaptureRunsOnce { it.toggleTimer() }

    @Test fun roomTaskAddCancelledAsItsCaptureStarts() = assertCaptureRunsOnce { it.addTask("Write") }

    // A capture that ends with its own cancellation (a transport timeout) in a tap that is still
    // active is not handed off: only a cancelled caller hands off, and a hand-off here would
    // retry the timed-out capture without end.
    @Test fun roomCaptureTimingOutInAnActiveTapIsNotHandedOff() = runBlocking {
        val tapWorkspace = workspace(TapMode.Iroh)
        val repository = tapWorkspace.start()

        val attempts = with(tapWorkspace) { captureAttemptsWhileTimingOut { repository.toggleTimer() } }

        assertEquals("one capture attempt, no hand-off", 1, attempts)
        tapWorkspace.assertMemoryMatchesStorage { error("a room workspace restarts offline") }
        assertNotNull("the start stays installed", repository.state.value.timer)
    }

    /**
     * R55-AV21 shared turn: the tap first ends the undo window, so the earlier delete commits in
     * the tap's lock turn. A tap cancelled at that commit never saves its own change, but the
     * delete is shown and the room captures it, once.
     */
    @Test fun roomSharedTurnCancelledBetweenDeleteCommitAndInstall() =
        assertDeleteInSharedTurnIsCaptured(BetweenCommitAndInstall)

    @Test fun roomSharedTurnCancelledAfterDeleteCommitReturned() =
        assertDeleteInSharedTurnIsCaptured(AfterCommitReturned)

    private fun assertCancelledBeforeCommitSavesNothing(mode: TapMode) = runBlocking {
        val tapWorkspace = workspace(mode)
        val repository = tapWorkspace.start()
        val before = tapWorkspace.shown()

        with(tapWorkspace) { cancelBeforeCommit { repository.toggleTimer() } }

        assertNull(repository.state.value.timer)
        assertEquals(emptyList<String>(), tapWorkspace.workspace.queuedCommandTypes())
        assertEquals(before, tapWorkspace.assertMemoryMatchesStorage { before })
        if (mode != TapMode.Local) assertEquals(0, tapWorkspace.followUps(expected = 0))
    }

    // Rolling back the start and saving it whole are both consistent; a half is not.
    private fun assertStartIsWholeOrAbsent(mode: TapMode) = runBlocking {
        val tapWorkspace = workspace(mode)
        val repository = tapWorkspace.start()
        val before = tapWorkspace.shown()
        val whole = uncancelled(mode) { it.toggleTimer() }

        with(tapWorkspace) { cancelAtCommit(CommitCancellation.InsideTransaction) { repository.toggleTimer() } }

        val after = tapWorkspace.shown()
        if (mode == TapMode.Cloud) {
            assertTrue("the start must be saved whole or not at all: $after", after == before || after == whole)
        } else {
            tapWorkspace.assertMemoryMatchesStorage { whole }
        }
        val saved = tapWorkspace.workspace.queuedCommandTypes().isNotEmpty()
        val followUps = if (saved) 1 else 0
        if (mode != TapMode.Local) assertEquals(followUps, tapWorkspace.followUps(expected = followUps))
    }

    private fun assertCommittedTapIsInstalled(
        mode: TapMode,
        step: CommitCancellation,
        setup: TapSetup = TapSetup(),
        tap: suspend (TimerRepository) -> Unit,
    ) = runBlocking {
        val tapWorkspace = workspace(mode)
        val repository = tapWorkspace.start(*setup.taskTitles)
        if (setup.timerRunning) repository.toggleTimer()
        tapWorkspace.room.captures.set(0)
        val before = tapWorkspace.shown()

        with(tapWorkspace) { cancelAtCommit(step) { tap(repository) } }

        val after = tapWorkspace.assertMemoryMatchesStorage { uncancelled(mode, setup, tap) }
        assertTrue("the commit must change storage", before != after)
        if (mode != TapMode.Local) assertEquals(1, tapWorkspace.followUps(expected = 1))
    }

    private fun assertCaptureRunsOnce(tap: suspend (TimerRepository) -> Unit) = runBlocking {
        val tapWorkspace = workspace(TapMode.Iroh)
        val repository = tapWorkspace.start()

        with(tapWorkspace) { cancelAtFollowUp { tap(repository) } }

        tapWorkspace.assertMemoryMatchesStorage { uncancelled(TapMode.Iroh, tap = tap) }
        assertEquals(1, tapWorkspace.followUps(expected = 1))
    }

    // Only a tap that can start a timer or change a task ends the undo window.
    private fun assertDeleteInSharedTurnIsCaptured(step: CommitCancellation) = runBlocking {
        val tapWorkspace = workspace(TapMode.Iroh)
        val repository = tapWorkspace.start("Plan", "Write")
        repository.requestTaskDeletion(repository.taskId("Plan"))

        with(tapWorkspace) { cancelAtCommit(step) { repository.toggleTimer() } }

        assertEquals(listOf("Write"), repository.state.value.tasks.map { it.title })
        assertNull(repository.state.value.timer)
        tapWorkspace.assertMemoryMatchesStorage { error("a room workspace restarts offline") }
        assertEquals(1, tapWorkspace.followUps(expected = 1))
    }

    /** What [tap] shows and stores in a fresh workspace in [mode] when nothing cancels it. */
    private suspend fun uncancelled(
        mode: TapMode,
        setup: TapSetup = TapSetup(),
        tap: suspend (TimerRepository) -> Unit,
    ): List<Any?> {
        val twin = workspace(mode)
        val repository = twin.start(*setup.taskTitles)
        if (setup.timerRunning) repository.toggleTimer()
        tap(repository)
        return twin.shown()
    }

    private fun workspace(mode: TapMode) = CancelledTapWorkspace(mode).also(workspaces::add)

    /** The tasks a workspace starts with, and whether its timer runs when the tap comes. */
    class TapSetup(vararg val taskTitles: String, val timerRunning: Boolean = false)
}
