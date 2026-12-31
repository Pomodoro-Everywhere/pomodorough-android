package me.egigoka.pomodorough.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.crash.CrashReportingRuntime
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.DurationsMs
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.BootstrapStrategy
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerRepositoryContract
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import me.egigoka.pomodorough.data.auth.GoogleCredentialProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description

@OptIn(ExperimentalCoroutinesApi::class)
class PomodoroughViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun presetsUseValidatedDurationChangesOnceAndStopAtAnActiveTimer() = runTest(mainDispatcherRule.dispatcher) {
        val repo = RecordingTimerRepository()
        val state = AppState(ready = true, authStatus = AuthStatus.SignedOut)
        repo.mutableState.value = state
        val model = PomodoroughViewModel(repo)
        val target = DurationsMs(30 * 60_000L, 10 * 60_000L, 12 * 60_000L)
        model.applyPreset(target)
        model.applyPreset(target)
        runCurrent()
        assertEquals(target, repo.state.value.settings.effectiveDurationsMs())
        assertEquals(3, repo.events.count { it.startsWith("changeDuration:") })
        val paused = CanonicalTimer("id", TimerPhase.Focus, TimerStatus.Paused, 60_000, 1_000, "2026-01-02T00:00:00Z")
        repo.mutableState.value = state.copy(timer = paused)
        model.applyPreset(target)
        runCurrent()
        assertEquals(3, repo.events.count { it.startsWith("changeDuration:") })
        repo.mutableState.value = state.copy(localAccountResetRequired = true)
        model.applyPreset(target)
        runCurrent()
        assertEquals(3, repo.events.count { it.startsWith("changeDuration:") })
    }

    @Test
    fun initializesAndForwardsEveryUserAction() = runTest(mainDispatcherRule.dispatcher) {
        val repository = RecordingTimerRepository()
        val credentialProvider = object : GoogleCredentialProvider {
            override suspend fun identityToken(serverClientId: String, nonce: String) =
                "identity-token"
        }
        val viewModel = PomodoroughViewModel(repository)
        runCurrent()

        val signInJob = launch { viewModel.signIn(credentialProvider) }
        viewModel.logout()
        viewModel.resetLocalAccount()
        viewModel.refresh()
        viewModel.toggleTimer()
        viewModel.finishTimer()
        viewModel.cancelTimer()
        viewModel.clearTimer()
        viewModel.selectPhase("short_break")
        viewModel.skipPhase("focus", "timer-shown")
        viewModel.changeDuration("focus", 5)
        viewModel.setAutoStart(true)
        viewModel.selectTask("task-1")
        viewModel.addTask("Write tests") {}
        viewModel.deleteTask("task-1")
        viewModel.resolveHistory(BootstrapStrategy.Merge)
        viewModel.recoverHistoryResolution()
        viewModel.confirmAccountSwitch()
        viewModel.cancelAccountSwitch()
        viewModel.dismissConflict()
        viewModel.dismissNotice()
        viewModel.setReplicationMode(ReplicationMode.OFFLINE)
        viewModel.createIrohRoom("Design desk")
        viewModel.joinIrohRoom("invite")
        viewModel.leaveIrohRoom()
        viewModel.refreshIrohInvite()
        viewModel.syncIrohNow()
        runCurrent()
        signInJob.join()

        assertSame(repository.state, viewModel.state)
        assertSame(credentialProvider, repository.credentialProvider)
        assertEquals("initialize", repository.events.first())
        assertEquals(
            setOf(
                "initialize",
                "signIn",
                "refresh",
                "dismissConflict",
                "dismissNotice",
                "logout",
                "resetLocalAccount",
                "toggleTimer",
                "finishTimer",
                "cancelAndClearTimer",
                "clearTimer",
                "selectPhase:short_break",
                "skipPhase:focus:timer-shown",
                "changeDuration:focus:5",
                "setAutoStart:true",
                "selectTask:task-1",
                "addTask:Write tests",
                "deleteTask:task-1",
                "resolveHistory:Merge",
                "recoverCorruptedResolution",
                "confirmAccountSwitch",
                "cancelAccountSwitch",
                "setReplicationMode:OFFLINE",
                "createIrohRoom:Design desk",
                "joinIrohRoom:invite",
                "leaveIrohRoom",
                "refreshIrohInvite",
                "syncIrohNow",
            ),
            repository.events.toSet(),
        )
        assertEquals(28, repository.events.size)
    }

    @Test
    fun foregroundPollsRunningTimerAndBackgroundStopsPolling() =
        runTest(mainDispatcherRule.dispatcher) {
            val repository = RecordingTimerRepository()
            val viewModel = PomodoroughViewModel(repository)
            runCurrent()
            repository.mutableState.value = AppState(timer = runningTimer())

            viewModel.onForeground()
            runCurrent()
            advanceTimeBy(1_000)
            runCurrent()
            val completionsBeforeBackground = repository.events.count { it == "finishExpiredTimer" }

            viewModel.onBackground()
            advanceTimeBy(1_000)
            runCurrent()

            assertEquals(2, completionsBeforeBackground)
            assertEquals(
                completionsBeforeBackground,
                repository.events.count { it == "finishExpiredTimer" },
            )
            assertEquals(1, repository.events.count { it == "onForeground" })
            assertEquals(1, repository.events.count { it == "onBackground" })
        }

    @Test
    fun replacingForegroundLoopDoesNotDuplicatePolling() = runTest(mainDispatcherRule.dispatcher) {
        val repository = RecordingTimerRepository()
        val viewModel = PomodoroughViewModel(repository)
        runCurrent()
        repository.mutableState.value = AppState(timer = runningTimer())

        viewModel.onForeground()
        runCurrent()
        viewModel.onForeground()
        runCurrent()
        advanceTimeBy(500)
        runCurrent()

        assertEquals(1, repository.events.count { it == "finishExpiredTimer" })
        viewModel.onBackground()
        runCurrent()
    }

    @Test
    fun successfulExpiryStopsPollingWithoutWaitingForStateEmission() =
        runTest(mainDispatcherRule.dispatcher) {
            val repository = RecordingTimerRepository().apply { finishExpiredResult = true }
            val viewModel = PomodoroughViewModel(repository)
            runCurrent()
            repository.mutableState.value = AppState(timer = runningTimer())

            viewModel.onForeground()
            runCurrent()
            advanceTimeBy(1_500)
            runCurrent()

            assertEquals(1, repository.events.count { it == "finishExpiredTimer" })
            viewModel.onBackground()
            runCurrent()
        }

    @Test
    fun tickerDeliversAlertThroughSharedCoordinatorAndStops() =
        runTest(mainDispatcherRule.dispatcher) {
            val repository = RecordingTimerRepository().apply {
                finishExpiredResult = true
                consumeResult = true
            }
            val notified = mutableListOf<String>()
            val viewModel = PomodoroughViewModel(repository) { timerId ->
                notified += timerId
                true
            }
            runCurrent()
            repository.mutableState.value = AppState(timer = runningTimer())

            viewModel.onForeground()
            runCurrent()
            advanceTimeBy(1_500)
            runCurrent()
            advanceTimeBy(1_500)
            runCurrent()

            assertEquals(1, repository.events.count { it == "finishExpiredTimer" })
            assertEquals(listOf("consumeCompletionAlert:timer-1"), repository.consumeCalls)
            assertEquals(listOf("timer-1"), notified)
            viewModel.onBackground()
            runCurrent()
        }

    @Test
    fun tickerAlertFailureStillStopsPollingWithoutCrashing() =
        runTest(mainDispatcherRule.dispatcher) {
            val repository = RecordingTimerRepository().apply {
                finishExpiredResult = true
                consumeError = java.io.IOException("sound failed")
            }
            val viewModel = PomodoroughViewModel(repository) { true }
            runCurrent()
            repository.mutableState.value = AppState(timer = runningTimer())

            viewModel.onForeground()
            runCurrent()
            advanceTimeBy(1_500)
            runCurrent()

            assertEquals(1, repository.events.count { it == "finishExpiredTimer" })
            assertEquals(listOf("consumeCompletionAlert:timer-1"), repository.consumeCalls)
            viewModel.onBackground()
            runCurrent()
        }

    // R55-L02: a failed foreground alert records one bounded report that
    // carries no timer id, task name or exception text.
    @Test
    fun tickerAlertFailureRecordsOneReportWithoutPrivateData() =
        runTest(mainDispatcherRule.dispatcher) {
            val reports = recordCrashReports()
            val repository = RecordingTimerRepository().apply {
                finishExpiredResult = true
                consumeError = IllegalStateException("alert failed for timer-1 task Write the quarterly report")
            }
            val viewModel = PomodoroughViewModel(repository) { true }
            runCurrent()
            repository.mutableState.value = AppState(timer = runningTimer())

            viewModel.onForeground()
            runCurrent()
            advanceTimeBy(1_500)
            runCurrent()

            assertEquals(listOf("consumeCompletionAlert:timer-1"), repository.consumeCalls)
            assertEquals(1, reports.size)
            val report = reports.single()
            assertTrue(report is CompletionAlertReport)
            assertEquals(CompletionAlertFailure.Unexpected.reportMessage, report.message)
            assertEquals(null, report.cause)
            assertFalse(report.message.orEmpty().contains("timer-1"))
            assertFalse(report.message.orEmpty().contains("quarterly"))
            viewModel.onBackground()
            runCurrent()
        }

    @Test
    fun tickerAlertCancellationIsNotReported() = runTest(mainDispatcherRule.dispatcher) {
        val reports = recordCrashReports()
        val repository = RecordingTimerRepository().apply {
            finishExpiredResult = true
            consumeError = kotlinx.coroutines.CancellationException("ticker cancelled")
        }
        val viewModel = PomodoroughViewModel(repository) { true }
        runCurrent()
        repository.mutableState.value = AppState(timer = runningTimer())

        viewModel.onForeground()
        runCurrent()
        advanceTimeBy(1_500)
        runCurrent()

        assertEquals(listOf("consumeCompletionAlert:timer-1"), repository.consumeCalls)
        assertTrue("a cancellation is not a failure", reports.isEmpty())
        viewModel.onBackground()
        runCurrent()
    }

    @Test
    fun completionAlertFailuresAreClassifiedAndBounded() {
        val reports = recordCrashReports()

        assertEquals(
            CompletionAlertFailure.NotificationRefused,
            handleCompletionAlertFailure(SecurityException("permission withdrawn")),
        )
        assertTrue("a refused post is expected and stays unreported", reports.isEmpty())
        repeat(2) {
            assertEquals(
                CompletionAlertFailure.Unexpected,
                handleCompletionAlertFailure(java.io.IOException("sound failed")),
            )
        }
        assertEquals("one report per process", 1, reports.size)
        val cancellation = kotlinx.coroutines.CancellationException("cancelled")
        val thrown = runCatching { classifyCompletionAlertFailure(cancellation) }.exceptionOrNull()
        assertSame(cancellation, thrown)
    }

    // R55-L02 L5: a failure while reporting is off is not reported and does
    // not use up the once-per-process slot; after consent the next one is.
    @Test
    fun completionAlertReportSlotWaitsForConsent() {
        val reports = recordCrashReports()
        CrashReportingRuntime.reportingEnabled = false

        handleCompletionAlertFailure(java.io.IOException("sound failed"))
        assertTrue(reports.isEmpty())
        CrashReportingRuntime.reportingEnabled = true
        handleCompletionAlertFailure(java.io.IOException("sound failed"))

        assertEquals("the first failure after consent is reported", 1, reports.size)
        assertEquals(CompletionAlertFailure.Unexpected.reportMessage, reports.single().message)
    }

    private fun recordCrashReports(): MutableList<Throwable> {
        val reports = mutableListOf<Throwable>()
        val previousDelegate = CrashReporter.delegate
        val previousEnabled = CrashReportingRuntime.reportingEnabled
        CompletionAlertReporter.resetForTest()
        CrashReporter.delegate = { reports += it }
        CrashReportingRuntime.reportingEnabled = true
        crashReporterRestore = {
            CrashReporter.delegate = previousDelegate
            CrashReportingRuntime.reportingEnabled = previousEnabled
            CompletionAlertReporter.resetForTest()
        }
        return reports
    }

    private var crashReporterRestore: () -> Unit = {}

    @After
    fun restoreCrashReporter() {
        crashReporterRestore()
    }

    // AND-16: a join that leaves no room open marks the invite form as failed until the invite changes.
    @Test
    fun failedJoinMarksTheInviteUntilItIsEdited() = runTest(mainDispatcherRule.dispatcher) {
        val repository = RecordingTimerRepository()
        val viewModel = PomodoroughViewModel(repository)
        runCurrent()

        viewModel.joinIrohRoom("pomodorough1:broken")
        runCurrent()
        assertTrue("a join that opened no room is a failure", viewModel.joinInviteFailed)

        viewModel.updateJoinInviteDraft("pomodorough1:fixed")
        assertFalse("an edited invite clears the failure", viewModel.joinInviteFailed)

        viewModel.joinIrohRoom("pomodorough1:broken")
        runCurrent()
        viewModel.clearJoinInviteDraft()
        assertFalse("a cleared invite clears the failure", viewModel.joinInviteFailed)
    }

    @Test
    fun joinThatOpensARoomIsNotAFailure() = runTest(mainDispatcherRule.dispatcher) {
        val repository = RecordingTimerRepository().apply { joinedRoomId = "room-1" }
        val viewModel = PomodoroughViewModel(repository)
        runCurrent()

        viewModel.joinIrohRoom("pomodorough1:good")
        runCurrent()

        assertFalse(viewModel.joinInviteFailed)
    }

    private fun runningTimer() = CanonicalTimer(
        id = "timer-1",
        phase = "focus",
        status = TimerStatus.Running,
        plannedDurationMs = 60_000,
        elapsedAtAnchorMs = 0,
        anchorAt = "2026-01-01T00:00:00Z",
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val dispatcher: TestDispatcher = StandardTestDispatcher(),
) : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(dispatcher)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}

