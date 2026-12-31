package me.egigoka.pomodorough.data.iroh

import computer.iroh.Connection
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.EventLogSyncEngine
import me.egigoka.pomodorough.data.IrohEventLogDelta
import me.egigoka.pomodorough.data.IrohEventLogHello
import me.egigoka.pomodorough.data.local.IrohPeerEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Calls between two devices of a room: who is on the other end, and who hangs up. */
@OptIn(ExperimentalCoroutinesApi::class)
class RoomLogConnectorTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val core by lazy {
        val assets = listOf("src/main/assets", "app/src/main/assets").map { File(it, "pomodorough_core.wasm") }
        SharedCore.load(assets.first(File::exists).inputStream())
    }
    private val phone = Node("device-phone")
    private val laptop = Node("device-laptop")

    @Test
    fun oneCallGivesBothDevicesAllEdits() = runTest {
        phone.edit()
        laptop.edit()
        val line = PeerConnections("device-phone", "device-laptop")
        phone.dialed = line.calling

        val answer = async { laptop.connector.answer(line.answering, laptop.context) }
        phone.connector.sync(IrohSyncTestEndpoint(), phone.context, laptop.asPeer())
        answer.await()

        val clock = mapOf("device-phone" to 1L, "device-laptop" to 1L)
        assertEquals(listOf(clock, clock), listOf(phone, laptop).map { it.engine.vectorClock() })
        assertEquals(listOf(1, 1), listOf(phone, laptop).map { it.reloads })
        assertEquals(listOf("device-laptop"), phone.peers.map { it.endpointId })
        assertEquals(listOf("device-phone"), laptop.peers.map { it.endpointId })
        assertEquals("the caller hangs up when it has read everything", listOf("device-phone", "device-laptop"), line.closedBy)
    }

    @Test
    fun anAnswerDoesNotWaitForeverForTheCallerToHangUp() = runTest {
        val line = PeerConnections("device-phone", "device-laptop", callerHangsUp = false)
        phone.dialed = line.calling
        val call = async { phone.connector.sync(IrohSyncTestEndpoint(), phone.context, laptop.asPeer()) }

        laptop.connector.answer(line.answering, laptop.context)
        call.await()

        assertEquals(listOf("device-laptop"), line.closedBy)
        assertEquals(5_000L, currentTime)
    }

    @Test
    fun anotherDeviceBehindTheTicketGetsNothing() = runTest {
        val line = PeerConnections("device-phone", "device-stranger")
        phone.dialed = line.calling

        val refused = runCatching {
            phone.connector.sync(IrohSyncTestEndpoint(), phone.context, laptop.asPeer())
        }

        assertTrue(refused.exceptionOrNull() is IllegalArgumentException)
        assertEquals(listOf("device-phone"), line.closedBy)
        assertTrue("no stream was opened", runCatching { line.answering.acceptBi() }.isFailure)
    }

    @Test
    fun aSavedTicketOfAnotherDeviceIsNotCalled() = runTest {
        val refused = runCatching {
            phone.connector.sync(
                IrohSyncTestEndpoint(), phone.context, laptop.asPeer().copy(endpointTicket = "ticket-device-stranger"),
            )
        }

        assertTrue(refused.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun aJoiningDeviceReceivesTheRoomWithoutStoringIt() = runTest {
        laptop.edit()

        val copy = phone.receiveCopyFrom(laptop)

        assertEquals(listOf("device-laptop"), copy.events.map { it.deviceId })
        assertEquals("the room opens later, with the copy", 0, phone.reloads)
        assertEquals("the join tells the peer how to call back", listOf("device-phone"), laptop.peers.map { it.endpointId })
    }

    private suspend fun Node.receiveCopyFrom(peer: Node): IrohEventLogDelta = coroutineScope {
        val line = PeerConnections(id, peer.id)
        dialed = line.calling
        val answer = async { peer.connector.answer(line.answering, peer.context) }
        connector.receiveCopy(IrohSyncTestEndpoint(), context, "ticket-${peer.id}").also { answer.await() }
    }

    /** A device whose endpoint id is its device id. */
    private inner class Node(val id: String) : IrohReplicationStore by unusedStore() {
        val context = IrohServiceContext(Room, RoomKey, id, null)
        val engine = EventLogSyncEngine(id, ::coreCall, json)
        val peers = mutableListOf<IrohPeerEntity>()
        var reloads = 0
        lateinit var dialed: Connection
        val connector = RoomLogConnector(
            transport = IrohEndpointTransport(),
            ticketIdentity = { it.removePrefix("ticket-") },
            store = this,
            localTicket = { "ticket-$id" },
            coreCall = ::coreCall,
            reloadWorkspace = { reloads += 1 },
            dial = { _, _ -> dialed },
        )

        fun edit() {
            engine.recordLocalAction(buildJsonObject { put("type", "pref.autoStart"); put("enabled", true) }, Now)
        }

        fun asPeer() = IrohPeerEntity(Room, id, "ticket-$id", id, null, Now)

        override suspend fun peers(roomId: String): List<IrohPeerEntity> = peers.toList()

        override suspend fun upsertPeer(peer: IrohPeerEntity) {
            peers.removeAll { it.endpointId == peer.endpointId }
            peers += peer
        }

        override suspend fun roomLogHello(roomId: String, keyEpoch: Long): IrohEventLogHello =
            engine.buildIrohHello(roomId, keyEpoch)

        override suspend fun roomLogDelta(
            roomId: String,
            remote: IrohEventLogHello,
            keyEpoch: Long,
        ): IrohEventLogDelta = engine.buildIrohDelta(roomId, remote, keyEpoch)

        override suspend fun applyRoomLogDelta(
            roomId: String,
            delta: IrohEventLogDelta,
            onStored: suspend () -> Unit,
        ) {
            engine.applyIrohDelta(delta, Now)
            onStored()
        }
    }

    private fun coreCall(operation: String, input: String): String = core.dispatch(operation, input).toString()

    private companion object {
        const val Now = 1_766_728_800_000L
        val RoomKey = ByteArray(32) { 7 }
        val Room = IrohProtocolV1.roomId(RoomKey)
    }
}
