package me.egigoka.pomodorough.data.iroh

import computer.iroh.BiStream
import computer.iroh.Connection
import computer.iroh.EndpointId
import computer.iroh.NoHandle
import computer.iroh.RecvStream
import computer.iroh.SendStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import me.egigoka.pomodorough.data.AutoStartOperation
import me.egigoka.pomodorough.data.iroh.protocol.IrohMessageCodec
import me.egigoka.pomodorough.data.iroh.protocol.IrohOperationRecord
import me.egigoka.pomodorough.data.iroh.protocol.IrohRetargetCapability
import me.egigoka.pomodorough.data.local.IrohPeerEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IrohBidirectionalAndPeerGossipTest {
    private val roomSecret = ByteArray(32) { (it + 7).toByte() }
    private val roomId = IrohProtocolV1.roomId(roomSecret)

    @Test
    fun peersRpcCodecRoundTripsAndValidatesBounds() {
        val requestId = IrohProtocolV1.requestId(1_800_000_000_000L)
        val req = IrohRpcMessage.Peers(IrohPeersRequest(IrohProtocolV1.Version, roomId, requestId, "peers"))
        assertEquals(req, IrohMessageCodec.decode(IrohMessageCodec.encode(req)))

        val peerWithName = IrohPeerInfo("ep-1", "ticket-1", "device-peer0001", "Linux")
        val peerWithoutName = IrohPeerInfo("ep-2", "ticket-2", "device-peer0002", null)
        val res = IrohRpcMessage.PeersResult(
            IrohPeersResult(IrohProtocolV1.Version, roomId, requestId, "peersResult", listOf(peerWithName, peerWithoutName)),
        )
        val encoded = IrohMessageCodec.encode(res)
        assertFalse(encoded.decodeToString().contains("\"displayName\":null"))
        assertEquals(res, IrohMessageCodec.decode(encoded))

        val tooMany = (1..65).map { IrohPeerInfo("ep-$it", "ticket-$it", "device-$it", null) }
        val overLimit = IrohMessageCodec.encode(
            IrohRpcMessage.PeersResult(IrohPeersResult(IrohProtocolV1.Version, roomId, requestId, "peersResult", tooMany)),
        )
        assertThrows(IllegalArgumentException::class.java) { IrohMessageCodec.decode(overLimit) }

        val unknownKey = """{"protocolVersion":2,"roomId":"$roomId","requestId":"$requestId","kind":"peers","extra":1}"""
        assertThrows(IllegalArgumentException::class.java) { IrohMessageCodec.decode(unknownKey.encodeToByteArray()) }

        val explicitNullName = """{"protocolVersion":2,"roomId":"$roomId","requestId":"$requestId","kind":"peersResult","peers":[{"endpointId":"ep-1","endpointTicket":"t1","deviceId":"device-1","displayName":null}]}"""
        assertThrows(IllegalArgumentException::class.java) { IrohMessageCodec.decode(explicitNullName.encodeToByteArray()) }

        val emptyEndpoint = """{"protocolVersion":2,"roomId":"$roomId","requestId":"$requestId","kind":"peersResult","peers":[{"endpointId":"","endpointTicket":"t1","deviceId":"device-1"}]}"""
        assertThrows(IllegalArgumentException::class.java) { IrohMessageCodec.decode(emptyEndpoint.encodeToByteArray()) }

        val nonArrayPeers = """{"protocolVersion":2,"roomId":"$roomId","requestId":"$requestId","kind":"peersResult","peers":{}}"""
        assertThrows(SerializationException::class.java) { IrohMessageCodec.decode(nonArrayPeers.encodeToByteArray()) }
    }

    @Test
    fun incomingHandlerServesPeersBoundedAndRejectsWrongRoom() = runTest {
        val stored = (1..70).map { i ->
            IrohPeerEntity(roomId, "ep-$i", "ticket-$i", "device-$i", "Peer $i", 1_000L + i)
        } + IrohPeerEntity(roomId, "ep-unauth", "ticket-unauth", null, null, null)
        val harness = PeerNodeHarness(
            roomId = roomId,
            roomSecret = roomSecret,
            endpointId = "ep-local",
            deviceId = "device-local",
            initialPeers = stored,
        )
        val reqId = IrohProtocolV1.requestId(1_800_000_000_100L)
        val reply = harness.incoming.response(
            IrohRpcMessage.Peers(IrohPeersRequest(IrohProtocolV1.Version, roomId, reqId, "peers")),
            harness.context,
        ) as IrohRpcMessage.PeersResult
        assertEquals(IrohProtocolV1.MaxPeers, reply.value.peers.size)
        assertTrue(reply.value.peers.none { it.endpointId == "ep-unauth" })

        val otherRoom = IrohProtocolV1.roomId(ByteArray(32) { 99 })
        val wrong = harness.incoming.response(
            IrohRpcMessage.Peers(IrohPeersRequest(IrohProtocolV1.Version, otherRoom, reqId, "peers")),
            harness.context,
        ) as IrohRpcMessage.Error
        assertEquals("wrong_room", wrong.value.code)
    }

    @Test
    fun inboundConnectionPullsRecordsFromInitiatorConcurrentlyAndUpdatesProjection() = runTest {
        val windowsRecord = autoStartRecord("device-windows", "op-win-1", enabled = true, wallMs = 1_800_000_001_000L)
        val androidRecord = autoStartRecord("device-android", "op-and-1", enabled = false, wallMs = 1_800_000_000_500L)

        val android = PeerNodeHarness(
            roomId = roomId,
            roomSecret = roomSecret,
            endpointId = "ep-android",
            deviceId = "device-android",
            initialRecords = listOf(androidRecord),
        )
        val windows = PeerNodeHarness(
            roomId = roomId,
            roomSecret = roomSecret,
            endpointId = "ep-windows",
            deviceId = "device-windows",
            initialRecords = listOf(windowsRecord),
            advertisedCapabilities = IrohRetargetCapability.advertised(),
        )

        val (windowsConn, androidConn) = createConnectionPair(
            clientEndpointId = "ep-windows",
            serverEndpointId = "ep-android",
        )
        val serverJob = launch { android.incoming.handleIncoming(androidConn, 1L) }
        val peerHello = windows.authentication.performHello(windowsConn, windows.context)
        windows.sync.pullWhileServing(
            connection = windowsConn,
            context = windows.context,
            owner = 1L,
            includeTaskPlans = IrohRetargetCapability.supportsTaskPlans(peerHello),
            supportsPeerGossip = IrohRetargetCapability.supportsPeerGossip(peerHello),
            drainAfterPull = true,
        )
        windowsConn.close(0, "sync complete".encodeToByteArray())
        serverJob.join()

        assertTrue("Android must pull Windows's record on inbound connection", android.records.containsKey("op-win-1"))
        assertTrue("Windows must pull Android's record on outbound connection", windows.records.containsKey("op-and-1"))
        assertEquals(1, android.projectionNotifications)
        assertEquals(1, windows.projectionNotifications)
    }

    @Test
    fun peerGossipIsGatedByCapabilityAndPreservesFresherLastSeenAndSkipsSelfAndMismatchedTicket() = runTest {
        val existingFresh = IrohPeerEntity(roomId, "ep-linux", "ticket-ep-linux-old", "device-linux", "Linux", 55_000L)
        val gossipedLinux = IrohPeerEntity(roomId, "ep-linux", "ticket-ep-linux", "device-linux", "Linux", 10_000L)
        val gossipedMac = IrohPeerEntity(roomId, "ep-mac", "ticket-ep-mac", "device-mac", "Mac", 20_000L)
        val gossipedSelf = IrohPeerEntity(roomId, "ep-android", "ticket-ep-android", "device-android", "Android", 30_000L)
        val gossipedSpoof = IrohPeerEntity(roomId, "ep-spoof", "ticket-ep-other", "device-spoof", "Spoof", 40_000L)

        // 1. Legacy peer WITHOUT peer-gossip-v1 must NEVER receive a `peers` RPC.
        val androidLegacy = PeerNodeHarness(
            roomId = roomId,
            roomSecret = roomSecret,
            endpointId = "ep-android",
            deviceId = "device-android",
            initialPeers = listOf(existingFresh),
        )
        val legacyPeer = PeerNodeHarness(
            roomId = roomId,
            roomSecret = roomSecret,
            endpointId = "ep-legacy",
            deviceId = "device-legacy",
            initialPeers = listOf(gossipedMac),
            advertisedCapabilities = listOf(IrohRetargetCapability.RetargetV1, IrohRetargetCapability.TaskPlansV1),
        )
        runExchange(initiator = legacyPeer, responder = androidLegacy)
        assertEquals(0, legacyPeer.peersRequestsServed)
        assertFalse(androidLegacy.peersByEndpoint.containsKey("ep-mac"))

        // 2. Modern peer WITH peer-gossip-v1 exchanges peers on BOTH inbound and outbound.
        val androidModern = PeerNodeHarness(
            roomId = roomId,
            roomSecret = roomSecret,
            endpointId = "ep-android",
            deviceId = "device-android",
            initialPeers = listOf(existingFresh),
        )
        val modernPeer = PeerNodeHarness(
            roomId = roomId,
            roomSecret = roomSecret,
            endpointId = "ep-windows",
            deviceId = "device-windows",
            initialPeers = listOf(gossipedLinux, gossipedMac, gossipedSelf, gossipedSpoof),
            advertisedCapabilities = IrohRetargetCapability.advertised(),
        )
        runExchange(initiator = modernPeer, responder = androidModern)

        assertEquals(1, modernPeer.peersRequestsServed)
        assertEquals(1, androidModern.peersRequestsServed)
        assertTrue("Unknown valid gossiped peer is stored", androidModern.peersByEndpoint.containsKey("ep-mac"))
        assertNull("Gossiped unknown peer starts with unknown lastSeenAt", androidModern.peersByEndpoint["ep-mac"]?.lastSeenAtMs)
        assertEquals(
            "Existing fresher peer must not lose lastSeenAtMs",
            55_000L,
            androidModern.peersByEndpoint["ep-linux"]?.lastSeenAtMs,
        )
        assertFalse("Local self endpoint ID must be skipped", androidModern.peersByEndpoint.containsKey("ep-android"))
        assertFalse("Mismatched ticket must be skipped", androidModern.peersByEndpoint.containsKey("ep-spoof"))
    }

    private suspend fun runExchange(initiator: PeerNodeHarness, responder: PeerNodeHarness) = kotlinx.coroutines.coroutineScope {
        val (clientConn, serverConn) = createConnectionPair(
            clientEndpointId = initiator.endpointId,
            serverEndpointId = responder.endpointId,
        )
        val serverJob = launch { responder.incoming.handleIncoming(serverConn, 1L) }
        val peerHello = initiator.authentication.performHello(clientConn, initiator.context)
        initiator.sync.pullWhileServing(
            connection = clientConn,
            context = initiator.context,
            owner = 1L,
            includeTaskPlans = IrohRetargetCapability.supportsTaskPlans(peerHello),
            supportsPeerGossip = IrohRetargetCapability.supportsPeerGossip(peerHello),
            drainAfterPull = true,
        )
        clientConn.close(0, "sync complete".encodeToByteArray())
        serverJob.join()
    }

    private fun autoStartRecord(deviceId: String, id: String, enabled: Boolean, wallMs: Long): IrohOperationRecord =
        IrohOperationRecord.autoStart(
            deviceId,
            AutoStartOperation(
                id = id,
                deviceId = deviceId,
                enabled = enabled,
                occurredAt = java.time.Instant.ofEpochMilli(wallMs).toString(),
                hlcWallMs = wallMs,
                hlcCounter = 0L,
            ),
        )
}

