package me.egigoka.pomodorough.data.iroh

/**
 * R55-AV06: why the last route action or endpoint step failed. The network state carries this
 * reason, never display text; the network screen maps it to a string resource. Crash reports
 * get the exception itself, so these values never reach Sentry.
 */
enum class IrohRouteFailure {
    ROUTE_CHANGE,
    ROOM_CREATE,
    ROOM_JOIN,
    OUTDATED_INVITE,
    ROOM_LEAVE,
    INVITE_REFRESH,
    SAVED_OPERATIONS_RECOVERY,
    ENDPOINT_START,
    ENDPOINT_TICKET,
    PEER_SYNC,
    SAVED_PEERS_READ,
    PEER_ACCEPT_STOPPED,
}
