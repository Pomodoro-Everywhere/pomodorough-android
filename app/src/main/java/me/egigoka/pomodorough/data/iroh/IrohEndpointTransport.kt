package me.egigoka.pomodorough.data.iroh

import computer.iroh.Connection
import computer.iroh.Endpoint
import computer.iroh.EndpointTicket

internal fun interface IrohEndpointTicketIdentity {
    fun endpointId(ticket: String): String
}

internal class IrohEndpointTransport {
    fun endpointIdForTicket(value: String): String {
        var result: String? = null
        withParsedTicketBlocking(value) { result = it }
        return checkNotNull(result)
    }

    suspend fun <T> withParsedTicket(
        value: String,
        block: suspend (endpointId: String, ticket: EndpointTicket) -> T,
    ): T {
        require(value.encodeToByteArray().size <= IrohProtocolV1.MaxEndpointTicketBytes)
        val ticket = EndpointTicket.fromString(value)
        return try {
            val endpointId = ticket.endpointAddr().use { it.id().use(Any::toString) }
            block(endpointId, ticket)
        } finally {
            ticket.close()
        }
    }

    /** Calls the endpoint behind [ticket]. The caller checks who answered. */
    suspend fun dial(endpoint: Endpoint, ticket: String): Connection = withParsedTicket(ticket) { _, parsed ->
        parsed.endpointAddr().use { address -> endpoint.connect(address, IrohV3Alpn) }
    }

    fun closeConnection(connection: Connection, reason: String) {
        runCatching { connection.close(0, reason.encodeToByteArray()) }
        connection.close()
    }

    private fun withParsedTicketBlocking(value: String, block: (String) -> Unit) {
        require(value.encodeToByteArray().size <= IrohProtocolV1.MaxEndpointTicketBytes)
        EndpointTicket.fromString(value).use { ticket ->
            block(ticket.endpointAddr().use { it.id().use(Any::toString) })
        }
    }
}
