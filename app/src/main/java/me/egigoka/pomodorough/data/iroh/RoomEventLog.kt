package me.egigoka.pomodorough.data.iroh

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import me.egigoka.pomodorough.data.CoreJsonCaller
import me.egigoka.pomodorough.data.CorruptStateCategory
import me.egigoka.pomodorough.data.CorruptStateReporter
import me.egigoka.pomodorough.data.EventLogReduceProjection
import me.egigoka.pomodorough.data.PersistedEventLogState

/**
 * The event log of a room. It is stored where the account's log is stored, and the owner tells
 * the two apart, so a workspace never shows or sends the log of another one.
 */
internal object RoomEventLog {
    private const val OwnerPrefix = "room:"
    private const val SeedOperation = "eventLog.seedSnapshot.v1"
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Serializable
    private data class StoredLogOwner(val ownerId: String? = null)

    fun ownerId(roomId: String): String = OwnerPrefix + roomId

    fun isRoomLog(ownerId: String?): Boolean = ownerId?.startsWith(OwnerPrefix) == true

    /** A log that cannot be read counts as no room log: it is dropped as before. */
    fun isStoredRoomLog(eventLogStateJson: String?): Boolean {
        if (eventLogStateJson == null) return false
        val stored = runCatching { json.decodeFromString<StoredLogOwner>(eventLogStateJson) }
            .onFailure { CorruptStateReporter.report(CorruptStateCategory.Decoding) }
            .getOrNull()
        return isRoomLog(stored?.ownerId)
    }

    /**
     * Starts the log of a room from the state its records show. Later events have to be dated
     * after the seed, or Core would sort them behind it.
     */
    fun seed(
        roomId: String,
        deviceId: String,
        state: EventLogReduceProjection,
        coreCall: CoreJsonCaller,
    ): PersistedEventLogState {
        val input = buildJsonObject {
            put("state", json.encodeToJsonElement(EventLogReduceProjection.serializer(), state))
        }
        val output = json.parseToJsonElement(coreCall(SeedOperation, input.toString())).jsonObject
        val snapshot = output.getValue("snapshot").jsonObject
        return PersistedEventLogState(
            ownerId = ownerId(roomId),
            active = true,
            deviceId = deviceId,
            maxAtMs = snapshot.getValue("compactedAtMs").jsonPrimitive.long,
            snapshot = snapshot,
        )
    }
}
