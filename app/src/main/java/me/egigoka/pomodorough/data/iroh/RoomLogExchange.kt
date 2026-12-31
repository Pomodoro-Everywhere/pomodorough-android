package me.egigoka.pomodorough.data.iroh

import computer.iroh.BiStream
import computer.iroh.RecvStream
import computer.iroh.SendStream
import java.nio.ByteBuffer
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.egigoka.pomodorough.data.CoreJsonCaller
import me.egigoka.pomodorough.data.IrohEventLogDelta
import me.egigoka.pomodorough.data.IrohEventLogHello
import me.egigoka.pomodorough.data.iroh.protocol.strictJson

private const val FrameHeaderBytes = 36

/** The event log one v3 exchange reads and changes. */
internal interface RoomLogPort {
    suspend fun hello(roomId: String, keyEpoch: Long): IrohEventLogHello
    suspend fun delta(remote: IrohEventLogHello, keyEpoch: Long): IrohEventLogDelta
    suspend fun apply(delta: IrohEventLogDelta)
}

/**
 * One v3 sync with one authenticated peer, over one stream: each side says hello and gets back
 * what it misses. The initiator closes last, when the responder has stored its delta.
 */
internal class RoomLogExchange(
    membership: IrohRoomMembershipState,
    private val roomSecret: ByteArray,
    private val peerId: String,
    private val log: RoomLogPort,
    private val routes: RoomPeerRoutes,
    private val coreCall: CoreJsonCaller,
) {
    private val membership = membership.admitting(peerId)
    private val roomId = membership.roomId
    private val keyEpoch = membership.keyEpoch

    suspend fun asInitiator(stream: BiStream) = exchange(stream) { send, recv ->
        sendHello(send)
        applyDelta(recv)
        val answer = answerHello(recv)
        sendDelta(send, answer)
        send.finish()
        awaitPeerFinish(recv)
    }

    suspend fun asResponder(stream: BiStream) = exchange(stream) { send, recv ->
        val answer = answerHello(recv)
        sendDelta(send, answer)
        sendHello(send)
        applyDelta(recv)
        send.finish()
    }

    private suspend fun awaitPeerFinish(recv: RecvStream) {
        do {
            val rest = recv.read(16u)
        } while (rest.isNotEmpty())
    }

    private suspend fun exchange(stream: BiStream, steps: suspend (SendStream, RecvStream) -> Unit) {
        val send = stream.send()
        val recv = stream.recv()
        try {
            withTimeout(TimeoutMs) { steps(send, recv) }
        } finally {
            send.close()
            recv.close()
            stream.close()
        }
    }

    private suspend fun sendHello(send: SendStream) {
        val hello = wireJson.encodeToJsonElement(IrohEventLogHello.serializer(), log.hello(roomId, keyEpoch))
        writeFrame(send, JsonObject(routes.helloFields() + hello.jsonObject))
    }

    private suspend fun sendDelta(send: SendStream, delta: IrohEventLogDelta) =
        writeFrame(send, wireJson.encodeToJsonElement(IrohEventLogDelta.serializer(), delta).jsonObject)

    private suspend fun answerHello(recv: RecvStream): IrohEventLogDelta {
        val frame = readFrame(recv, "event_log_hello")
        val hello = wireJson.decodeFromJsonElement(IrohEventLogHello.serializer(), frame)
        parsePeerRoutes(frame)?.let { routes.save(peerId, it) }
        return log.delta(hello, keyEpoch)
    }

    private suspend fun applyDelta(recv: RecvStream) {
        val frame = readFrame(recv, "event_log_delta")
        log.apply(wireJson.decodeFromJsonElement(IrohEventLogDelta.serializer(), frame))
    }

    private suspend fun writeFrame(send: SendStream, message: JsonObject) =
        send.writeAll(IrohV3Codec.encodeEpochFrame(keyEpoch, roomSecret, message.toString().encodeToByteArray()))

    private suspend fun readFrame(recv: RecvStream, type: String): JsonObject {
        val header = recv.readExact(FrameHeaderBytes.toUInt())
        val bodyBytes = ByteBuffer.wrap(header).int
        require(bodyBytes in 1..MAX_V3_FRAME_BYTES) { "Invalid v3 frame length" }
        val body = IrohV3Codec.decodeEpochFrame(header + recv.readExact(bodyBytes.toUInt()), keyEpoch, roomSecret)
        val message = wireJson.parseToJsonElement(strictJson(body)) as? JsonObject
        requireNotNull(message) { "Room message is not an object" }
        require(message["type"] == JsonPrimitive(type)) { "Unexpected room message" }
        require(message["roomId"] == JsonPrimitive(roomId)) { "Wrong room" }
        val peerKeyEpoch = requireNotNull(keyEpochOf(message)) { "Room message has an invalid key epoch" }
        if (!authorizeIrohPeer(membership, peerId, peerKeyEpoch, coreCall)) {
            throw SecurityException("Peer is not authorized for this room")
        }
        return message
    }

    private fun keyEpochOf(message: JsonObject): Long? = (message["keyEpoch"] as? JsonPrimitive)
        ?.takeUnless(JsonPrimitive::isString)
        ?.content?.toLongOrNull()
        ?.takeIf { it in 1L..MAX_SAFE_INTEGER }

    companion object {
        const val TimeoutMs = 30_000L
    }
}

private val wireJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

/** Whoever holds the room's key is a member. Core still refuses a peer the room revoked. */
private fun IrohRoomMembershipState.admitting(peerId: String): IrohRoomMembershipState =
    if (peerId in activePeerIds) this else copy(activePeerIds = activePeerIds + peerId)

internal fun authorizeIrohPeer(
    membership: IrohRoomMembershipState,
    peerId: String,
    peerKeyEpoch: Long,
    coreCall: CoreJsonCaller,
): Boolean {
    val request = buildJsonObject {
        put("state", wireJson.encodeToJsonElement(IrohRoomMembershipState.serializer(), membership))
        put("peerId", peerId)
        put("peerKeyEpoch", peerKeyEpoch)
    }
    val answer = wireJson.parseToJsonElement(coreCall("iroh.authorizePeer.v1", request.toString())).jsonObject
    return answer["authorized"]?.jsonPrimitive?.booleanOrNull == true
}
