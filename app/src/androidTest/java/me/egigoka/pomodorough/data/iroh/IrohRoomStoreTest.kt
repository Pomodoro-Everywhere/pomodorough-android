package me.egigoka.pomodorough.data.iroh

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.EventLogRuntime
import me.egigoka.pomodorough.data.EventLogSyncEngine
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.IrohEventLogDelta
import me.egigoka.pomodorough.data.PersistedEventLogState
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.domain.TaskReducer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IrohRoomStoreTest {
    private lateinit var context: Context
    private lateinit var database: PomodoroughDatabase
    private lateinit var store: IrohRoomStore
    private lateinit var core: SharedCore
    private var failSeed = false
    private var persistentDatabaseName: String? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, PomodoroughDatabase::class.java).build()
        core = SharedCore.fromAssets(context.assets)
        failSeed = false
        store = newStore()
    }

    @After
    fun tearDown() {
        database.close()
        persistentDatabaseName?.let(context::deleteDatabase)
    }

    @Test
    fun roomSwitchPreservesLatestRoomLocalSelectionsAndRestoresCentralWorkspace() = runBlocking {
        val task = requireNotNull(TaskReducer.taskFromTitle("Write tests"))
        val central = state().copy(
            revision = 9,
            historyJson = IrohJson.strict.encodeToString(
                listOf(
                    history(
                        "history-central01",
                        "timer-central01",
                        "2026-01-01T00:00:10Z",
                    ),
                ),
            ),
            tasksJson = IrohJson.strict.encodeToString(listOf(task)),
            knownTasksJson = IrohJson.strict.encodeToString(listOf(task)),
        )
        database.timerDao().insertState(central)
        store.createRoom("Design desk")
        val roomLocal = requireNotNull(database.timerDao().localState()).copy(
            selectedTaskId = task.id,
            settingsJson = IrohJson.strict.encodeToString(
                TimerSettings(selectedPhase = TimerPhase.LongBreak),
            ),
        )
        database.timerDao().updateState(roomLocal)

        store.setMode(ReplicationMode.OFFLINE)
        assertEquals(central, database.timerDao().localState())

        store.setMode(ReplicationMode.IROH)
        val restored = requireNotNull(database.timerDao().localState())
        assertEquals(task.id, restored.selectedTaskId)
        assertEquals(
            TimerPhase.LongBreak,
            IrohJson.strict.decodeFromString<TimerSettings>(restored.settingsJson).selectedPhase,
        )
        assertEquals(0L, restored.revision)
    }

    @Test
    fun aCreatedRoomKeepsEveryEndedSessionInOrder() = runBlocking {
        val older = history("history-old01", "timer-old", "2026-01-01T00:00:10Z")
        val newer = history("history-new01", "timer-new", "2026-01-01T00:00:20Z")
        database.timerDao().insertState(
            state().copy(
                canonicalTimerJson = IrohJson.strict.encodeToString(
                    CanonicalTimer(
                        id = "timer-live",
                        phase = TimerPhase.Focus,
                        status = TimerStatus.Running,
                        plannedDurationMs = 60_000,
                        elapsedAtAnchorMs = 30_000,
                        anchorAt = "2026-01-01T00:00:00Z",
                    ),
                ),
                historyJson = IrohJson.strict.encodeToString(listOf(older, newer)),
            ),
        )

        store.createRoom(null)

        val local = requireNotNull(database.timerDao().localState())
        val history = IrohJson.strict.decodeFromString<List<HistoryItem>>(local.historyJson)
        assertEquals(listOf("timer-old", "timer-new", "timer-live"), history.map { it.timerId })
        assertEquals(
            listOf(older.endedAt, newer.endedAt, "2026-01-01T00:00:30Z").map(Instant::parse),
            history.map { Instant.parse(it.endedAt) },
        )
        assertTrue(history.all { it.status == TimerStatus.Completed && !it.pending })
        // An event log names a session by its timer, so a row has no ID of its own.
        assertEquals(history.map { it.timerId }, history.map { it.id })
        assertEquals(null, history.last().commandId)
        // The session that ran out is a row now, and the timer is ready for the next one.
        assertEquals(null, local.canonicalTimerJson)
    }

    @Test
    fun leaveAndRejoinKeepTheHistory() = runBlocking {
        val seeded = history(
            "history-rejoin01",
            "timer-rejoin01",
            "2026-01-01T00:00:20Z",
        )
        database.timerDao().insertState(
            state().copy(historyJson = IrohJson.strict.encodeToString(listOf(seeded))),
        )
        val room = store.createRoom("Rejoin history")

        store.leaveActiveRoom()
        store.setMode(ReplicationMode.IROH)

        val rejoined = IrohJson.strict.decodeFromString<List<HistoryItem>>(
            requireNotNull(database.timerDao().localState()).historyJson,
        ).single()
        val persisted = IrohJson.strict.decodeFromString<List<HistoryItem>>(
            WorkspaceCodec.decode(
                requireNotNull(database.timerDao().irohRoom(room.roomId)).roomStateJson,
            ).local.historyJson,
        ).single()
        assertEquals(seeded.timerId, rejoined.timerId)
        assertEquals(Instant.parse(seeded.endedAt), Instant.parse(rejoined.endedAt))
        assertEquals(rejoined, persisted)
    }

    @Test
    fun aProcessRestartKeepsTheHistoryOfTheRoom() = runBlocking {
        usePersistentDatabase(PersistentDatabaseName)
        val seeded = history(
            "history-restart01",
            "timer-restart01",
            "2026-01-01T00:00:20Z",
        )
        database.timerDao().insertState(
            state().copy(historyJson = IrohJson.strict.encodeToString(listOf(seeded))),
        )
        val room = store.createRoom("Restart history")
        store.setMode(ReplicationMode.OFFLINE)

        restartPersistentDatabase()
        store.setMode(ReplicationMode.IROH)

        assertEquals(room.roomId, store.activeRoom()?.roomId)
        val restarted = IrohJson.strict.decodeFromString<List<HistoryItem>>(
            requireNotNull(database.timerDao().localState()).historyJson,
        ).single()
        val persisted = IrohJson.strict.decodeFromString<List<HistoryItem>>(
            WorkspaceCodec.decode(
                requireNotNull(database.timerDao().irohRoom(room.roomId)).roomStateJson,
            ).local.historyJson,
        ).single()
        assertEquals(seeded.timerId, restarted.timerId)
        assertEquals(Instant.parse(seeded.endedAt), Instant.parse(restarted.endedAt))
        assertEquals(restarted, persisted)
    }

    @Test
    fun partialJoinPreparationWithoutGenesisIsIdempotentAndKeepsOriginalReturnWorkspace() =
        runBlocking {
        val original = state().copy(revision = 7)
        database.timerDao().insertState(original)
        val secret = ByteArray(32) { it.toByte() }
        val invite = IrohRoomInvite(
            roomId = IrohProtocolV1.roomId(secret),
            roomName = "Shared room",
            endpointTicket = "endpoint-ticket-placeholder",
            roomSecret = secret,
        )
        val first = store.prepareJoinedRoom(invite, "endpoint-1")
        database.timerDao().updateState(original.copy(revision = 99))

        val second = store.prepareJoinedRoom(invite, "endpoint-1")

        assertTrue(first.second)
        assertFalse(second.second)
        assertEquals(first.first.returnStateJson, second.first.returnStateJson)
        assertNotEquals(
            99L,
            WorkspaceCodec.decode(second.first.returnStateJson).local.revision,
        )
    }

    @Test
    fun rejoiningCurrentlyActiveRoomKeepsOriginalReturnWorkspace() = runBlocking {
        val original = state().copy(revision = 7)
        database.timerDao().insertState(original)
        val created = store.createRoom("Active room")
        val secret = requireNotNull(store.activeRoomSecret())
        val invite = IrohRoomInvite(
            roomId = created.roomId,
            roomName = created.roomName,
            endpointTicket = "endpoint-ticket-placeholder",
            roomSecret = secret.copyOf(),
        )
        secret.fill(0)
        val before = requireNotNull(database.timerDao().irohRoom(created.roomId)).returnStateJson

        val prepared = store.prepareJoinedRoom(invite, "endpoint-1").first
        invite.roomSecret.fill(0)

        assertEquals(before, prepared.returnStateJson)
        assertEquals(7L, WorkspaceCodec.decode(prepared.returnStateJson).local.revision)
    }

    @Test
    fun aCreatedRoomAttributesTheTimerOfThisDevice() = runBlocking {
        val timer = CanonicalTimer(
            id = "timer-owned0001",
            phase = TimerPhase.Focus,
            status = TimerStatus.Paused,
            plannedDurationMs = 60_000,
            elapsedAtAnchorMs = 10_000,
            anchorAt = "2026-01-01T00:01:00Z",
        )
        database.timerDao().insertState(
            state().copy(
                ownedTimerId = timer.id,
                canonicalTimerJson = IrohJson.strict.encodeToString(timer),
            ),
        )

        store.createRoom(null)

        val projected = IrohJson.strict.decodeFromString<CanonicalTimer>(
            requireNotNull(database.timerDao().localState()).canonicalTimerJson!!,
        )
        assertEquals("device-1", projected.startedByDeviceId)
    }

    @Test
    fun accountClearScrubsEveryRoomSnapshotWhenIrohIsInactive() = runBlocking {
        val account = state().copy(
            userJson = "{\"id\":\"user-1\"}",
            ownerUserId = "user-1",
            revision = 8,
        )
        database.timerDao().insertState(account)
        val first = store.createRoom("First")
        store.setMode(ReplicationMode.OFFLINE)
        val second = store.createRoom("Second")
        store.setMode(ReplicationMode.CENTRALIZED)

        store.clearAccountData()

        assertEquals(null, database.timerDao().localState()?.ownerUserId)
        listOf(first.roomId, second.roomId).forEach { roomId ->
            val room = requireNotNull(database.timerDao().irohRoom(roomId))
            listOf(room.returnStateJson, room.roomStateJson).forEach { encoded ->
                val snapshot = WorkspaceCodec.decode(encoded)
                assertEquals(null, snapshot.local.ownerUserId)
                assertEquals(null, snapshot.local.userJson)
            }
        }
    }

    @Test
    fun accountClearScrubsCentralReturnWorkspaceWithoutDeletingRoomLog() = runBlocking {
        val account = state().copy(
            userJson = "{\"id\":\"user-1\"}",
            ownerUserId = "user-1",
            revision = 8,
            historyJson = IrohJson.strict.encodeToString(
                listOf(
                    history(
                        "history-account01",
                        "timer-account01",
                        "2026-01-01T00:01:00Z",
                    ),
                ),
            ),
        )
        database.timerDao().insertState(account)
        val room = store.createRoom(null)

        store.clearAccountData()
        store.leaveActiveRoom()

        val restored = requireNotNull(database.timerDao().localState())
        assertEquals(null, restored.ownerUserId)
        assertEquals(null, restored.userJson)
        assertEquals(0L, restored.revision)
        assertEquals("[]", restored.historyJson)
        assertEquals(
            RoomEventLog.ownerId(room.roomId),
            logOwner(WorkspaceCodec.decode(requireNotNull(database.timerDao().irohRoom(room.roomId)).roomStateJson).local),
        )
    }

    @Test
    fun aRoomWhoseLogCannotStartIsNotCreated() = runBlocking {
        val original = state()
        database.timerDao().insertState(original)
        failSeed = true

        assertTrue(runCatching { store.createRoom("Design desk") }.isFailure)

        assertEquals(original, database.timerDao().localState())
        assertEquals(0, database.timerDao().irohRoomCount())
        assertNull(store.replicationSettings().activeRoomId)
    }

    @Test
    fun joiningAClosedRoomAgainRefreshesReturnWorkspace() = runBlocking {
        val original = state().copy(revision = 7)
        database.timerDao().insertState(original)
        val secret = ByteArray(32) { it.toByte() }
        val invite = IrohRoomInvite(
            roomId = IrohProtocolV1.roomId(secret),
            roomName = "Shared room",
            endpointTicket = "endpoint-ticket-placeholder",
            roomSecret = secret,
        )
        store.prepareJoinedRoom(invite, "endpoint-1")
        store.activateJoinedRoom(invite.roomId, emptyCopy(invite.roomId))
        store.setMode(ReplicationMode.OFFLINE)
        val current = original.copy(revision = 99)
        database.timerDao().updateState(current)

        val prepared = store.prepareJoinedRoom(invite, "endpoint-1").first
        store.activateJoinedRoom(invite.roomId, emptyCopy(invite.roomId))
        store.leaveActiveRoom()

        assertEquals(99L, WorkspaceCodec.decode(prepared.returnStateJson).local.revision)
        assertEquals(current, database.timerDao().localState())
    }

    @Test
    fun aRoomCreatedInAnotherRoomReturnsToTheAccountAndKeepsTheLogOfTheFirst() = runBlocking {
        val original = state().copy(revision = 7)
        database.timerDao().insertState(original)
        val first = store.createRoom("First")
        val roomLog = database.timerDao().localState()?.eventLogStateJson

        val second = store.createRoom("Second")

        assertEquals(RoomEventLog.ownerId(second.roomId), logOwner(requireNotNull(database.timerDao().localState())))
        store.leaveActiveRoom()
        assertEquals(original, database.timerDao().localState())
        store.activateExistingRoom(first.roomId)
        assertEquals(roomLog, database.timerDao().localState()?.eventLogStateJson)
        store.leaveActiveRoom()
        assertEquals(original, database.timerDao().localState())
    }

    private fun logOwner(local: LocalStateEntity) = EventLogRuntime.parseState(local)?.ownerId

    private fun emptyCopy(roomId: String): IrohEventLogDelta {
        val peer = EventLogSyncEngine.fromPersisted(
            PersistedEventLogState(ownerId = RoomEventLog.ownerId(roomId), active = true, deviceId = "device-2"),
            { operation, input -> core.dispatch(operation, input).toString() },
        )
        return peer.buildIrohDelta(roomId, peer.buildIrohHello(roomId))
    }

    private fun newStore() = IrohRoomStore(
        database.timerDao(),
        IrohSecretVault(context),
        { operation, input ->
            check(!failSeed || operation != "eventLog.seedSnapshot.v1") { "seed unavailable" }
            core.dispatch(operation, input)
        },
        currentTimeMillis = { NowMs },
    )

    private fun usePersistentDatabase(name: String) {
        database.close()
        context.deleteDatabase(name)
        persistentDatabaseName = name
        database = Room.databaseBuilder(context, PomodoroughDatabase::class.java, name).build()
        store = newStore()
    }

    private fun restartPersistentDatabase() {
        val name = requireNotNull(persistentDatabaseName)
        database.close()
        database = Room.databaseBuilder(context, PomodoroughDatabase::class.java, name).build()
        store = newStore()
    }

    private fun state() = LocalStateEntity(
        deviceId = "device-1",
        settingsJson = IrohJson.strict.encodeToString(TimerSettings()),
    )

    private fun history(id: String, timerId: String, endedAt: String) = HistoryItem(
        id = id,
        timerId = timerId,
        phase = TimerPhase.Focus,
        status = TimerStatus.Completed,
        plannedDurationMs = 60_000,
        completedAt = endedAt,
        endedAt = endedAt,
    )

    private companion object {
        const val NowMs = 1_767_225_700_000L
        const val PersistentDatabaseName = "iroh-history-identity-p1-3.db"
    }
}
