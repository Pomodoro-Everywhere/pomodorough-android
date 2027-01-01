package me.egigoka.pomodorough.data.iroh

import computer.iroh.Connection
import computer.iroh.Endpoint
import computer.iroh.IrohException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeout
import me.egigoka.pomodorough.crash.CrashReporter

internal sealed interface IrohIncomingRpcEvent {
    data class Unavailable(val failure: IrohRouteFailure?) : IrohIncomingRpcEvent
}

internal class IrohIncomingRpcHandler(
    private val sessions: IrohEndpointSessionSource,
    private val transport: IrohEndpointTransport,
    private val onEvent: suspend (IrohIncomingRpcEvent) -> Unit,
    private val answerPeer: suspend (Connection, IrohServiceContext) -> Unit,
) {
    private val inboundSessions = Semaphore(8)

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
                            require(accepting.alpn().contentEquals(IrohV3Alpn)) { "Wrong ALPN" }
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

    internal suspend fun handleIncoming(connection: Connection, owner: Long) {
        try {
            val session = sessions.session()
            val context = session?.context
            if (owner != sessions.generation() || context == null ||
                !connection.alpn().contentEquals(IrohV3Alpn)
            ) return transport.closeConnection(connection, "wrong protocol")
            answerPeer(connection, context)
        } catch (error: CancellationException) {
            throw error
        } catch (error: IOException) {
            // expected-silent: the peer disconnected mid-stream;
            // the connection is closed without a crash report.
            transport.closeConnection(connection, "connection ended")
        } catch (error: IllegalArgumentException) {
            // expected-silent: the peer sent a malformed message or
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
}
