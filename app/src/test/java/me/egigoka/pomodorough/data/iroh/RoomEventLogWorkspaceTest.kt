package me.egigoka.pomodorough.data.iroh

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import computer.iroh.Endpoint
import java.time.Instant
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.EventLogReduceProjection
import me.egigoka.pomodorough.data.EventLogRuntime
import me.egigoka.pomodorough.data.EventLogSyncEngine
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.PendingDeletionWorkspace
import me.egigoka.pomodorough.data.PersistedEventLogState
import me.egigoka.pomodorough.data.TaskCompletion
import me.egigoka.pomodorough.data.TaskPlanRecord
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerRepository
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.User
import me.egigoka.pomodorough.data.local.IrohRoomEntity
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A room that keeps an event log: where the log is stored, and which edits and ends go into it. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RoomEventLogWorkspaceTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val core by lazy { SharedCore.fromAssets(context.assets) }

    // The repository reads part of its time from the system clock, so the test runs in the past.
    @Volatile private var nowMs = System.currentTimeMillis() - 2 * 60 * 60_000L
    private val roomId = IrohProtocolV1.roomId(ByteArray(32) { 11 })
    private val repositories = mutableListOf<TimerRepository>()
    private lateinit var db: PomodoroughDatabase
    private lateinit var store: IrohRoomStore
    private lateinit var room: RoomRoute
    private var accountIsSignedIn = true
    private var onCoreCall: (String) -> Unit = {}

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, PomodoroughDatabase::class.java).allowMainThreadQueries().build()
        store = IrohRoomStore(
            dao = db.timerDao(),
            vault = IrohSecretVault(context, "room-log-${System.nanoTime()}"),
            sharedCoreDispatch = core::dispatch,
            currentTimeMillis = { nowMs },
        )
        db.timerDao().insertState(accountState())
    }

    @After
    fun tearDown() = runBlocking {
        repositories.asReversed().forEach { it.shutdownForTest() }
        db.close()
    }

    @Test
    fun aSeedKeepsAnOwnSessionThatRanOutOpen() {
        val seeded = seededFrom(runOutFocus(owned = true))

        assertEquals(TimerStatus.Running, seeded.canonicalTimer?.status)
        assertEquals(emptyList<String>(), seeded.history.map { it.timerId })
        assertEquals(listOf(CompletedTaxes), seeded.taskCompletions)
        assertEquals(listOf(PlannedTaxes), seeded.taskPlans)
    }

    @Test
    fun aMarkMadeAsAnOwnSessionRanOutKeepsItOpen() {
        val sessionEnd = nowMs + FocusMs
        val late = CompletedTaxes.copy(updatedAtMs = sessionEnd + 1_000L)
        val seeded = seededFrom(runOutFocus(owned = true), late)

        assertEquals(TimerStatus.Running, seeded.canonicalTimer?.status)
        assertEquals(listOf(late), seeded.taskCompletions)
    }

    @Test
    fun aSeedCompletesASessionOfAnotherDeviceThatRanOut() {
        val seeded = seededFrom(runOutFocus(owned = false))

        assertEquals(listOf(Focus to TimerStatus.Completed), seeded.history.map { it.timerId to it.status })
    }

    @Test
    fun theLogOfARoomIsDatedAfterItsSeed() {
        val log = roomLog(EventLogReduceProjection(tasks = listOf(Taxes), taskCompletions = listOf(CompletedTaxes)))

        assertTrue("later events sort behind the seed", log.maxAtMs >= CompletedTaxes.updatedAtMs)
        assertTrue(RoomEventLog.isRoomLog(log.ownerId))
    }

    @Test
    fun aRoomStateKeepsTheLogOfTheRoomOnly() {
        val account = LocalWorkspaceSnapshot(accountState())
        val roomState = LocalWorkspaceSnapshot(roomState(roomLog(EventLogReduceProjection())))

        assertNull(stored(account).local.eventLogStateJson)
        assertEquals(roomState.local.eventLogStateJson, stored(roomState).local.eventLogStateJson)
    }

    @Test
    fun leavingAndReopeningTheRoomKeepsBothLogs() = runBlocking {
        insertRoom()
        store.activateExistingRoom(roomId)
        assertTrue(startProcess().addTask("Room task"))
        val roomLog = storedLocal().eventLogStateJson

        store.leaveActiveRoom()

        assertEquals("user-1", storedLog().ownerId)
        store.activateExistingRoom(roomId)
        assertEquals(roomLog, storedLocal().eventLogStateJson)
    }

    @Test
    fun openingTheOpenRoomAgainKeepsTheNewestLog() = runBlocking {
        insertRoom()
        store.activateExistingRoom(roomId)
        assertTrue(startProcess().addTask("Room task"))
        val roomLog = storedLocal().eventLogStateJson

        store.activateExistingRoom(roomId)

        assertEquals(roomLog, storedLocal().eventLogStateJson)
        store.leaveActiveRoom()
        assertEquals("user-1", storedLog().ownerId)
    }

    @Test
    fun switchingRoomsKeepsTheLogOfTheFirstRoom() = runBlocking {
        val roomLog = editRoomAndOpenAnother()

        store.activateExistingRoom(roomId)

        assertEquals(roomLog, storedLocal().eventLogStateJson)
    }

    @Test
    fun leavingAfterARoomSwitchReturnsToTheAccount() = runBlocking {
        editRoomAndOpenAnother()

        store.leaveActiveRoom()

        assertEquals("OFFLINE", store.replicationSettings().mode)
        assertEquals("user-1", storedLog().ownerId)
        store.activateExistingRoom(roomId)
        store.leaveActiveRoom()
        assertEquals("user-1", storedLog().ownerId)
    }

    @Test
    fun onlyARoomWithoutALogAndWithoutRecordsIsDiscarded() = runBlocking {
        insertRoom()
        insertRoom(id = "unfinished", log = null)

        store.discardIncompleteRooms()

        assertEquals(listOf(roomId), db.timerDao().irohRooms().map { it.roomId })
        store.discardIncompleteInactiveRoom(roomId)
        assertEquals(listOf(roomId), db.timerDao().irohRooms().map { it.roomId })
    }

    @Test
    fun editsInTheRoomGoToItsLogAndNotToTheOldQueues() = runBlocking {
        val repository = openRoom()

        assertTrue(repository.addTask("Write report"))
        repository.setAutoStart(true)
        repository.setTaskDone(repository.state.value.tasks.single().id, true)
        nowMs += 1_000L
        repository.toggleTimer()

        val edits = listOf("task.upsert", "pref.selectedTask", "pref.autoStart", "task.complete", "timer.start")
        assertEquals(edits, eventTypes())
        val stored = db.timerDao().localWorkspaceSnapshot()
        val queued = stored.commands.size + stored.taskOperations.size + stored.autoStartOperations.size
        assertEquals(0, queued)
        assertEquals(0, repository.state.value.pendingCount)
        assertEquals("every edit has to reach the peers", 4, room.mutations)
    }

    @Test
    fun anOwnSessionThatRunsOutIsFinishedOnceAndStartsTheBreak() = runBlocking {
        val repository = openRoom()
        repository.setAutoStart(true)
        nowMs += 1_000L
        repository.toggleTimer()
        nowMs += requireNotNull(repository.state.value.timer).plannedDurationMs + 1_000L

        assertTrue(repository.finishExpiredTimer())

        assertEquals(TimerPhase.ShortBreak, repository.state.value.timer?.phase)
        assertEquals(TimerPhase.ShortBreak, repository.state.value.settings.selectedPhase)
        assertFalse(repository.finishExpiredTimer())
        assertEquals(listOf("timer.start", "timer.finish", "timer.start"), eventTypes().filter { "timer." in it })
    }

    @Test
    fun anOwnFocusFinishedLateStartsItsBreakWhenItEnded() = runBlocking {
        val repository = openRoom()
        val focusEndMs = repository.startFocusWithAutoBreaks()
        nowMs = focusEndMs + 60_000L

        assertTrue(repository.finishExpiredTimer())

        val state = repository.state.value
        assertEquals(TimerPhase.ShortBreak, state.timer?.phase)
        assertEquals(TimerStatus.Running, state.timer?.status)
        assertEquals(focusEndMs + 1, state.timer?.startedAtMs())
        assertEquals(focusEndMs, Instant.parse(state.history.single().endedAt).toEpochMilli())
    }

    @Test
    fun aBreakThatRanOutBeforeTheRoomWasReopenedIsOnlyRecorded() = runBlocking {
        val focusEndMs = openRoom().startFocusWithAutoBreaks()
        nowMs = focusEndMs + 30 * 60_000L
        val reopened = startProcess()

        assertTrue(reopened.finishExpiredTimer())

        for (process in listOf(reopened, startProcess())) {
            val state = process.state.value
            assertNotEquals(TimerStatus.Running, state.timer?.status)
            assertEquals(TimerPhase.Focus, state.settings.selectedPhase)
            assertEquals(
                listOf(focusEndMs + 1 + 5 * 60_000L, focusEndMs),
                state.history.map { Instant.parse(it.endedAt).toEpochMilli() },
            )
            assertFalse("the break ended again", process.finishExpiredTimer())
        }
        assertEquals(listOf("timer.start", "timer.finish", "timer.start"), eventTypes().filter { "timer." in it })
    }

    private fun CanonicalTimer.startedAtMs() = Instant.parse(anchorAt).toEpochMilli()

    private suspend fun TimerRepository.startFocusWithAutoBreaks(): Long {
        setAutoStart(true)
        nowMs += 1_000L
        toggleTimer()
        return requireNotNull(state.value.timer).let { it.startedAtMs() + it.plannedDurationMs }
    }

    @Test
    fun aSessionOfAPeerThatRunsOutMovesToTheBreakAndRecordsNothing() = runBlocking {
        val repository = openRoom(EventLogReduceProjection(canonicalTimer = focus(), autoStartBreaks = true))
        assertEquals(TimerStatus.Running, repository.state.value.timer?.status)
        nowMs += FocusMs + 1_000L

        repository.finishExpiredTimer()

        assertEquals(TimerPhase.ShortBreak, repository.state.value.settings.selectedPhase)
        val history = repository.state.value.history.map { it.timerId to it.status }
        assertEquals(listOf(Focus to TimerStatus.Completed), history)
        assertEquals(emptyList<String>(), eventTypes())
    }

    @Test
    fun signingOutInTheRoomKeepsItsLogAndDropsTheAccount() = runBlocking {
        val repository = openRoom()
        assertTrue(repository.addTask("Room task"))
        val roomLog = storedLocal().eventLogStateJson

        repository.logout()

        assertEquals(roomLog, storedLocal().eventLogStateJson)
        assertEquals(listOf("Room task"), repository.state.value.tasks.map { it.title })
        assertNull(storedLocal().ownerUserId)
        assertEquals(roomId, room.state.value.roomId)
        assertFalse(room.onScreen)
        assertTrue(repository.addTask("Task after sign-out"))
        assertEquals(2, eventTypes().count { it == "task.upsert" })
        val tasks = startProcess().state.value.tasks.map { it.title }
        assertEquals(setOf("Room task", "Task after sign-out"), tasks.toSet())
        store.leaveActiveRoom()
        assertNull(storedLocal().eventLogStateJson)
    }

    @Test
    fun signingOutOnScreenConnectsTheRoomAgain() = runBlocking {
        val repository = openRoom()
        repository.onForeground()

        repository.logout()

        assertTrue(room.onScreen)
    }

    @Test
    fun signingOutAgainConnectsTheRoomAgain() = runBlocking {
        val repository = openRoom()
        repository.onForeground()
        repository.logout()

        repository.logout()

        assertTrue(room.onScreen)
    }

    @Test
    fun aSessionThatEndsRightAfterAPeerDeltaKeepsBoth() = runBlocking {
        val state = EventLogReduceProjection(tasks = listOf(Taxes))
        val repository = openRoom(state)
        repository.toggleTimer()
        nowMs += requireNotNull(repository.state.value.timer).plannedDurationMs + 1_000L
        val peer = EventLogSyncEngine.fromPersisted(roomLog(state).copy(deviceId = "device-2"), ::coreCall)
        val peerEdit = """{"type":"task.upsert","taskId":"${CallDad.id}","title":"${CallDad.title}"}"""
        peer.recordLocalAction(json.parseToJsonElement(peerEdit).jsonObject, nowMs)
        val delta = peer.buildIrohDelta(roomId, store.roomLog.hello(roomId, 1), 1)

        store.roomLog.apply(roomId, delta) { repository.reloadWorkspace(ReplicationMode.IROH) }
        assertTrue(repository.finishExpiredTimer())

        assertEquals(listOf("timer.start", "timer.finish"), eventTypes())
        assertEquals(setOf(Taxes, CallDad), repository.state.value.tasks.toSet())
    }

    @Test
    fun signingOutKeepsARoomLogThatCannotBeShown() = runBlocking {
        val repository = openRoom()
        assertTrue(repository.addTask("Room task"))
        repository.toggleTimer()
        val before = storedLocal()
        onCoreCall = { operation -> check(operation != "eventLog.reduce.v1") { "no projection" } }

        repository.logout()

        assertEquals(before.eventLogStateJson, storedLocal().eventLogStateJson)
        assertEquals(before.ownedTimerId, storedLocal().ownedTimerId)
        assertNull(storedLocal().ownerUserId)
        withTimeout(10_000) { while (repository.state.value.tasks.isEmpty()) delay(10) }
        onCoreCall = {}
        val restarted = startProcess().state.value
        assertEquals(listOf("Room task"), restarted.tasks.map { it.title })
        assertEquals(TimerStatus.Running, restarted.timer?.status)
    }

    @Test
    fun aResetRepairsTheOpenRoomFromItsLog() = runBlocking {
        assertTrue(openRoom().addTask("Room task"))
        db.timerDao().updateState(storedLocal().copy(historyJson = "broken"))

        startProcess().resetLocalAccount()

        assertEquals(listOf("Room task"), startProcess().state.value.tasks.map { it.title })
    }

    @Test
    fun aResetDropsBrokenStateThatTheRoomLogCannotRepair() = runBlocking {
        assertTrue(openRoom().addTask("Room task"))
        db.timerDao().updateState(storedLocal().copy(historyJson = "broken"))
        onCoreCall = { operation -> check(operation != "eventLog.reduce.v1") { "no projection" } }

        startProcess().resetLocalAccount()

        assertEquals("[]", storedLocal().historyJson)
    }

    @Test
    fun aTaskMarkCancelledAfterItsCommitStillReachesTheRoom() = runBlocking {
        val repository = openRoom()
        assertTrue(repository.addTask("Room task"))
        val sent = room.mutations
        val taskId = repository.state.value.tasks.single().id
        val tap = launch(Dispatchers.Default, CoroutineStart.LAZY) { repository.setTaskDone(taskId, true) }
        onCoreCall = { operation -> if (operation == "eventLog.engine.recordAction.v1") tap.cancel() }

        tap.join()

        assertTrue("task.complete" in eventTypes())
        withTimeout(10_000) { while (room.mutations == sent) delay(10) }
        assertEquals(sent + 1, room.mutations)
    }

    @Test
    fun clearingTheAccountDataOfRoomsKeepsTheRoomLogOnly() = runBlocking {
        assertTrue(openRoom().addTask("Room task"))
        val roomLog = storedLocal().eventLogStateJson

        store.clearAccountData()

        assertEquals(roomLog, storedLocal().eventLogStateJson)
        assertNull(storedLocal().ownerUserId)
        store.leaveActiveRoom()
        assertNull(storedLocal().eventLogStateJson)
    }

    private fun seededFrom(
        local: LocalStateEntity,
        completion: TaskCompletion = CompletedTaxes,
    ): EventLogReduceProjection {
        val projection = IrohRoomProjectionPersistence(
            sharedCoreDispatch = core::dispatch,
            currentTimeMillis = { nowMs },
        )
        val state = projection.eventLogSeed(
            LocalWorkspaceSnapshot(local), listOf(completion), listOf(PlannedTaxes),
        )
        val log = roomLog(state)
        val shown = EventLogRuntime.reduceProjection(log, ::coreCall, nowMs)
        return EventLogRuntime.withOwnedSessionOpen(log, shown, local.ownedTimerId, ::coreCall)
    }

    private fun runOutFocus(owned: Boolean): LocalStateEntity {
        val started = focus()
        nowMs += FocusMs + 60_000L
        return accountState().copy(
            tasksJson = json.encodeToString(listOf(Taxes)),
            knownTasksJson = json.encodeToString(listOf(Taxes)),
            canonicalTimerJson = json.encodeToString(started),
            ownedTimerId = Focus.takeIf { owned },
            eventLogStateJson = null,
        )
    }

    private fun focus() = CanonicalTimer(
        id = Focus,
        phase = TimerPhase.Focus,
        status = TimerStatus.Running,
        plannedDurationMs = FocusMs,
        elapsedAtAnchorMs = 0,
        anchorAt = Instant.ofEpochMilli(nowMs).toString(),
        startedAt = Instant.ofEpochMilli(nowMs).toString(),
    )

    private suspend fun openRoom(state: EventLogReduceProjection = EventLogReduceProjection()): TimerRepository {
        insertRoom(log = roomLog(state))
        store.activateExistingRoom(roomId)
        return startProcess()
    }

    private suspend fun editRoomAndOpenAnother(): String? {
        insertRoom()
        insertRoom(id = "other", log = RoomEventLog.seed("other", "device-1", EventLogReduceProjection(), ::coreCall))
        store.activateExistingRoom(roomId)
        assertTrue(startProcess().addTask("Room task"))
        val roomLog = storedLocal().eventLogStateJson
        store.openRoomLog {}
        store.activateExistingRoom("other")
        assertNotEquals(roomLog, storedLocal().eventLogStateJson)
        return roomLog
    }

    private suspend fun startProcess(): TimerRepository {
        room = RoomRoute()
        val signedIn = storedLocal().ownerUserId != null || accountIsSignedIn
        val repository = TimerRepository(
            context = context,
            dao = db.timerDao(),
            api = PendingDeletionWorkspace.AccountService(),
            auth = PendingDeletionWorkspace.RecordingAuth(signedIn),
            json = json,
            networkAvailable = { false },
            currentTimeMillis = { nowMs },
            sharedCoreDispatch = { operation, input ->
                onCoreCall(operation)
                core.dispatch(operation, input)
            },
            replication = room,
            workspaceCoordinator = store.coordinator,
        ).also(repositories::add)
        repository.initialize()
        return repository
    }

    private suspend fun insertRoom(
        id: String = roomId,
        log: PersistedEventLogState? = roomLog(EventLogReduceProjection()),
    ) {
        db.timerDao().insertIrohRoom(
            IrohRoomEntity(
                roomId = id,
                roomName = "Room",
                encryptedRoomSecret = ByteArray(32) { 11 },
                returnStateJson = WorkspaceCodec.encodeReturnState(LocalWorkspaceSnapshot(accountState())),
                roomStateJson = WorkspaceCodec.encodeRoomState(LocalWorkspaceSnapshot(roomState(log))),
                createdAtMs = nowMs,
                activated = true,
            ),
        )
    }

    private fun roomLog(state: EventLogReduceProjection) = RoomEventLog.seed(roomId, "device-1", state, ::coreCall)

    private fun roomState(log: PersistedEventLogState?): LocalStateEntity {
        val empty = accountState().copy(eventLogStateJson = null)
        if (log == null) return empty
        val shown = EventLogRuntime.reduceProjection(log, ::coreCall, nowMs)
        return EventLogRuntime.applyProjectionToLocal(empty, log, shown, TimerSettings(), json).first
    }

    private fun accountState(): LocalStateEntity {
        val account = User("user-1", "person@example.com", "Person", "")
        val log = PersistedEventLogState(ownerId = account.id, active = true, deviceId = "device-1")
        return LocalStateEntity(
            deviceId = "device-1",
            settingsJson = json.encodeToString(TimerSettings()),
            userJson = json.encodeToString(account),
            ownerUserId = account.id,
            eventLogStateJson = EventLogRuntime.encodeState(log),
        )
    }

    private fun stored(snapshot: LocalWorkspaceSnapshot) =
        WorkspaceCodec.decode(WorkspaceCodec.encodeRoomState(snapshot))

    private fun coreCall(operation: String, input: String): String = core.dispatch(operation, input).toString()

    private suspend fun storedLocal(): LocalStateEntity = requireNotNull(db.timerDao().localState())

    private suspend fun storedLog(): PersistedEventLogState = requireNotNull(EventLogRuntime.parseState(storedLocal()))

    private suspend fun eventTypes(): List<String> = storedLog().pendingEvents.values
        .sortedBy { it.originSeq }
        .map { it.action.getValue("type").jsonPrimitive.content }

    /** The production route of the stored workspace. Its endpoint cannot start. */
    private inner class RoomRoute(
        private val route: IrohReplicationController = IrohReplicationRepository(
            db.timerDao(), db.timerDao(), store, IrohReplicationService(store, NoEndpoint, onProjection = {}),
        ),
    ) : IrohReplicationController by route {
        var mutations = 0
        var onScreen = false

        override fun onForeground() {
            onScreen = true
            route.onForeground()
        }

        override suspend fun quarantineAccount() {
            onScreen = false
            route.quarantineAccount()
        }

        override suspend fun afterLocalMutation() {
            mutations += 1
            route.afterLocalMutation()
        }

        override suspend fun clearAccountData() {
            accountIsSignedIn = false
            route.clearAccountData()
        }
    }

    private object NoEndpoint : IrohEndpointBinding {
        override suspend fun bind(): Endpoint = error("no endpoint in this test")
        override fun ticket(endpoint: Endpoint): String = error("no endpoint in this test")
    }

    private companion object {
        const val Focus = "timer-peer"
        const val FocusMs = 60_000L
        val Taxes = FocusTask("167a0fe5-9ab6-86f6-9c82-7b695782770d", "Taxes")
        val CallDad = FocusTask("36de63e9-1bc3-8f38-9d4c-db18ca594f7a", "Call dad")
        val CompletedTaxes = TaskCompletion(Taxes.id, true, "edit-done", 1_767_225_600_000)
        val PlannedTaxes = TaskPlanRecord(
            Taxes.id, "2026-12-31", 1024, 2, "3f2b8c1e-5d4a-4e6f-8a7b-9c0d1e2f3a4b", 1_767_225_600_000,
        )
    }
}
