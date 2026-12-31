package me.egigoka.pomodorough.data.iroh

import kotlinx.coroutines.withTimeout
import me.egigoka.pomodorough.data.IrohEventLogDelta
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot

internal class IrohRoomJoinTransport(
    private val sessions: IrohEndpointSessionSource,
    private val connector: RoomLogConnector,
    private val activateRoom: suspend (String, IrohEventLogDelta) -> LocalWorkspaceSnapshot,
    private val onProjection: suspend () -> Unit,
) {
    suspend fun join(invite: IrohRoomInvite): LocalWorkspaceSnapshot {
        val session = sessions.session()
            ?: throw IllegalStateException("Iroh endpoint is not running")
        val context = session.context.takeIf { it.roomId == invite.roomId }
            ?: throw IllegalStateException("Iroh endpoint is running for another room")
        return withTimeout(45_000L) {
            val copy = connector.receiveCopy(session.endpoint, context, invite.endpointTicket)
            activateRoom(invite.roomId, copy).also { onProjection() }
        }
    }
}
