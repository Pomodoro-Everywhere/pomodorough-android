package me.egigoka.pomodorough.data

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.api.ApiException
import me.egigoka.pomodorough.data.api.PomodoroughService
import me.egigoka.pomodorough.data.auth.AuthCredentialState
import me.egigoka.pomodorough.data.auth.AuthSession
import me.egigoka.pomodorough.data.auth.GoogleCredentialProvider
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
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

/** A failed completion or plan request is a notice only when one of the user's changes waits for it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class QuietCompletionSyncTest {
    private lateinit var database: PomodoroughDatabase
    private lateinit var repository: TimerRepository
    private val service = FailingCompletionService()
    private val auth = LocalAuth()
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, PomodoroughDatabase::class.java)
            .allowMainThreadQueries().build()
        database.timerDao().insertState(
            LocalStateEntity(
                deviceId = "device-1",
                settingsJson = json.encodeToString(TimerSettings()),
                userJson = json.encodeToString(service.profile),
                ownerUserId = service.profile.id,
            ),
        )
        repository = openRepository()
    }

    private suspend fun openRepository() = TimerRepository(
        context = ApplicationProvider.getApplicationContext(),
        dao = database.timerDao(),
        api = service,
        auth = auth,
        json = json,
        networkAvailable = { true },
    ).also { it.initialize() }

    @After
    fun tearDown() = runBlocking {
        repository.shutdownForTest()
        database.close()
    }

    @Test
    fun aFailedRequestWithNothingWaitingShowsNoNotice() = runBlocking {
        awaitFailedRequests()

        assertFalse(repository.state.value.completionSyncError)
        assertFalse(repository.state.value.planSyncError)
    }

    @Test
    fun aFailedRequestWithAWaitingCompletionShowsTheNotice() = runBlocking {
        assertTrue(repository.addTask("Alpha"))
        withTimeout(5_000) { while (repository.state.value.tasks.isEmpty()) delay(10) }

        repository.setTaskDone(repository.state.value.tasks.single().id, true)
        repository.refresh()

        withTimeout(5_000) { while (!repository.state.value.completionSyncError) delay(10) }
    }

    @Test
    fun aFailedRequestWithAWaitingPlanShowsTheNotice() = runBlocking {
        assertTrue(repository.addTask("Alpha"))
        withTimeout(5_000) { while (repository.state.value.tasks.isEmpty()) delay(10) }

        repository.planTaskForToday(repository.state.value.tasks.single().id, "last", null)
        repository.refresh()

        withTimeout(5_000) { while (!repository.state.value.planSyncError) delay(10) }
    }

    @Test
    fun anUnreadableCompletionFileShowsTheNoticeWithNothingWaiting() = runBlocking {
        repository.shutdownForTest()
        val file = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("task-board", Context.MODE_PRIVATE)
        file.edit().clear().putString("completion:account:${service.profile.id}", "not json").commit()

        repository = openRepository()

        assertTrue(repository.state.value.completionSyncError)
    }

    @Test
    fun unreadablePlansKeepTheNoticeUntilTheyOpenAgain() = runBlocking {
        repository.shutdownForTest()
        val file = database.openHelper.writableDatabase
        val createTable = file.query("SELECT sql FROM sqlite_master WHERE name = 'pending_task_plans'")
            .use { it.moveToFirst(); it.getString(0) }
        file.execSQL("DROP TABLE pending_task_plans")
        service.acceptsPlans = true

        repository = openRepository()
        assertTrue(repository.state.value.planSyncError)
        val before = service.completionFailures.get()
        awaitSyncs { service.completionFailures.get() >= before + 2 }
        assertTrue(repository.state.value.planSyncError)

        file.execSQL(createTable)
        awaitSyncs { !repository.state.value.planSyncError }
    }

    @Test
    fun plansThatDidNotMoveAtSignInMoveBeforeTheNextPlanSync() = runBlocking {
        val taskId = openSignedOutRepositoryWithAPlannedTask()
        val file = database.openHelper.writableDatabase
        file.execSQL(
            "CREATE TRIGGER refuse_account_plans BEFORE INSERT ON task_plans " +
                "WHEN NEW.scope LIKE 'account:%' BEGIN SELECT RAISE(ABORT, 'refused'); END",
        )

        repository.signIn(UnusedCredentialProvider)
        withTimeout(5_000) { while (!repository.state.value.planSyncError) delay(10) }
        assertTrue(service.receivedPlans.isEmpty())

        file.execSQL("DROP TRIGGER refuse_account_plans")
        // The server has the plan before the answer clears the notice.
        awaitSyncs { taskId in service.receivedPlans && !repository.state.value.planSyncError }
    }

    @Test
    fun aPlanEditAfterAFailedResetIsKept() = runBlocking {
        val remote = remoteTask("Remote")
        keepRemoteWithAFailedPlanReset(remote)

        repository.planTaskForToday(remote.id, "last", null)
        assertTrue(repository.state.value.todayPlan.isEmpty())

        allowThePlanReset()
        repository.planTaskForToday(remote.id, "last", null)
        awaitSyncs { remote.id in service.receivedPlans }
        assertEquals(setOf(remote.id), service.receivedPlans)
    }

    @Test
    fun anUnplanAfterAFailedResetClearsTheTaskFromToday() = runBlocking {
        val remote = remoteTask("Alpha")
        keepRemoteWithAFailedPlanReset(remote)
        assertEquals(listOf(remote.id), repository.state.value.todayPlan.map { it.taskId })

        allowThePlanReset()
        repository.unplanTask(remote.id)

        assertTrue(repository.state.value.todayPlan.isEmpty())
    }

    /** Signs in with a planned "Alpha" and keeps the server's history while the saved plans refuse the reset. */
    private suspend fun keepRemoteWithAFailedPlanReset(remote: FocusTask) {
        openSignedOutRepositoryWithAPlannedTask()
        service.addRemoteTaskWithSession(remote)
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse_account_meta BEFORE INSERT ON task_plan_meta " +
                "WHEN NEW.scope LIKE 'account:%' BEGIN SELECT RAISE(ABORT, 'refused'); END",
        )
        repository.signIn(UnusedCredentialProvider)
        withTimeout(5_000) { while (repository.state.value.historyResolution == null) delay(10) }
        repository.resolveHistory(BootstrapStrategy.KeepRemote)
        assertNull(repository.state.value.historyResolution)
        withTimeout(5_000) { while (!repository.state.value.planSyncError) delay(10) }
    }

    private fun allowThePlanReset() =
        database.openHelper.writableDatabase.execSQL("DROP TRIGGER refuse_account_meta")

    /** The core refuses a task whose id does not come from its title. */
    private fun remoteTask(title: String): FocusTask {
        val assets = ApplicationProvider.getApplicationContext<Context>().assets
        val identity = SharedCore.fromAssets(assets).dispatch("task.identity.v1", """{"title":"$title"}""").jsonObject
        return FocusTask(identity.getValue("id").jsonPrimitive.content, title)
    }

    private suspend fun openSignedOutRepositoryWithAPlannedTask(): String {
        repository.shutdownForTest()
        database.clearAllTables()
        database.timerDao().insertState(
            LocalStateEntity(deviceId = "device-1", settingsJson = json.encodeToString(TimerSettings())),
        )
        auth.signedIn = false
        service.acceptsPlans = true
        repository = openRepository()
        assertTrue(repository.addTask("Alpha"))
        withTimeout(5_000) { while (repository.state.value.tasks.isEmpty()) delay(10) }
        val taskId = repository.state.value.tasks.single().id
        repository.planTaskForToday(taskId, "last", null)
        withTimeout(5_000) { while (repository.state.value.todayPlan.isEmpty()) delay(10) }
        return taskId
    }

    private suspend fun awaitSyncs(done: () -> Boolean) = withTimeout(10_000) {
        while (!done()) {
            repository.refresh()
            delay(50)
        }
    }

    /** The second failure of each kind proves that the first one was published. */
    private suspend fun awaitFailedRequests() = withTimeout(10_000) {
        while (service.planFailures.get() < 1) delay(10)
        repository.refresh()
        while (service.planFailures.get() < 2) {
            delay(50)
            repository.refresh()
        }
        assertTrue(service.completionFailures.get() >= 2)
    }

    private object UnusedCredentialProvider : GoogleCredentialProvider {
        override suspend fun identityToken(serverClientId: String, nonce: String) = error("unused")
    }

    private class LocalAuth : AuthSession {
        @Volatile var signedIn = true

        override suspend fun signIn(credentialProvider: GoogleCredentialProvider, deviceId: String): TokenPair {
            signedIn = true
            return TokenPair("a", "2030-01-01T00:00:00Z", "r", "2030-01-01T00:00:00Z")
        }

        override fun hasTokens() = signedIn
        override fun credentialState() = if (signedIn) AuthCredentialState.Active else AuthCredentialState.Empty
        override suspend fun <T> authorized(block: suspend (String) -> T) = block("access")
        override suspend fun logout() = Unit
        override fun clear() = Unit
    }

    private class FailingCompletionService : PomodoroughService {
        val profile = User("account-1", "a1@example.test", "A", "")
        val completionFailures = AtomicInteger()
        val planFailures = AtomicInteger()

        val receivedPlans: MutableSet<String> = ConcurrentHashMap.newKeySet()

        @Volatile var acceptsPlans = false
        private val tasks = ConcurrentHashMap<String, FocusTask>()

        @Volatile private var selectedTaskId: String? = null

        @Volatile private var history: List<HistoryItem> = emptyList()

        private val empty = SyncResponse(
            acknowledgements = emptyList(),
            revision = 0,
            canonicalTimer = null,
            history = emptyList(),
            serverTime = "2026-01-01T00:00:00Z",
            serverHlcWallMs = 1_767_225_600_000,
            serverHlcCounter = 0,
            durationAcknowledgements = emptyList(),
            durationsMs = DurationsMs(),
            taskAcknowledgements = emptyList(),
            tasks = emptyList(),
            taskCompletionIncarnation = "11111111-1111-4111-8111-111111111111",
            taskPlanIncarnation = "11111111-1111-4111-8111-111111111111",
        )

        /** A finished session on the server makes the sign-in ask which history to keep. */
        fun addRemoteTaskWithSession(task: FocusTask) {
            tasks[task.id] = task
            history = listOf(
                HistoryItem(
                    id = "remote-history",
                    timerId = "remote-timer",
                    phase = TimerPhase.Focus,
                    status = TimerStatus.Completed,
                    plannedDurationMs = 1_500_000,
                    completedAt = "2025-12-31T00:00:00Z",
                    elapsedMs = 1_500_000,
                    taskId = task.id,
                ),
            )
        }

        override suspend fun me(accessToken: String) = MeResponse(profile, "")
        override suspend fun bootstrap(accessToken: String) = accept(emptyList(), emptyList())
        override suspend fun resolveBootstrap(accessToken: String, request: BootstrapResolutionRequest) =
            accept(request.taskOperations, request.selectedTaskOperations.orEmpty())

        /** Accepts new tasks as the server does. The sync stops when an operation has no acknowledgement. */
        override suspend fun sync(accessToken: String, request: SyncRequest) =
            accept(request.taskOperations, request.selectedTaskOperations)

        private fun accept(
            taskOperations: List<TaskOperation>,
            selectedTaskOperations: List<SelectedTaskOperation>,
        ): SyncResponse {
            taskOperations.forEach { tasks[it.taskId] = FocusTask(it.taskId, checkNotNull(it.title)) }
            selectedTaskOperations.lastOrNull()?.let { selectedTaskId = it.taskId }
            return empty.copy(
                history = history,
                taskAcknowledgements = taskOperations.map { TaskAcknowledgement(it.id, "applied") },
                tasks = tasks.values.toList(),
                selectedTaskAcknowledgements = selectedTaskOperations.map {
                    SelectedTaskAcknowledgement(it.id, "applied")
                },
                selectedTaskId = selectedTaskId,
            )
        }

        override suspend fun taskCompletions(
            accessToken: String,
            incarnation: String,
            request: TaskCompletionRequest,
        ): TaskCompletionResponse {
            completionFailures.incrementAndGet()
            throw ApiException(503, "unavailable")
        }
        override suspend fun taskPlans(
            accessToken: String,
            incarnation: String,
            request: TaskPlanRequest,
        ): TaskPlanResponse {
            if (acceptsPlans) {
                receivedPlans += request.changes.map { it.taskId }
                return TaskPlanResponse(request.changes)
            }
            planFailures.incrementAndGet()
            throw ApiException(503, "unavailable")
        }
        override suspend fun createChallenge() = error("unused")
        override suspend fun exchange(request: NativeExchangeRequest) = error("unused")
        override suspend fun refresh(refreshToken: String) = error("unused")
        override suspend fun logout(accessToken: String) = Unit
    }
}