private class RecordingTimerRepository : TimerRepositoryContract {
    val mutableState = MutableStateFlow(AppState())
    override val state: StateFlow<AppState> = mutableState
    val events = mutableListOf<String>()
    var credentialProvider: GoogleCredentialProvider? = null
    var finishExpiredResult = false
    var consumeResult = false
    var consumeError: Throwable? = null
    val consumeCalls = mutableListOf<String>()

    override suspend fun initialize() = record("initialize")
    override suspend fun signIn(credentialProvider: GoogleCredentialProvider) {
        this.credentialProvider = credentialProvider
        record("signIn")
    }
    override suspend fun logout() = record("logout")
    override suspend fun resetLocalAccount() = record("resetLocalAccount")
    override suspend fun deleteAccount(confirmation: String) = record("deleteAccount:$confirmation")
    override fun refresh() = record("refresh")
    override suspend fun toggleTimer() = record("toggleTimer")
    override suspend fun finishTimer() = record("finishTimer")
    override suspend fun cancelAndClearTimer() = record("cancelAndClearTimer")
    override suspend fun clearTimer() = record("clearTimer")
    override suspend fun selectPhase(phase: String) = record("selectPhase:$phase")
    override suspend fun skipPhase(destination: String, endedTimerId: String?) =
        record("skipPhase:$destination:$endedTimerId")
    override suspend fun changeDuration(phase: String, delta: Int) {
        record("changeDuration:$phase:$delta")
        val settings = state.value.settings
        mutableState.value = state.value.copy(settings = settings.withMinutes(phase, settings.minutesFor(phase) + delta))
    }
    override suspend fun setAutoStart(enabled: Boolean) = record("setAutoStart:$enabled")
    override suspend fun selectTask(taskId: String?) = record("selectTask:$taskId")
    override suspend fun addTask(title: String): Boolean {
        record("addTask:$title")
        return true
    }
    override suspend fun deleteTask(taskId: String) = record("deleteTask:$taskId")
    override suspend fun finishExpiredTimer(): Boolean {
        record("finishExpiredTimer")
        return finishExpiredResult
    }
    override suspend fun consumeCompletionAlert(
        timerId: String,
        notify: suspend (timerId: String) -> Boolean,
    ): Boolean {
        record("consumeCompletionAlert:$timerId")
        consumeCalls += "consumeCompletionAlert:$timerId"
        consumeError?.let { throw it }
        return if (consumeResult) notify(timerId) else false
    }
    override suspend fun resolveHistory(strategy: BootstrapStrategy) =
        record("resolveHistory:${strategy.name}")
    override suspend fun recoverCorruptedResolution() = record("recoverCorruptedResolution")
    override suspend fun confirmAccountSwitch() = record("confirmAccountSwitch")
    override suspend fun cancelAccountSwitch() = record("cancelAccountSwitch")
    override fun dismissConflict() = record("dismissConflict")
    override fun dismissNotice() = record("dismissNotice")
    override suspend fun setReplicationMode(mode: ReplicationMode) =
        record("setReplicationMode:${mode.name}")
    override suspend fun createIrohRoom(name: String) = record("createIrohRoom:$name")
    var joinedRoomId: String? = null
    override suspend fun joinIrohRoom(invite: String) {
        record("joinIrohRoom:$invite")
        mutableState.value = mutableState.value.let { it.copy(network = it.network.copy(roomId = joinedRoomId)) }
    }
    override suspend fun leaveIrohRoom() = record("leaveIrohRoom")
    override suspend fun refreshIrohInvite() = record("refreshIrohInvite")
    override suspend fun syncIrohNow() = record("syncIrohNow")
    override fun onForeground() = record("onForeground")
    override fun onBackground() = record("onBackground")

    private fun record(event: String) {
        events += event
    }
}
