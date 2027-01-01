package me.egigoka.pomodorough.data

import java.util.UUID
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

typealias CoreJsonCaller = (operation: String, inputJson: String) -> String

@Serializable
data class SyncV2Event(
    val seq: Long? = null,
    val id: String,
    val deviceId: String,
    val originSeq: Long,
    val atMs: Long,
    val action: JsonObject,
)

@Serializable
data class SyncV2Ack(
    val id: String,
    val status: String,
    val seq: Long? = null,
    val reason: String? = null,
    val code: String? = null,
)

@Serializable
data class SyncV2Request(
    val deviceId: String,
    val afterSeq: Long,
    val expectedLogEpoch: Long = 1,
    val limit: Int = 500,
    val push: List<SyncV2Event> = emptyList(),
    val cutoverRevision: Long? = null,
    val includeFingerprint: Boolean = false,
)

@Serializable
data class SyncV2Response(
    val serverTimeMs: Long,
    val logEpoch: Long,
    val reset: Boolean = false,
    val headSeq: Long,
    val baseSeq: Long = 0,
    /** The server folded its log up to here. Core folds the confirmed events of this device too. */
    val compactedSeq: Long? = null,
    val hasMore: Boolean = false,
    val snapshot: JsonObject? = null,
    val acks: List<SyncV2Ack> = emptyList(),
    val events: List<SyncV2Event> = emptyList(),
    val originHead: Long = 0,
    val fingerprint: String? = null,
)

@Serializable
data class RejectedEventRecord(
    val id: String,
    val status: String = "rejected",
    val code: String? = null,
    val reason: String? = null,
    val event: SyncV2Event? = null,
    val rejectedAtMs: Long = 0L,
    val logEpoch: Long = 1L,
)

data class EventLogFingerprintMismatch(
    val expected: String,
    val actual: String,
    val logEpoch: Long,
    val headSeq: Long,
)

@Serializable
data class IrohEventLogHello(
    val type: String = "event_log_hello",
    val roomId: String,
    val deviceId: String,
    val vectorClock: Map<String, Long>,
    val compactedClock: Map<String, Long>,
    val keyEpoch: Long? = null,
)

@Serializable
data class IrohEventLogDelta(
    val type: String = "event_log_delta",
    val roomId: String,
    val deviceId: String,
    val snapshot: JsonObject? = null,
    val events: List<SyncV2Event> = emptyList(),
    val vectorClock: Map<String, Long>,
    val compactedClock: Map<String, Long>,
    val keyEpoch: Long? = null,
)

data class EventLogCompactionPolicy(
    val triggerRowCount: Int = 1000,
    val minTailEvents: Int = 200,
    val maxUncompactedRows: Int = 5000,
    val activeWindowMs: Long = 30L * 24L * 60L * 60L * 1000L,
)

@Serializable
data class PeerCursorRecord(
    val vectorClock: Map<String, Long>,
    val lastSeenAtMs: Long,
)

@Serializable
data class HealingStagingState(
    val lastSeq: Long = 0L,
    val snapshot: JsonObject? = null,
    val syncedEvents: Map<String, SyncV2Event> = emptyMap(),
)

@Serializable
data class PersistedEventLogState(
    val ownerId: String? = null,
    val active: Boolean = false,
    val cutoverRevision: Long? = null,
    val deviceId: String,
    val logEpoch: Long = 1L,
    val lastSeq: Long = 0L,
    val nextOriginSeq: Long = 1L,
    val maxAtMs: Long = 0L,
    val snapshot: JsonObject? = null,
    val syncedEvents: Map<String, SyncV2Event> = emptyMap(),
    val pendingEvents: Map<String, SyncV2Event> = emptyMap(),
    val peerCursors: Map<String, PeerCursorRecord> = emptyMap(),
    val rejectedEvents: List<RejectedEventRecord> = emptyList(),
    val restampAttempts: Map<String, Int> = emptyMap(),
    val divergenceHealing: Boolean = false,
    val healingStaging: HealingStagingState? = null,
) {
    val pendingEventCount: Int get() = pendingEvents.size
}

