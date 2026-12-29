package me.egigoka.pomodorough.data.iroh

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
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

@Serializable
data class IrohInviteV3(
    val version: Int = 3,
    val roomId: String,
    val keyEpoch: Long = 1L,
    val secretBase64: String,
    val ticket: String,
    val roomName: String = "",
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
    val secretBase64: String,
)

object IrohV3Codec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encodeInviteV3(invite: IrohInviteV3): String {
        val raw = json.encodeToString(invite).toByteArray(Charsets.UTF_8)
        return IROH_V3_INVITE_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
    }

    fun decodeInviteV3(encoded: String): IrohInviteV3 {
        require(encoded.startsWith(IROH_V3_INVITE_PREFIX)) { "Not a pomodorough3 invite." }
        val payload = Base64.getUrlDecoder().decode(encoded.removePrefix(IROH_V3_INVITE_PREFIX))
        val invite = json.decodeFromString<IrohInviteV3>(payload.toString(Charsets.UTF_8))
        require(invite.version == 3 && invite.keyEpoch >= 1L) { "Invalid invite v3 metadata." }
        return invite
    }

    fun encodeEpochFrame(keyEpoch: Long, secret: ByteArray, body: ByteArray): ByteArray {
        require(keyEpoch >= 1L) { "Invalid keyEpoch." }
        require(body.size <= MAX_V3_FRAME_BYTES) { "Frame body exceeds 16 MiB." }
        val mac = computeEpochMac(keyEpoch, secret, body)
        val buffer = ByteBuffer.allocate(4 + 8 + 32 + body.size)
        buffer.putInt(body.size)
        buffer.putLong(keyEpoch)
        buffer.put(mac)
        buffer.put(body)
        return buffer.array()
    }

    fun decodeEpochFrame(frame: ByteArray, secretForEpoch: (Long) -> ByteArray?): Pair<Long, ByteArray> {
        require(frame.size >= 44) { "Truncated v3 frame." }
        val buffer = ByteBuffer.wrap(frame)
        val bodyLen = buffer.int
        val keyEpoch = buffer.long
        require(bodyLen >= 0 && bodyLen <= MAX_V3_FRAME_BYTES && frame.size == 44 + bodyLen) {
            "Malformed v3 frame length."
        }
        val receivedMac = ByteArray(32)
        buffer.get(receivedMac)
        val body = ByteArray(bodyLen)
        buffer.get(body)
        val secret = secretForEpoch(keyEpoch) ?: throw SecurityException("Unknown keyEpoch $keyEpoch.")
        val expectedMac = computeEpochMac(keyEpoch, secret, body)
        if (!MessageDigest.isEqual(receivedMac, expectedMac)) {
            throw SecurityException("Invalid v3 frame MAC.")
        }
        return keyEpoch to body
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

    fun currentSecret(): ByteArray = Base64.getDecoder().decode(room.secretBase64)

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

    fun buildDelta(remoteHello: IrohEventLogHello): IrohEventLogDelta =
        engine.buildIrohDelta(room.membership.roomId, remoteHello, keyEpoch = room.membership.keyEpoch)

    fun applyDelta(peerId: String, delta: IrohEventLogDelta, nowMs: Long) {
        val epoch = delta.keyEpoch ?: 0L
        if (!authorizePeer(peerId, epoch)) {
            throw SecurityException("Peer $peerId is not authorized for keyEpoch $epoch.")
        }
        engine.applyIrohDelta(delta, nowMs)
    }

    fun planRotation(removePeerId: String, nowMs: Long): IrohRoomKeyRotation {
        val freshSecret = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val newSecretB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(freshSecret)
        val req = buildJsonObject {
            put("state", json.encodeToJsonElement(IrohRoomMembershipState.serializer(), room.membership))
            put("removePeerId", removePeerId)
            put("newRoomSecret", newSecretB64)
            put("rotatedByDeviceId", engine.deviceId)
            put("rotatedAtMs", nowMs)
        }
        val out = json.parseToJsonElement(coreCall("iroh.planRotation.v1", req.toString())).jsonObject
        return json.decodeFromJsonElement(IrohRoomKeyRotation.serializer(), out["rotation"]!!)
    }

    fun applyRotation(rotation: IrohRoomKeyRotation, localPeerId: String): Boolean {
        val req = buildJsonObject {
            put("state", json.encodeToJsonElement(IrohRoomMembershipState.serializer(), room.membership))
            put("localPeerId", localPeerId)
            put("rotation", json.encodeToJsonElement(IrohRoomKeyRotation.serializer(), rotation))
        }
        val out = json.parseToJsonElement(coreCall("iroh.applyRotation.v1", req.toString())).jsonObject
        val nextMembership = json.decodeFromJsonElement(IrohRoomMembershipState.serializer(), out["state"]!!)
        val nextSecret = out["newRoomSecret"]?.jsonPrimitive?.contentOrNull ?: room.secretBase64
        room = IrohRoomState(membership = nextMembership, secretBase64 = nextSecret)
        return out["localRevoked"]?.jsonPrimitive?.booleanOrNull != true
    }
}
