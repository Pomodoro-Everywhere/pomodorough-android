package me.egigoka.pomodorough.data.iroh

import computer.iroh.Connection
import computer.iroh.Endpoint
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import me.egigoka.pomodorough.data.CoreJsonCaller
import me.egigoka.pomodorough.data.EventLogSyncEngine
import me.egigoka.pomodorough.data.IrohEventLogDelta
import me.egigoka.pomodorough.data.IrohEventLogHello
import me.egigoka.pomodorough.data.local.IrohPeerEntity

internal val IrohV3Alpn: ByteArray = IROH_V3_ALPN.encodeToByteArray()

private const val AcceptTimeoutMs = 10_000L
private const val PeerCloseTimeoutMs = 5_000L

/** Runs room exchanges over real connections: it calls peers and answers their calls. */
internal class RoomLogConnector(
    private val transport: IrohEndpointTransport,
    private val ticketIdentity: IrohEndpointTicketIdentity,
    private val store: IrohReplicationStore,
    private val localTicket: () -> String?,
    private val coreCall: CoreJsonCaller,
    private val reloadWorkspace: suspend () -> Unit,
    private val dial: suspend (Endpoint, String) -> Connection = transport::dial,
) {
    /** Syncs the open room with a known peer. */
    suspend fun sync(endpoint: Endpoint, context: IrohServiceContext, peer: IrohPeerEntity) {
        require(ticketIdentity.endpointId(peer.endpointTicket) == peer.endpointId) {
            "Saved endpoint ticket identity changed"
        }
        call(endpoint, context, peer.endpointTicket, OpenRoom(context.roomId))
    }

    /** What the peer behind [ticket] has of a room that is not open here yet. */
    suspend fun receiveCopy(endpoint: Endpoint, context: IrohServiceContext, ticket: String): IrohEventLogDelta {
        val copy = RoomCopy(context, coreCall)
        call(endpoint, context, ticket, copy)
        return checkNotNull(copy.received) { "The peer sent no copy of the room." }
    }

    /** Answers a peer that called this device about the open room. */
    suspend fun answer(connection: Connection, context: IrohServiceContext) {
        val peerId = connection.remoteId().use(Any::toString)
        try {
            val stream = withTimeout(AcceptTimeoutMs) { connection.acceptBi() }
            exchange(context, peerId, OpenRoom(context.roomId)).asResponder(stream)
            // Closing now could cut off the last bytes: the peer closes when it has read them.
            withTimeoutOrNull(PeerCloseTimeoutMs) { connection.closed() }
        } finally {
            transport.closeConnection(connection, "done")
        }
    }

    private suspend fun call(endpoint: Endpoint, context: IrohServiceContext, ticket: String, log: RoomLogPort) {
        val expectedId = ticketIdentity.endpointId(ticket)
        val connection = dial(endpoint, ticket)
        try {
            require(connection.remoteId().use(Any::toString) == expectedId) {
                "Connected endpoint does not match its ticket"
            }
            exchange(context, expectedId, log).asInitiator(connection.openBi())
        } finally {
            transport.closeConnection(connection, "done")
        }
    }

    private fun exchange(context: IrohServiceContext, peerId: String, log: RoomLogPort): RoomLogExchange {
        val ownTicket = checkNotNull(localTicket()) { "Iroh endpoint is not running" }
        return RoomLogExchange(
            membership = IrohRoomMembershipState(context.roomId),
            roomSecret = context.roomSecret,
            peerId = peerId,
            log = log,
            routes = RoomPeerRoutes(context, ownTicket, ticketIdentity, store::peers, store::upsertPeer),
            coreCall = coreCall,
        )
    }

    private inner class OpenRoom(private val roomId: String) : RoomLogPort {
        override suspend fun hello(roomId: String, keyEpoch: Long): IrohEventLogHello =
            store.roomLogHello(roomId, keyEpoch)

        override suspend fun delta(remote: IrohEventLogHello, keyEpoch: Long): IrohEventLogDelta =
            store.roomLogDelta(roomId, remote, keyEpoch)

        override suspend fun apply(delta: IrohEventLogDelta) =
            store.applyRoomLogDelta(roomId, delta, reloadWorkspace)
    }
}

/** A device without the room yet: it has nothing to give and keeps what it gets. */
private class RoomCopy(private val context: IrohServiceContext, coreCall: CoreJsonCaller) : RoomLogPort {
    private val empty = EventLogSyncEngine(context.deviceId, coreCall)
    var received: IrohEventLogDelta? = null
        private set

    override suspend fun hello(roomId: String, keyEpoch: Long): IrohEventLogHello =
        empty.buildIrohHello(roomId, keyEpoch)

    override suspend fun delta(remote: IrohEventLogHello, keyEpoch: Long): IrohEventLogDelta =
        empty.buildIrohDelta(context.roomId, remote, keyEpoch)

    override suspend fun apply(delta: IrohEventLogDelta) {
        received = delta
    }
}