data class SyncV2ApplyOutcome(
    val rejected: List<SyncV2Ack>,
    val hasMore: Boolean,
    val headSeq: Long,
    val displaced: List<SyncV2Event> = emptyList(),
    val restampedCount: Int = 0,
    val retrySuggested: Boolean = false,
    val fingerprintMismatch: EventLogFingerprintMismatch? = null,
)

@OptIn(ExperimentalSerializationApi::class)
class EventLogSyncEngine(
    deviceId: String,
    private val coreCall: CoreJsonCaller,
    private val json: Json = defaultEventLogJson(),
) {
    var deviceId: String = deviceId
        private set
    var logEpoch: Long = 1L
        private set
    var lastSeq: Long = 0L
        private set
    var nextOriginSeq: Long = 1L
        private set
    var maxAtMs: Long = 0L
        private set
    var snapshot: JsonObject? = null
        private set
    var divergenceHealing: Boolean = false
        private set

    private val syncedEvents = LinkedHashMap<String, SyncV2Event>()
    private val pendingEvents = LinkedHashMap<String, SyncV2Event>()
    private val peerCursors = LinkedHashMap<String, PeerCursorRecord>()
    private val rejectedEvents = ArrayList<RejectedEventRecord>()
    private val restampAttempts = LinkedHashMap<String, Int>()

    fun recordLocalAction(
        action: JsonObject,
        wallNowMs: Long,
        eventId: String = UUID.randomUUID().toString(),
    ): SyncV2Event {
        // Core only needs identity and counters to mint/validate an event (O(1) payload).
        val slice = buildJsonObject {
            put("deviceId", deviceId)
            put("logEpoch", logEpoch)
            put("lastSeq", lastSeq)
            put("nextOriginSeq", nextOriginSeq)
            put("maxAtMs", maxAtMs)
            // An automatic break starts when its focus ended, which the log tells.
            if ("afterTimerId" in action) putLogContents()
        }
        val req = buildJsonObject {
            put("state", slice)
            put("action", action)
            put("nowMs", maxOf(wallNowMs, 1L))
            put("eventId", eventId)
        }
        val out = callCoreObject("eventLog.engine.recordAction.v1", req)
        val nextState = out["state"]!!.jsonObject
        val event = json.decodeFromJsonElement(SyncV2Event.serializer(), out["event"]!!)
        nextOriginSeq = nextState["nextOriginSeq"]!!.jsonPrimitive.long
        maxAtMs = nextState["maxAtMs"]!!.jsonPrimitive.long
        pendingEvents[event.id] = event
        return event
    }

    fun buildSyncRequest(
        limit: Int = 500,
        cutoverRevision: Long? = null,
        includeFingerprint: Boolean = false,
    ): SyncV2Request = SyncV2Request(
        deviceId = deviceId,
        afterSeq = lastSeq,
        expectedLogEpoch = logEpoch,
        limit = limit,
        push = pendingEvents.values.sortedBy { it.originSeq }.take(500),
        cutoverRevision = cutoverRevision,
        includeFingerprint = includeFingerprint,
    )

    fun toPersisted(
        ownerId: String?,
        active: Boolean,
        cutoverRevision: Long?,
        healingStaging: HealingStagingState? = null,
    ): PersistedEventLogState = PersistedEventLogState(
        ownerId = ownerId,
        active = active,
        cutoverRevision = if (active) null else cutoverRevision,
        deviceId = deviceId,
        logEpoch = logEpoch,
        lastSeq = lastSeq,
        nextOriginSeq = nextOriginSeq,
        maxAtMs = maxAtMs,
        snapshot = snapshot,
        syncedEvents = syncedEvents.toMap(),
        pendingEvents = pendingEvents.toMap(),
        peerCursors = peerCursors.toMap(),
        rejectedEvents = rejectedEvents.toList(),
        restampAttempts = restampAttempts.toMap(),
        divergenceHealing = divergenceHealing,
        healingStaging = healingStaging,
    )

    companion object {
        internal fun defaultEventLogJson(): Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }

        fun fromPersisted(
            persisted: PersistedEventLogState,
            coreCall: CoreJsonCaller,
            json: Json = defaultEventLogJson(),
        ): EventLogSyncEngine = EventLogSyncEngine(persisted.deviceId, coreCall, json).apply {
            logEpoch = persisted.logEpoch
            lastSeq = persisted.lastSeq
            nextOriginSeq = persisted.nextOriginSeq
            maxAtMs = persisted.maxAtMs
            snapshot = persisted.snapshot
            divergenceHealing = persisted.divergenceHealing
            syncedEvents.putAll(persisted.syncedEvents)
            pendingEvents.putAll(persisted.pendingEvents)
            peerCursors.putAll(persisted.peerCursors)
            rejectedEvents.addAll(persisted.rejectedEvents)
            restampAttempts.putAll(persisted.restampAttempts)
        }
    }

    fun applySyncResponse(response: SyncV2Response): SyncV2ApplyOutcome {
        val normalized = response.copy(snapshot = normalizeSnapshot(response.snapshot))
        val req = buildJsonObject {
            put("state", exportCoreState())
            put("response", json.encodeToJsonElement(SyncV2Response.serializer(), normalized))
        }
        val out = callCoreObject("eventLog.engine.applySyncResponse.v1", req)
        importCoreState(out["state"]!!.jsonObject)
        return decodeApplyOutcome(out["outcome"]!!.jsonObject)
    }

    fun restoreRejectedEdit(
        eventId: String,
        wallNowMs: Long,
        newEventId: String = UUID.randomUUID().toString(),
    ): SyncV2Event {
        val req = buildJsonObject {
            put("state", exportCoreState())
            put("eventId", eventId)
            put("nowMs", maxOf(wallNowMs, 1L))
            put("newEventId", newEventId)
        }
        val out = callCoreObject("eventLog.engine.restoreRejected.v1", req)
        importCoreState(out["state"]!!.jsonObject)
        return json.decodeFromJsonElement(SyncV2Event.serializer(), out["restoredEvent"]!!)
    }

    fun dismissRejectedEdit(eventId: String): Boolean {
        val req = buildJsonObject {
            put("state", exportCoreState())
            put("eventId", eventId)
        }
        val out = callCoreObject("eventLog.engine.dismissRejected.v1", req)
        importCoreState(out["state"]!!.jsonObject)
        return out["dismissed"]?.jsonPrimitive?.booleanOrNull == true
    }

    fun rotateDeviceId(newDeviceId: String): Int {
        val req = buildJsonObject {
            put("state", exportCoreState())
            put("newDeviceId", newDeviceId)
        }
        val out = callCoreObject("eventLog.engine.rotateDeviceId.v1", req)
        importCoreState(out["state"]!!.jsonObject)
        return out["rebasedCount"]?.jsonPrimitive?.intOrNull ?: 0
    }

    fun startDivergenceHealing() {
        divergenceHealing = true
    }

    fun clearDivergenceHealing() {
        divergenceHealing = false
    }

    fun reduce(nowMs: Long): JsonObject {
        val merged = LinkedHashMap<String, SyncV2Event>(syncedEvents)
        for ((id, ev) in pendingEvents) merged[id] = ev
        val req = buildJsonObject {
            normalizeSnapshot(snapshot)?.let { put("snapshot", it) }
            put("events", json.parseToJsonElement(json.encodeToString(merged.values.toList())))
            put("nowMs", maxOf(nowMs, 1L))
        }
        return callCoreObject("eventLog.reduce.v1", req)
    }

    fun vectorClock(): Map<String, Long> {
        val req = buildJsonObject { put("state", exportCoreState()) }
        val out = callCoreObject("eventLog.engine.vectorClock.v1", req)
        return parseClock(out["vectorClock"]?.jsonObject)
    }

    fun buildIrohHello(roomId: String, keyEpoch: Long? = null): IrohEventLogHello {
        val req = buildJsonObject {
            put("state", exportCoreState())
            put("roomId", roomId)
            keyEpoch?.let { put("keyEpoch", it) }
        }
        val out = callCoreObject("eventLog.engine.buildIrohHello.v1", req)
        return json.decodeFromJsonElement(IrohEventLogHello.serializer(), out["hello"]!!)
    }

    fun buildIrohDelta(
        roomId: String,
        remoteHello: IrohEventLogHello,
        keyEpoch: Long? = null,
    ): IrohEventLogDelta {
        val req = buildJsonObject {
            put("state", exportCoreState())
            put("roomId", roomId)
            put("remoteHello", json.encodeToJsonElement(IrohEventLogHello.serializer(), remoteHello))
            keyEpoch?.let { put("keyEpoch", it) }
        }
        val out = callCoreObject("eventLog.engine.buildIrohDelta.v1", req)
        return json.decodeFromJsonElement(IrohEventLogDelta.serializer(), out["delta"]!!)
    }

    fun applyIrohDelta(delta: IrohEventLogDelta, nowMs: Long) {
        val normalized = delta.copy(snapshot = normalizeSnapshot(delta.snapshot))
        val req = buildJsonObject {
            put("state", exportCoreState())
            put("delta", json.encodeToJsonElement(IrohEventLogDelta.serializer(), normalized))
            put("nowMs", maxOf(nowMs, 1L))
        }
        val out = callCoreObject("eventLog.engine.applyIrohDelta.v1", req)
        importCoreState(out["state"]!!.jsonObject)
    }

    fun maybeCompactLocal(
        nowMs: Long,
        policy: EventLogCompactionPolicy = EventLogCompactionPolicy(),
    ): Boolean {
        val req = buildJsonObject {
            put("state", exportCoreState())
            put("nowMs", maxOf(nowMs, 1L))
            put("policy", buildJsonObject {
                put("triggerRowCount", policy.triggerRowCount)
                put("minTailEvents", policy.minTailEvents)
                put("maxUncompactedRows", policy.maxUncompactedRows)
                put("activeWindowMs", policy.activeWindowMs)
            })
        }
        val out = callCoreObject("eventLog.engine.maybeCompact.v1", req)
        importCoreState(out["state"]!!.jsonObject)
        return out["compacted"]?.jsonPrimitive?.booleanOrNull == true
    }

    fun syncedEventCount(): Int = syncedEvents.size
    fun pendingEventCount(): Int = pendingEvents.size
    fun rejectedEvents(): List<RejectedEventRecord> = rejectedEvents.toList()

    private fun callCoreObject(operation: String, request: JsonObject): JsonObject =
        json.parseToJsonElement(coreCall(operation, request.toString())).jsonObject

    private fun JsonObjectBuilder.putLogContents() {
        normalizeSnapshot(snapshot)?.let { put("snapshot", it) }
        put("syncedEvents", buildJsonObject {
            for ((k, v) in syncedEvents) put(k, json.encodeToJsonElement(SyncV2Event.serializer(), v))
        })
        put("pendingEvents", buildJsonObject {
            for ((k, v) in pendingEvents) put(k, json.encodeToJsonElement(SyncV2Event.serializer(), v))
        })
    }

    private fun exportCoreState(): JsonObject = buildJsonObject {
        put("deviceId", deviceId)
        put("logEpoch", logEpoch)
        put("lastSeq", lastSeq)
        put("nextOriginSeq", nextOriginSeq)
        put("maxAtMs", maxAtMs)
        putLogContents()
        put("rejectedEvents", json.parseToJsonElement(json.encodeToString(rejectedEvents)))
        put("peerCursors", buildJsonObject {
            for ((k, v) in peerCursors) put(k, json.encodeToJsonElement(PeerCursorRecord.serializer(), v))
        })
        put("restampAttempts", buildJsonObject {
            for ((k, v) in restampAttempts) put(k, v)
        })
    }

    private fun importCoreState(state: JsonObject) {
        deviceId = state["deviceId"]?.jsonPrimitive?.contentOrNull ?: deviceId
        logEpoch = state["logEpoch"]?.jsonPrimitive?.longOrNull ?: logEpoch
        lastSeq = state["lastSeq"]?.jsonPrimitive?.longOrNull ?: lastSeq
        nextOriginSeq = state["nextOriginSeq"]?.jsonPrimitive?.longOrNull ?: nextOriginSeq
        maxAtMs = state["maxAtMs"]?.jsonPrimitive?.longOrNull ?: maxAtMs
        snapshot = state["snapshot"]?.takeIf { it is JsonObject }?.jsonObject
        syncedEvents.clear()
        state["syncedEvents"]?.jsonObject?.forEach { (k, v) ->
            syncedEvents[k] = json.decodeFromJsonElement(SyncV2Event.serializer(), v)
        }
        pendingEvents.clear()
        state["pendingEvents"]?.jsonObject?.forEach { (k, v) ->
            pendingEvents[k] = json.decodeFromJsonElement(SyncV2Event.serializer(), v)
        }
        importAuxiliaryCoreState(state)
    }

    private fun importAuxiliaryCoreState(state: JsonObject) {
        rejectedEvents.clear()
        state["rejectedEvents"]?.jsonArray?.forEach { item ->
            rejectedEvents.add(json.decodeFromJsonElement(RejectedEventRecord.serializer(), item))
        }
        peerCursors.clear()
        state["peerCursors"]?.jsonObject?.forEach { (k, v) ->
            peerCursors[k] = json.decodeFromJsonElement(PeerCursorRecord.serializer(), v)
        }
        restampAttempts.clear()
        state["restampAttempts"]?.jsonObject?.forEach { (k, v) ->
            restampAttempts[k] = v.jsonPrimitive.int
        }
    }

    private fun decodeApplyOutcome(outcome: JsonObject): SyncV2ApplyOutcome {
        val rejected = outcome["rejected"]?.jsonArray?.map {
            json.decodeFromJsonElement(SyncV2Ack.serializer(), it)
        } ?: emptyList()
        val displaced = outcome["displaced"]?.jsonArray?.map {
            json.decodeFromJsonElement(SyncV2Event.serializer(), it)
        } ?: emptyList()
        val mismatchObj = outcome["fingerprintMismatch"]?.takeIf { it is JsonObject }?.jsonObject
        val mismatch = mismatchObj?.let {
            EventLogFingerprintMismatch(
                expected = it["expected"]!!.jsonPrimitive.content,
                actual = it["actual"]!!.jsonPrimitive.content,
                logEpoch = it["logEpoch"]?.jsonPrimitive?.longOrNull ?: logEpoch,
                headSeq = it["headSeq"]?.jsonPrimitive?.longOrNull ?: lastSeq,
            )
        }
        return SyncV2ApplyOutcome(
            rejected = rejected,
            hasMore = outcome["hasMore"]?.jsonPrimitive?.booleanOrNull == true,
            headSeq = outcome["headSeq"]?.jsonPrimitive?.longOrNull ?: lastSeq,
            displaced = displaced,
            restampedCount = outcome["restampedCount"]?.jsonPrimitive?.intOrNull ?: 0,
            retrySuggested = outcome["retrySuggested"]?.jsonPrimitive?.booleanOrNull == true,
            fingerprintMismatch = mismatch,
        )
    }

    private fun normalizeSnapshot(raw: JsonObject?): JsonObject? {
        if (raw == null) return null
        if (raw.containsKey("version") && raw.containsKey("compactedUpToSeq") && raw.containsKey("compactedAtMs")) {
            return raw
        }
        return buildJsonObject {
            for ((k, v) in raw) put(k, v)
            if (!raw.containsKey("version")) put("version", JsonPrimitive(1))
            if (!raw.containsKey("compactedUpToSeq")) put("compactedUpToSeq", JsonPrimitive(0))
            if (!raw.containsKey("compactedAtMs")) put("compactedAtMs", JsonPrimitive(0))
        }
    }

    private fun parseClock(obj: JsonObject?): Map<String, Long> =
        obj?.mapValues { (_, v) -> v.jsonPrimitive.long } ?: emptyMap()
}
