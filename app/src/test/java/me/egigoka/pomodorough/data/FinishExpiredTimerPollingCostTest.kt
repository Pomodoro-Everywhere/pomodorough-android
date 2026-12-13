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

    private fun dispatch(operation: String, input: String): JsonElement {
        dispatches.incrementAndGet()
        return core.dispatch(operation, input)
    }

    @After
    fun close() = runBlocking {
        repository?.shutdownForTest()
        database.close()
    }

    @Test
    fun nonExpiredOfflinePollSkipsWorkspaceReloadAndCoreProjection() = runBlocking {
        val state = LocalStateEntity(deviceId = "device-1", settingsJson = json.encodeToString(TimerSettings()))
        database.timerDao().insertState(state)
        val repo = TimerRepository(
            context = context,
            dao = database.timerDao(),
            api = PendingDeletionWorkspace.AccountService(),
            auth = PendingDeletionWorkspace.RecordingAuth(signedIn = false),
            json = json,
            networkAvailable = { false },
            sharedCoreDispatch = ::dispatch,
            replication = WorkspaceSwapReplication(database.timerDao(), ReplicationMode.OFFLINE),
        ).also { repository = it; it.initialize() }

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
}
