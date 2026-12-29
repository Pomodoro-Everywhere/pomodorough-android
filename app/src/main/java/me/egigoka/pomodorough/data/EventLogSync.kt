package me.egigoka.pomodorough.data

import java.util.UUID
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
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
)

@Serializable
data class SyncV2Request(
    val deviceId: String,
    val afterSeq: Long,
    val expectedLogEpoch: Long = 1,
    val limit: Int = 500,
    val push: List<SyncV2Event> = emptyList(),
    val cutoverRevision: Long? = null,
)

@Serializable
data class SyncV2Response(
    val serverTimeMs: Long,
    val logEpoch: Long,
    val reset: Boolean = false,
    val headSeq: Long,
    val baseSeq: Long = 0,
    val hasMore: Boolean = false,
    val snapshot: JsonObject? = null,
    val acks: List<SyncV2Ack> = emptyList(),
    val events: List<SyncV2Event> = emptyList(),
    val originHead: Long = 0,
)

@Serializable
data class IrohEventLogHello(
    val type: String = "event_log_hello",
    val roomId: String,
    val deviceId: String,
    val vectorClock: Map<String, Long>,
    val compactedClock: Map<String, Long>,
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
) {
    val pendingEventCount: Int get() = pendingEvents.size
}

data class SyncV2ApplyOutcome(
    val rejected: List<SyncV2Ack>,
    val hasMore: Boolean,
    val headSeq: Long,
    val displaced: List<SyncV2Event> = emptyList(),
)

