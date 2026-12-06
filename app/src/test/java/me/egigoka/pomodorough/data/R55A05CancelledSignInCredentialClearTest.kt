package me.egigoka.pomodorough.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.crash.CrashReportingRuntime
import me.egigoka.pomodorough.data.PendingDeletionWorkspace.CredentialProvider
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-A05: a sign-in cancelled after the credential arrived clears that credential. When the
 * credential store refuses the clear, the tokens stay with no account, so the attempt must ask
 * for a local reset, as a failed sign-in and the R54-A04 account-switch cancel already do.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55A05CancelledSignInCredentialClearTest {
    private val workspaces = mutableListOf<PendingDeletionWorkspace>()
    private val reported = CopyOnWriteArrayList<Throwable>()
    private var previousDelegate: ((Throwable) -> Unit)? = null
    private var previousEnabled = false

    @Before
    fun setUp() {
        previousDelegate = CrashReporter.delegate
        previousEnabled = CrashReportingRuntime.reportingEnabled
        CrashReporter.delegate = reported::add
        CrashReportingRuntime.reportingEnabled = true
        CorruptStateReporter.resetForTest()
    }

    @After
    fun tearDown() {
        workspaces.forEach { it.close() }
        CrashReporter.delegate = previousDelegate ?: CrashReporter.delegate
        CrashReportingRuntime.reportingEnabled = previousEnabled
        CorruptStateReporter.resetForTest()
    }

    @Test
    fun refusedClearOnCancelAsksForTheLocalReset() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.OFFLINE)
        val repository = workspace.startProcess(route)
        workspace.auth.failingClears = 1

        val ended = cancelAfterTheCredentialArrived(workspace, repository)

        assertTrue("the cancellation still reaches the caller", ended.cancelled)
        assertFalse(ended.returned)
        val state = repository.state.value
        assertEquals(AuthStatus.SignedOut, state.authStatus)
        assertNull(state.user)
        assertEquals(text(R.string.unreadable_credential), state.notice)
        assertTrue("the app asks for a local reset", state.localAccountResetRequired)
        assertEquals("the store still holds the attempt's tokens", true, workspace.auth.active)
        val stored = workspace.storedLocal()
        assertNull("no stored account", stored.userJson)
        assertNull("no stored owner", stored.ownerUserId)
        assertEquals(
            listOf("Credential clear failed: stale tokens need recovery"),
            reported.map { it.message },
        )
    }

    // The held tokens belong to no account, so nothing may send them again before the reset.
    @Test
    fun refusedClearOnCancelNeverReplaysTheHeldTokens() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.OFFLINE)
        val repository = workspace.startProcess(route)
        workspace.auth.failingClears = 1
        cancelAfterTheCredentialArrived(workspace, repository)
        val profileRequests = workspace.service.profileRequests.get()

        repository.refresh()
        repository.onForeground()
        repository.initialize()
        delay(200)

        assertEquals("the held tokens never reach the server", profileRequests, workspace.service.profileRequests.get())
        assertEquals(AuthStatus.SignedOut, repository.state.value.authStatus)
        assertTrue(repository.state.value.localAccountResetRequired)
    }

    // The user sees what a failed sign-in with a refused clear shows: the same notice, the
    // reset request, no account and Cloud kept until the reset (R55-A01 acceptance N9).
    @Test
    fun refusedClearOnCancelShowsWhatARefusedClearOnAFailedSignInShows() = runBlocking {
        val cancelledWorkspace = PendingDeletionWorkspace().also(workspaces::add)
        val cancelledRoute = cancelledWorkspace.workspaceSwap(ReplicationMode.OFFLINE)
        val cancelled = cancelledWorkspace.startProcess(cancelledRoute)
        cancelledWorkspace.auth.failingClears = 1
        cancelAfterTheCredentialArrived(cancelledWorkspace, cancelled)

        val failedWorkspace = PendingDeletionWorkspace().also(workspaces::add)
        val failedRoute = failedWorkspace.workspaceSwap(ReplicationMode.OFFLINE)
        val failed = failedWorkspace.startProcess(failedRoute)
        failedWorkspace.service.account = Account.copy(id = "")
        failedWorkspace.auth.failingClears = 1
        failed.signIn(CredentialProvider)

        assertEquals(visibleAccountState(failed, failedWorkspace), visibleAccountState(cancelled, cancelledWorkspace))
        assertEquals(ReplicationMode.CENTRALIZED, failedRoute.state.value.mode)
        assertEquals(ReplicationMode.CENTRALIZED, cancelledRoute.state.value.mode)
    }

    // The reset the app asks for retries the clear, so the held tokens go and the account is free.
    @Test
    fun resetAfterARefusedClearOnCancelRemovesTheHeldTokens() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.OFFLINE)
        val repository = workspace.startProcess(route)
        workspace.auth.failingClears = 1
        cancelAfterTheCredentialArrived(workspace, repository)

        repository.resetLocalAccount()

        assertFalse("the tokens are gone", workspace.auth.active)
        assertFalse("the reset finished", repository.state.value.localAccountResetRequired)
        assertEquals(AuthStatus.SignedOut, repository.state.value.authStatus)
        assertNull(workspace.storedLocal().ownerUserId)
    }

    // Started on Cloud, the reset's initialize() finds nothing new to clear and the fake logout keeps
    // the tokens, so only the reset's own clear() can remove them.
    @Test
    fun resetOnACloudStartRunsItsOwnClear() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.CENTRALIZED)
        val repository = workspace.startProcess(route)
        workspace.auth.failingClears = 1
        cancelAfterTheCredentialArrived(workspace, repository)
        assertTrue(workspace.auth.active)
        assertTrue(repository.state.value.localAccountResetRequired)
        workspace.auth.logoutKeepsTokens = true

        repository.resetLocalAccount()

        assertFalse("the reset's clear removed the tokens", workspace.auth.active)
        assertFalse(repository.state.value.localAccountResetRequired)
        assertEquals(AuthStatus.SignedOut, repository.state.value.authStatus)
        assertNull(workspace.storedLocal().ownerUserId)
    }

    // The reset gate refuses a new sign-in while the attempt's tokens are held, so nothing reaches
    // the server until the reset. Base lets the new sign-in run and sign in.
    @Test
    fun newSignInAfterARefusedClearOnCancelSendsNoProfileRequest() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.OFFLINE)
        val repository = workspace.startProcess(route)
        workspace.auth.failingClears = 1
        cancelAfterTheCredentialArrived(workspace, repository)
        val profileRequests = workspace.service.profileRequests.get()
        workspace.service.profileGate = null

        withTimeout(10_000) { repository.signIn(CredentialProvider) }

        assertEquals("no profile request before the reset", profileRequests, workspace.service.profileRequests.get())
        assertEquals(AuthStatus.SignedOut, repository.state.value.authStatus)
        assertTrue(repository.state.value.localAccountResetRequired)
        assertNull(workspace.storedLocal().ownerUserId)
    }

    // Three refused clears in a row (the cancel, the orphan check in the first reset's initialize()
    // and that reset's own clear) file one report. It carries a fixed sentence and no account data.
    @Test
    fun repeatedRefusedClearsFileOneFixedReport() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.OFFLINE)
        val repository = workspace.startProcess(route)
        workspace.auth.failingClears = 3
        workspace.auth.logoutKeepsTokens = true
        cancelAfterTheCredentialArrived(workspace, repository)

        repository.resetLocalAccount()
        assertEquals(text(R.string.local_account_reset_failed_credentials_were_not_cleared), repository.state.value.notice)
        assertTrue("the reset is still asked for", repository.state.value.localAccountResetRequired)
        repository.resetLocalAccount()

        assertFalse(workspace.auth.active)
        assertFalse(repository.state.value.localAccountResetRequired)
        val report = reported.single()
        assertEquals("Credential clear failed: stale tokens need recovery", report.message)
        assertNull(report.cause)
        val rendered = report.toString() + report.stackTraceToString()
        listOf(Account.id, Account.email, "id-token", "2030-01-01").forEach {
            assertFalse("report leaks $it", rendered.contains(it))
        }
    }

    // A cancellation thrown by clear() itself is rethrown, not read as a refused clear: no reset
    // request and no CredentialClear report.
    @Test
    fun cancelledClearOnCancelIsNotReadAsARefusal() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.OFFLINE)
        val repository = workspace.startProcess(route)
        workspace.auth.clearFailure = CancellationException("clear cancelled")

        val ended = cancelAfterTheCredentialArrived(workspace, repository)

        assertTrue(ended.cancelled)
        assertFalse("no reset for a cancelled clear", repository.state.value.localAccountResetRequired)
        assertTrue("no CredentialClear report for a cancelled clear", reported.isEmpty())
    }

    // A clean clear behaves as before: no notice, no reset, the chosen route comes back.
    @Test
    fun clearedCredentialOnCancelStaysSilent() = runBlocking {
        val workspace = PendingDeletionWorkspace().also(workspaces::add)
        val route = workspace.workspaceSwap(ReplicationMode.OFFLINE)
        val repository = workspace.startProcess(route)

        val ended = cancelAfterTheCredentialArrived(workspace, repository)

        assertTrue(ended.cancelled)
        assertFalse("the token is cleared", workspace.auth.active)
        val state = repository.state.value
        assertEquals(AuthStatus.SignedOut, state.authStatus)
        assertNull(state.notice)
        assertFalse(state.localAccountResetRequired)
        assertTrue("a clean clear stays silent", reported.isEmpty())
        assertEquals(ReplicationMode.OFFLINE, route.state.value.mode)
        awaitDeletionCondition("published OFFLINE") { repository.state.value.network.mode == ReplicationMode.OFFLINE }
    }

    private class SignInEnd(val cancelled: Boolean, val returned: Boolean)

    // Holds the profile request so the credential is stored, then cancels the caller as an
    // activity recreation does.
    private suspend fun CoroutineScope.cancelAfterTheCredentialArrived(
        workspace: PendingDeletionWorkspace,
        repository: TimerRepository,
    ): SignInEnd {
        workspace.service.account = Account
        workspace.service.profileGate = CompletableDeferred()
        var returned = false
        val signingIn: Job = launch {
            repository.signIn(CredentialProvider)
            returned = true
        }
        withTimeout(10_000) { workspace.service.profileReached.await() }
        assertTrue("credential stored before the cancel", workspace.auth.active)
        signingIn.cancelAndJoin()
        return SignInEnd(signingIn.isCancelled, returned)
    }

    private suspend fun visibleAccountState(repository: TimerRepository, workspace: PendingDeletionWorkspace) =
        repository.state.value.let { state ->
            listOf(
                state.authStatus, state.user, state.notice, state.noticeAction, state.localAccountResetRequired,
                workspace.auth.active, workspace.storedLocal().ownerUserId, workspace.storedLocal().userJson,
            )
        }

    private fun text(id: Int): String = ApplicationProvider.getApplicationContext<Application>().getString(id)

    private companion object {
        val Account = User("account-a", "a@example.test", "A", "")
    }
}
