package me.egigoka.pomodorough.data

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

@Serializable
private data class CoreBreakLengthOutput(
    val schemaVersion: Int,
    val durationMs: Long,
)

/**
 * OPEN_ENDED_FOCUS.md: asks Shared Core how long the next break is, scaling
 * after an open-ended focus without duplicating the scale rule in the client.
 */
internal class CoreBreakLengthDispatcher(
    private val dispatch: (String, String) -> JsonElement,
) {
    private val wireJson = Json { explicitNulls = false }
    private val strictJson = Json { ignoreUnknownKeys = false }

    fun durationMs(
        breakPhase: String,
        durationsMs: DurationsMs,
        history: List<HistoryItem>,
    ): Long {
        require(breakPhase == TimerPhase.ShortBreak || breakPhase == TimerPhase.LongBreak) {
            "breakPhase must be short_break or long_break"
        }
        val cleanedHistory = history.map(HistoryItem::forCoreHistory)
        val input = buildJsonObject {
            put("breakPhase", breakPhase)
            put("durationsMs", buildJsonObject {
                put(TimerPhase.Focus, durationsMs.focus)
                put(TimerPhase.ShortBreak, durationsMs.shortBreak)
                put(TimerPhase.LongBreak, durationsMs.longBreak)
            })
            put("history", wireJson.encodeToJsonElement(cleanedHistory))
        }.toString()
        val output = try {
            strictJson.decodeFromJsonElement(
                CoreBreakLengthOutput.serializer(),
                dispatch(Operation, input),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw CoreProjectionException.InvalidOutput("Could not decode Shared Core break length", error)
        }
        if (output.schemaVersion != 1 ||
            output.durationMs !in CoreProjectionDispatcher.CoreMinDurationMs..CoreProjectionDispatcher.CoreMaxDurationMs
        ) {
            throw CoreProjectionException.InvalidOutput("Shared Core returned invalid break length")
        }
        return output.durationMs
    }

    internal companion object {
        const val Operation = "timer.breakLength.v1"
    }
}
