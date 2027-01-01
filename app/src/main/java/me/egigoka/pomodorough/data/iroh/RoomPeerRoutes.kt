package me.egigoka.pomodorough.data.iroh

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import me.egigoka.pomodorough.data.iroh.protocol.IrohPeerInfo
import me.egigoka.pomodorough.data.local.IrohPeerEntity

private const val MaxEndpointIdBytes = 128

/** The routes a peer sent in its hello: its own, and those of the peers it knows. */
internal data class PeerRoutes(
    val endpointTicket: String,
    val deviceId: String,
    val displayName: String?,
    val peers: List<IrohPeerInfo>,
)

/** The address book of one room, as it travels in a v3 hello next to the log's clocks. */
internal class RoomPeerRoutes(
    private val context: IrohServiceContext,
    private val localTicket: String,
    private val ticketIdentity: IrohEndpointTicketIdentity,
    private val peers: suspend (roomId: String) -> List<IrohPeerEntity>,
    private val upsert: suspend (IrohPeerEntity) -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    /** What this device's hello says about routes. */
    suspend fun helloFields(): JsonObject {
        val known = peers(context.roomId).mapNotNull(::sharedPeer).take(IrohProtocolV1.MaxPeers)
        return buildJsonObject {
            put("endpointTicket", localTicket)
            context.displayName?.takeIf(IrohProtocolV1::isDisplayName)?.let { put("displayName", it) }
            putJsonArray("peers") { known.forEach { add(peerJson(it)) } }
        }
    }

    /** Keeps the routes of an authenticated and authorized peer. */
    suspend fun save(peerId: String, routes: PeerRoutes) {
        require(ticketIdentity.endpointId(routes.endpointTicket) == peerId) {
            "Peer ticket does not match authenticated endpoint"
        }
        upsert(
            IrohPeerEntity(
                roomId = context.roomId,
                endpointId = peerId,
                endpointTicket = routes.endpointTicket,
                deviceId = routes.deviceId,
                displayName = routes.displayName,
                lastSeenAtMs = nowMs(),
            ),
        )
        saveHeardOf(routes.peers)
    }

    /** Peers another device told us about. A route this device saw itself wins over hearsay. */
    private suspend fun saveHeardOf(heardOf: List<IrohPeerInfo>) {
        val known = peers(context.roomId).associateBy(IrohPeerEntity::endpointId)
        val localId = ticketIdentity.endpointId(localTicket)
        val (knownNews, unknown) = heardOf.distinctBy(IrohPeerInfo::endpointId)
            .filter { it.endpointId != localId && namesItsEndpoint(it) && isNews(it, known[it.endpointId]) }
            .partition { it.endpointId in known }
        val free = (IrohProtocolV1.MaxPeers - known.size).coerceAtLeast(0)
        for (peer in knownNews + unknown.take(free)) {
            upsert(
                IrohPeerEntity(
                    roomId = context.roomId,
                    endpointId = peer.endpointId,
                    endpointTicket = peer.endpointTicket,
                    deviceId = peer.deviceId,
                    displayName = peer.displayName,
                    lastSeenAtMs = null,
                ),
            )
        }
    }

    // expected-silent: a ticket this build cannot read is a route it cannot use.
    private fun namesItsEndpoint(peer: IrohPeerInfo): Boolean =
        runCatching { ticketIdentity.endpointId(peer.endpointTicket) }.getOrNull() == peer.endpointId

    private fun isNews(peer: IrohPeerInfo, saved: IrohPeerEntity?): Boolean =
        saved == null || saved.lastSeenAtMs == null && saved.endpointTicket != peer.endpointTicket

    /** Null for a saved peer whose route would make the whole hello invalid. */
    private fun sharedPeer(peer: IrohPeerEntity): IrohPeerInfo? {
        val deviceId = peer.deviceId?.takeIf(IrohProtocolV1::isIdentifier) ?: return null
        if (!isText(peer.endpointId, MaxEndpointIdBytes)) return null
        if (!isText(peer.endpointTicket, IrohProtocolV1.MaxEndpointTicketBytes)) return null
        val displayName = peer.displayName?.takeIf(IrohProtocolV1::isDisplayName)
        return IrohPeerInfo(peer.endpointId, peer.endpointTicket, deviceId, displayName)
    }

    private fun peerJson(peer: IrohPeerInfo) = buildJsonObject {
        put("endpointId", peer.endpointId)
        put("endpointTicket", peer.endpointTicket)
        put("deviceId", peer.deviceId)
        peer.displayName?.let { put("displayName", it) }
    }
}

/** The checked route fields of a hello, or null if the peer sent no route. */
internal fun parsePeerRoutes(hello: JsonObject): PeerRoutes? {
    if ("endpointTicket" !in hello) return null
    val peers = hello["peers"] ?: JsonArray(emptyList())
    require(peers is JsonArray && peers.size <= IrohProtocolV1.MaxPeers) { "Peer hello has an invalid peer list" }
    return PeerRoutes(
        endpointTicket = routeTicket(hello),
        deviceId = routeDevice(hello),
        displayName = routeName(hello),
        peers = peers.map(::parseKnownPeer),
    )
}

private fun parseKnownPeer(peer: JsonElement): IrohPeerInfo {
    require(peer is JsonObject) { "Peer hello has an invalid peer" }
    val endpointId = requireNotNull(text(peer, "endpointId")?.takeIf { isText(it, MaxEndpointIdBytes) }) {
        "Peer hello has an invalid peer"
    }
    return IrohPeerInfo(endpointId, routeTicket(peer), routeDevice(peer), routeName(peer))
}

private fun routeTicket(entry: JsonObject): String =
    requireNotNull(text(entry, "endpointTicket")?.takeIf { isText(it, IrohProtocolV1.MaxEndpointTicketBytes) }) {
        "Peer hello has an invalid route"
    }

private fun routeDevice(entry: JsonObject): String =
    requireNotNull(text(entry, "deviceId")?.takeIf(IrohProtocolV1::isIdentifier)) { "Peer hello has an invalid route" }

/** A name is only a label, so a bad one is dropped and the route stays. */
private fun routeName(entry: JsonObject): String? = text(entry, "displayName")?.takeIf(IrohProtocolV1::isDisplayName)

private fun text(entry: JsonObject, field: String): String? =
    (entry[field] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content

private fun isText(value: String, maxBytes: Int): Boolean = value.encodeToByteArray().size in 1..maxBytes
