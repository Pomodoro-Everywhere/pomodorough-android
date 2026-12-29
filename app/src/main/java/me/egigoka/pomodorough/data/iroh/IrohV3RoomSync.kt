package me.egigoka.pomodorough.data.iroh

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.egigoka.pomodorough.data.CoreJsonCaller
import me.egigoka.pomodorough.data.EventLogSyncEngine
import me.egigoka.pomodorough.data.IrohEventLogDelta
import me.egigoka.pomodorough.data.IrohEventLogHello

const val IROH_V3_ALPN = "me.egigoka.pomodorough/sync/3"
const val IROH_V3_INVITE_PREFIX = "pomodorough3."
private const val IROH_V3_FRAME_MAC_PREFIX = "pomodorough-iroh-frame-v3\u0000"
private const val MAX_V3_FRAME_BYTES = 16 * 1024 * 1024
private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L

@Serializable
data class IrohInviteV3(
    val v: Int = 3,
    val roomId: String,
    val keyEpoch: Long = 1L,
    val roomSecret: String,
    val endpointTicket: String,
    val roomName: String? = null,
)

@Serializable
data class IrohRoomKeyRotation(
    val type: String = "room_key_rotate",
    val roomId: String,
    val fromKeyEpoch: Long,
    val toKeyEpoch: Long,
    val newRoomSecret: String,
    val revokedPeerIds: List<String>,
    val rotatedByDeviceId: String,
    val rotatedAtMs: Long,
)

@Serializable
data class IrohRoomMembershipState(
    val roomId: String,
    val keyEpoch: Long = 1L,
    val activePeerIds: List<String> = emptyList(),
    val revokedPeerIds: List<String> = emptyList(),
)

data class IrohRoomState(
    val membership: IrohRoomMembershipState,
    val roomSecret: String,
)

data class PlannedIrohRotation(
    val rotation: IrohRoomKeyRotation,
    val retainedPeerIds: List<String>,
)

@OptIn(ExperimentalSerializationApi::class)
object IrohV3Codec {
    private val inviteJson = Json {
        ignoreUnknownKeys = false
        encodeDefaults = true
        explicitNulls = false
    }

    fun encodeSecret(secret: ByteArray): String {
        require(secret.size == 32) { "Room secret must be 32 bytes." }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(secret)
    }

    fun decodeSecret(encoded: String): ByteArray {
        val decoded = Base64.getUrlDecoder().decode(encoded)
        require(decoded.size == 32) { "Room secret must decode to 32 bytes." }
        return decoded
    }

    fun encodeInviteV3(invite: IrohInviteV3): String {
        require(invite.v == 3 && invite.keyEpoch in 1L..MAX_SAFE_INTEGER) { "Invalid invite v3." }
        decodeSecret(invite.roomSecret)
        val normalized = invite.copy(roomName = invite.roomName?.takeIf { it.isNotEmpty() })
        val raw = inviteJson.encodeToString(normalized).toByteArray(Charsets.UTF_8)
        return IROH_V3_INVITE_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
    }

    fun decodeInviteV3(encoded: String): IrohInviteV3 {
        require(encoded.startsWith(IROH_V3_INVITE_PREFIX)) { "Not a pomodorough3 invite." }
        val payload = Base64.getUrlDecoder().decode(encoded.removePrefix(IROH_V3_INVITE_PREFIX))
        val invite = inviteJson.decodeFromString<IrohInviteV3>(payload.toString(Charsets.UTF_8))
        require(invite.v == 3 && invite.keyEpoch in 1L..MAX_SAFE_INTEGER) { "Invalid invite v3 metadata." }
        decodeSecret(invite.roomSecret)
        return invite
    }

    fun encodeEpochFrame(keyEpoch: Long, secret: ByteArray, body: ByteArray): ByteArray {
        require(keyEpoch in 1L..MAX_SAFE_INTEGER) { "Invalid keyEpoch." }
        require(secret.size == 32) { "Room secret must be 32 bytes." }
        require(body.isNotEmpty() && body.size <= MAX_V3_FRAME_BYTES) { "Invalid v3 frame body size." }
        val mac = computeEpochMac(keyEpoch, secret, body)
        val buffer = ByteBuffer.allocate(4 + 32 + body.size)
        buffer.putInt(body.size)
        buffer.put(mac)
        buffer.put(body)
        return buffer.array()
    }

