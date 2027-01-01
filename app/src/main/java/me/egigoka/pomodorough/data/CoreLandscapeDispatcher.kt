package me.egigoka.pomodorough.data

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

enum class LandscapeRange { Day, Week, Month, Quarter, Year }

data class LandscapeSpan(
    val start: String,
    val end: String,
    val startDate: LocalDate,
    val endDateExclusive: LocalDate,
)

data class LandscapePoint(val x: Int, val y: Int)

sealed interface LandscapePeak {
    val x: Int
    val y: Int
    val elapsedMs: Long

    data class Session(
        val historyId: String,
        val startedAt: String?,
        val endedAt: String,
        override val elapsedMs: Long,
        override val x: Int,
        override val y: Int,
    ) : LandscapePeak

    data class Span(
        val span: Int,
        val sessions: Int,
        override val elapsedMs: Long,
        val longestHistoryId: String?,
        override val x: Int,
        override val y: Int,
    ) : LandscapePeak
}

data class LandscapeResult(
    val windowStart: String,
    val windowEnd: String,
    val near: List<LandscapePoint>,
    val far: List<LandscapePoint>,
    val peaks: List<LandscapePeak>,
)

internal const val LandscapeCoordMax = 10_000

/**
 * LANDSCAPE.md: builds DST-safe local-calendar spans (1..62 spans, each 22h..31d+2h).
 * Core knows no time zone, so the platform computes UTC instants from local midnights.
 */
fun buildLandscapeSpans(
    range: LandscapeRange,
    anchorDate: LocalDate,
    zone: ZoneId,
): List<LandscapeSpan> = when (range) {
    LandscapeRange.Day -> listOf(daySpan(anchorDate, zone))
    LandscapeRange.Week -> {
        val start = anchorDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        (0L until 7L).map { offset -> daySpan(start.plusDays(offset), zone) }
    }
    LandscapeRange.Month -> {
        val month = YearMonth.from(anchorDate)
        (1..month.lengthOfMonth()).map { day -> daySpan(month.atDay(day), zone) }
    }
    LandscapeRange.Quarter -> {
        val endWeekStart = anchorDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val firstWeekStart = endWeekStart.minusWeeks(12)
        (0L until 13L).map { w ->
            val s = firstWeekStart.plusWeeks(w)
            localSpan(s, s.plusWeeks(1), zone)
        }
    }
    LandscapeRange.Year -> {
        val year = anchorDate.year
        (1..12).map { m ->
            val ym = YearMonth.of(year, m)
            localSpan(ym.atDay(1), ym.plusMonths(1).atDay(1), zone)
        }
    }
}

private fun daySpan(date: LocalDate, zone: ZoneId): LandscapeSpan =
    localSpan(date, date.plusDays(1), zone)

private fun localSpan(startDate: LocalDate, endDateExclusive: LocalDate, zone: ZoneId): LandscapeSpan =
    LandscapeSpan(
        start = startDate.atStartOfDay(zone).toInstant().toString(),
        end = endDateExclusive.atStartOfDay(zone).toInstant().toString(),
        startDate = startDate,
        endDateExclusive = endDateExclusive,
    )

/** LANDSCAPE.md: delegates all ridge/peak computation strictly to Core `history.landscape.v1`. */
internal class CoreLandscapeDispatcher(
    private val dispatch: (String, String) -> JsonElement,
) {
    private val json = Json { explicitNulls = false }

    fun landscape(spans: List<LandscapeSpan>, history: List<HistoryItem>): LandscapeResult? {
        if (spans.isEmpty() || spans.size > 62) return null
        val payload = buildJsonObject {
            put("spans", buildJsonArray {
                spans.forEach { span ->
                    add(buildJsonObject {
                        put("start", span.start)
                        put("end", span.end)
                    })
                }
            })
            put("history", json.encodeToJsonElement(history.map { it.forCoreHistory() }))
        }
        // expected-silent: Core validation errors return null so the UI renders calm flat land.
        val response = runCatching { dispatch(Operation, payload.toString()).jsonObject }.getOrNull() ?: return null
        return decodeLandscapeResult(response)
    }

    private companion object {
        const val Operation = "history.landscape.v1"
    }
}

internal fun decodeLandscapeResult(obj: JsonObject): LandscapeResult? {
    if (obj["schemaVersion"]?.jsonPrimitive?.intOrNull != 1) return null
    val window = obj["window"]?.jsonObject ?: return null
    val start = window["start"]?.jsonPrimitive?.content ?: return null
    val end = window["end"]?.jsonPrimitive?.content ?: return null
    val near = decodePoints(obj["near"]?.jsonArray ?: return null) ?: return null
    val far = decodePoints(obj["far"]?.jsonArray ?: return null) ?: return null
    val peaks = decodePeaks(obj["peaks"]?.jsonArray ?: return null) ?: return null
    return LandscapeResult(start, end, near, far, peaks)
}

private fun decodePoints(array: JsonArray): List<LandscapePoint>? = buildList(array.size) {
    for (element in array) {
        val pair = element as? JsonArray ?: return null
        if (pair.size != 2) return null
        val x = pair[0].jsonPrimitive.intOrNull ?: return null
        val y = pair[1].jsonPrimitive.intOrNull ?: return null
        if (x !in 0..LandscapeCoordMax || y !in 0..LandscapeCoordMax) return null
        add(LandscapePoint(x, y))
    }
}

private fun decodePeaks(array: JsonArray): List<LandscapePeak>? = buildList(array.size) {
    for (element in array) {
        val peak = (element as? JsonObject)?.let(::decodePeak) ?: return null
        add(peak)
    }
}

private fun decodePeak(obj: JsonObject): LandscapePeak? {
    val x = obj["x"]?.jsonPrimitive?.intOrNull ?: return null
    val y = obj["y"]?.jsonPrimitive?.intOrNull ?: return null
    val elapsedMs = obj["elapsedMs"]?.jsonPrimitive?.longOrNull ?: return null
    val historyId = obj["historyId"]?.jsonPrimitive?.takeIf { it.isString }?.content
    if (historyId != null) {
        val startedAt = obj["startedAt"]?.jsonPrimitive?.takeIf { it.isString }?.content
        val endedAt = obj["endedAt"]?.jsonPrimitive?.takeIf { it.isString }?.content ?: return null
        return LandscapePeak.Session(historyId, startedAt, endedAt, elapsedMs, x, y)
    }
    val span = obj["span"]?.jsonPrimitive?.intOrNull ?: return null
    val sessions = obj["sessions"]?.jsonPrimitive?.intOrNull ?: return null
    val longest = obj["longestHistoryId"]?.jsonPrimitive?.takeIf { it.isString }?.content
    return LandscapePeak.Span(span, sessions, elapsedMs, longest, x, y)
}
