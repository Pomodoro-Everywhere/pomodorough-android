package me.egigoka.pomodorough.data

import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.egigoka.pomodorough.core.SharedCoreInputTooLargeException
import me.egigoka.pomodorough.data.local.HistorySegmentDao
import me.egigoka.pomodorough.data.local.HistorySegmentEntity

private const val REDUCE = "eventLog.reduce.v1"
private const val PROJECT_SEGMENTS = "eventLog.projectSegments.v1"
private const val SEGMENTS_FIELD = "historySegments"

/** Leaves room for the snapshot and the events in each projection call. */
private const val MAX_PROJECTED_SEGMENT_CHARS = 4 * 1024 * 1024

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
    private val maxProjectedChars: Int = MAX_PROJECTED_SEGMENT_CHARS,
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
        if (!dao.historySegmentIds().containsAll(segmentRefs(snapshot).keys)) return null
        val completed = restoreRequired(input, projection)
        // Sealing archives only sessions that ended before every retained session started.
        val history = project(
            snapshot,
            input.getValue("events").jsonArray,
            completed[SEGMENTS_FIELD]?.jsonArray ?: JsonArray(emptyList()),
        ) + completed["history"]?.jsonArray.orEmpty()
        return JsonObject(completed + ("history" to JsonArray(history)))
    }

    /**
     * Gives Core the sealed months that a late event reaches, until it asks for no more.
     * When they do not fit in one request, the last projection stays valid and the event waits.
     */
    private fun restoreRequired(input: JsonObject, projection: JsonObject): JsonObject {
        var current = projection
        var required = requiredSegmentIds(current)
        while (required.isNotEmpty()) {
            val request = JsonObject(input + ("segments" to bodies(required)))
            current = try {
                parse(coreCall(REDUCE, request.toString()))
            } catch (_: SharedCoreInputTooLargeException) {
                // expected-silent: Core reports the event as waiting for archived history.
                return current
            }
            val next = requiredSegmentIds(current)
            check(next.isEmpty() || next.size > required.size) { "Core asks for the same sealed months again" }
            required = next
        }
        return current
    }

    private fun requiredSegmentIds(projection: JsonObject): List<String> =
        projection["historyRequiredSegmentIds"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }

    /** The rows of the months that are still sealed, oldest first. */
    private fun project(snapshot: JsonObject, events: JsonArray, refs: JsonArray): JsonArray {
        if (refs.isEmpty()) return refs
        val key = listOf(refs, renamingInputs(snapshot, events))
        cached?.takeIf { it.key == key }?.let { return it.rows }
        var batchCount = 0
        val rows = batches(refs).flatMap { batch ->
            batchCount += 1
            val request = buildJsonObject {
                put("segments", JsonArray(batch.values.toList()))
                put("expectedRefs", JsonArray(batch.keys.toList()))
                put(SEGMENTS_FIELD, refs)
                put("snapshot", snapshot)
                put("events", events)
            }
            parse(coreCall(PROJECT_SEGMENTS, request.toString())).getValue("history").jsonArray
        }.toList()
        val ordered = if (batchCount > 1) rows.sortedWith(compareBy({ it.text("endedAt") }, { it.text("timerId") })) else rows
        return JsonArray(ordered).also { cached = SealedRows(key, it) }
    }

    /** Only renames change sealed rows. They depend on the tasks and on the task events around them. */
    private fun renamingInputs(snapshot: JsonObject, events: JsonArray): JsonArray? {
        val taskEvents = events.filter { it.actionType().startsWith("task.") }
        val renames = snapshot["renames"]
        if ((renames as? JsonObject).isNullOrEmpty() && taskEvents.none { it.actionType() == "task.rename" }) return null
        return JsonArray(
            listOf(renames, snapshot["tasks"], snapshot["vectorClock"]).map { it ?: JsonNull } + JsonArray(taskEvents),
        )
    }

    /** Splits the months so that each projection call fits in the input limit of Core. */
    private fun batches(refs: JsonArray): Sequence<Map<JsonElement, JsonObject>> = sequence {
        val stored = dao.historySegments().associateBy { it.segmentId }
        var batch = LinkedHashMap<JsonElement, JsonObject>()
        var batchChars = 0
        for (ref in refs) {
            val body = stored.getValue(ref.text("segmentId")).bodyJson()
            if (batch.isNotEmpty() && batchChars + body.length > maxProjectedChars) {
                yield(batch)
                batch = LinkedHashMap()
                batchChars = 0
            }
            batch[ref] = parse(body)
            batchChars += body.length
        }
        if (batch.isNotEmpty()) yield(batch)
    }

    private fun bodies(segmentIds: List<String>): JsonArray {
        val stored = dao.historySegments().associateBy { it.segmentId }
        return JsonArray(segmentIds.map { parse(stored.getValue(it).bodyJson()) })
    }

    private fun JsonElement.text(field: String): String = jsonObject.getValue(field).jsonPrimitive.content

    private fun JsonElement.actionType(): String = jsonObject.getValue("action").text("type")

    private fun parse(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
}
