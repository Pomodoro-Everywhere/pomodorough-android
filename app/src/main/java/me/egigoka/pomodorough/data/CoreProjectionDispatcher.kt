package me.egigoka.pomodorough.data

import java.nio.charset.StandardCharsets
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

internal data class DeviceOperation<T>(
    val deviceId: String,
    val value: T,
)

@Serializable
internal data class CoreProjectionBase(
    val canonicalTimer: CanonicalTimer? = null,
    val history: List<HistoryItem> = emptyList(),
    val tasks: List<FocusTask> = emptyList(),
    val durationsMs: DurationsMs = DurationsMs(),
    val autoStartBreaks: Boolean = false,
    val selectedTaskId: String? = null,
)

internal data class CoreProjectionPending(
    val commands: List<DeviceOperation<TimerCommand>> = emptyList(),
    val taskOperations: List<DeviceOperation<TaskOperation>> = emptyList(),
    val durationOperations: List<DeviceOperation<DurationOperation>> = emptyList(),
    val autoStartOperations: List<DeviceOperation<AutoStartOperation>> = emptyList(),
    val selectedTaskOperations: List<DeviceOperation<SelectedTaskOperation>> = emptyList(),
)

@Serializable
internal data class CoreTimerOutcome(
    val outcome: String,
    val reason: String,
)

@Serializable
internal data class CoreWinningOperationIds(
    val tasks: Map<String, String>,
    val durations: Map<String, String>,
    val autoStart: String?,
    val selectedTask: String?,
)

@Serializable
internal data class CoreProjectionResult(
    val canonicalTimer: CanonicalTimer?,
    val history: List<HistoryItem>,
    val tasks: List<FocusTask>,
    val durationsMs: DurationsMs,
    val autoStartBreaks: Boolean,
    val selectedTaskId: String?,
    val timerOutcomes: Map<String, CoreTimerOutcome>,
    val winningOperationIds: CoreWinningOperationIds,
) {
    fun requireApplied(command: TimerCommand): CoreProjectionResult {
        if (timerOutcomes[command.id]?.outcome != "applied") {
            throw CoreProjectionException.InvalidOutput("Shared Core rejected timer command ${command.id}")
        }
        return this
    }

    fun requireWinner(operation: TaskOperation): CoreProjectionResult {
        val projected = tasks.firstOrNull { it.id == operation.taskId }
        val expected = operation.title
            ?.takeIf { operation.type == TaskOperationType.Upsert }
            ?.let { FocusTask(operation.taskId, it) }
        if (winningOperationIds.tasks[operation.taskId] != operation.id || projected != expected) {
            throw CoreProjectionException.InvalidOutput("Shared Core returned invalid task winner")
        }
        return this
    }

    fun requireWinner(operation: DurationOperation): CoreProjectionResult {
        if (
            winningOperationIds.durations[operation.phase] != operation.id ||
            durationsMs.forPhase(operation.phase) != operation.durationMs
        ) {
            throw CoreProjectionException.InvalidOutput("Shared Core returned invalid duration winner")
        }
        return this
    }

    fun requireWinner(operation: AutoStartOperation): CoreProjectionResult {
        if (winningOperationIds.autoStart != operation.id || autoStartBreaks != operation.enabled) {
            throw CoreProjectionException.InvalidOutput("Shared Core returned invalid auto-start winner")
        }
        return this
    }

    fun requireWinner(operation: SelectedTaskOperation): CoreProjectionResult {
        if (
            winningOperationIds.selectedTask != operation.id ||
            selectedTaskId != operation.taskId
        ) {
            throw CoreProjectionException.InvalidOutput("Shared Core returned invalid selected-task winner")
        }
        return this
    }
}

/** R55-AV18: the IDs `projection.checkpoint.v1` folded into its checkpoint. */
@Serializable
internal data class CoreCheckpointFoldedIds(
    val commands: List<String>,
    val taskOperations: List<String>,
    val durationOperations: List<String>,
    val autoStartOperations: List<String>,
    val selectedTaskOperations: List<String>,
)

@Serializable
internal data class CoreCheckpointResult(
    val checkpoint: CoreProjectionBase,
    val folded: CoreCheckpointFoldedIds,
)

internal sealed class CoreProjectionException(message: String, cause: Throwable? = null) :
    Exception(message, cause) {
    class InvalidInput(message: String, cause: Throwable? = null) :
        CoreProjectionException(message, cause)

    class InvalidOutput(message: String, cause: Throwable? = null) :
        CoreProjectionException(message, cause)
}