private class PeerNodeHarness(
    val roomId: String,
    roomSecret: ByteArray,
    val endpointId: String,
    val deviceId: String,
    initialRecords: List<IrohOperationRecord> = emptyList(),
    initialPeers: List<IrohPeerEntity> = emptyList(),
    private val advertisedCapabilities: List<String> = IrohRetargetCapability.advertised(),
) : IrohEndpointSessionSource {
    val records = linkedMapOf<String, IrohOperationRecord>().apply {
        initialRecords.forEach { put(it.id, it) }
    }
    val peersByEndpoint = linkedMapOf<String, IrohPeerEntity>().apply {
        initialPeers.forEach { put(it.endpointId, it) }
    }
    var peersRequestsServed = 0
    var projectionNotifications = 0

    private val endpoint = IrohSyncTestEndpoint()
    val context = IrohServiceContext(roomId, roomSecret.copyOf(), deviceId, null)
    private val ticket = "ticket-$endpointId"
    private val transport = IrohEndpointTransport()
    private val ticketIdentity = IrohEndpointTicketIdentity { value ->
        require(value.startsWith("ticket-")) { "Bad ticket" }
        value.removePrefix("ticket-")
    }
    private val authorization = IrohPeerAuthorization(advertisedCapabilities, ticketIdentity)
    val authentication = IrohPeerAuthentication(
        transport = transport,
        authorization = authorization,
        endpointTicket = { ticket },
        rememberPeer = { peersByEndpoint[it.endpointId] = it },
    )
    val incoming = IrohIncomingRpcHandler(
        sessions = this,
        authentication = authentication,
        transport = transport,
        dependencies = IrohIncomingRpcDependencies(
            inventory = { _, _, _ ->
                records.values.map { IrohInventoryEntry(it.domain, it.id, it.digest()) }
                    .sortedWith(compareBy(IrohMessageCodec.referenceComparator) { it.reference }) to null
            },
            operations = { _, refs ->
                refs.map { ref -> checkNotNull(records[ref.id]) { "Missing ${ref.id}" } }
            },
            peers = { _ ->
                peersRequestsServed += 1
                peersByEndpoint.values.toList()
            },
        ),
        onEvent = {},
    )
    val sync = IrohPeerSynchronization(
        sessions = this,
        transport = transport,
        authentication = authentication,
        incomingRpc = incoming,
        dependencies = IrohPeerSyncDependencies(
            peers = { _ -> peersByEndpoint.values.toList() },
            snapshot = { IrohNetworkState(mode = ReplicationMode.IROH, roomId = roomId) },
            hasGenesis = { true },
            missingReferences = { _, entries ->
                entries.filter { it.id !in records }.map(IrohInventoryEntry::reference)
            },
            insertRemoteRecords = { _, incomingRecords ->
                incomingRecords.forEach { records[it.id] = it }
            },
            refreshProjection = {
                IrohRoomProjection(
                    me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot(
                        me.egigoka.pomodorough.data.local.LocalStateEntity(deviceId = deviceId, settingsJson = "{}"),
                    ),
                    records.size,
                )
            },
            onProjection = { projectionNotifications += 1 },
            upsertPeer = { peersByEndpoint[it.endpointId] = it },
        ),
        onEvent = {},
        random = Random(1),
        ticketIdentity = ticketIdentity,
    )

    init {
        incoming.exchangeIncomingPeer = sync::exchangeIncoming
    }

    override fun session() = IrohEndpointSession(endpoint, context, ticket, 1L)

    override fun generation() = 1L
}

