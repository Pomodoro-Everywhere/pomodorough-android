package me.egigoka.pomodorough.data.iroh

import computer.iroh.BiStream
import computer.iroh.Connection
import computer.iroh.Endpoint
import computer.iroh.IrohException
import computer.iroh.RecvStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.data.iroh.protocol.IrohRetargetCapability
import me.egigoka.pomodorough.data.local.IrohPeerEntity

internal data class IrohIncomingRpcDependencies(
    val inventory: suspend (String, String?, Int) -> Pair<List<IrohInventoryEntry>, String?>,
    val operations: suspend (String, List<IrohInventoryReference>) -> List<IrohOperationRecord>,
    val inventoryFiltered: (suspend (String, String?, Int, Boolean) -> Pair<List<IrohInventoryEntry>, String?>)? = null,
    val peers: (suspend (String) -> List<IrohPeerEntity>)? = null,
)

internal sealed interface IrohIncomingRpcEvent {
    data class Unavailable(val failure: IrohRouteFailure?) : IrohIncomingRpcEvent
}

internal class IrohIncomingRpcHandler(
    private val sessions: IrohEndpointSessionSource,
    private val authentication: IrohPeerAuthentication,
    private val transport: IrohEndpointTransport,
    private val dependencies: IrohIncomingRpcDependencies,
    private val onEvent: suspend (IrohIncomingRpcEvent) -> Unit,
    private val answerPeer: (suspend (Connection, IrohServiceContext) -> Unit)? = null,
) {
    private val alpn = if (answerPeer == null) IrohProtocolV1.Alpn else IrohV3Alpn
    private val inboundSessions = Semaphore(8)
    internal var exchangeIncomingPeer: (suspend (Connection, IrohServiceContext, IrohHello, Long) -> Unit)? = null

    suspend fun acceptLoop(endpoint: Endpoint, owner: Long) = supervisorScope {
        while (currentCoroutineContext().isActive && owner == sessions.generation() &&
            !endpoint.isClosed()
        ) {
            val incoming = try {
                endpoint.acceptNext()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // expected-silent: listener socket closed or failed; loop ends via Unavailable event, not a crash.
                onEvent(IrohIncomingRpcEvent.Unavailable(IrohRouteFailure.PEER_ACCEPT_STOPPED))
                return@supervisorScope
            } ?: return@supervisorScope
            launch {
                if (!inboundSessions.tryAcquire()) {
                    runCatching { incoming.ignore() }
                    incoming.close()
                    return@launch
                }
                try {
                    val connection = withTimeout(10_000L) {
                        val accepting = incoming.accept()
                        try {
                            require(accepting.alpn().contentEquals(alpn)) { "Wrong ALPN" }
                            accepting.connect()
                        } finally {
                            accepting.close()
                        }
                    }
                    handleIncoming(connection, owner)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: IOException) {
                    // expected-silent: inbound handshake from an untrusted peer failed
                    // (network drop/reset); the half-open inbound is ignored and closed.
                    runCatching { incoming.ignore() }
                } catch (error: IllegalArgumentException) {
                    // expected-silent: inbound handshake carried the wrong ALPN or a
                    // malformed frame; the half-open inbound is ignored and closed.
                    runCatching { incoming.ignore() }
                } catch (error: Exception) {
                    CrashReporter.report(error)
                    runCatching { incoming.ignore() }
                } finally {
                    incoming.close()
                    inboundSessions.release()
                }
            }
        }
    }

    suspend fun serveAuthenticatedRequests(
        connection: Connection,
        context: IrohServiceContext,
        owner: Long,
        includeTaskPlans: Boolean = true,
        idleTimeoutMs: Long = DefaultServingTimeoutMs,
        keepWaiting: () -> Boolean = { false },
    ) {
        var waitedMs = 0L
        while (currentCoroutineContext().isActive && owner == sessions.generation()) {
            val stream = withTimeoutOrNull(idleTimeoutMs) { connection.acceptBi() }
            if (stream == null) {
                waitedMs += idleTimeoutMs
                if (!keepWaiting() || waitedMs >= DefaultServingTimeoutMs) return
                continue
            }
            waitedMs = 0L
            handleAuthenticatedRequest(stream, context, includeTaskPlans)
        }
    }

    internal suspend fun handleIncoming(connection: Connection, owner: Long) {
        try {
            val session = sessions.session()
            val context = session?.context
            if (owner != sessions.generation() || context == null ||
                !connection.alpn().contentEquals(alpn)
            ) return transport.closeConnection(connection, "wrong protocol")
            if (answerPeer != null) return answerPeer.invoke(connection, context)
            val peerHello = authentication.authenticateIncoming(connection, context) ?: return
            val exchange = exchangeIncomingPeer
            if (exchange != null) {
                exchange(connection, context, peerHello, owner)
            } else {
                serveAuthenticatedRequests(
                    connection,
                    context,
                    owner,
                    includeTaskPlans = IrohRetargetCapability.supportsTaskPlans(peerHello),
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: IOException) {
            // expected-silent: authenticated peer disconnected mid-stream;
            // the connection is closed without a crash report.
            transport.closeConnection(connection, "connection ended")
        } catch (error: IllegalArgumentException) {
            // expected-silent: authenticated peer sent a malformed request or
            // violated the room/protocol invariant; the connection is closed.
            transport.closeConnection(connection, "connection ended")
        } catch (error: SecurityException) {
            // expected-silent: the peer is not a member of this room, or signed with another key.
            transport.closeConnection(connection, "connection ended")
        } catch (error: RoomLogUnavailableException) {
            // expected-silent: the room was left or switched while the peer called.
            transport.closeConnection(connection, "connection ended")
        } catch (error: IrohException) {
            // expected-silent: the peer or the network dropped the connection mid-exchange.
            transport.closeConnection(connection, "connection ended")
        } catch (error: Exception) {
            CrashReporter.report(error)
            transport.closeConnection(connection, "connection ended")
        } finally {
            connection.close()
        }
    }

    private suspend fun handleAuthenticatedRequest(
        stream: BiStream,
        context: IrohServiceContext,
        includeTaskPlans: Boolean,
    ) {
        val recv = stream.recv()
        val send = stream.send()
        try {
            val message = readAuthenticatedRequest(recv, context) ?: return
            transport.writeMessage(response(message, context, includeTaskPlans), send, context.roomSecret)
        } finally {
            send.close()
            recv.close()
            stream.close()
        }
    }

    internal suspend fun readAuthenticatedRequest(
        recv: RecvStream,
        context: IrohServiceContext,
    ): IrohRpcMessage? = try {
        transport.readMessage(recv, context.roomSecret)
    } catch (error: CancellationException) {
        throw error
    } catch (error: IOException) {
        // expected-silent: untrusted peer sent a truncated frame or dropped the
        // stream; the request is skipped without responding.
        null
    } catch (error: IllegalArgumentException) {
        // expected-silent: untrusted peer sent an undecryptable or malformed
        // frame; the request is skipped without responding.
        null
    } catch (error: Exception) {
        CrashReporter.report(error)
        null
    }

    internal suspend fun response(
        message: IrohRpcMessage,
        context: IrohServiceContext,
        includeTaskPlans: Boolean = true,
    ): IrohRpcMessage = try {
        when (message) {
            is IrohRpcMessage.Inventory -> inventoryResponse(message, context, includeTaskPlans)
            is IrohRpcMessage.Operations -> operationsResponse(message, context, includeTaskPlans)
            is IrohRpcMessage.Peers -> peersResponse(message, context)
            else -> throw IllegalArgumentException("Request kind is unavailable after hello")
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        // expected-silent: peer request mapping failure replies as protocol error, not a crash.
        errorResponse(message, context, error)
    }

    private suspend fun inventoryResponse(
        message: IrohRpcMessage.Inventory,
        context: IrohServiceContext,
        includeTaskPlans: Boolean,
    ): IrohRpcMessage.InventoryResult {
        require(message.value.roomId == context.roomId) { "Wrong room" }
        val filtered = dependencies.inventoryFiltered
        val inventory = if (filtered != null) {
            filtered(context.roomId, message.value.after, message.value.limit, includeTaskPlans)
        } else {
            val raw = dependencies.inventory(context.roomId, message.value.after, message.value.limit)
            if (includeTaskPlans) raw else raw.first.filter { it.domain != IrohDomain.taskPlan } to raw.second
        }
        return IrohRpcMessage.InventoryResult(IrohInventoryResult(
            IrohProtocolV1.Version,
            context.roomId,
            message.requestId,
            "inventoryResult",
            inventory.first,
            inventory.second,
        ))
    }

    private suspend fun operationsResponse(
        message: IrohRpcMessage.Operations,
        context: IrohServiceContext,
        includeTaskPlans: Boolean,
    ): IrohRpcMessage.OperationsResult {
        require(message.value.roomId == context.roomId) { "Wrong room" }
        if (!includeTaskPlans && message.value.refs.any { it.domain == IrohDomain.taskPlan }) {
            throw NoSuchElementException("Iroh operation was not found")
        }
        return IrohRpcMessage.OperationsResult(IrohOperationsResult(
            IrohProtocolV1.Version,
            context.roomId,
            message.requestId,
            dependencies.operations(context.roomId, message.value.refs),
        ))
    }

    private suspend fun peersResponse(
        message: IrohRpcMessage.Peers,
        context: IrohServiceContext,
    ): IrohRpcMessage.PeersResult {
        require(message.value.roomId == context.roomId) { "Wrong room" }
        val peers = dependencies.peers?.invoke(context.roomId).orEmpty()
            .mapNotNull(::toPeerInfo)
            .take(IrohProtocolV1.MaxPeers)
        return IrohRpcMessage.PeersResult(IrohPeersResult(
            protocolVersion = IrohProtocolV1.Version,
            roomId = context.roomId,
            requestId = message.requestId,
            kind = "peersResult",
            peers = peers,
        ))
    }

    private fun toPeerInfo(peer: IrohPeerEntity): IrohPeerInfo? {
        val deviceId = peer.deviceId?.takeIf(IrohProtocolV1::isIdentifier) ?: return null
        if (peer.endpointId.isEmpty() || peer.endpointTicket.isEmpty()) return null
        if (peer.endpointTicket.encodeToByteArray().size > IrohProtocolV1.MaxEndpointTicketBytes) return null
        if (!IrohProtocolV1.isDisplayName(peer.displayName)) return null
        return IrohPeerInfo(peer.endpointId, peer.endpointTicket, deviceId, peer.displayName)
    }

    private fun errorResponse(
        message: IrohRpcMessage,
        context: IrohServiceContext,
        error: Exception,
    ) = IrohRpcMessage.Error(IrohErrorResponse(
        protocolVersion = IrohProtocolV1.Version,
        roomId = context.roomId,
        requestId = message.requestId,
        kind = "error",
        code = when {
            error is NoSuchElementException -> "not_found"
            error.message == "Wrong room" -> "wrong_room"
            else -> "invalid_request"
        },
        message = error.message?.take(1_024) ?: "Invalid request",
        retryable = false,
    ))

    companion object {
        const val DefaultServingTimeoutMs = 60_000L
        const val DrainIdleTimeoutMs = 2_000L
    }
}
