package me.egigoka.pomodorough.data.iroh.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject

class OutdatedIrohInviteException(message: String) : IllegalArgumentException(message)

@Serializable
private data class InvitePayload(
    val v: Int,
    val roomId: String,
    val keyEpoch: Long,
    val roomName: String? = null,
    val endpointTicket: String,
    val roomSecret: String,
)

data class IrohRoomInvite(
    val roomId: String,
    val roomName: String?,
    val endpointTicket: String,
    val roomSecret: ByteArray,
) {
    init {
        require(IrohProtocolV1.isRoomId(roomId)) { "Room ID is malformed" }
        require(IrohProtocolV1.roomId(roomSecret) == roomId) {
            "Room ID does not match room secret"
        }
        require(IrohProtocolV1.isDisplayName(roomName)) {
            "Room name must contain 1 through 64 Unicode scalars"
        }
        require(endpointTicket.isNotEmpty() &&
            endpointTicket.encodeToByteArray().size <= IrohProtocolV1.MaxEndpointTicketBytes
        ) { "Endpoint ticket exceeds 16 KiB" }
    }

    fun encode(): String {
        val payload = JsonObject(
            buildMap {
                put("v", JsonPrimitive(IrohProtocolV1.InviteVersion))
                put("roomId", JsonPrimitive(roomId))
                put("keyEpoch", JsonPrimitive(RoomKeyEpoch))
                roomName?.let { put("roomName", JsonPrimitive(it)) }
                put("endpointTicket", JsonPrimitive(endpointTicket))
                put("roomSecret", JsonPrimitive(Base64Url.encode(roomSecret)))
            },
        )
        return IrohProtocolV1.InvitePrefix + Base64Url.encode(
            payload.toString().encodeToByteArray(),
        )
    }

    companion object {
        // Supported encoders produce less than 100 KiB even when every bounded
        // field is JSON-escaped. This envelope leaves syntax headroom while
        // preventing unbounded whitespace or numeric-token allocation.
        internal const val MaxPayloadBytes = 128 * 1_024
        internal const val MaxEncodedPayloadCharacters = (MaxPayloadBytes * 4 + 2) / 3

        // Rooms do not save a key epoch yet, so a later epoch could join but never sync.
        private const val RoomKeyEpoch = 1L
        private val RequiredFields = setOf("v", "roomId", "keyEpoch", "endpointTicket", "roomSecret")

        fun decode(text: String): IrohRoomInvite {
            if (text.startsWith(IrohProtocolV1.OutdatedInvitePrefix)) {
                throw OutdatedIrohInviteException("This invite is from an older app version")
            }
            require(text.startsWith(IrohProtocolV1.InvitePrefix)) {
                "Invite must start with ${IrohProtocolV1.InvitePrefix}"
            }
            val encodedLength = text.length - IrohProtocolV1.InvitePrefix.length
            require(encodedLength <= MaxEncodedPayloadCharacters) {
                "Invite payload exceeds maximum size"
            }
            val encoded = text.substring(IrohProtocolV1.InvitePrefix.length)
            val bytes = Base64Url.decode(encoded)
            require(bytes.size <= MaxPayloadBytes) { "Invite payload exceeds maximum size" }
            val objectValue = runCatching {
                IrohJson.strict.parseToJsonElement(
                    strictJson(
                        bytes,
                        canonicalRootIntegerFields = setOf("v", "keyEpoch"),
                    ),
                ).jsonObject
            }.getOrElse { throw IllegalArgumentException("Invite payload must be a JSON object", it) }
            require(objectValue.keys.containsAll(RequiredFields)) { "Invite payload has missing fields" }
            require(objectValue["roomName"] !is JsonNull) { "roomName must be omitted instead of null" }
            val payload = runCatching {
                // A newer app may add fields. They are left out here, because the format refuses unknown ones.
                IrohJson.strict.decodeFromJsonElement<InvitePayload>(
                    JsonObject(objectValue.filterKeys { it in RequiredFields || it == "roomName" }),
                )
            }.getOrElse { throw IllegalArgumentException("Invite payload field types are invalid", it) }
            require(payload.v == IrohProtocolV1.InviteVersion) { "Unsupported invite version" }
            require(payload.keyEpoch == RoomKeyEpoch) { "Unsupported room key epoch" }
            require(IrohProtocolV1.isRoomId(payload.roomId)) { "Room ID is malformed" }
            val secret = Base64Url.decode(payload.roomSecret)
            require(secret.size == 32) { "Room secret must contain 32 bytes" }
            return IrohRoomInvite(
                roomId = payload.roomId,
                roomName = payload.roomName,
                endpointTicket = payload.endpointTicket,
                roomSecret = secret,
            )
        }
    }

    override fun equals(other: Any?): Boolean = other is IrohRoomInvite &&
        roomId == other.roomId && roomName == other.roomName &&
        endpointTicket == other.endpointTicket && roomSecret.contentEquals(other.roomSecret)

    override fun hashCode(): Int = 31 * (
        31 * (31 * roomId.hashCode() + (roomName?.hashCode() ?: 0)) + endpointTicket.hashCode()
        ) + roomSecret.contentHashCode()
}