private fun createConnectionPair(
    clientEndpointId: String,
    serverEndpointId: String,
): Pair<InMemoryConnection, InMemoryConnection> {
    val clientToServer = Channel<BiStream>(Channel.UNLIMITED)
    val serverToClient = Channel<BiStream>(Channel.UNLIMITED)
    val client = InMemoryConnection(remoteEndpointId = serverEndpointId, outgoing = clientToServer, incoming = serverToClient)
    val server = InMemoryConnection(remoteEndpointId = clientEndpointId, outgoing = serverToClient, incoming = clientToServer)
    return client to server
}

private class InMemoryConnection(
    private val remoteEndpointId: String,
    private val outgoing: Channel<BiStream>,
    private val incoming: Channel<BiStream>,
) : Connection(NoHandle) {
    override fun alpn(): ByteArray = IrohProtocolV1.Alpn.copyOf()

    override fun remoteId(): EndpointId = object : EndpointId(NoHandle) {
        override fun toString() = remoteEndpointId
        override fun close() = Unit
    }

    override suspend fun openBi(): BiStream {
        val c2s = Channel<ByteArray>(Channel.UNLIMITED)
        val s2c = Channel<ByteArray>(Channel.UNLIMITED)
        val remoteStream = InMemoryBiStream(InMemorySendStream(s2c), InMemoryRecvStream(c2s))
        val localStream = InMemoryBiStream(InMemorySendStream(c2s), InMemoryRecvStream(s2c))
        if (outgoing.trySend(remoteStream).isFailure) throw IOException("Connection closed")
        return localStream
    }

    override suspend fun acceptBi(): BiStream {
        val next = incoming.receiveCatching().getOrNull() ?: throw IOException("Connection closed")
        return next
    }

    override fun close(errorCode: Long, reason: ByteArray) {
        outgoing.close()
        incoming.close()
    }

    override fun close() {
        outgoing.close()
        incoming.close()
    }
}

