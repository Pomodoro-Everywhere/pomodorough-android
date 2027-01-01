package me.egigoka.pomodorough.data

import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import me.egigoka.pomodorough.data.local.HistorySegmentDao
import me.egigoka.pomodorough.data.local.HistorySegmentEntity

private const val REDUCE = "eventLog.reduce.v1"
private const val PROJECT_SEGMENTS = "eventLog.projectSegments.v1"
private const val SEGMENTS_FIELD = "historySegments"

/** The months that the server sealed outside [snapshot], by segment ID. */
internal fun segmentRefs(snapshot: JsonObject?): Map<String, JsonElement> =
    snapshot?.get(SEGMENTS_FIELD) as? JsonObject ?: emptyMap()

private fun refsAfterPage(
    page: SyncV2Response,
    current: Map<String, JsonElement>,
): Map<String, JsonElement> =
    if (page.reset || page.snapshot != null) segmentRefs(page.snapshot) else current

/** Lets the sync worker choose the segments to download along with a page. */
internal data class HeldSegments(
    val segmentIds: Set<String> = emptySet(),
    val currentRefs: Map<String, JsonElement> = emptyMap(),
) {
    fun missingFor(page: SyncV2Response): List<String> =
        (refsAfterPage(page, currentRefs).keys - segmentIds).sorted()
}

/** Stores verified segments and puts their rows in front of the recent history. */
internal class SealedHistory(
    private val dao: HistorySegmentDao,
    private val coreCall: CoreJsonCaller,
) {
    private class SealedRows(val key: List<JsonElement?>, val rows: JsonArray)

    /** The last projected rows, kept in memory because sealed months rarely change. */
    @Volatile private var cached: SealedRows? = null

    /** Calls Core and completes the history of every reduced sealed snapshot. */
    val completingCoreCall: CoreJsonCaller = { operation, input ->
        val output = coreCall(operation, input)
        if (operation == REDUCE && "\"$SEGMENTS_FIELD\"" in output) {
            complete(parse(input), parse(output))?.toString() ?: output
        } else {
            output
        }
    }

    fun heldFor(snapshot: JsonObject?) =
        HeldSegments(dao.historySegmentIds().toSet(), segmentRefs(snapshot))

    /** Refuses a page whose sealed history is not complete and verified. */
    suspend fun storeForPage(
        page: SyncV2Response,
        snapshot: JsonObject?,
        bodies: Map<String, JsonObject>,
    ) {
        val refs = refsAfterPage(page, segmentRefs(snapshot))
        if (refs.isEmpty()) return
        val held = dao.historySegmentIds().toSet()
        for ((segmentId, ref) in refs) {
            if (segmentId in held) continue
            val body = bodies[segmentId] ?: throw IOException("Sealed history is incomplete")
            val request = buildJsonObject {
                put("segments", JsonArray(listOf(body)))
                put("expectedRefs", JsonArray(listOf(ref)))
            }
            coreCall(PROJECT_SEGMENTS, request.toString())
            dao.insertHistorySegment(HistorySegmentEntity.of(segmentId, body.toString()))
        }
    }

    suspend fun keepOnly(segmentIds: Set<String>) {
        val unused = dao.historySegmentIds() - segmentIds
        if (unused.isNotEmpty()) dao.deleteHistorySegments(unused)
    }

    /** Returns null, so the recent history stays alone, when a segment is missing. */
    private fun complete(input: JsonObject, projection: JsonObject): JsonObject? {
        val snapshot = input["snapshot"] as? JsonObject ?: return null
        val refs = segmentRefs(snapshot)
        if (!dao.historySegmentIds().containsAll(refs.keys)) return null
        if (projection["historyRequiredEventIds"] != null) {
            return parse(coreCall(REDUCE, JsonObject(input + ("segments" to bodies(refs))).toString()))
        }
        // Sealing archives only sessions that ended before every retained session started.
        val history = project(snapshot, input.getValue("events").jsonArray, refs) +
            projection["history"]?.jsonArray.orEmpty()
        return JsonObject(projection + ("history" to JsonArray(history)))
    }

    private fun project(
        snapshot: JsonObject,
        events: JsonArray,
        refs: Map<String, JsonElement>,
    ): JsonArray {
        // Only a rename changes sealed rows. A pending one depends on the events around it.
        val renaming = events.any {
            it.jsonObject["action"]?.jsonObject?.get("type") == JsonPrimitive("task.rename")
        }
        val key = listOf(JsonObject(refs), snapshot["renames"]) +
            if (renaming) listOf(snapshot["vectorClock"], events) else emptyList()
        cached?.takeIf { it.key == key }?.let { return it.rows }
        val request = buildJsonObject {
            put("segments", bodies(refs))
            put("expectedRefs", JsonArray(refs.values.toList()))
            put("snapshot", snapshot)
            put("events", events)
        }
        val rows = parse(coreCall(PROJECT_SEGMENTS, request.toString())).getValue("history").jsonArray
        cached = SealedRows(key, rows)
        return rows
    }

    private fun bodies(refs: Map<String, JsonElement>): JsonArray {
        val stored = dao.historySegments().associateBy { it.segmentId }
        return JsonArray(refs.keys.map { parse(stored.getValue(it).bodyJson()) })
    }

    private fun parse(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
}
