package me.egigoka.pomodorough.data.iroh.protocol

import kotlinx.serialization.Serializable
import me.egigoka.pomodorough.data.iroh.IrohIdentityRecoveryKind
import me.egigoka.pomodorough.data.iroh.IrohRouteFailure

enum class ReplicationMode { OFFLINE, IROH, CENTRALIZED }

enum class IrohConnectionStatus {
    STOPPED,
    STARTING,
    LISTENING,
    SYNCING,
    WAITING_FOR_PEERS,
    UNAVAILABLE,
}

data class IrohNetworkState(
    val mode: ReplicationMode = ReplicationMode.CENTRALIZED,
    val status: IrohConnectionStatus = IrohConnectionStatus.STOPPED,
    val roomId: String? = null,
    val roomName: String? = null,
    val invite: String? = null,
    val peerCount: Int = 0,
    val endpointMark: String? = null,
    val failure: IrohRouteFailure? = null,
    val transitioning: Boolean = false,
    val identityRecovery: IrohIdentityRecoveryKind? = null,
    val recoveryAttemptFailed: Boolean = false,
)

object IrohProtocolV2 {
    const val InvitePrefix = "pomodorough3."
    const val OutdatedInvitePrefix = "pomodorough1."
    const val InviteVersion = 3
    const val MaxEndpointTicketBytes = 16 * 1_024
    const val MaxPeers = 64

    fun roomId(roomSecret: ByteArray): String = EndpointIdentity.roomId(roomSecret)

    fun isIdentifier(value: String): Boolean = EndpointIdentity.isIdentifier(value)

    fun isRoomId(value: String): Boolean = EndpointIdentity.isRoomId(value)

    fun isDisplayName(value: String?): Boolean = EndpointIdentity.isDisplayName(value)
}

typealias IrohProtocolV1 = IrohProtocolV2

@Serializable
data class IrohPeerInfo(
    val endpointId: String,
    val endpointTicket: String,
    val deviceId: String,
    val displayName: String? = null,
)
