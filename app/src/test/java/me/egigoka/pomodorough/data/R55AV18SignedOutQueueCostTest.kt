package me.egigoka.pomodorough.data

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.iroh.IrohReplicationController
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV18: signed-out use must not make every tap replay the whole local command log. After
 * hundreds of signed-out timer cycles, the next tap's projections may carry only a small,
 * bounded number of queued commands.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV18SignedOutQueueCostTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val database = Room.inMemoryDatabaseBuilder(context, PomodoroughDatabase::class.java)
        .allowMainThreadQueries().build()
    private val core = SharedCore.fromAssets(context.assets)
    private val projectedCommandCounts = CopyOnWriteArrayList<Int>()
    private var repository: TimerRepository? = null

    private fun dispatch(operation: String, input: String): JsonElement {
        if (CoreProjectionDispatcher.isProjectionOperation(operation)) {
            val pending = json.parseToJsonElement(input).jsonObject.getValue("pending").jsonObject
            projectedCommandCounts += pending["commands"]?.jsonArray?.size ?: 0
        }
        return core.dispatch(operation, input)
    }

    private suspend fun startSignedOut(replication: IrohReplicationController? = null): TimerRepository {
        val state = LocalStateEntity(deviceId = "device-1", settingsJson = json.encodeToString(TimerSettings()))
        database.timerDao().insertState(state)
        return TimerRepository(
            context = context,
            dao = database.timerDao(),
            api = PendingDeletionWorkspace.AccountService(),
            auth = PendingDeletionWorkspace.RecordingAuth(signedIn = false),
            json = json,
            networkAvailable = { false },
            sharedCoreDispatch = ::dispatch,
            replication = replication,
        ).also { repository = it; it.initialize() }
    }

    @After
    fun close() = runBlocking {
        repository?.shutdownForTest()
        database.close()
    }

    @Test
    fun nextTapAfterHundredsOfSignedOutCommandsDoesNotReplayThem() = runBlocking {
        assertNextTapIsBounded(startSignedOut())
    }

    // "On device" is the default route of a fresh install.
    @Test
    fun nextTapAfterHundredsOfOnDeviceCommandsDoesNotReplayThem() = runBlocking {
        assertNextTapIsBounded(startSignedOut(WorkspaceSwapReplication(database.timerDao(), ReplicationMode.OFFLINE)))
    }

    private suspend fun assertNextTapIsBounded(repository: TimerRepository) {
        repeat(SEEDED_CYCLES) {
            repository.toggleTimer()
            repository.finishTimer()
            repository.clearTimer()
        }
        val history = repository.state.value.history.size
        repository.drainProjectionCheckpointForTest()
        projectedCommandCounts.clear()

        repository.toggleTimer()

        val largest = projectedCommandCounts.maxOrNull() ?: 0
        assertTrue("the tap projected nothing", projectedCommandCounts.isNotEmpty())
        assertTrue("next tap replayed $largest queued commands", largest <= MAX_REPLAYED_COMMANDS)
        assertTrue("signed-out history shrank", repository.state.value.history.size >= history)
    }

    private companion object {
        const val SEEDED_CYCLES = 110
        const val MAX_REPLAYED_COMMANDS = 64
    }
}
