package me.egigoka.pomodorough.data.iroh

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.CommandType
import me.egigoka.pomodorough.data.EventLogRuntime
import me.egigoka.pomodorough.data.TimerCommand
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.local.IrohPeerEntity
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.PendingCommandEntity
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import me.egigoka.pomodorough.data.local.ReplicationSettingsEntity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IrohRoomPersistenceDatabaseTest {
    private lateinit var context: Context
    private lateinit var database: PomodoroughDatabase
    private lateinit var store: IrohRoomStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, PomodoroughDatabase::class.java).build()
        val core = SharedCore.fromAssets(context.assets)
        store = IrohRoomStore(
            database.timerDao(),
            IrohSecretVault(context),
            core::dispatch,
            currentTimeMillis = { NowMs },
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun aCreatedRoomIsSavedOpenWithItsSecretAndItsLog() = runBlocking {
        database.timerDao().insertState(state())

        val room = store.createRoom("Persistence boundaries")

        assertEquals(
            ReplicationSettingsEntity(mode = ReplicationMode.IROH.name, activeRoomId = room.roomId),
            database.timerDao().replicationSettings(),
        )
        assertEquals(room.roomId, store.activeRoom()?.roomId)
        val local = requireNotNull(database.timerDao().localState())
        assertEquals(RoomEventLog.ownerId(room.roomId), EventLogRuntime.parseState(local)?.ownerId)
        val saved = WorkspaceCodec.decode(requireNotNull(database.timerDao().irohRoom(room.roomId)).roomStateJson)
        assertEquals(local.eventLogStateJson, saved.local.eventLogStateJson)
        val secret = requireNotNull(store.activeRoomSecret())
        try {
            assertEquals(room.roomId, IrohProtocolV1.roomId(secret))
        } finally {
            secret.fill(0)
        }
    }

    @Test
    fun peersPreserveDeterministicDatabaseOrder() = runBlocking {
        database.timerDao().insertState(state())
        val room = store.createRoom(null)

        store.upsertPeer(peer(room.roomId, "endpoint-b0001", "ticket-b"))
        store.upsertPeer(peer(room.roomId, "endpoint-a0001", "ticket-a"))
        store.upsertPeer(peer(room.roomId, "endpoint-b0001", "ticket-b-new"))

        assertEquals(
            listOf("endpoint-a0001", "endpoint-b0001"),
            store.peers(room.roomId).map(IrohPeerEntity::endpointId),
        )
        assertEquals("ticket-b-new", store.peers(room.roomId).last().endpointTicket)
        assertEquals(2, store.snapshot(room.roomId).peerCount)
    }

    @Test
    fun peerRegistryRejectsSixtyFifthPeerWithoutEvictionAndStillUpdatesExistingPeer() = runBlocking {
        database.timerDao().insertState(state())
        val room = store.createRoom(null)
        repeat(IrohProtocolV1.MaxPeers) { index ->
            store.upsertPeer(peer(room.roomId, "endpoint-${index.toString().padStart(4, '0')}", "ticket-$index"))
        }

        val error = assertThrows(IllegalStateException::class.java) {
            runBlocking { store.upsertPeer(peer(room.roomId, "endpoint-overflow", "overflow")) }
        }

        assertEquals("Iroh room address book contains 64 peers", error.message)
        assertEquals(IrohProtocolV1.MaxPeers, store.peers(room.roomId).size)
        val existing = store.peers(room.roomId).first()
        store.upsertPeer(existing.copy(endpointTicket = "updated-ticket"))
        assertEquals(IrohProtocolV1.MaxPeers, store.peers(room.roomId).size)
        assertEquals("updated-ticket", store.peers(room.roomId).first().endpointTicket)
    }

    @Test
    fun openingARoomRollsBackRoomRouteAndWorkspaceWhenWorkspaceReplacementFails() =
        runBlocking {
            database.timerDao().insertState(state())
            val room = store.createRoom(null)
            val originalPending = PendingCommandEntity.from(
                command("command-original01", 1, "timer-original01"),
            )
            database.timerDao().insertCommand(originalPending)
            val roomBefore = requireNotNull(database.timerDao().irohRoom(room.roomId))
            val workspaceBefore = database.timerDao().localWorkspaceSnapshot()
            val routeBefore = database.timerDao().replicationSettings()
            val duplicate = PendingCommandEntity.from(
                command("command-duplicate01", 2, "timer-duplicate01"),
            )
            val invalidSnapshot = workspaceBefore.copy(
                local = workspaceBefore.local.copy(revision = 99),
                commands = listOf(duplicate, duplicate),
            )

            assertThrows(SQLiteConstraintException::class.java) {
                runBlocking {
                    database.timerDao().activateIrohWorkspace(
                        roomBefore.copy(roomName = "must roll back"),
                        ReplicationSettingsEntity(mode = ReplicationMode.IROH.name, activeRoomId = "other-room"),
                        invalidSnapshot,
                    )
                }
            }

            val roomAfter = requireNotNull(database.timerDao().irohRoom(room.roomId))
            assertTrue(roomBefore.encryptedRoomSecret.contentEquals(roomAfter.encryptedRoomSecret))
            assertEquals(roomBefore.copy(encryptedRoomSecret = roomAfter.encryptedRoomSecret), roomAfter)
            assertEquals(workspaceBefore, database.timerDao().localWorkspaceSnapshot())
            assertEquals(routeBefore, database.timerDao().replicationSettings())
        }

    @Test
    fun accountScrubDeletesMalformedRoomsWithoutDecodingSnapshots() = runBlocking {
        database.timerDao().insertState(
            state().copy(ownerUserId = "account-1", userJson = "{\"id\":\"account-1\"}"),
        )
        val room = store.createRoom("Malformed hidden room")
        database.insertRecordRoomRows(room.roomId)
        database.timerDao().updateIrohRoom(
            room.copy(returnStateJson = "{malformed", roomStateJson = "[malformed"),
        )
        database.timerDao().insertState(
            // As an older version left it: a workspace with the log of the room keeps its settings.
            requireNotNull(database.timerDao().localState())
                .copy(settingsJson = "{malformed", eventLogStateJson = null),
        )

        store.clearAccountData()

        assertTrue(database.timerDao().irohRooms().isEmpty())
        assertEquals(listOf(0, 0), RecordRoomTables.map(database::rowCount))
        assertEquals(ReplicationMode.OFFLINE.name, database.timerDao().replicationSettings()?.mode)
        assertEquals(null, database.timerDao().replicationSettings()?.activeRoomId)
        val cleared = requireNotNull(database.timerDao().localState())
        assertEquals(null, cleared.ownerUserId)
        assertEquals(null, cleared.userJson)
        IrohJson.strict.decodeFromString<TimerSettings>(cleared.settingsJson)
        Unit
    }

    private fun state() = LocalStateEntity(
        deviceId = "device-1",
        settingsJson = IrohJson.strict.encodeToString(TimerSettings()),
    )

    private fun command(id: String, sequence: Long, timerId: String) = TimerCommand(
        id = id,
        deviceSequence = sequence,
        timerId = timerId,
        type = CommandType.Start,
        phase = TimerPhase.Focus,
        plannedDurationMs = 60_000,
        occurredAt = "2026-01-01T00:01:00Z",
        hlcWallMs = NowMs + sequence,
        hlcCounter = 0,
        observedElapsedMs = 0,
    )

    private fun peer(roomId: String, endpointId: String, ticket: String) = IrohPeerEntity(
        roomId = roomId,
        endpointId = endpointId,
        endpointTicket = ticket,
        deviceId = null,
        displayName = "Peer",
        lastSeenAtMs = null,
    )

    private companion object {
        const val NowMs = 1_767_225_700_000L
    }
}
