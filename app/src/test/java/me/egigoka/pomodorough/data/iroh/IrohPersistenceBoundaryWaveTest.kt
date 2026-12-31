package me.egigoka.pomodorough.data.iroh

import kotlinx.coroutines.test.runTest
import me.egigoka.pomodorough.data.local.IrohPeerEntity
import me.egigoka.pomodorough.data.local.IrohRoomEntity
import me.egigoka.pomodorough.data.local.IrohRoomTransactionsDao
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IrohPersistencePositiveUnitTest {
    @Test
    fun joinedPeerRetainsInviteCredentialsWithoutInventingIdentityMetadata() {
        val harness = RegistryPersistenceHarness()

        val peer = harness.persistence.joinedRoomPeer(invite(), EndpointId)

        assertEquals(RoomId, peer.roomId)
        assertEquals(EndpointId, peer.endpointId)
        assertEquals("ticket-value", peer.endpointTicket)
        assertNull(peer.deviceId)
        assertNull(peer.displayName)
        assertNull(peer.lastSeenAtMs)
    }
}

class IrohPersistenceNegativeUnitTest {
    @Test
    fun peerValidationFailsBeforeBoundedPersistence() = runTest {
        val harness = RegistryPersistenceHarness()
        val valid = peer()
        val invalid = listOf(
            valid.copy(endpointTicket = "x".repeat(IrohProtocolV1.MaxEndpointTicketBytes + 1)),
            valid.copy(displayName = ""),
        )

        invalid.forEach { candidate ->
            assertSuspendThrows<IllegalArgumentException> {
                harness.persistence.upsertPeer(candidate)
            }
        }

        assertTrue(harness.upsertedPeers.isEmpty())
    }

    @Test
    fun joinedPeerRejectsInvalidEndpointIdentity() {
        val harness = RegistryPersistenceHarness()

        val error = assertThrows(IllegalArgumentException::class.java) {
            harness.persistence.joinedRoomPeer(invite(), "bad")
        }

        assertEquals("Endpoint ID is invalid", error.message)
    }
}

class IrohPersistencePositiveIntegrationTest {
    @Test
    fun joinedRoomTransactionsPersistRoomBeforePeerAndBoundExistingPeers() = runTest {
        val harness = RegistryPersistenceHarness()
        val room = room()
        val peer = peer()

        harness.persistence.prepareJoinedRoom(room, peer)
        harness.persistence.prepareExistingJoinedRoom(room.copy(activated = true), peer)

        assertEquals(
            listOf("insertRoom", "upsertPeer", "updateRoom", "listPeers", "peerCount", "upsertPeer"),
            harness.calls,
        )
        assertEquals(listOf(peer, peer), harness.upsertedPeers)
    }

    @Test
    fun existingPeerCanRefreshWhenAddressBookIsAtCapacity() = runTest {
        val harness = RegistryPersistenceHarness()
        val peer = peer()
        harness.peers += peer
        harness.reportedPeerCount = IrohProtocolV1.MaxPeers

        harness.persistence.upsertPeer(peer.copy(displayName = "Current device"))

        assertEquals(1, harness.upsertedPeers.size)
        assertEquals("Current device", harness.upsertedPeers.single().displayName)
    }
}

class IrohPersistenceNegativeIntegrationTest {
    @Test
    fun fullAddressBookRejectsNewPeerWithoutPartialWrite() = runTest {
        val harness = RegistryPersistenceHarness()
        harness.reportedPeerCount = IrohProtocolV1.MaxPeers

        val error = assertSuspendThrows<IllegalStateException> {
            harness.persistence.upsertPeer(peer())
        }

        assertEquals("Iroh room address book contains 64 peers", error.message)
        assertTrue(harness.upsertedPeers.isEmpty())
    }
}

private class RegistryPersistenceHarness : IrohRoomTransactionsDao {
    val calls = mutableListOf<String>()
    val peers = mutableListOf<IrohPeerEntity>()
    val upsertedPeers = mutableListOf<IrohPeerEntity>()
    var reportedPeerCount = 0
    val persistence = IrohPeerRegistryPersistence(this)

    override suspend fun irohRooms(): List<IrohRoomEntity> = emptyList()
    override suspend fun irohRoomsCapped(limit: Int): List<IrohRoomEntity> = emptyList()
    override suspend fun irohRoomCount(): Int = 0
    override suspend fun irohRoom(roomId: String): IrohRoomEntity? = null
    override suspend fun preferredIrohRoom(): IrohRoomEntity? = null
    override suspend fun insertIrohRoom(room: IrohRoomEntity) { calls += "insertRoom" }
    override suspend fun updateIrohRoom(room: IrohRoomEntity) { calls += "updateRoom" }
    override suspend fun deleteIrohRoom(roomId: String) { calls += "deleteRoom" }

    override suspend fun deleteAllIrohRooms() { calls += "deleteAllRooms" }

    override suspend fun irohRoomsWithoutGenesis(): List<IrohRoomEntity> { calls += "roomsWithoutGenesis"; return emptyList() }
    override suspend fun irohPeers(roomId: String): List<IrohPeerEntity> {
        calls += "listPeers"
        return peers.toList()
    }
    override suspend fun irohPeersCapped(roomId: String, limit: Int): List<IrohPeerEntity> {
        calls += "listPeers"
        return peers.take(limit)
    }
    override suspend fun irohPeerCount(roomId: String): Int {
        calls += "peerCount"
        return reportedPeerCount
    }
    override suspend fun upsertIrohPeer(peer: IrohPeerEntity) {
        calls += "upsertPeer"
        upsertedPeers += peer
    }
    override suspend fun deleteAllIrohPeers() { calls += "deleteAllPeers" }
}

private fun invite() = IrohRoomInvite(RoomId, "Room", "ticket-value", RoomSecret.copyOf())
private fun peer() = IrohPeerEntity(RoomId, EndpointId, "ticket-value", DeviceId, null, null)
private fun room() = IrohRoomEntity(RoomId, "Room", byteArrayOf(1), "return", "state", 1L)

private suspend inline fun <reified T : Throwable> assertSuspendThrows(
    crossinline block: suspend () -> Unit,
): T = try {
    block()
    throw AssertionError("Expected ${T::class.java.name}")
} catch (error: Throwable) {
    if (error is T) error else throw AssertionError(
        "Expected ${T::class.java.name}, got ${error::class.java.name}",
        error,
    )
}

private val RoomSecret = ByteArray(32) { it.toByte() }
private val RoomId = IrohProtocolV1.roomId(RoomSecret)
private const val EndpointId = "endpoint-valid01"
private const val DeviceId = "device-valid01"
