package me.egigoka.pomodorough.data

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import me.egigoka.pomodorough.data.CommitCancellation.AfterCommitReturned
import me.egigoka.pomodorough.data.CommitCancellation.BetweenCommitAndInstall
import me.egigoka.pomodorough.data.PendingDeletionWorkspace.CredentialProvider
import me.egigoka.pomodorough.data.PendingTaskDeletionMarker.Companion.SignedOutWorkspaceOwner
import me.egigoka.pomodorough.data.iroh.IrohConflictEvidence
import me.egigoka.pomodorough.data.iroh.IrohDomain
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R56-A02: requestTaskDeletion must serialize under the workspace lock, enforce mutationsBlocked(),
 * and never orphan a durable deletion marker or record one under a stale workspace owner.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R56A02TaskDeleteRaceTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val workspaces = mutableListOf<PendingDeletionWorkspace>()
    private val cancelledWorkspaces = mutableListOf<CancelledTapWorkspace>()

    @After
    fun tearDown() {
        workspaces.forEach(PendingDeletionWorkspace::close)
        cancelledWorkspaces.forEach(CancelledTapWorkspace::close)
    }

    @Test
    fun concurrentDeleteRequestsCommitFirstTaskAndLeaveOnlySecondMarker() = runBlocking {
        val workspace = workspace()
        val repository = workspace.startProcess()
        val taskA = repository.seedTask("Write report")
        val taskB = repository.seedTask("Read mail")

        burstBehindBusyLock(
            workspace,
            { repository.requestTaskDeletion(taskA.id) },
            { repository.requestTaskDeletion(taskB.id) },
        )

        assertEquals(listOf(taskB), repository.state.value.tasks)
        assertTrue(TaskOperationType.Delete in workspace.queuedTaskOperationTypes())
        assertEquals(PendingTaskDeletion(taskB.id, taskB.title), repository.pendingTaskDeletion.value)
        assertEquals(setOf(taskB.id), workspace.markerTaskIds(SignedOutWorkspaceOwner))

        repository.undoTaskDeletion()
        assertNull(repository.pendingTaskDeletion.value)
        assertEquals(emptySet<String>(), workspace.markerTaskIds(SignedOutWorkspaceOwner))
        assertEquals(listOf(taskB), workspace.startProcess().state.value.tasks)
    }

    @Test
    fun concurrentDuplicateDeleteRequestsCommitOnceWithoutReopeningMarker() = runBlocking {
        val workspace = workspace()
        val repository = workspace.startProcess()
        val taskA = repository.seedTask("Write report")
        val taskB = repository.seedTask("Read mail")

        burstBehindBusyLock(
            workspace,
            { repository.requestTaskDeletion(taskA.id) },
            { repository.requestTaskDeletion(taskA.id) },
        )

        assertEquals(listOf(taskB), repository.state.value.tasks)
        assertNull(repository.pendingTaskDeletion.value)
        assertEquals(emptySet<String>(), workspace.markerTaskIds(SignedOutWorkspaceOwner))
        assertEquals(1, workspace.queuedTaskOperationTypes().count { it == TaskOperationType.Delete })
    }

    @Test
    fun openingSecondWindowWithoutClosingFirstFailsClosedWithoutOrphaning() {
        val workspace = workspace()
        val window = PendingTaskDeletionWindow(workspace.markers)
        val taskA = FocusTask("task-a", "Write report")
        val taskB = FocusTask("task-b", "Read mail")
        window.open(taskA, SignedOutWorkspaceOwner)

        assertThrows(IllegalStateException::class.java) {
            window.open(taskB, SignedOutWorkspaceOwner)
        }

        assertEquals(PendingTaskDeletion(taskA.id, taskA.title), window.pending.value)
        assertEquals(setOf(taskA.id), workspace.markerTaskIds(SignedOutWorkspaceOwner))
    }

    @Test
    fun requestTaskDeletionDuringSigningInDoesNotOpenMarker() = runBlocking {
        val workspace = workspace()
        val repository = workspace.startProcess()
        val task = repository.seedTask("Write report")
        val gate = CompletableDeferred<Unit>().also { workspace.auth.signInGate = it }
        val signingIn = launch { repository.signIn(CredentialProvider) }
        awaitDeletionCondition("sign-in started") { repository.state.value.authStatus == AuthStatus.SigningIn }

        repository.requestTaskDeletion(task.id)

        assertNull(repository.pendingTaskDeletion.value)
        assertEquals(emptySet<String>(), workspace.markerTaskIds(SignedOutWorkspaceOwner))
        signingIn.cancelAndJoin()
        gate.complete(Unit)
        assertEquals(listOf(task), workspace.startProcess().state.value.tasks)
    }

    @Test
    fun requestTaskDeletionDuringAccountSwitchDoesNotOpenMarker() = runBlocking {
        val workspace = workspace(AccountA)
        val repository = workspace.startProcess()
        val task = repository.seedTask("Write report")
        workspace.service.account = AccountB
        repository.signIn(CredentialProvider)
        assertNotNull(repository.state.value.accountSwitch)

        repository.requestTaskDeletion(task.id)

        assertNull(repository.pendingTaskDeletion.value)
        assertEquals(emptySet<String>(), workspace.markerTaskIds(AccountA.id))
        assertEquals(emptySet<String>(), workspace.markerTaskIds(AccountB.id))
    }

    @Test
    fun requestTaskDeletionDuringRoomConflictRefusesPriorWindowWithoutOpeningNewMarker() = runBlocking {
        val workspace = workspace()
        val route = workspace.workspaceSwap(ReplicationMode.IROH)
        val repository = workspace.startProcess(route)
        val taskA = repository.seedTask("Write report")
        val taskB = repository.seedTask("Read mail")
        repository.requestTaskDeletion(taskA.id)
        route.reportConflict(RoomConflict)
        awaitDeletionCondition("conflict published") { repository.state.value.network.conflict != null }

        repository.requestTaskDeletion(taskB.id)

        assertNull(repository.pendingTaskDeletion.value)
        assertEquals(emptySet<String>(), workspace.markerTaskIds(SignedOutWorkspaceOwner))
        assertEquals("Could not delete “Write report”. The task is back in your list.", repository.state.value.notice)
        assertEquals(setOf(taskA.id, taskB.id), repository.state.value.tasks.map(FocusTask::id).toSet())
    }

    @Test
    fun interleavedAccountSwitchCannotRecordMarkerUnderStaleOwner() = runBlocking {
        val workspace = workspace(AccountA)
        val repository = workspace.startProcess()
        val sharedTask = repository.seedTask("Shared task")
        workspace.service.tasks[AccountB.id] = listOf(sharedTask)
        workspace.service.account = AccountB
        repository.signIn(CredentialProvider)
        assertNotNull(repository.state.value.accountSwitch)

        burstBehindBusyLock(
            workspace,
            { repository.requestTaskDeletion(sharedTask.id) },
            { repository.confirmAccountSwitch() },
        )

        assertEquals(AccountB, repository.state.value.user)
        assertEquals(emptySet<String>(), workspace.markerTaskIds(AccountA.id))
        assertEquals(emptySet<String>(), workspace.markerTaskIds(AccountB.id))
        assertNull(repository.pendingTaskDeletion.value)
    }

    @Test
    fun interleavedOwnerReloadRecordsMarkerUnderNewOwnerOnly() = runBlocking {
        val workspace = workspace(AccountA).also { it.service.account = AccountA }
        val repository = workspace.startProcess()
        assertEquals(AccountA, repository.state.value.user)
        val sharedTask = repository.seedTask("Shared task")

        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.IO) {
            workspace.coordinator.withLock {
                holding.complete(Unit)
                release.await()
            }
        }
        holding.await()
        workspace.replaceStoredOwner(AccountB)
        val reload = launch(start = CoroutineStart.UNDISPATCHED) {
            repository.reloadWorkspace(ReplicationMode.CENTRALIZED)
        }
        val delete = launch(start = CoroutineStart.UNDISPATCHED) {
            repository.requestTaskDeletion(sharedTask.id)
        }
        release.complete(Unit)
        listOf(reload, delete, holder).joinAll()

        assertEquals(AccountB, repository.state.value.user)
        assertEquals(PendingTaskDeletion(sharedTask.id, sharedTask.title), repository.pendingTaskDeletion.value)
        assertEquals(emptySet<String>(), workspace.markerTaskIds(AccountA.id))
        assertEquals(setOf(sharedTask.id), workspace.markerTaskIds(AccountB.id))
    }

    @Test
    fun interleavedWorkspaceReloadCannotRecordMarkerForRemovedTask() = runBlocking {
        val workspace = workspace()
        val route = workspace.workspaceSwap(ReplicationMode.CENTRALIZED)
        val repository = workspace.startProcess(route)
        val roomTask = repository.seedTask("Room task")
        repository.selectTask(null)
        route.copyCurrentToAway()
        val homeOnlyTask = repository.seedTask("Home task")
        repository.deleteTask(roomTask.id)

        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.IO) {
            workspace.coordinator.withLock {
                holding.complete(Unit)
                release.await()
            }
        }
        holding.await()
        route.createRoom("Design desk")
        val reload = launch(start = CoroutineStart.UNDISPATCHED) { repository.reloadWorkspace(ReplicationMode.IROH) }
        val delete = launch(start = CoroutineStart.UNDISPATCHED) { repository.requestTaskDeletion(homeOnlyTask.id) }
        release.complete(Unit)
        listOf(reload, delete, holder).joinAll()

        assertEquals(listOf(roomTask), repository.state.value.tasks)
        assertNull(repository.pendingTaskDeletion.value)
        assertEquals(emptySet<String>(), workspace.markerTaskIds(SignedOutWorkspaceOwner))
    }

    @Test
    fun concurrentRequestUndoAndCompleteDoNotDeadlockOrOrphanMarkers() = runBlocking {
        val workspace = workspace()
        val repository = workspace.startProcess()
        val tasks = (1..8).map { repository.seedTask("Task $it") }

        withTimeout(10_000) {
            coroutineScope {
                tasks.forEach { task ->
                    launch(Dispatchers.Default) { repository.requestTaskDeletion(task.id) }
                    launch(Dispatchers.Default) { repository.undoTaskDeletion() }
                    launch(Dispatchers.Default) { repository.completePendingTaskDeletion() }
                }
            }
            repository.completePendingTaskDeletion()
        }

        assertNull(repository.pendingTaskDeletion.value)
        assertEquals(emptySet<String>(), workspace.markerTaskIds(SignedOutWorkspaceOwner))
        assertFalse(repository.state.value.tasks.any { it.id in workspace.markerTaskIds(SignedOutWorkspaceOwner) })
    }

    @Test
    fun cancelledRequestDeletionBetweenPriorCommitAndInstallDoesNotOpenSecondMarker() =
        assertCancelledRequestDeletionSettlesFirstWithoutOpeningSecond(BetweenCommitAndInstall)

    @Test
    fun cancelledRequestDeletionAfterPriorCommitReturnedDoesNotOpenSecondMarker() =
        assertCancelledRequestDeletionSettlesFirstWithoutOpeningSecond(AfterCommitReturned)

    @Test
    fun cancellationAfterInstallClearsOnlyTheCommittedMarker() {
        val workspace = workspace()
        val window = PendingTaskDeletionWindow(workspace.markers)
        val task = FocusTask("task-a", "Write report")
        val other = FocusTask("task-b", "Read mail")
        workspace.markers.write(PendingTaskDeletionMarker(other.id, SignedOutWorkspaceOwner))
        window.open(task, SignedOutWorkspaceOwner)
        val deletion = checkNotNull(window.take())

        window.settleCancellation(deletion, listOf(other))

        assertNull(window.pending.value)
        assertEquals(setOf(other.id), workspace.markerTaskIds(SignedOutWorkspaceOwner))
    }

    @Test
    fun cancelledRequestDeletionBeforeCommitRestoresPriorWindowWithoutOrphaning() = runBlocking {
        val tapWorkspace = cancelledWorkspace(TapMode.Iroh)
        val repository = tapWorkspace.start("Write report", "Read mail")
        val taskA = repository.state.value.tasks.first { it.title == "Write report" }
        val taskB = repository.state.value.tasks.first { it.title == "Read mail" }
        repository.requestTaskDeletion(taskA.id)
        tapWorkspace.room.captures.set(0)

        with(tapWorkspace) { cancelBeforeCommit { repository.requestTaskDeletion(taskB.id) } }

        assertEquals(setOf(taskA, taskB), repository.state.value.tasks.toSet())
        assertNull(repository.state.value.notice)
        assertEquals(PendingTaskDeletion(taskA.id, taskA.title), repository.pendingTaskDeletion.value)
        assertEquals(setOf(taskA.id), tapWorkspace.markerTaskIds(SignedOutWorkspaceOwner))
        assertEquals(0, tapWorkspace.followUps(expected = 0))

        repository.requestTaskDeletion(taskB.id)
        assertEquals(listOf(taskB), repository.state.value.tasks)
        assertEquals(PendingTaskDeletion(taskB.id, taskB.title), repository.pendingTaskDeletion.value)
        assertEquals(setOf(taskB.id), tapWorkspace.markerTaskIds(SignedOutWorkspaceOwner))
    }

    @Test
    fun cancelledCompletePendingTaskDeletionBeforeCommitRestoresWindowForUndo(): Unit = runBlocking {
        val tapWorkspace = cancelledWorkspace(TapMode.Local)
        val repository = tapWorkspace.start("Write report", "Read mail")
        val taskA = repository.state.value.tasks.first { it.title == "Write report" }
        val taskB = repository.state.value.tasks.first { it.title == "Read mail" }
        repository.requestTaskDeletion(taskA.id)

        with(tapWorkspace) { cancelBeforeCommit { repository.completePendingTaskDeletion() } }

        assertEquals(setOf(taskA, taskB), repository.state.value.tasks.toSet())
        assertNull(repository.state.value.notice)
        assertEquals(PendingTaskDeletion(taskA.id, taskA.title), repository.pendingTaskDeletion.value)
        assertEquals(setOf(taskA.id), tapWorkspace.markerTaskIds(SignedOutWorkspaceOwner))

        repository.undoTaskDeletion()
        assertNull(repository.pendingTaskDeletion.value)
        assertEquals(emptySet<String>(), tapWorkspace.markerTaskIds(SignedOutWorkspaceOwner))
        tapWorkspace.assertMemoryMatchesStorage { error("local workspace restarts offline") }
    }

    private fun assertCancelledRequestDeletionSettlesFirstWithoutOpeningSecond(step: CommitCancellation): Unit =
        runBlocking {
            val tapWorkspace = cancelledWorkspace(TapMode.Iroh)
            val repository = tapWorkspace.start("Write report", "Read mail")
            val taskA = repository.state.value.tasks.first { it.title == "Write report" }
            val taskB = repository.state.value.tasks.first { it.title == "Read mail" }
            repository.requestTaskDeletion(taskA.id)
            tapWorkspace.room.captures.set(0)

            with(tapWorkspace) { cancelAtCommit(step) { repository.requestTaskDeletion(taskB.id) } }

            assertEquals(listOf(taskB), repository.state.value.tasks)
            assertNull(repository.pendingTaskDeletion.value)
            assertEquals(emptySet<String>(), tapWorkspace.markerTaskIds(SignedOutWorkspaceOwner))
            assertEquals(1, tapWorkspace.followUps(expected = 1))
            tapWorkspace.assertMemoryMatchesStorage { error("a room workspace restarts offline") }
        }

    private suspend fun CoroutineScope.burstBehindBusyLock(
        workspace: PendingDeletionWorkspace,
        vararg actions: suspend () -> Unit,
    ) {
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.IO) {
            workspace.coordinator.withLock {
                holding.complete(Unit)
                release.await()
            }
        }
        holding.await()
        val started = actions.map { action -> launch(start = CoroutineStart.UNDISPATCHED) { action() } }
        release.complete(Unit)
        (started + holder).joinAll()
    }

    private fun workspace(account: User? = null) = PendingDeletionWorkspace(account).also(workspaces::add)

    private fun cancelledWorkspace(mode: TapMode) = CancelledTapWorkspace(mode).also(cancelledWorkspaces::add)

    private fun CancelledTapWorkspace.markerTaskIds(owner: String): Set<String> =
        PendingTaskDeletionMarkerStore(
            workspace.context.getSharedPreferences(PendingTaskDeletionMarkerStore.PreferencesName, Context.MODE_PRIVATE),
        ).read(owner)

    private companion object {
        val AccountA = User("account-a", "a@example.test", "A", "")
        val AccountB = User("account-b", "b@example.test", "B", "")
        val RoomConflict = IrohConflictEvidence(IrohDomain.task, "operation-1", "local", "received", 1L)
    }
}