@OptIn(ExperimentalSerializationApi::class)
class EventLogSyncEngine(
    val deviceId: String,
    private val coreCall: CoreJsonCaller,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    },
) {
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

    private val syncedEvents = LinkedHashMap<String, SyncV2Event>()
    private val pendingEvents = LinkedHashMap<String, SyncV2Event>()
    private val peerCursors = LinkedHashMap<String, PeerCursorRecord>()

    fun recordLocalAction(
        action: JsonObject,
        wallNowMs: Long,
        eventId: String = UUID.randomUUID().toString(),
    ): SyncV2Event {
        val atMs = maxOf(wallNowMs, maxAtMs + 1L, 1L)
        val event = SyncV2Event(
            id = eventId,
            deviceId = deviceId,
            originSeq = nextOriginSeq,
            atMs = atMs,
            action = action,
        )
        nextOriginSeq += 1L
        maxAtMs = atMs
        pendingEvents[event.id] = event
        return event
    }

    fun buildSyncRequest(limit: Int = 500, cutoverRevision: Long? = null): SyncV2Request = SyncV2Request(
        deviceId = deviceId,
        afterSeq = lastSeq,
        expectedLogEpoch = logEpoch,
        limit = limit,
        push = pendingEvents.values.sortedBy { it.originSeq }.take(500),
        cutoverRevision = cutoverRevision,
    )

    fun toPersisted(
        ownerId: String?,
        active: Boolean,
        cutoverRevision: Long?,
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
    )

    companion object {
        fun fromPersisted(
            persisted: PersistedEventLogState,
            coreCall: CoreJsonCaller,
            json: Json = Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
                explicitNulls = false
            },
        ): EventLogSyncEngine = EventLogSyncEngine(persisted.deviceId, coreCall, json).apply {
            logEpoch = persisted.logEpoch
            lastSeq = persisted.lastSeq
            nextOriginSeq = persisted.nextOriginSeq
            maxAtMs = persisted.maxAtMs
            snapshot = persisted.snapshot
            syncedEvents.putAll(persisted.syncedEvents)
            pendingEvents.putAll(persisted.pendingEvents)
            peerCursors.putAll(persisted.peerCursors)
        }
    }

    fun applySyncResponse(response: SyncV2Response): SyncV2ApplyOutcome {
        val rejected = mutableListOf<SyncV2Ack>()
        val completeReset = response.reset && !response.hasMore
        val replaced = response.reset && response.logEpoch != logEpoch
        val displaced = if (replaced) replaceEpoch(response) else emptyList()
        if (completeReset || replaced) nextOriginSeq = response.originHead + 1
        if (response.reset || response.snapshot != null) {
            snapshot = response.snapshot
            syncedEvents.clear()
            pruneCoveredEvents(serverConfirmed = true)
            logEpoch = response.logEpoch
            lastSeq = response.baseSeq
            val compactedAt = response.snapshot?.get("compactedAtMs")?.jsonPrimitive?.long ?: 0L
            if (compactedAt > maxAtMs) maxAtMs = compactedAt
        }
        for (ev in response.events) {
            syncedEvents[ev.id] = ev
            if (ev.deviceId == deviceId && pendingEvents[ev.id]?.originSeq == ev.originSeq) {
                pendingEvents.remove(ev.id)
            }
            val seq = ev.seq ?: 0L
            if (seq > lastSeq) lastSeq = seq
            if (ev.atMs > maxAtMs) maxAtMs = ev.atMs
        }
        for (ack in response.acks) {
            when (ack.status) {
                "accepted" -> if (!completeReset || response.headSeq != 0L) continue
                "rejected" -> rejected.add(ack)
                else -> continue
            }
            pendingEvents.remove(ack.id)
        }
        advanceNextOriginSeq()
        val reported = rejected.mapTo(mutableSetOf()) { it.id }
        for (event in displaced) {
            if (reported.add(event.id)) rejected.add(SyncV2Ack(event.id, "rejected", reason = "log epoch mismatch"))
        }
        return SyncV2ApplyOutcome(rejected, response.hasMore, response.headSeq, displaced)
    }

    private fun replaceEpoch(response: SyncV2Response): List<SyncV2Event> {
        val accepted = response.acks.filter { it.status == "accepted" }.mapTo(mutableSetOf()) { it.id }
        val displaced = pendingEvents.values.filter { it.id !in accepted }
        for (event in displaced) pendingEvents.remove(event.id)
        peerCursors.clear()
        return displaced
    }

    fun reduce(nowMs: Long): JsonObject {
        val merged = LinkedHashMap<String, SyncV2Event>(syncedEvents)
        for ((id, ev) in pendingEvents) merged[id] = ev
        val req = buildJsonObject {
            snapshot?.let { put("snapshot", it) }
            put("events", json.parseToJsonElement(json.encodeToString(merged.values.toList())))
            put("nowMs", nowMs)
        }
        return json.parseToJsonElement(coreCall("eventLog.reduce.v1", req.toString())).jsonObject
    }

    fun vectorClock(): Map<String, Long> {
        val clock = snapshotVectorClock().toMutableMap()
        val byDevice = HashMap<String, MutableSet<Long>>()
        for (ev in syncedEvents.values) byDevice.getOrPut(ev.deviceId) { HashSet() }.add(ev.originSeq)
        for (ev in pendingEvents.values) byDevice.getOrPut(ev.deviceId) { HashSet() }.add(ev.originSeq)
        for ((dev, seqs) in byDevice) {
            var head = clock[dev] ?: 0L
            while (seqs.contains(head + 1L)) head += 1L
            if (head > 0L) clock[dev] = head
        }
        return clock
    }

    fun buildIrohHello(roomId: String): IrohEventLogHello = IrohEventLogHello(
        roomId = roomId,
        deviceId = deviceId,
        vectorClock = vectorClock(),
        compactedClock = snapshotVectorClock(),
    )

    fun buildIrohDelta(roomId: String, remoteHello: IrohEventLogHello): IrohEventLogDelta {
        val localClock = vectorClock()
        val localCompacted = snapshotVectorClock()
        val planInput = buildJsonObject {
            put("localClock", mapToJson(localClock))
            put("localCompactedClock", mapToJson(localCompacted))
            put("remoteClock", mapToJson(remoteHello.vectorClock))
            put("remoteCompactedClock", mapToJson(remoteHello.compactedClock))
        }
        val plan = json.parseToJsonElement(coreCall("eventLog.planPeerDelta.v1", planInput.toString())).jsonObject
        val sendSnapshot = plan["sendSnapshot"]?.jsonPrimitive?.content == "true"
        val sendAfter = parseClock(plan["sendAfter"]?.jsonObject)
        val all = LinkedHashMap<String, SyncV2Event>(syncedEvents).apply { putAll(pendingEvents) }
        val deltaEvents = all.values.filter { ev ->
            val floor = sendAfter[ev.deviceId]
            floor != null && ev.originSeq > floor
        }.sortedWith(compareBy<SyncV2Event> { it.deviceId }.thenBy { it.originSeq }.thenBy { it.id })
        return IrohEventLogDelta(
            roomId = roomId,
            deviceId = deviceId,
            snapshot = if (sendSnapshot) snapshot else null,
            events = deltaEvents,
            vectorClock = localClock,
            compactedClock = localCompacted,
        )
    }

    fun applyIrohDelta(delta: IrohEventLogDelta, nowMs: Long) {
        if (delta.snapshot != null) {
            snapshot = if (snapshot != null) {
                val mergeReq = buildJsonObject {
                    put("left", snapshot!!)
                    put("right", delta.snapshot)
                }
                json.parseToJsonElement(coreCall("eventLog.mergeSnapshots.v1", mergeReq.toString()))
                    .jsonObject["snapshot"]?.jsonObject
            } else {
                delta.snapshot
            }
            val compactedAt = snapshot?.get("compactedAtMs")?.jsonPrimitive?.long ?: 0L
            if (compactedAt > maxAtMs) maxAtMs = compactedAt
            pruneCoveredEvents()
        }
        val compacted = snapshotVectorClock()
        for (ev in delta.events) {
            if (ev.originSeq <= (compacted[ev.deviceId] ?: 0L)) continue
            syncedEvents[ev.id] = ev
            if (ev.atMs > maxAtMs) maxAtMs = ev.atMs
        }
        peerCursors[delta.deviceId] = PeerCursorRecord(delta.vectorClock, nowMs)
        advanceNextOriginSeq()
    }

    private fun advanceNextOriginSeq() {
        var maxOwn = snapshotVectorClock()[deviceId] ?: 0L
        for (ev in syncedEvents.values) {
            if (ev.deviceId == deviceId) maxOwn = maxOf(maxOwn, ev.originSeq)
        }
        for (ev in pendingEvents.values) {
            if (ev.deviceId == deviceId) maxOwn = maxOf(maxOwn, ev.originSeq)
        }
        if (maxOwn + 1L > nextOriginSeq) nextOriginSeq = maxOwn + 1L
    }

    fun maybeCompactLocal(nowMs: Long, policy: EventLogCompactionPolicy = EventLogCompactionPolicy()): Boolean {
        val sorted = syncedEvents.values.sortedWith(compareBy<SyncV2Event> { it.atMs }.thenBy { it.id })
        if (sorted.size < policy.triggerRowCount || sorted.size <= policy.minTailEvents) return false
        val force = sorted.size >= policy.maxUncompactedRows
        val safeClock = if (force) null else computePeerSafeClock(nowMs, policy.activeWindowMs)
        val candidates = sorted.take(sorted.size - policy.minTailEvents).filter { ev ->
            force || ev.originSeq <= (safeClock?.get(ev.deviceId) ?: 0L)
        }
        if (candidates.isEmpty()) return false
        val req = buildJsonObject {
            snapshot?.let { put("snapshot", it) }
            put("events", json.parseToJsonElement(json.encodeToString(candidates)))
            put("compactedUpToSeq", lastSeq)
            put("nowMs", nowMs)
        }
        val out = json.parseToJsonElement(coreCall("eventLog.compact.v1", req.toString())).jsonObject
        snapshot = out["snapshot"]?.jsonObject
        pruneCoveredEvents()
        return true
    }

    fun syncedEventCount(): Int = syncedEvents.size
    fun pendingEventCount(): Int = pendingEvents.size

    private fun computePeerSafeClock(nowMs: Long, activeWindowMs: Long): Map<String, Long> {
        val active = peerCursors.values.filter { it.lastSeenAtMs >= nowMs - activeWindowMs }
        return vectorClock().mapValues { (dev, seq) ->
            active.fold(seq) { acc, peer -> minOf(acc, peer.vectorClock[dev] ?: 0L) }
        }
    }

    private fun pruneCoveredEvents(serverConfirmed: Boolean = false) {
        val compacted = snapshotVectorClock()
        syncedEvents.entries.removeIf { (_, ev) -> ev.originSeq <= (compacted[ev.deviceId] ?: 0L) }
        if (serverConfirmed) pendingEvents.entries.removeIf { (_, ev) -> ev.originSeq <= (compacted[ev.deviceId] ?: 0L) }
    }

    private fun snapshotVectorClock(): Map<String, Long> =
        parseClock(snapshot?.get("vectorClock")?.jsonObject)

    private fun parseClock(obj: JsonObject?): Map<String, Long> =
        obj?.mapValues { (_, v) -> v.jsonPrimitive.long } ?: emptyMap()

    private fun mapToJson(clock: Map<String, Long>): JsonObject = buildJsonObject {
        for ((k, v) in clock) put(k, v)
    }
}
