package me.egigoka.pomodorough.data

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object StartParseAction {
    const val StartFocus = "startFocus"
    const val StartBreak = "startBreak"
    const val Plan = "plan"
    const val Pause = "pause"
    const val Resume = "resume"
    const val Finish = "finish"
    const val Cancel = "cancel"
    const val Skip = "skip"
    const val None = "none"
}

object StartParseReason {
    const val Empty = "empty"
    const val MissingTitle = "missingTitle"
    const val InvalidTitle = "invalidTitle"
    const val TimerActive = "timerActive"
    const val NoActiveTimer = "noActiveTimer"
}

@Serializable
data class StartParseTask(
    val taskId: String,
    val title: String,
    val isNew: Boolean,
)

@Serializable
data class StartParseResult(
    val schemaVersion: Int,
    val action: String,
    val reason: String? = null,
    val phase: String? = null,
    val plannedDurationMs: Long? = null,
    val openEnded: Boolean = false,
    val task: StartParseTask? = null,
    val position: String? = null,
    val matches: List<String> = emptyList(),
)

internal data class CoreStartParseInput(
    val text: String,
    val tasks: List<FocusTask>,
    val completedTaskIds: Set<String>,
    val selectedTaskId: String?,
    val nextBreakPhase: String,
    val timerStatus: String,
)

/** START_TEXT.md: delegates all typed-start parsing to Core `start.parse.v1`. */
internal class CoreStartParseDispatcher(
    private val dispatch: (String, String) -> JsonElement,
) {
    private val strictJson = Json { ignoreUnknownKeys = false }

    fun parse(input: CoreStartParseInput): StartParseResult {
        val payload = buildJsonObject {
            put("text", input.text)
            put("tasks", buildJsonArray {
                input.tasks.forEach { task ->
                    add(buildJsonObject {
                        put("id", task.id)
                        put("title", task.title)
                        put("done", task.id in input.completedTaskIds)
                    })
                }
            })
            put("selectedTaskId", input.selectedTaskId?.let(::JsonPrimitive) ?: JsonNull)
            put("nextBreakPhase", input.nextBreakPhase)
            put("timerStatus", input.timerStatus)
        }.toString()
        val decoded = try {
            strictJson.decodeFromJsonElement(
                StartParseResult.serializer(),
                dispatch(Operation, payload),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw CoreProjectionException.InvalidOutput("Could not decode Shared Core start.parse.v1", error)
        }
        if (decoded.schemaVersion != 1) {
            throw CoreProjectionException.InvalidOutput("Shared Core returned unsupported start.parse schemaVersion")
        }
        return decoded
    }

    internal companion object {
        const val Operation = "start.parse.v1"
    }
}
