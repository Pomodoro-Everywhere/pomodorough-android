package me.egigoka.pomodorough.data

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.core.SharedCoreException
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Polling [TimerRepository.finishExpiredTimer] while a timer is still running in Offline mode
 * must not reload the workspace or re-run Shared Core projection before planned end.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FinishExpiredTimerPollingCostTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val database = Room.inMemoryDatabaseBuilder(context, PomodoroughDatabase::class.java)
        .allowMainThreadQueries().build()
    private val core = SharedCore.fromAssets(context.assets)
    private val dispatches = AtomicInteger()
    private var repository: TimerRepository? = null
    private var clockOffsetMs = 0L
    private var refusesFinish = false
    private var finishAttempts = 0
    private var planningFinish = false

    private fun dispatch(operation: String, input: String): JsonElement {
        dispatches.incrementAndGet()
        // A finish reserves its clock first and projects its command next.
        if (refusesFinish && operation == "hlc.tick.v1") {
            finishAttempts += 1
            planningFinish = true
        }
        if (planningFinish && operation.startsWith("projection.")) {
            throw SharedCoreException.Operation(operation, "test refuses the finish")
        }
        return core.dispatch(operation, input)
    }

    @After
    fun close() = runBlocking {
        repository?.shutdownForTest()
        database.close()
    }

    @Test
    fun nonExpiredOfflinePollSkipsWorkspaceReloadAndCoreProjection() = runBlocking {
        val repo = createOfflineRepository()

        repo.toggleTimer()
        assertEquals(TimerStatus.Running, repo.state.value.timer?.status)
        val dispatchesBefore = dispatches.get()

        repeat(5) {
            assertFalse(repo.finishExpiredTimer())
        }

        assertEquals(
            "non-expired finishExpiredTimer polls must not invoke Shared Core",
            dispatchesBefore,
            dispatches.get(),
        )
    }

    @Test
    fun aFailedFinishWaitsForTheNextSavedAction() = runBlocking {
        clockOffsetMs = -120L * 60_000L
        val repo = createOfflineRepository()
        repo.toggleTimer()
        clockOffsetMs = 0L
        refusesFinish = true

        repeat(3) {
            assertFalse(repo.finishExpiredTimer())
            planningFinish = false
        }
        assertEquals("the tick must not repeat a failed finish", 1, finishAttempts)

        refusesFinish = false
        repo.setAutoStart(true)
        assertEquals("the next saved action ends the session", TimerStatus.Completed, repo.state.value.timer?.status)
    }

    private suspend fun createOfflineRepository(): TimerRepository {
        val state = LocalStateEntity(deviceId = "device-1", settingsJson = json.encodeToString(TimerSettings()))
        database.timerDao().insertState(state)
        return TimerRepository(
            context = context,
            dao = database.timerDao(),
            api = PendingDeletionWorkspace.AccountService(),
            auth = PendingDeletionWorkspace.RecordingAuth(signedIn = false),
            json = json,
            networkAvailable = { false },
            currentTimeMillis = { System.currentTimeMillis() + clockOffsetMs },
            elapsedRealtimeMillis = { System.currentTimeMillis() + clockOffsetMs },
            sharedCoreDispatch = ::dispatch,
            replication = WorkspaceSwapReplication(database.timerDao(), ReplicationMode.OFFLINE),
        ).also { repository = it; it.initialize() }
    }
}
