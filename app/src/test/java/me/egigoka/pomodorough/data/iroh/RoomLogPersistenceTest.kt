package me.egigoka.pomodorough.data.iroh

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.EventLogReduceProjection
import me.egigoka.pomodorough.data.EventLogRuntime
import me.egigoka.pomodorough.data.EventLogSyncEngine
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.PersistedEventLogState
import me.egigoka.pomodorough.data.TaskCompletion
import me.egigoka.pomodorough.data.TaskCompletionJournal
import me.egigoka.pomodorough.data.TaskCompletionStore
import me.egigoka.pomodorough.data.TaskOperation
import me.egigoka.pomodorough.data.TaskPlanRecord
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.local.IrohRoomEntity
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot
import me.egigoka.pomodorough.data.local.PendingTaskOperationEntity
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import me.egigoka.pomodorough.data.local.ReplicationSettingsEntity
import me.egigoka.pomodorough.data.local.TaskPlanEntity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The stored log of the open room: how it starts, and what an exchange with a peer changes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RoomLogPersistenceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val core by lazy { SharedCore.fromAssets(context.assets) }
    private var nowMs = System.currentTimeMillis() - 2 * 60 * 60_000L
    private val roomId = IrohProtocolV1.roomId(ByteArray(32) { 11 })
    private lateinit var db: PomodoroughDatabase
    private lateinit var store: IrohRoomStore
    private var reloads = 0
    private var onCoreCall: (String) -> Unit = {}

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, PomodoroughDatabase::class.java).allowMainThreadQueries().build()
        store = IrohRoomStore(
            dao = db.timerDao(),
            vault = IrohSecretVault(context, "room-log-${System.nanoTime()}"),
            sharedCoreDispatch = { operation, input ->
                onCoreCall(operation)
                core.dispatch(operation, input)
            },
            currentTimeMillis = { nowMs },
            roomCompletions = TaskCompletionStore.of(context)::saved,
        )
        db.timerDao().insertState(LocalStateEntity(deviceId = Own, settingsJson = json.encodeToString(TimerSettings())))
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun editsOfAPeerAreStoredAndShown() = runBlocking {
        openRoom(emptyLog(Own))
        val peer = peerWith(Taxes)

        apply(peer)

        assertEquals(listOf(Taxes), shownTasks())
        assertEquals(1, storedLog().syncedEvents.size)
        assertEquals(1, reloads)
    }

    @Test
    fun aDeltaWithNothingNewIsNotStoredAgain() = runBlocking {
        openRoom(emptyLog(Own))
        val peer = peerWith(Taxes)
        apply(peer)
        val before = storedLocal()

        apply(peer)

        assertEquals(before, storedLocal())
        assertEquals(1, reloads)
    }

    @Test
    fun aLaterDeltaWithNothingNewOnlySavesWhenThePeerWasSeen() = runBlocking {
        openRoom(emptyLog(Own))
        val peer = peerWith(Taxes)
        apply(peer)
        val before = storedLocal()
        nowMs += 5_000L

        apply(peer)

        assertEquals(nowMs, storedLog().peerCursors.getValue(Peer).lastSeenAtMs)
        assertEquals(before, storedLocal().copy(eventLogStateJson = before.eventLogStateJson))
        assertEquals(1, reloads)
    }

    @Test
    fun aPeerEditReplacedByAnOlderLogComesBackWithTheNextExchange() = runBlocking {
        openRoom(emptyLog(Own))
        val before = storedLocal()
        val peer = peerWith(Taxes)
        apply(peer)
        // What an expiry writes when the reload after the first delta failed.
        db.timerDao().updateState(before)

        val delta = peer.buildIrohDelta(roomId, store.roomLog.hello(roomId, 1), 1)
        store.roomLog.apply(roomId, delta) { reloads += 1 }

        assertEquals(listOf(Taxes), shownTasks())
        assertEquals(2, reloads)
    }

    @Test
    fun aSnapshotWithoutEventsIsShown() = runBlocking {
        openRoom(emptyLog(Own))

        apply(EventLogSyncEngine.fromPersisted(seededLog(Peer, EventLogReduceProjection(tasks = listOf(Taxes))), ::coreCall))

        assertEquals(listOf(Taxes), shownTasks())
        assertEquals(1, reloads)
    }

    @Test
    fun thePeerReceivesWhatItLacks() = runBlocking {
        openRoom(seededLog(Own, EventLogReduceProjection(tasks = listOf(Taxes))))
        val peer = EventLogSyncEngine.fromPersisted(emptyLog(Peer), ::coreCall)

        assertEquals(Own, store.roomLog.hello(roomId, 1).deviceId)
        peer.applyIrohDelta(store.roomLog.delta(roomId, peer.buildIrohHello(roomId, 1), 1), nowMs)

        assertTrue(Taxes.id in peer.reduce(nowMs).getValue("tasks").toString())
    }

    @Test
    fun anOwnSessionThatRanOutStaysOpenAfterAPeerEdit() = runBlocking {
        openRoom(seededLog(Own, EventLogReduceProjection(canonicalTimer = focus())), owned = Focus)
        nowMs += FocusMs + 60_000L

        apply(peerWith(Taxes))

        assertEquals(TimerStatus.Running, shownTimer()?.status)
        assertEquals(listOf(Taxes), shownTasks())
    }

    @Test
    fun aBreakThatAPeerClearedReturnsToFocus() = runBlocking {
        val peerLog = seededLog(Peer, EventLogReduceProjection(canonicalTimer = focus()))
        val peer = EventLogSyncEngine.fromPersisted(peerLog, ::coreCall)
        nowMs += FocusMs
        peer.recordLocalAction(action("""{"type":"timer.finish","timerId":"$Focus"}"""), nowMs)
        openRoom(persisted(peer).copy(deviceId = Own), settings = TimerSettings(selectedPhase = TimerPhase.ShortBreak))
        assertEquals(TimerStatus.Completed, shownTimer()?.status)
        nowMs += 1_000L
        peer.recordLocalAction(action("""{"type":"timer.clear","timerId":"$Focus"}"""), nowMs)

        apply(peer)

        assertNull(shownTimer())
        assertEquals(TimerPhase.Focus, json.decodeFromString<TimerSettings>(storedLocal().settingsJson).selectedPhase)
    }

    @Test
    fun aRoomWithRecordsStartsItsLogWithEverythingItShows() = runBlocking {
        openRoom(log = null, tasks = listOf(Taxes))
        db.insertRoomRecord(roomId)
        db.timerDao().upsertTaskPlans(listOf(TaskPlanEntity.from(scope(), PlannedTaxes)))
        TaskCompletionStore.of(context).run {
            open(scope(), listOf(Taxes))
            save(TaskCompletionJournal(flags = mapOf(Taxes.id to CompletedTaxes)))
        }

        store.roomLog.start(roomId)

        val shown = EventLogRuntime.reduceProjection(storedLog(), ::coreCall, nowMs)
        assertEquals(listOf(Taxes), shown.tasks)
        assertEquals(listOf(CompletedTaxes), shown.taskCompletions)
        assertEquals(listOf(PlannedTaxes), shown.taskPlans)
        assertEquals(listOf(Taxes), shownTasks())
    }

    @Test
    fun editsStillInTheQueueAndMarksWithoutADateReachTheLog() = runBlocking {
        openRoom(log = null, tasks = listOf(Taxes))
        db.insertRoomRecord(roomId)
        val queued = TaskOperation(
            "77777777-7777-4777-8777-777777777777", CallDad.id, "upsert", CallDad.title,
            Instant.ofEpochMilli(nowMs).toString(), nowMs, 0,
        )
        db.timerDao().insertTaskOperation(PendingTaskOperationEntity.from(queued))
        val undated = CompletedTaxes.copy(updatedAtMs = 0)
        TaskCompletionStore.of(context).run {
            open(scope(), listOf(Taxes))
            save(TaskCompletionJournal(flags = mapOf(Taxes.id to undated)))
        }

        store.roomLog.start(roomId)

        val shown = EventLogRuntime.reduceProjection(storedLog(), ::coreCall, nowMs)
        assertEquals(setOf(Taxes, CallDad), shown.tasks.toSet())
        assertEquals(listOf(Taxes.id), shown.taskCompletions.filter { it.done }.map { it.taskId })
        assertEquals(emptyList<TaskOperation>(), db.timerDao().localWorkspaceSnapshot().taskOperations)
    }

    @Test
    fun anOpenLogIsNotStartedAgain() = runBlocking {
        openRoom(emptyLog(Own))
        apply(peerWith(Taxes))
        val before = storedLocal()

        store.roomLog.start(roomId)

        assertEquals(before, storedLocal())
    }

    @Test
    fun theLogOfTheAccountIsNotTakenForTheLogOfTheRoom() = runBlocking {
        openRoom(log = null, tasks = listOf(Taxes))
        db.insertRoomRecord(roomId)
        val account = seededLog(Own, EventLogReduceProjection(tasks = listOf(CallDad))).copy(ownerId = "account")
        db.timerDao().updateState(storedLocal().copy(eventLogStateJson = EventLogRuntime.encodeState(account)))

        store.roomLog.start(roomId)

        assertEquals(RoomEventLog.ownerId(roomId), storedLog().ownerId)
        assertEquals(listOf(Taxes), shownTasks())
    }

    @Test
    fun aJoinedRoomShowsOnlyWhatThePeerSent() = runBlocking {
        showInOwnWorkspace(Taxes)
        saveRoom(activated = false)

        store.activateJoinedRoom(roomId, deltaOf(peerWith(CallDad)))

        assertEquals(listOf(CallDad), shownTasks())
        assertEquals(RoomEventLog.ownerId(roomId), storedLog().ownerId)
        assertEquals(roomId, store.replicationSettings().activeRoomId)
        val room = requireNotNull(db.timerDao().irohRoom(roomId))
        assertTrue(room.activated)
        assertNotNull(WorkspaceCodec.decode(room.roomStateJson).local.eventLogStateJson)
        assertEquals(json.encodeToString(listOf(Taxes)), WorkspaceCodec.decode(room.returnStateJson).local.tasksJson)
    }

    @Test
    fun aCopyThatCoreRefusesLeavesTheRoomClosed() = runBlocking {
        showInOwnWorkspace(Taxes)
        saveRoom(activated = false)
        val before = storedLocal()

        val refused = runCatching {
            store.activateJoinedRoom(roomId, deltaOf(peerWith(CallDad)).copy(vectorClock = mapOf(Peer to -1L)))
        }

        assertTrue(refused.isFailure)
        assertEquals(before, storedLocal())
        assertEquals(false, db.timerDao().irohRoom(roomId)?.activated)
        assertNull(store.replicationSettings().activeRoomId)
    }

    @Test
    fun joiningAgainKeepsTheEditsOfThisDevice() = runBlocking {
        openRoom(seededLog(Own, EventLogReduceProjection(tasks = listOf(Taxes))))

        store.activateJoinedRoom(roomId, deltaOf(peerWith(CallDad)))

        assertEquals(setOf(Taxes, CallDad), shownTasks().toSet())
    }

    @Test
    fun joiningARoomThatStillHasRecordsKeepsWhatItShows() = runBlocking {
        saveRoom(activated = true, state = localWith(Taxes))
        db.insertRoomRecord(roomId)

        store.activateJoinedRoom(roomId, deltaOf(peerWith(CallDad)))

        assertEquals(setOf(Taxes, CallDad), shownTasks().toSet())
    }

    @Test
    fun aRoomWhoseOpenWorkspaceLostItsLogTakesTheSavedOne() = runBlocking {
        openRoom(seededLog(Own, EventLogReduceProjection(tasks = listOf(Taxes))))
        val room = requireNotNull(db.timerDao().irohRoom(roomId))
        val saved = WorkspaceCodec.encodeRoomState(LocalWorkspaceSnapshot(storedLocal()))
        db.timerDao().updateIrohRoom(room.copy(roomStateJson = saved))
        db.timerDao().updateState(storedLocal().copy(eventLogStateJson = null, tasksJson = "[]", knownTasksJson = "[]"))

        store.openRoomLog { reloads += 1 }

        assertEquals(listOf(Taxes), shownTasks())
        assertEquals(1, reloads)
    }

    @Test
    fun anOpenRoomWithoutALogOrRecordsGetsItsStateFromPeersAgain() = runBlocking {
        openRoom(log = null, tasks = listOf(Taxes))

        store.openRoomLog()
        assertEquals(emptyList<FocusTask>(), shownTasks())
        apply(peerWith(CallDad))

        assertEquals(listOf(CallDad), shownTasks())
    }

    @Test
    fun aRoomInConflictOpensWithWhatItShowedLast() = runBlocking {
        saveRoom(activated = true, state = localWith(Taxes))
        db.insertRoomRecord(roomId)
        db.insertRoomConflict(roomId)

        store.activateExistingRoom(roomId)
        store.openRoomLog()

        assertEquals(listOf(Taxes), shownTasks())
        assertEquals(listOf(Taxes), EventLogRuntime.reduceProjection(storedLog(), ::coreCall, nowMs).tasks)
    }

    @Test
    fun openingTheOpenRoomOfAnOlderVersionStartsFromItsLatestEdits() = runBlocking {
        saveRoom(activated = true, state = localWith(Taxes))
        db.insertRoomRecord(roomId)
        db.timerDao().upsertReplicationSettings(
            ReplicationSettingsEntity(mode = ReplicationMode.IROH.name, activeRoomId = roomId),
        )
        db.timerDao().updateState(localWith(CallDad))

        store.activateExistingRoom(roomId)

        assertEquals(listOf(CallDad), shownTasks())
        assertEquals(RoomEventLog.ownerId(roomId), storedLog().ownerId)
    }

    @Test
    fun aRoomWhoseLogCannotStartStaysClosed() = runBlocking {
        showInOwnWorkspace(CallDad)
        saveRoom(activated = true, state = localWith(Taxes))
        db.insertRoomRecord(roomId)
        val before = storedLocal() to db.timerDao().irohRoom(roomId)?.roomStateJson
        onCoreCall = { error("Core is broken") }

        assertTrue(runCatching { store.activateExistingRoom(roomId) }.isFailure)

        assertEquals(before, storedLocal() to db.timerDao().irohRoom(roomId)?.roomStateJson)
        assertNull(store.replicationSettings().activeRoomId)
    }

    @Test
    fun anOpenedRoomHasItsLogFromTheStart() = runBlocking {
        saveRoom(activated = true, state = localWith(Taxes))
        db.insertRoomRecord(roomId)

        store.activateExistingRoom(roomId)

        assertEquals(listOf(Taxes), EventLogRuntime.reduceProjection(storedLog(), ::coreCall, nowMs).tasks)
        val saved = WorkspaceCodec.decode(requireNotNull(db.timerDao().irohRoom(roomId)).roomStateJson)
        assertEquals(storedLocal().eventLogStateJson, saved.local.eventLogStateJson)
    }

    @Test
    fun aRoomWithALogOpensWithoutCore() = runBlocking {
        openRoom(seededLog(Own, EventLogReduceProjection(tasks = listOf(Taxes))))
        val opened = storedLocal()
        store.leaveActiveRoom()
        onCoreCall = { error("Core is broken") }

        store.activateExistingRoom(roomId)

        assertEquals(opened, storedLocal())
    }

    @Test
    fun aRoomThatIsNotOpenIsRefused() = runBlocking {
        openRoom(emptyLog(Own))
        val before = storedLocal()
        val delta = deltaOf(peerWith(Taxes))

        for (refused in listOf<suspend () -> Unit>(
            { store.roomLog.apply("other", delta) { reloads += 1 } },
            { store.roomLog.hello("other", 1) },
            { store.roomLog.start("other") },
        )) {
            assertTrue(runCatching { refused() }.exceptionOrNull() is IllegalStateException)
        }
        assertEquals(before, storedLocal())
        assertEquals(0, reloads)
    }

    private suspend fun apply(peer: EventLogSyncEngine) =
        store.roomLog.apply(roomId, deltaOf(peer)) { reloads += 1 }

    private suspend fun deltaOf(peer: EventLogSyncEngine) = peer.buildIrohDelta(
        roomId, EventLogSyncEngine.fromPersisted(emptyLog(Own), ::coreCall).buildIrohHello(roomId, 1), 1,
    )

    private fun peerWith(task: FocusTask) = EventLogSyncEngine.fromPersisted(emptyLog(Peer), ::coreCall).also {
        it.recordLocalAction(
            action("""{"type":"task.upsert","taskId":"${task.id}","title":"${task.title}"}"""), nowMs,
        )
    }

    private fun persisted(engine: EventLogSyncEngine) =
        engine.toPersisted(RoomEventLog.ownerId(roomId), active = true, cutoverRevision = null, healingStaging = null)

    private fun action(text: String) = json.parseToJsonElement(text).jsonObject

    private suspend fun openRoom(
        log: PersistedEventLogState?,
        tasks: List<FocusTask> = emptyList(),
        owned: String? = null,
        settings: TimerSettings = TimerSettings(),
    ) {
        val empty = LocalStateEntity(
            deviceId = Own,
            settingsJson = json.encodeToString(settings),
            tasksJson = json.encodeToString(tasks),
            knownTasksJson = json.encodeToString(tasks),
            ownedTimerId = owned,
        )
        val opened = log ?: emptyLog(Own)
        val shown = EventLogRuntime.applyProjectionToLocal(
            empty, opened, EventLogRuntime.reduceProjection(opened, ::coreCall, nowMs), settings, json,
        ).first
        saveRoom(activated = true, state = shown)
        store.activateExistingRoom(roomId)
        if (log == null) {
            db.timerDao().updateState(empty)
            val room = requireNotNull(db.timerDao().irohRoom(roomId))
            val saved = WorkspaceCodec.encodeRoomState(LocalWorkspaceSnapshot(empty))
            db.timerDao().updateIrohRoom(room.copy(roomStateJson = saved))
        }
    }

    private suspend fun saveRoom(activated: Boolean, state: LocalStateEntity? = null) =
        db.timerDao().insertIrohRoom(
            IrohRoomEntity(
                roomId = roomId,
                roomName = "Room",
                encryptedRoomSecret = ByteArray(32) { 11 },
                returnStateJson = WorkspaceCodec.encodeReturnState(LocalWorkspaceSnapshot(storedLocal())),
                roomStateJson = WorkspaceCodec.encodeRoomState(LocalWorkspaceSnapshot(state ?: storedLocal())),
                createdAtMs = nowMs,
                activated = activated,
            ),
        )

    private fun localWith(task: FocusTask) = json.encodeToString(listOf(task)).let { tasks ->
        LocalStateEntity(
            deviceId = Own, settingsJson = json.encodeToString(TimerSettings()), tasksJson = tasks, knownTasksJson = tasks,
        )
    }

    private suspend fun showInOwnWorkspace(task: FocusTask) = db.timerDao().updateState(localWith(task))

    private fun focus(phase: String = TimerPhase.Focus) = CanonicalTimer(
        id = Focus,
        phase = phase,
        status = TimerStatus.Running,
        plannedDurationMs = FocusMs,
        elapsedAtAnchorMs = 0,
        anchorAt = Instant.ofEpochMilli(nowMs).toString(),
        startedAt = Instant.ofEpochMilli(nowMs).toString(),
    )

    private fun scope() = "room:$roomId"

    private fun emptyLog(deviceId: String) =
        PersistedEventLogState(ownerId = RoomEventLog.ownerId(roomId), active = true, deviceId = deviceId)

    private fun seededLog(deviceId: String, state: EventLogReduceProjection) =
        RoomEventLog.seed(roomId, deviceId, state, ::coreCall)

    private fun coreCall(operation: String, input: String): String = core.dispatch(operation, input).toString()

    private suspend fun storedLocal(): LocalStateEntity = requireNotNull(db.timerDao().localState())

    private suspend fun storedLog(): PersistedEventLogState = requireNotNull(EventLogRuntime.parseState(storedLocal()))

    private suspend fun shownTasks(): List<FocusTask> = json.decodeFromString(storedLocal().tasksJson)

    private suspend fun shownTimer(): CanonicalTimer? =
        storedLocal().canonicalTimerJson?.let { json.decodeFromString<CanonicalTimer>(it) }

    private companion object {
        const val Own = "device-own"
        const val Peer = "device-peer"
        const val Focus = "timer-room"
        const val FocusMs = 60_000L
        val Taxes = FocusTask("167a0fe5-9ab6-86f6-9c82-7b695782770d", "Taxes")
        val CallDad = FocusTask("36de63e9-1bc3-8f38-9d4c-db18ca594f7a", "Call dad")
        val CompletedTaxes = TaskCompletion(Taxes.id, true, "edit-done", 1_767_225_600_000)
        val PlannedTaxes = TaskPlanRecord(
            Taxes.id, "2026-12-31", 1024, 2, "3f2b8c1e-5d4a-4e6f-8a7b-9c0d1e2f3a4b", 1_767_225_600_000,
        )
    }
}