private class InMemoryBiStream(
    private val sendStream: SendStream,
    private val recvStream: RecvStream,
) : BiStream(NoHandle) {
    override fun send(): SendStream = sendStream
    override fun recv(): RecvStream = recvStream
    override fun close() = Unit
}

private class InMemorySendStream(private val channel: Channel<ByteArray>) : SendStream(NoHandle) {
    private val buffer = ByteArrayOutputStream()
    override suspend fun writeAll(buf: ByteArray) {
        buffer.write(buf)
    }

    override suspend fun finish() {
        channel.send(buffer.toByteArray())
        channel.close()
    }

    override fun close() {
        channel.close()
    }
}

private class InMemoryRecvStream(private val channel: Channel<ByteArray>) : RecvStream(NoHandle) {
    private var bytes: ByteArray? = null
    private var offset = 0

    private suspend fun ensureLoaded(): ByteArray {
        bytes?.let { return it }
        val loaded = channel.receiveCatching().getOrNull() ?: throw IOException("EOF")
        bytes = loaded
        return loaded
    }

    override suspend fun readExact(size: UInt): ByteArray {
        val data = ensureLoaded()
        val count = size.toInt()
        if (offset + count > data.size) throw IOException("Unexpected EOF")
        val slice = data.copyOfRange(offset, offset + count)
        offset += count
        return slice
    }

    override suspend fun read(sizeLimit: UInt): ByteArray {
        val data = ensureLoaded()
        if (offset >= data.size) return ByteArray(0)
        val count = minOf(sizeLimit.toInt(), data.size - offset)
        val slice = data.copyOfRange(offset, offset + count)
        offset += count
        return slice
    }

    override fun close() = Unit
}
