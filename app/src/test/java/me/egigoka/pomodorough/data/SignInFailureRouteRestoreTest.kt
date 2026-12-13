package me.egigoka.pomodorough.data

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.egigoka.pomodorough.data.PendingDeletionWorkspace.CredentialProvider
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot
import okhttp3.Request
import okhttp3.sse.EventSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * AND-18: sign-in moves the route to Cloud before the account exists. A sign-in that fails puts
 * back the route the user chose, so the Network tab never shows Cloud without an account.
 * The scripted server has no account unless a test sets one, so the profile request fails offline.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SignInFailureRouteRestoreTest {
    private val workspaces = mutableListOf<PendingDeletionWorkspace>()

    @After
    fun tearDown() = workspaces.forEach { it.close() }

    @Test
    fun failedSignInFromOnDeviceKeepsOnDevice() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.OFFLINE)
        val repository = workspace.startProcess(route)

        repository.signIn(CredentialProvider)

        assertEquals(AuthStatus.SignedOut, repository.state.value.authStatus)
        assertRouteSettles(repository, route, ReplicationMode.OFFLINE)
    }

    @Test
    fun failedSignInFromARoomReturnsToTheRoomWorkspace() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.IROH)
        val repository = workspace.startProcess(route)
        route.copyCurrentToAway()
        val roomTask = repository.seedTask("Room plan")
        repository.selectTask(null)

        repository.signIn(CredentialProvider)

        assertEquals(AuthStatus.SignedOut, repository.state.value.authStatus)
        assertRouteSettles(repository, route, ReplicationMode.IROH)
        val shown = repository.state.value.tasks
        assertTrue("the room workspace is back on screen: $shown", shown.any { it.id == roomTask.id })
    }

    @Test
    fun failedSignInFromCloudStaysOnCloud() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.CENTRALIZED)
        val repository = workspace.startProcess(route)

        repository.signIn(CredentialProvider)

        assertEquals(AuthStatus.SignedOut, repository.state.value.authStatus)
        assertRouteSettles(repository, route, ReplicationMode.CENTRALIZED)
    }

    @Test
    fun successfulSignInFromOnDeviceKeepsCloud() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.OFFLINE)
        val repository = workspace.startProcess(route)
        workspace.service.account = Account

        repository.signIn(CredentialProvider)

        assertEquals(AuthStatus.SignedIn, repository.state.value.authStatus)
        assertRouteSettles(repository, route, ReplicationMode.CENTRALIZED)
    }

    // R55-A01: the caller's scope ends while auth.signIn waits, as MainActivity's lifecycleScope
    // does on a configuration change. The route goes back, and the cancellation still ends the
    // caller: nothing after signIn runs in the cancelled coroutine.
    @Test
    fun cancelledSignInFromOnDeviceKeepsOnDevice() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.OFFLINE)
        val repository = workspace.startProcess(route)
        workspace.auth.signInGate = CompletableDeferred()
        var signInReturned = false
        val signingIn = launch {
            repository.signIn(CredentialProvider)
            signInReturned = true
        }
        awaitSigningIn(repository)

        signingIn.cancelAndJoin()

        assertTrue("the caller ends cancelled", signingIn.isCancelled)
        assertFalse("the cancellation reaches the caller", signInReturned)
        assertEquals(AuthStatus.SignedOut, repository.state.value.authStatus)
        assertNull(repository.state.value.notice)
        assertRouteSettles(repository, route, ReplicationMode.OFFLINE)
    }

    @Test
    fun cancelledSignInFromARoomReturnsToTheRoomWorkspace() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.IROH)
        val repository = workspace.startProcess(route)
        route.copyCurrentToAway()
        val roomTask = repository.seedTask("Room plan")
        repository.selectTask(null)
        workspace.auth.signInGate = CompletableDeferred()
        val signingIn = launch { repository.signIn(CredentialProvider) }
        awaitSigningIn(repository)

        signingIn.cancelAndJoin()

        assertEquals(AuthStatus.SignedOut, repository.state.value.authStatus)
        assertRouteSettles(repository, route, ReplicationMode.IROH)
        val shown = repository.state.value.tasks
        assertTrue("the room workspace is back on screen: $shown", shown.any { it.id == roomTask.id })
    }

    // A user who dismisses the Google account picker gets no notice and the chosen route back;
    // R55-A01 leaves this path as it was.
    @Test
    fun dismissedAccountPickerFromARoomReturnsToTheRoomWithoutANotice() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.IROH)
        val repository = workspace.startProcess(route)
        route.copyCurrentToAway()
        workspace.auth.signInFailure = GetCredentialCancellationException("dismissed")

        repository.signIn(CredentialProvider)

        assertEquals(AuthStatus.SignedOut, repository.state.value.authStatus)
        assertNull(repository.state.value.notice)
        assertRouteSettles(repository, route, ReplicationMode.IROH)
    }

    // R55-A01 trigger: a sign-in started in an activity's lifecycleScope, as MainActivity.signIn
    // does, is cancelled when the activity is recreated for a configuration change.
    @Test
    fun activityRecreationDuringSignInKeepsTheChosenRoute(): Unit = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.OFFLINE)
        val repository = workspace.startProcess(route)
        workspace.auth.signInGate = CompletableDeferred()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val signingIn = activity.get().lifecycleScope.launch { repository.signIn(CredentialProvider) }
        awaitOnMainLooper("sign-in started") { repository.state.value.authStatus == AuthStatus.SigningIn }

        activity.recreate()

        awaitOnMainLooper("the sign-in coroutine ended") { signingIn.isCompleted }
        assertTrue("recreation cancels the sign-in", signingIn.isCancelled)
        assertEquals(AuthStatus.SignedOut, repository.state.value.authStatus)
        assertNull(repository.state.value.notice)
        assertEquals(ReplicationMode.OFFLINE, route.state.value.mode)
        awaitOnMainLooper("published route OFFLINE") {
            repository.state.value.network.mode == ReplicationMode.OFFLINE
        }
        activity.pause().stop().destroy()
    }

    // R3 acceptance N9: the failed sign-in itself blocked the account network, so the restore
    // is refused like every other route change and Cloud stays selected until the reset.
    @Test
    fun refusedCredentialClearKeepsCloudWhileTheResetIsRequired() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.IROH)
        val repository = workspace.startProcess(route)
        route.copyCurrentToAway()
        rejectProfileAndRefuseTheCredentialClear(workspace)

        repository.signIn(CredentialProvider)

        assertEquals(AuthStatus.SignedOut, repository.state.value.authStatus)
        assertTrue("the app asks for a local reset", repository.state.value.localAccountResetRequired)
        assertRouteSettles(repository, route, ReplicationMode.CENTRALIZED)
    }

    // R3 acceptance N9: the reset the app asks for clears the workspace of the stored route.
    // That route stays Cloud, so the room the user signed in from keeps its tasks.
    @Test
    fun resetAfterARefusedCredentialClearKeepsTheRoomTasks() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.IROH)
        val repository = workspace.startProcess(route)
        route.copyCurrentToAway()
        val roomTask = repository.seedTask("Room plan")
        repository.selectTask(null)
        rejectProfileAndRefuseTheCredentialClear(workspace)
        repository.signIn(CredentialProvider)

        repository.resetLocalAccount()
        repository.setReplicationMode(ReplicationMode.IROH)

        assertFalse("the reset finished", repository.state.value.localAccountResetRequired)
        assertRouteSettles(repository, route, ReplicationMode.IROH)
        awaitDeletionCondition("the room task back on screen") {
            repository.state.value.tasks.any { it.id == roomTask.id }
        }
        val restarted = workspace.startProcess(route)
        awaitDeletionCondition("the room task after a process restart") {
            restarted.state.value.tasks.any { it.id == roomTask.id }
        }
    }

    // R55-A01 acceptance L3: a provider that throws CancellationException while the caller's job
    // is still active did not cancel the caller. The exception still reaches the caller, the
    // caller stays active, and the route goes back.
    @Test
    fun providerCancellationReachesTheActiveCallerAndKeepsOnDevice() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.OFFLINE)
        val repository = workspace.startProcess(route)
        workspace.auth.signInFailure = CancellationException("provider gave up")

        val thrown = runCatching { repository.signIn(CredentialProvider) }.exceptionOrNull()

        assertTrue("the provider's exception reaches the caller: $thrown", thrown is CancellationException)
        assertEquals("provider gave up", thrown?.message)
        assertTrue("the caller's job is still active", isActive)
        assertEquals(AuthStatus.SignedOut, repository.state.value.authStatus)
        assertRouteSettles(repository, route, ReplicationMode.OFFLINE)
    }

    @Test
    fun cancelledSignInFromARoomSettlesTheUndoWindowAtHome() = runBlocking {
        assertUndoWindowSettlesAtHome(SignInEnd.Cancelled)
    }

    @Test
    fun failedSignInFromARoomSettlesTheUndoWindowAtHome() = runBlocking {
        assertUndoWindowSettlesAtHome(SignInEnd.Failed)
    }

    @Test
    fun cancelledSignInRetiresTheCloudAttempt() = runBlocking {
        assertRestoreRetiresTheCloudAttempt(SignInEnd.Cancelled)
    }

    @Test
    fun failedSignInRetiresTheCloudAttempt() = runBlocking {
        assertRestoreRetiresTheCloudAttempt(SignInEnd.Failed)
    }

    @Test
    fun cancelledSignInClosesTheRevisionStream() = runBlocking {
        assertRestoreClosesTheRevisionStream(SignInEnd.Cancelled)
    }

    @Test
    fun failedSignInClosesTheRevisionStream() = runBlocking {
        assertRestoreClosesTheRevisionStream(SignInEnd.Failed)
    }

    @Test
    fun cancelledSignInFromCloudKeepsTheUndoWindowOpen() = runBlocking {
        assertCloudSignInKeepsTheUndoWindow(SignInEnd.Cancelled)
    }

    @Test
    fun failedSignInFromCloudKeepsTheUndoWindowOpen() = runBlocking {
        assertCloudSignInKeepsTheUndoWindow(SignInEnd.Failed)
    }

    // R55-A01 acceptance L4: an undo window opened while the sign-in holds Cloud belongs to the
    // home workspace. The restore settles it there before the room comes back, as every
    // workspace swap does (UX round 2, S1), so the room never deletes the task.
    private suspend fun CoroutineScope.assertUndoWindowSettlesAtHome(end: SignInEnd) {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.IROH)
        val repository = workspace.startProcess(route)
        val task = repository.seedTask("Write report")
        repository.selectTask(null)
        route.copyCurrentToAway()

        // R56-A02 blocks requestTaskDeletion during SigningIn, so the test leaves a home window
        // open (as a tap between reloadWorkspace(Cloud) and beginSignInAttempt can) before restore.
        endSignIn(workspace, repository, end) { repository.leaveHomeUndoWindowOpen(task) }

        assertRouteSettles(repository, route, ReplicationMode.IROH)
        assertNull("the window settled before the swap", repository.pendingTaskDeletion.value)
        val shown = repository.state.value.tasks
        assertTrue("the room keeps its task: $shown", shown.any { it.id == task.id })
        val queued = workspace.queuedTaskOperationTypes()
        assertFalse("the room never deletes it: $queued", TaskOperationType.Delete in queued)
        assertTrue("the delete is queued at home", route.away.queuesDelete(task))
    }

    // R55-A01 acceptance L4: the restore is a route change, so it starts a new account
    // generation, as setReplicationMode does. Work that the Cloud attempt started can no longer
    // commit under the restored route.
    private suspend fun CoroutineScope.assertRestoreRetiresTheCloudAttempt(end: SignInEnd) {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.OFFLINE)
        val repository = workspace.startProcess(route)
        val accountWorkspace = repository.accountWorkspace()
        var cloudAttempt: AccountAttemptIdentity? = null

        endSignIn(workspace, repository, end) { cloudAttempt = accountWorkspace.attemptIdentity(null) }

        assertRouteSettles(repository, route, ReplicationMode.OFFLINE)
        val attempt = checkNotNull(cloudAttempt)
        assertFalse(
            "the Cloud attempt (generation ${attempt.accountGeneration}) still owns generation " +
                "${accountWorkspace.generation}",
            accountWorkspace.owns(attempt, null),
        )
    }

    // R55-A01 acceptance L4: the restore closes the revision stream, as a route change away
    // from Cloud does. No fixture path opens one deterministically during a sign-in, so the test
    // leaves one open while the sign-in holds Cloud.
    private suspend fun CoroutineScope.assertRestoreClosesTheRevisionStream(end: SignInEnd) {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.OFFLINE)
        val repository = workspace.startProcess(route)
        val stream = RecordingRevisionStream()

        endSignIn(workspace, repository, end) { repository.leaveRevisionStreamOpen(stream) }
        repository.awaitPendingRevisionSignals()

        assertRouteSettles(repository, route, ReplicationMode.OFFLINE)
        assertTrue("the restore closed the revision stream", stream.cancelled)
    }

    // R55-A01 acceptance, v7: a sign-in from Cloud changes no route, so its end must not settle
    // an undo window the user opened before it; the delete can still be undone.
    private suspend fun CoroutineScope.assertCloudSignInKeepsTheUndoWindow(end: SignInEnd) {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.CENTRALIZED)
        val repository = workspace.startProcess(route)
        val task = repository.seedTask("Write report")
        repository.selectTask(null)
        repository.requestTaskDeletion(task.id)

        endSignIn(workspace, repository, end) {}

        assertRouteSettles(repository, route, ReplicationMode.CENTRALIZED)
        assertEquals("the undo window stays open", task.id, repository.pendingTaskDeletion.value?.taskId)
        val queued = workspace.queuedTaskOperationTypes()
        assertFalse("nothing is deleted yet: $queued", TaskOperationType.Delete in queued)
    }

    // Holds auth.signIn at its gate while the route is Cloud, runs [whileSigningIn], then ends the
    // attempt: the caller is cancelled, or the gate opens and the profile request fails offline.
    private suspend fun CoroutineScope.endSignIn(
        workspace: PendingDeletionWorkspace,
        repository: TimerRepository,
        end: SignInEnd,
        whileSigningIn: suspend () -> Unit,
    ) {
        val gate = CompletableDeferred<Unit>()
        workspace.auth.signInGate = gate
        val signingIn = launch { repository.signIn(CredentialProvider) }
        awaitSigningIn(repository)
        whileSigningIn()
        when (end) {
            SignInEnd.Cancelled -> signingIn.cancelAndJoin()
            SignInEnd.Failed -> {
                gate.complete(Unit)
                signingIn.join()
            }
        }
        assertEquals(AuthStatus.SignedOut, repository.state.value.authStatus)
    }

    private enum class SignInEnd { Cancelled, Failed }

    // A blank account id is a malformed profile (TimerSyncValidation.validateUser), which makes
    // the repository clear the rejected credentials; the store refuses that clear once.
    private fun rejectProfileAndRefuseTheCredentialClear(workspace: PendingDeletionWorkspace) {
        workspace.service.account = Account.copy(id = "")
        workspace.auth.failingClears = 1
    }

    // The route itself changes before signIn returns; the published state follows on the
    // repository's collector, so the test waits for it instead of reading a stale value.
    private suspend fun assertRouteSettles(
        repository: TimerRepository,
        route: WorkspaceSwapReplication,
        expected: ReplicationMode,
    ) {
        assertEquals(expected, route.state.value.mode)
        awaitDeletionCondition("published route $expected") { repository.state.value.network.mode == expected }
    }

    private suspend fun awaitSigningIn(repository: TimerRepository) =
        awaitDeletionCondition("sign-in started") { repository.state.value.authStatus == AuthStatus.SigningIn }

    // lifecycleScope runs on the main looper, which Robolectric drains only when asked.
    private suspend fun awaitOnMainLooper(label: String, condition: () -> Boolean) =
        awaitDeletionCondition(label) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }

    private fun LocalWorkspaceSnapshot?.queuesDelete(task: FocusTask): Boolean =
        this?.taskOperations.orEmpty().any { it.taskId == task.id && it.type == TaskOperationType.Delete }

    // The account generation and the revision stream have no public reader, so these tests reach
    // them as R54A04CredentialClearSitesTest reaches the account workspace lock.
    private fun TimerRepository.accountWorkspace(): AccountWorkspaceController =
        (privateField(this, "centralizedAccountSync") as CentralizedAccountSyncAggregate).workspace

    private fun TimerRepository.leaveHomeUndoWindowOpen(task: FocusTask) {
        (privateField(this, "pendingTaskDeletionWindow") as PendingTaskDeletionWindow)
            .open(task, PendingTaskDeletionMarker.SignedOutWorkspaceOwner)
    }

    private fun TimerRepository.leaveRevisionStreamOpen(stream: EventSource) {
        val lifecycle = privateField(privateField(this, "centralizedSyncRuntime"), "revisionLifecycle")
        lifecycle.javaClass.getDeclaredField("eventSource").apply { isAccessible = true }.set(lifecycle, stream)
    }

    private fun privateField(owner: Any, name: String): Any =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)

    private class RecordingRevisionStream : EventSource {
        @Volatile var cancelled = false
            private set

        override fun request(): Request = Request.Builder().url("https://example.test/revisions").build()

        override fun cancel() {
            cancelled = true
        }
    }

    private companion object {
        val Account = User("account-a", "a@example.test", "A", "")
    }
}