internal class CoreProjectionDispatcher(
    private val dispatch: (String, String) -> JsonElement,
) {
    private val wireJson = Json { explicitNulls = false }
    private val strictJson = Json { ignoreUnknownKeys = false; explicitNulls = false }

    fun apply(
        base: CoreProjectionBase,
        pending: CoreProjectionPending,
        now: Instant,
    ): CoreProjectionResult {
        val useDelta = CoreHistoryDelta.canUseDelta(base, pending)
        val partitioned = if (useDelta) CoreHistoryDelta.partition(base, pending) else null
        val input = try {
            if (partitioned != null) {
                projectionInput(base, pending, now, historyField = "relevantHistory", history = partitioned.relevant)
            } else {
                projectionInput(base, pending, now)
            }
        } catch (error: CancellationException) {
            // A69 guard-first (A60 pattern): pure serialize, non-suspend
            // caller, so cancel cannot arise today; rethrow keeps convention.
            throw error
        } catch (error: Exception) {
            throw CoreProjectionException.InvalidInput("Could not serialize Shared Core projection", error)
        }
        val operation = if (partitioned != null) ProjectionDeltaOperation else ProjectionOperation
        val output = dispatch(operation, wireJson.encodeToString(input))
        val result = try {
            if (partitioned != null) {
                val delta = strictJson.decodeFromJsonElement(CoreProjectionDeltaResult.serializer(), output)
                toProjectionResult(delta, CoreHistoryDelta.merge(base.history, partitioned, delta.historyDelta))
            } else {
                strictJson.decodeFromJsonElement(CoreProjectionResult.serializer(), output)
            }
        } catch (error: CancellationException) {
            // A69 guard-first (A60 pattern): pure decode, non-suspend caller,
            // so cancel cannot arise today; rethrow keeps the convention.
            throw error
        } catch (error: Exception) {
            throw CoreProjectionException.InvalidOutput("Could not decode Shared Core projection", error)
        }
        validateResult(result, pending)
        return result
    }

    internal fun applyFull(
        base: CoreProjectionBase,
        pending: CoreProjectionPending,
        now: Instant,
    ): CoreProjectionResult {
        val input = serializeInput("projection") { projectionInput(base, pending, now) }
        val output = dispatch(ProjectionOperation, wireJson.encodeToString(input))
        val result = decodeOutput("projection") {
            strictJson.decodeFromJsonElement(CoreProjectionResult.serializer(), output)
        }
        validateResult(result, pending)
        return result
    }

    // R55-AV27: sends only relevantHistory to Core and merges historyDelta over untouched base rows.
    internal fun applyProjectionDelta(
        base: CoreProjectionBase,
        pending: CoreProjectionPending,
        now: Instant,
    ): CoreProjectionResult {
        val partitioned = CoreHistoryDelta.partition(base, pending)
        val input = serializeInput("projection") {
            projectionInput(base, pending, now, historyField = "relevantHistory", history = partitioned.relevant)
        }
        val output = dispatch(ProjectionDeltaOperation, wireJson.encodeToString(input))
        val delta = decodeOutput("projection") {
            strictJson.decodeFromJsonElement(CoreProjectionDeltaResult.serializer(), output)
        }
        val result = toProjectionResult(delta, CoreHistoryDelta.merge(base.history, partitioned, delta.historyDelta))
        validateResult(result, pending)
        return result
    }

    private fun toProjectionResult(
        delta: CoreProjectionDeltaResult,
        mergedHistory: List<HistoryItem>,
    ) = CoreProjectionResult(
        canonicalTimer = delta.canonicalTimer,
        history = mergedHistory,
        tasks = delta.tasks,
        durationsMs = delta.durationsMs,
        autoStartBreaks = delta.autoStartBreaks,
        selectedTaskId = delta.selectedTaskId,
        timerOutcomes = delta.timerOutcomes,
        winningOperationIds = delta.winningOperationIds,
    )

    // R55-AV18 / R55-AV27: folds pending rows into a checkpoint base using delta when rename-free.
    fun checkpoint(
        base: CoreProjectionBase,
        pending: CoreProjectionPending,
        now: Instant,
    ): CoreCheckpointResult = if (CoreHistoryDelta.canUseDelta(base, pending)) {
        checkpointProjectionDelta(base, pending, now)
    } else {
        checkpointFull(base, pending, now)
    }

    internal fun checkpointFull(
        base: CoreProjectionBase,
        pending: CoreProjectionPending,
        now: Instant,
    ): CoreCheckpointResult {
        val input = serializeInput("checkpoint") { projectionInput(base, pending, now) }
        val output = dispatch(CheckpointOperation, wireJson.encodeToString(input))
        val result = decodeOutput("checkpoint") {
            strictJson.decodeFromJsonElement(CoreCheckpointResult.serializer(), output)
        }
        validateCheckpoint(result, pending)
        return result
    }

    internal fun checkpointProjectionDelta(
        base: CoreProjectionBase,
        pending: CoreProjectionPending,
        now: Instant,
    ): CoreCheckpointResult {
        val partitioned = CoreHistoryDelta.partition(base, pending)
        val input = serializeInput("checkpoint") {
            projectionInput(base, pending, now, historyField = "relevantHistory", history = partitioned.relevant)
        }
        val output = dispatch(CheckpointDeltaOperation, wireJson.encodeToString(input))
        val delta = decodeOutput("checkpoint") {
            strictJson.decodeFromJsonElement(CoreCheckpointDeltaResult.serializer(), output)
        }
        val mergedHistory = CoreHistoryDelta.merge(base.history, partitioned, delta.historyDelta)
        val result = CoreCheckpointResult(
            checkpoint = CoreProjectionBase(
                canonicalTimer = delta.checkpoint.canonicalTimer,
                history = mergedHistory,
                tasks = delta.checkpoint.tasks,
                durationsMs = delta.checkpoint.durationsMs,
                autoStartBreaks = delta.checkpoint.autoStartBreaks,
                selectedTaskId = delta.checkpoint.selectedTaskId,
            ),
            folded = delta.folded,
        )
        validateCheckpoint(result, pending)
        return result
    }

    private inline fun serializeInput(label: String, build: () -> JsonObject): JsonObject = try {
        build()
    } catch (error: CancellationException) {
        // A69 guard-first (A60 pattern): pure serialize, non-suspend
        // caller, so cancel cannot arise today; rethrow keeps convention.
        throw error
    } catch (error: Exception) {
        throw CoreProjectionException.InvalidInput("Could not serialize Shared Core $label", error)
    }

    private inline fun <T> decodeOutput(label: String, decode: () -> T): T = try {
        decode()
    } catch (error: CancellationException) {
        // A69 guard-first (A60 pattern): pure decode, non-suspend caller,
        // so cancel cannot arise today; rethrow keeps the convention.
        throw error
    } catch (error: Exception) {
        throw CoreProjectionException.InvalidOutput("Could not decode Shared Core $label", error)
    }

    private fun projectionInput(
        base: CoreProjectionBase,
        pending: CoreProjectionPending,
        now: Instant,
        historyField: String = "history",
        history: List<HistoryItem> = base.history,
    ): JsonObject {
        val coreTimer = base.canonicalTimer?.takeUnless { timer ->
            history.any { it.timerId == timer.id }
        }
        val coreHistory = history.map(HistoryItem::forCoreHistory)
        return buildJsonObject {
            put("base", buildJsonObject {
                put("canonicalTimer", coreTimer?.let(wireJson::encodeToJsonElement) ?: JsonNull)
                put(historyField, wireJson.encodeToJsonElement(coreHistory))
                put("tasks", wireJson.encodeToJsonElement(base.tasks))
                put("durationsMs", buildJsonObject {
                    put(TimerPhase.Focus, base.durationsMs.focus)
                    put(TimerPhase.ShortBreak, base.durationsMs.shortBreak)
                    put(TimerPhase.LongBreak, base.durationsMs.longBreak)
                })
                put("autoStartBreaks", base.autoStartBreaks)
                put("selectedTaskId", base.selectedTaskId?.let(::JsonPrimitive) ?: JsonNull)
            })
            put("pending", buildJsonObject {
                put("commands", buildJsonArray {
                    pending.commands.forEach { add(operationJson(it)) }
                })
                put("taskOperations", buildJsonArray {
                    pending.taskOperations.forEach { add(operationJson(it)) }
                })
                put("durationOperations", buildJsonArray {
                    pending.durationOperations.forEach { add(operationJson(it)) }
                })
                put("autoStartOperations", buildJsonArray {
                    pending.autoStartOperations.forEach { add(operationJson(it)) }
                })
                put("selectedTaskOperations", buildJsonArray {
                    pending.selectedTaskOperations.forEach { add(operationJson(it)) }
                })
            })
            put("now", now.toString())
        }
    }

    private inline fun <reified T> operationJson(operation: DeviceOperation<T>): JsonObject {
        if (operation.deviceId.isBlank()) {
            throw CoreProjectionException.InvalidInput("Shared Core operation device ID is empty")
        }
        val encoded = wireJson.encodeToJsonElement(operation.value) as? JsonObject
            ?: throw CoreProjectionException.InvalidInput("Shared Core operation is not an object")
        return JsonObject(encoded + ("deviceId" to JsonPrimitive(operation.deviceId)))
    }

    private fun validateResult(result: CoreProjectionResult, pending: CoreProjectionPending) {
        validateState(
            CoreProjectionBase(
                result.canonicalTimer,
                result.history,
                result.tasks,
                result.durationsMs,
                result.autoStartBreaks,
                result.selectedTaskId,
            ),
        )
        val commandIds = pending.commands.map { it.value.id }
        if (commandIds.toSet().size != commandIds.size || result.timerOutcomes.keys != commandIds.toSet() ||
            result.timerOutcomes.values.any { it.outcome !in OutcomeValues }
        ) throw CoreProjectionException.InvalidOutput("Shared Core returned invalid timer outcomes")
        validateWinners(result, pending)
    }

    private fun validateState(state: CoreProjectionBase) {
        validateTimer(state.canonicalTimer)
        if (!hasValidHistory(state.history)) {
            throw CoreProjectionException.InvalidOutput("Shared Core returned invalid history")
        }
        if (!hasValidTasks(state.tasks)) {
            throw CoreProjectionException.InvalidOutput("Shared Core returned invalid tasks")
        }
        if (!validDuration(state.durationsMs.focus) ||
            !validDuration(state.durationsMs.shortBreak) ||
            !validDuration(state.durationsMs.longBreak)
        ) throw CoreProjectionException.InvalidOutput("Shared Core returned invalid durations")
        if (state.selectedTaskId != null && state.tasks.none { it.id == state.selectedTaskId }) {
            throw CoreProjectionException.InvalidOutput("Shared Core selected unavailable task")
        }
    }

    private fun hasValidHistory(history: List<HistoryItem>): Boolean {
        val ids = HashSet<String>(history.size * 2)
        val timerIds = HashSet<String>(history.size * 2)
        for (item in history) {
            if (!ids.add(item.id) || !timerIds.add(item.timerId) || !validHistory(item)) return false
        }
        return true
    }

    private fun hasValidTasks(tasks: List<FocusTask>): Boolean {
        val ids = HashSet<String>(tasks.size * 2)
        for (task in tasks) {
            if (!ids.add(task.id) || task.id.isBlank() || task.title.isBlank() ||
                task.title.toByteArray(StandardCharsets.UTF_8).size > 512
            ) return false
        }
        return true
    }

    // Folded IDs must be unique and name only items this call passed.
    private fun validateCheckpoint(result: CoreCheckpointResult, pending: CoreProjectionPending) {
        validateState(result.checkpoint)
        val folded = result.folded
        val valid = foldedSubset(folded.commands, pending.commands.map { it.value.id }) &&
            foldedSubset(folded.taskOperations, pending.taskOperations.map { it.value.id }) &&
            foldedSubset(folded.durationOperations, pending.durationOperations.map { it.value.id }) &&
            foldedSubset(folded.autoStartOperations, pending.autoStartOperations.map { it.value.id }) &&
            foldedSubset(folded.selectedTaskOperations, pending.selectedTaskOperations.map { it.value.id })
        if (!valid) throw CoreProjectionException.InvalidOutput("Shared Core returned invalid checkpoint IDs")
    }

    private fun foldedSubset(folded: List<String>, passed: List<String>): Boolean {
        if (folded.isEmpty()) return true
        val passedSet = passed.toHashSet()
        val seen = HashSet<String>(folded.size * 2)
        for (id in folded) {
            if (!seen.add(id) || id !in passedSet) return false
        }
        return true
    }

    private fun validateWinners(result: CoreProjectionResult, pending: CoreProjectionPending) {
        val taskGroups = pending.taskOperations.groupBy { it.value.taskId }
        val durationGroups = pending.durationOperations.groupBy { it.value.phase }
        if (result.winningOperationIds.tasks.keys != taskGroups.keys ||
            result.winningOperationIds.durations.keys != durationGroups.keys
        ) throw CoreProjectionException.InvalidOutput("Shared Core returned invalid winner keys")
        result.winningOperationIds.tasks.forEach { (taskId, operationId) ->
            val operation = taskGroups.getValue(taskId).firstOrNull { it.value.id == operationId }?.value
                ?: throw CoreProjectionException.InvalidOutput("Shared Core returned unknown task winner")
            val expected = operation.title
                ?.takeIf { operation.type == TaskOperationType.Upsert }
                ?.let { FocusTask(taskId, it) }
            if (result.tasks.firstOrNull { it.id == taskId } != expected) {
                throw CoreProjectionException.InvalidOutput("Shared Core returned inconsistent task winner")
            }
        }
        result.winningOperationIds.durations.forEach { (phase, operationId) ->
            val operation = durationGroups.getValue(phase).firstOrNull { it.value.id == operationId }?.value
                ?: throw CoreProjectionException.InvalidOutput("Shared Core returned unknown duration winner")
            if (result.durationsMs.forPhase(phase) != operation.durationMs) {
                throw CoreProjectionException.InvalidOutput("Shared Core returned inconsistent duration winner")
            }
        }
        val autoWinner = result.winningOperationIds.autoStart
        if (pending.autoStartOperations.isEmpty() != (autoWinner == null) || autoWinner != null &&
            pending.autoStartOperations.none { it.value.id == autoWinner && it.value.enabled == result.autoStartBreaks }
        ) throw CoreProjectionException.InvalidOutput("Shared Core returned invalid auto-start winner")
        val selectedWinner = result.winningOperationIds.selectedTask
        if (pending.selectedTaskOperations.isEmpty() != (selectedWinner == null) || selectedWinner != null &&
            pending.selectedTaskOperations.none { it.value.id == selectedWinner && it.value.taskId == result.selectedTaskId }
        ) throw CoreProjectionException.InvalidOutput("Shared Core returned invalid selected-task winner")
    }

    private fun validateTimer(timer: CanonicalTimer?) {
        if (timer == null) return
        val validOpen = timer.openEnded == null || (timer.openEnded == true && timer.phase == TimerPhase.Focus)
        val validStartedAt = timer.startedAt == null || runCatching { Instant.parse(timer.startedAt) }.isSuccess
        if (timer.id.isBlank() || timer.phase !in TimerPhase.all || timer.status !in TimerStatuses ||
            !validDuration(timer.plannedDurationMs) || !validOpen || !validStartedAt ||
            timer.elapsedAtAnchorMs !in 0..timer.elapsedLimitMs ||
            runCatching { Instant.parse(timer.anchorAt) }.isFailure
        ) throw CoreProjectionException.InvalidOutput("Shared Core returned invalid timer")
    }

    private fun validHistory(item: HistoryItem): Boolean {
        val validOpen = item.openEnded == null || (item.openEnded == true && item.phase == TimerPhase.Focus)
        if (item.id.isBlank() || item.timerId.isBlank() || item.phase !in TimerPhase.all ||
            item.status !in TerminalStatuses || !validDuration(item.plannedDurationMs) || !validOpen
        ) return false
        // Core 0.55.0 fills elapsedMs on every projected row, old rows included; the
        // history views count only this value, so a row without it fails closed.
        val elapsed = item.elapsedMs ?: return false
        if (elapsed !in 0..item.elapsedLimitMs) return false
        if (item.startedAt != null && runCatching { Instant.parse(item.startedAt) }.isFailure) return false
        val endedAt = item.endedAt
        if (endedAt != null && runCatching { Instant.parse(endedAt) }.isFailure) return false
        val completedAt = item.completedAt
        if (completedAt != null && completedAt != endedAt && runCatching { Instant.parse(completedAt) }.isFailure) {
            return false
        }
        return true
    }

    private fun validDuration(value: Long): Boolean = value in CoreMinDurationMs..CoreMaxDurationMs

    internal companion object {
        const val ProjectionOperation = "projection.apply.v2"
        const val ProjectionDeltaOperation = "projection.applyDelta.v1"
        const val CheckpointOperation = "projection.checkpoint.v1"
        const val CheckpointDeltaOperation = "projection.checkpointDelta.v1"
        const val CoreMinDurationMs = 60_000L
        const val CoreMaxDurationMs = 14_400_000L

        fun isProjectionOperation(operation: String): Boolean =
            operation == ProjectionOperation || operation == ProjectionDeltaOperation

        fun isCheckpointOperation(operation: String): Boolean =
            operation == CheckpointOperation || operation == CheckpointDeltaOperation
        val OutcomeValues = setOf("applied", "ignored", "rejected")
        val TimerStatuses = setOf(
            TimerStatus.Running,
            TimerStatus.Paused,
            TimerStatus.Completed,
            TimerStatus.Cancelled,
            TimerStatus.Superseded,
        )
        val TerminalStatuses = setOf(TimerStatus.Completed, TimerStatus.Cancelled, TimerStatus.Superseded)
    }
}