    fun decodeEpochFrame(frame: ByteArray, keyEpoch: Long, secret: ByteArray): ByteArray {
        require(keyEpoch in 1L..MAX_SAFE_INTEGER) { "Invalid keyEpoch." }
        require(secret.size == 32) { "Room secret must be 32 bytes." }
        require(frame.size >= 36) { "Truncated v3 frame." }
        val buffer = ByteBuffer.wrap(frame)
        val bodyLen = buffer.int
        require(bodyLen > 0 && bodyLen <= MAX_V3_FRAME_BYTES && frame.size == 36 + bodyLen) {
            "Malformed v3 frame length."
        }
        val receivedMac = ByteArray(32)
        buffer.get(receivedMac)
        val body = ByteArray(bodyLen)
        buffer.get(body)
        val expectedMac = computeEpochMac(keyEpoch, secret, body)
        if (!MessageDigest.isEqual(receivedMac, expectedMac)) {
            throw SecurityException("Invalid v3 frame MAC.")
        }
        return body
    }

    private fun computeEpochMac(keyEpoch: Long, secret: ByteArray, body: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret, "HmacSHA256"))
        mac.update(IROH_V3_FRAME_MAC_PREFIX.toByteArray(Charsets.UTF_8))
        mac.update(ByteBuffer.allocate(8).putLong(keyEpoch).array())
        mac.update(body)
        return mac.doFinal()
    }
}

class IrohV3RoomSession(
    var room: IrohRoomState,
    val engine: EventLogSyncEngine,
    private val coreCall: CoreJsonCaller,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun currentSecret(): ByteArray = IrohV3Codec.decodeSecret(room.roomSecret)

    fun authorizePeer(peerId: String, keyEpoch: Long): Boolean {
        val req = buildJsonObject {
            put("state", json.encodeToJsonElement(IrohRoomMembershipState.serializer(), room.membership))
            put("peerId", peerId)
            put("peerKeyEpoch", keyEpoch)
        }
        val out = json.parseToJsonElement(coreCall("iroh.authorizePeer.v1", req.toString())).jsonObject
        return out["authorized"]?.jsonPrimitive?.booleanOrNull == true
    }

    fun buildHello(): IrohEventLogHello =
        engine.buildIrohHello(room.membership.roomId, keyEpoch = room.membership.keyEpoch)

    fun buildDelta(peerId: String, remoteHello: IrohEventLogHello): IrohEventLogDelta {
        require(remoteHello.type == "event_log_hello") { "Unexpected frame type ${remoteHello.type}." }
        require(remoteHello.roomId == room.membership.roomId) { "Mismatched hello roomId." }
        val epoch = remoteHello.keyEpoch ?: 0L
        if (!authorizePeer(peerId, epoch)) {
            throw SecurityException("Peer $peerId is not authorized for keyEpoch $epoch.")
        }
        return engine.buildIrohDelta(room.membership.roomId, remoteHello, keyEpoch = room.membership.keyEpoch)
    }

    fun applyDelta(peerId: String, delta: IrohEventLogDelta, nowMs: Long) {
        require(delta.type == "event_log_delta") { "Unexpected frame type ${delta.type}." }
        require(delta.roomId == room.membership.roomId) { "Mismatched delta roomId." }
        val epoch = delta.keyEpoch ?: 0L
        if (!authorizePeer(peerId, epoch)) {
            throw SecurityException("Peer $peerId is not authorized for keyEpoch $epoch.")
        }
        engine.applyIrohDelta(delta, nowMs)
    }

    fun planRotation(removePeerId: String, nowMs: Long): PlannedIrohRotation {
        val freshSecret = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val req = buildJsonObject {
            put("state", json.encodeToJsonElement(IrohRoomMembershipState.serializer(), room.membership))
            put("removePeerId", removePeerId)
            put("newRoomSecret", IrohV3Codec.encodeSecret(freshSecret))
            put("rotatedByDeviceId", engine.deviceId)
            put("rotatedAtMs", nowMs)
        }
        val out = json.parseToJsonElement(coreCall("iroh.planRotation.v1", req.toString())).jsonObject
        val rotation = json.decodeFromJsonElement(IrohRoomKeyRotation.serializer(), out["rotation"]!!)
        val retained = out["retainedPeerIds"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
        return PlannedIrohRotation(rotation, retained)
    }

    fun applyRotation(rotation: IrohRoomKeyRotation, localPeerId: String): Boolean {
        val req = buildJsonObject {
            put("state", json.encodeToJsonElement(IrohRoomMembershipState.serializer(), room.membership))
            put("localPeerId", localPeerId)
            put("rotation", json.encodeToJsonElement(IrohRoomKeyRotation.serializer(), rotation))
        }
        val out = json.parseToJsonElement(coreCall("iroh.applyRotation.v1", req.toString())).jsonObject
        val nextMembership = json.decodeFromJsonElement(IrohRoomMembershipState.serializer(), out["state"]!!)
        val nextSecret = out["newRoomSecret"]?.jsonPrimitive?.contentOrNull ?: room.roomSecret
        IrohV3Codec.decodeSecret(nextSecret)
        room = IrohRoomState(membership = nextMembership, roomSecret = nextSecret)
        return out["localRevoked"]?.jsonPrimitive?.booleanOrNull != true
    }
}
