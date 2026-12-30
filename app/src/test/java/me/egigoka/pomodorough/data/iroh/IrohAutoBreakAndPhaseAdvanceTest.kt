package me.egigoka.pomodorough.data.iroh

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.BootstrapResolutionRequest
import me.egigoka.pomodorough.data.CommandType
import me.egigoka.pomodorough.data.DurationsMs
import me.egigoka.pomodorough.data.MeResponse
import me.egigoka.pomodorough.data.NativeChallenge
import me.egigoka.pomodorough.data.NativeExchangeRequest
import me.egigoka.pomodorough.data.SyncRequest
import me.egigoka.pomodorough.data.SyncResponse
import me.egigoka.pomodorough.data.TimerCommand
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerRepository
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.TokenPair
import me.egigoka.pomodorough.data.api.PomodoroughService
import me.egigoka.pomodorough.data.auth.AuthCredentialState
import me.egigoka.pomodorough.data.auth.AuthSession
import me.egigoka.pomodorough.data.auth.GoogleCredentialProvider
import me.egigoka.pomodorough.data.iroh.protocol.IrohOperationRecord
import me.egigoka.pomodorough.data.local.IrohRoomEntity
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import me.egigoka.pomodorough.data.local.ReplicationSettingsEntity
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class IrohAutoBreakAndPhaseAdvanceTest {
    private lateinit var context: Context
    private lateinit var db: PomodoroughDatabase
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val core by lazy {
        SharedCore.load(requireNotNull(javaClass.classLoader?.getResourceAsStream("pomodorough_core.wasm")))
    }
    private var nowMs = Instant.parse("2026-12-30T10:00:00Z").toEpochMilli()
    private val roomId = IrohProtocolV1.roomId(ByteArray(32) { 11 })
    private val repositories = mutableListOf<TimerRepository>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, PomodoroughDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() = runBlocking {
        repositories.forEach { it.shutdownForTest() }
        db.close()
    }

    @Test
    fun typedStartInIrohRoomAutoStartsShortBreakAtZeroEvenWhenNetworkSyncFails() = runBlocking {
        val (store, controller, repo) = createActiveIrohRepository()
        controller.syncFails = true

        repo.setAutoStart(true)
        assertTrue(repo.state.value.settings.autoStartBreaks)

        repo.submitStartText("1 AutoBreak Race", openEndedDefault = false)
        val runningFocus = repo.state.value.timer
        assertNotNull(runningFocus)
        assertEquals(TimerPhase.Focus, runningFocus!!.phase)
        assertEquals(TimerStatus.Running, runningFocus.status)
        assertEquals(60_000L, runningFocus.plannedDurationMs)

        // Advance clock to 00:00 and trigger expiry.
        nowMs += 60_500L
        assertTrue("Expired Iroh focus must finish cleanly", repo.finishExpiredTimer())

        val state = repo.state.value
        assertTrue(
            "Completed Focus must be recorded in history",
            state.history.any { it.timerId == runningFocus.id && it.status == TimerStatus.Completed },
        )
        assertEquals("Short break must auto-start at 00:00", TimerPhase.ShortBreak, state.timer?.phase)
        assertEquals(TimerStatus.Running, state.timer?.status)
        assertEquals(TimerPhase.ShortBreak, state.settings.selectedPhase)
        assertTrue(store.snapshot(roomId).operationCount >= 2)
    }

    @Test
    fun irohReloadAfterNaturalExpiryStillAutoStartsBreakWhenProjectionRunsBeforeTick() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()

        repo.setAutoStart(true)
        repo.submitStartText("1 AutoBreak Race", openEndedDefault = false)
        val runningFocus = requireNotNull(repo.state.value.timer)
        assertEquals(TimerStatus.Running, runningFocus.status)

        // Simulate peer sync / background projection running at 00:00 BEFORE finishExpiredTimer() ticks.
        nowMs += 60_500L
        store.refreshProjection(roomId)
        repo.reloadWorkspace(ReplicationMode.IROH)

        val state = repo.state.value
        assertTrue(state.history.any { it.timerId == runningFocus.id && it.status == TimerStatus.Completed })
        assertEquals(
            "Auto-break must start even when projection observed expiry first",
            TimerPhase.ShortBreak,
            state.timer?.phase,
        )
        assertEquals(TimerStatus.Running, state.timer?.status)
        assertEquals(TimerPhase.ShortBreak, state.settings.selectedPhase)
    }

    @Test
    fun naturalCompletionWithoutAutoStartAdvancesSelectedPhaseToShortBreakAndBackToFocus() = runBlocking {
        val (_, _, repo) = createActiveIrohRepository()
        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)

        repo.submitStartText("1 Focus Without AutoBreak", openEndedDefault = false)
        val focusId = requireNotNull(repo.state.value.timer?.id)
        nowMs += 60_500L
        assertTrue(repo.finishExpiredTimer())

        assertTrue(repo.state.value.history.any { it.timerId == focusId && it.status == TimerStatus.Completed })
        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)

        // Starting and completing the break advances selectedPhase back to Focus.
        repo.startSession(phase = TimerPhase.ShortBreak, plannedDurationMs = 60_000L, openEnded = false)
        nowMs += 60_500L
        assertTrue(repo.finishExpiredTimer())
        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)
    }

    @Test
    fun remotePeerFocusCompletionAdvancesSelectedPhaseToShortBreakAndLongBreakOnFourthFocus() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)

        // Remote Linux peer completes Focus #1 -> Android advances to ShortBreak.
        insertRemoteCompletedSession(store, seqStart = 1L, timerId = "linux-focus-1", phase = TimerPhase.Focus)
        repo.reloadWorkspace(ReplicationMode.IROH)
        assertEquals(1, repo.state.value.history.count { it.status == TimerStatus.Completed && it.phase == TimerPhase.Focus })
        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)

        // Remote Linux peer completes ShortBreak -> Android advances back to Focus.
        insertRemoteCompletedSession(store, seqStart = 3L, timerId = "linux-break-1", phase = TimerPhase.ShortBreak)
        repo.reloadWorkspace(ReplicationMode.IROH)
        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)

        // Remote Linux peer completes Focus #2, #3, #4 -> 4th focus of the day advances to LongBreak.
        insertRemoteCompletedSession(store, seqStart = 5L, timerId = "linux-focus-2", phase = TimerPhase.Focus)
        insertRemoteCompletedSession(store, seqStart = 7L, timerId = "linux-focus-3", phase = TimerPhase.Focus)
        insertRemoteCompletedSession(store, seqStart = 9L, timerId = "linux-focus-4", phase = TimerPhase.Focus)
        repo.reloadWorkspace(ReplicationMode.IROH)
        assertEquals(4, repo.state.value.history.count { it.status == TimerStatus.Completed && it.phase == TimerPhase.Focus })
        assertEquals(TimerPhase.LongBreak, repo.state.value.settings.selectedPhase)
    }

    @Test
    fun lateHistoricalCompletionDoesNotOverwriteNewerSelectedPhase() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        val olderStartMs = nowMs - 120_000L
        val olderFinishMs = nowMs - 60_000L

        // Newer focus completes first -> advances to ShortBreak.
        insertRemoteCompletedSession(store, seqStart = 1L, timerId = "linux-focus-new", phase = TimerPhase.Focus)
        repo.reloadWorkspace(ReplicationMode.IROH)
        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)

        // Late-arriving older short_break completion must NOT overwrite ShortBreak back to Focus.
        val oldStart = TimerCommand(
            id = "cmd-start-old-break",
            deviceSequence = 1L,
            timerId = "old-break-1",
            type = CommandType.Start,
            phase = TimerPhase.ShortBreak,
            plannedDurationMs = 60_000L,
            occurredAt = Instant.ofEpochMilli(olderStartMs).toString(),
            hlcWallMs = olderStartMs,
            hlcCounter = 0L,
            observedElapsedMs = 0L,
        )
        val oldFinish = TimerCommand(
            id = "cmd-finish-old-break",
            deviceSequence = 2L,
            timerId = "old-break-1",
            type = CommandType.Finish,
            phase = TimerPhase.ShortBreak,
            plannedDurationMs = 60_000L,
            occurredAt = Instant.ofEpochMilli(olderFinishMs).toString(),
            hlcWallMs = olderFinishMs,
            hlcCounter = 0L,
            observedElapsedMs = 60_000L,
        )
        store.insertRemoteRecords(
            roomId,
            listOf(
                IrohOperationRecord.timer("device-offline", oldStart),
                IrohOperationRecord.timer("device-offline", oldFinish),
            ),
        )
        repo.reloadWorkspace(ReplicationMode.IROH)
        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)
    }

    private suspend fun insertRemoteCompletedSession(
        store: IrohRoomStore,
        seqStart: Long,
        timerId: String,
        phase: String,
    ) {
        val startMs = nowMs
        val finishMs = nowMs + 60_000L
        nowMs = finishMs + 1_000L
        val start = TimerCommand(
            id = "cmd-start-$timerId",
            deviceSequence = seqStart,
            timerId = timerId,
            type = CommandType.Start,
            phase = phase,
            plannedDurationMs = 60_000L,
            occurredAt = Instant.ofEpochMilli(startMs).toString(),
            hlcWallMs = startMs,
            hlcCounter = 0L,
            observedElapsedMs = 0L,
        )
        val finish = TimerCommand(
            id = "cmd-finish-$timerId",
            deviceSequence = seqStart + 1L,
            timerId = timerId,
            type = CommandType.Finish,
            phase = phase,
            plannedDurationMs = 60_000L,
            occurredAt = Instant.ofEpochMilli(finishMs).toString(),
            hlcWallMs = finishMs,
            hlcCounter = 0L,
            observedElapsedMs = 60_000L,
        )
        store.insertRemoteRecords(
            roomId,
            listOf(
                IrohOperationRecord.timer("device-linux", start),
                IrohOperationRecord.timer("device-linux", finish),
            ),
        )
    }

    private suspend fun createActiveIrohRepository(): Triple<IrohRoomStore, LocalIrohTestController, TimerRepository> {
        val dao = db.timerDao()
        val initialLocal = LocalStateEntity(
            deviceId = "device-android",
            settingsJson = IrohJson.strict.encodeToString(TimerSettings()),
            tasksJson = "[]",
            knownTasksJson = "[]",
            hlcWallMs = nowMs,
            hlcCounter = 0L,
        )
        val snapshot = LocalWorkspaceSnapshot(initialLocal)
        val genesis = IrohGenesis(
            canonicalTimer = null,
            history = emptyList(),
            tasks = emptyList(),
            durationsMs = DurationsMs(),
            autoStartBreaks = false,
            selectedTaskId = null,
            hlcWallMs = nowMs,
            hlcCounter = 0L,
        )
        val room = IrohRoomEntity(
            roomId = roomId,
            roomName = "QA Room",
            encryptedRoomSecret = ByteArray(32) { 11 },
            returnStateJson = WorkspaceCodec.encodeReturnState(snapshot),
            roomStateJson = WorkspaceCodec.encodeRoomState(snapshot),
            createdAtMs = nowMs,
            activated = true,
        )
        dao.createIrohRoom(
            room = room,
            genesis = IrohOperationRecord.genesis("device-android", genesis).toIrohEntity(roomId),
            settings = ReplicationSettingsEntity(mode = ReplicationMode.IROH.name, activeRoomId = roomId),
            snapshot = snapshot,
        )
        val store = IrohRoomStore(
            dao = dao,
            vault = IrohSecretVault(context, "qa065-test-${System.nanoTime()}"),
            sharedCoreDispatch = core::dispatch,
            currentTimeMillis = { nowMs },
        )
        val controller = LocalIrohTestController(store, roomId)
        val repo = TimerRepository(
            context = context,
            dao = dao,
            api = UnusedService(),
            auth = SignedOutAuth(),
            json = json,
            networkAvailable = { false },
            currentTimeMillis = { nowMs },
            elapsedRealtimeMillis = { nowMs },
            bootId = { "boot-qa" },
            sharedCoreDispatch = core::dispatch,
            replication = controller,
            workspaceCoordinator = store.coordinator,
        ).also(repositories::add)
        repo.initialize()
        return Triple(store, controller, repo)
    }

    private class LocalIrohTestController(
        private val store: IrohRoomStore,
        roomId: String,
    ) : IrohReplicationController {
        @Volatile var syncFails = false
        private val _state = MutableStateFlow(
            IrohNetworkState(
                mode = ReplicationMode.IROH,
                status = IrohConnectionStatus.LISTENING,
                roomId = roomId,
            ),
        )
        override val state: StateFlow<IrohNetworkState> = _state

        override suspend fun initialize() = Unit
        override suspend fun setMode(mode: ReplicationMode) = Unit
        override suspend fun createRoom(name: String) = Unit
        override suspend fun joinRoom(invite: String) = Unit
        override suspend fun leaveRoom() = Unit
        override suspend fun refreshInvite() = Unit
        override suspend fun syncNow() {
            if (syncFails) throw IllegalStateException("peer sync stalled")
        }

        override suspend fun refreshLocalProjection() {
            val projected = store.captureLocalOperations()
            _state.value = _state.value.copy(operationCount = projected.operationCount)
        }

        override suspend fun afterLocalMutation() {
            refreshLocalProjection()
            // Matches IrohRoomOrchestration.syncAfterCapture: sync failures never abort local capture.
            runCatching { syncNow() }.onFailure {
                _state.value = _state.value.copy(
                    status = IrohConnectionStatus.UNAVAILABLE,
                    failure = IrohRouteFailure.PEER_SYNC,
                )
            }
        }

        override suspend fun clearAccountData() = Unit
        override fun onForeground() = Unit
    }

    private class SignedOutAuth : AuthSession {
        override suspend fun signIn(credentialProvider: GoogleCredentialProvider, deviceId: String): TokenPair =
            error("unused")
        override fun hasTokens() = false
        override fun credentialState() = AuthCredentialState.Empty
        override suspend fun <T> authorized(block: suspend (String) -> T): T = error("unused")
        override suspend fun logout() = Unit
        override suspend fun deleteAccount(confirmation: String) = Unit
        override fun clear() = Unit
    }

    private class UnusedService : PomodoroughService {
        override suspend fun createChallenge(): NativeChallenge = error("unused")
        override suspend fun exchange(request: NativeExchangeRequest): TokenPair = error("unused")
        override suspend fun refresh(refreshToken: String): TokenPair = error("unused")
        override suspend fun me(accessToken: String): MeResponse = error("unused")
        override suspend fun bootstrap(accessToken: String): SyncResponse = error("unused")
        override suspend fun sync(accessToken: String, request: SyncRequest): SyncResponse = error("unused")
        override suspend fun resolveBootstrap(accessToken: String, request: BootstrapResolutionRequest): SyncResponse = error("unused")
        override suspend fun logout(accessToken: String) = Unit
        override fun revisionStream(accessToken: String, listener: EventSourceListener): EventSource = error("unused")
    }
}
