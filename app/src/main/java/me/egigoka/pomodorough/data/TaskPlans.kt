package me.egigoka.pomodorough.data

import android.content.SharedPreferences
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.egigoka.pomodorough.data.local.PendingTaskPlanEntity
import me.egigoka.pomodorough.data.local.TaskPlanDao
import me.egigoka.pomodorough.data.local.TaskPlanEntity
import me.egigoka.pomodorough.data.local.TaskPlanMetaEntity

@Serializable
data class TaskPlanRecord(
    val taskId: String,
    val day: String?,
    val rank: Long,
    val estimate: Int?,
    val editId: String,
    val updatedAtMs: Long,
)

@Serializable
data class TodayPlannedTask(
    val taskId: String,
    val estimate: Int? = null,
    val carried: Boolean = false,
)

@Serializable
data class LaterPlannedTask(
    val taskId: String,
    val estimate: Int? = null,
    val day: String? = null,
)

@Serializable
data class TaskPlanRequest(val changes: List<TaskPlanRecord>)

@Serializable
data class TaskPlanResponse(val plans: List<TaskPlanRecord>)

@Serializable
internal data class CorePlanDayOutput(
    val schemaVersion: Int,
    val today: List<TodayPlannedTask>,
    val later: List<LaterPlannedTask>,
    val plans: List<TaskPlanRecord>,
    val edits: List<TaskPlanRecord>,
)

internal sealed interface DayPlanAction {
    data class Plan(
        val taskId: String,
        val position: String,
        val anchorTaskId: String? = null,
    ) : DayPlanAction

    data class Unplan(val taskId: String) : DayPlanAction
    data class Estimate(val taskId: String, val estimate: Int?) : DayPlanAction
    data class Rename(val taskId: String, val newTaskId: String) : DayPlanAction
    data class Adopt(val planned: List<String>, val estimates: Map<String, Int>) : DayPlanAction
}

internal data class DayPlanChange(
    val changeId: String,
    val nowMs: Long,
    val action: DayPlanAction,
)

/** DAY_PLAN.md: Core owns all day plan ordering, ranking, carryover, and merge rules. */
internal class CoreTaskPlanDispatcher(
    private val dispatch: (String, String) -> JsonElement,
) {
    private val strictJson = Json { ignoreUnknownKeys = false }

    fun planDay(
        today: String,
        tasks: List<FocusTask>,
        completedTaskIds: Set<String>,
        plans: List<TaskPlanRecord>,
        change: DayPlanChange? = null,
    ): CorePlanDayOutput {
        val payload = buildJsonObject {
            put("today", today)
            put("tasks", buildJsonArray {
                tasks.forEach { task ->
                    add(buildJsonObject {
                        put("id", task.id)
                        put("done", task.id in completedTaskIds)
                    })
                }
            })
            put("plans", encodePlanList(plans))
            put("change", change?.let(::encodeChange) ?: JsonNull)
        }.toString()
        val output = try {
            strictJson.decodeFromJsonElement(CorePlanDayOutput.serializer(), dispatch(PlanDayOperation, payload))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw CoreProjectionException.InvalidOutput("Could not decode Shared Core task.planDay.v1", error)
        }
        if (output.schemaVersion != 1) {
            throw CoreProjectionException.InvalidOutput("Unsupported task.planDay.v1 schemaVersion")
        }
        return output
    }

    fun mergePlans(
        taskIds: List<String>,
        plans: List<TaskPlanRecord>,
        changes: List<TaskPlanRecord>,
        nowMs: Long,
    ): List<TaskPlanRecord> {
        val payload = buildJsonObject {
            put("taskIds", buildJsonArray { taskIds.forEach { add(JsonPrimitive(it)) } })
            put("plans", encodePlanList(plans))
            put("changes", encodePlanList(changes))
            put("nowMs", nowMs)
        }.toString()
        return try {
            strictJson.decodeFromJsonElement(
                kotlinx.serialization.builtins.ListSerializer(TaskPlanRecord.serializer()),
                dispatch(MergePlansOperation, payload),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw CoreProjectionException.InvalidOutput("Could not decode Shared Core task.plans.v1", error)
        }
    }

    private fun encodeChange(change: DayPlanChange): JsonObject = buildJsonObject {
        put("changeId", change.changeId)
        put("nowMs", change.nowMs)
        put("action", encodeAction(change.action))
    }

    private fun encodeAction(action: DayPlanAction): JsonObject = when (action) {
        is DayPlanAction.Plan -> buildJsonObject {
            put("type", "plan")
            put("taskId", action.taskId)
            put("position", action.position)
            put("anchorTaskId", action.anchorTaskId?.let(::JsonPrimitive) ?: JsonNull)
        }
        is DayPlanAction.Unplan -> buildJsonObject {
            put("type", "unplan")
            put("taskId", action.taskId)
        }
        is DayPlanAction.Estimate -> buildJsonObject {
            put("type", "estimate")
            put("taskId", action.taskId)
            put("estimate", action.estimate?.let(::JsonPrimitive) ?: JsonNull)
        }
        is DayPlanAction.Rename -> buildJsonObject {
            put("type", "rename")
            put("taskId", action.taskId)
            put("newTaskId", action.newTaskId)
        }
        is DayPlanAction.Adopt -> buildJsonObject {
            put("type", "adopt")
            put("planned", buildJsonArray { action.planned.forEach { add(JsonPrimitive(it)) } })
            put("estimates", buildJsonArray {
                action.estimates.forEach { (id, count) ->
                    add(buildJsonObject {
                        put("taskId", id)
                        put("estimate", count)
                    })
                }
            })
        }
    }

    private fun encodePlanList(plans: List<TaskPlanRecord>): JsonArray = buildJsonArray {
        plans.forEach { plan ->
            add(buildJsonObject {
                put("taskId", plan.taskId)
                put("day", plan.day?.let(::JsonPrimitive) ?: JsonNull)
                put("rank", plan.rank)
                put("estimate", plan.estimate?.let(::JsonPrimitive) ?: JsonNull)
                put("editId", plan.editId)
                put("updatedAtMs", plan.updatedAtMs)
            })
        }
    }

    internal companion object {
        const val PlanDayOperation = "task.planDay.v1"
        const val MergePlansOperation = "task.plans.v1"
    }
}

/** Room-backed day plan store and outbox. Only accessed under the repository workspace lock. */
internal class TaskPlanStore(
    private val dao: TaskPlanDao,
    private val legacyPreferences: SharedPreferences,
    private val core: CoreTaskPlanDispatcher,
) {
    private var scope: String = ""
    private var meta: TaskPlanMetaEntity = TaskPlanMetaEntity(scope = "")
    var plans: List<TaskPlanRecord> = emptyList()
        private set
    var pending: Map<String, TaskPlanRecord> = emptyMap()
        private set
    var todayList: List<TodayPlannedTask> = emptyList()
        private set
    var laterList: List<LaterPlannedTask> = emptyList()
        private set

    val incarnation: String? get() = meta.incarnation

    suspend fun open(
        nextScope: String,
        today: String,
        tasks: List<FocusTask>,
        completedTaskIds: Set<String>,
        nowMs: Long,
        adoptLocal: Boolean = false,
        reset: Boolean = false,
    ) {
        if (reset) {
            if (scope.isNotEmpty() && scope != nextScope) dao.clearTaskPlanScope(scope)
            dao.clearTaskPlanScope(nextScope)
            val resetMeta = TaskPlanMetaEntity(scope = nextScope, adopted = true)
            dao.upsertTaskPlanMeta(resetMeta)
            scope = nextScope
            meta = resetMeta
            plans = emptyList()
            pending = emptyMap()
            refreshLists(today, tasks, completedTaskIds)
            return
        }
        if (adoptLocal && scope.startsWith("device:") && scope != nextScope) {
            dao.adoptDevicePlanScope(scope, nextScope)
        }
        scope = nextScope
        meta = dao.taskPlanMeta(nextScope) ?: TaskPlanMetaEntity(scope = nextScope)
        plans = dao.taskPlans(nextScope).map(TaskPlanEntity::toModel)
        pending = dao.pendingTaskPlans(nextScope).associate { it.taskId to it.toModel() }
        if (!meta.adopted) {
            adoptLegacyBoard(nextScope, today, tasks, completedTaskIds, nowMs)
        } else {
            refreshLists(today, tasks, completedTaskIds)
        }
    }

    suspend fun applyAction(
        today: String,
        tasks: List<FocusTask>,
        completedTaskIds: Set<String>,
        action: DayPlanAction,
        nowMs: Long,
    ): Boolean {
        if (scope.isEmpty()) return false
        val change = DayPlanChange(UUID.randomUUID().toString(), nowMs, action)
        val result = core.planDay(today, tasks, completedTaskIds, plans, change)
        commitOutput(result, nextMeta = null)
        return result.edits.isNotEmpty()
    }

    fun planEdits(
        today: String,
        tasks: List<FocusTask>,
        completedTaskIds: Set<String>,
        action: DayPlanAction,
        nowMs: Long,
    ): List<TaskPlanRecord> {
        if (scope.isEmpty()) return emptyList()
        val change = DayPlanChange(UUID.randomUUID().toString(), nowMs, action)
        return core.planDay(today, tasks, completedTaskIds, plans, change).edits
    }

    suspend fun installEventLogPlans(
        nextPlans: List<TaskPlanRecord>,
        today: String,
        tasks: List<FocusTask>,
        completedTaskIds: Set<String>,
    ) {
        if (scope.isEmpty()) return
        val normalized = nextPlans.map(EventLogRuntime::normalizePlanEditId)
        dao.replaceEventLogPlans(scope, normalized.map { TaskPlanEntity.from(scope, it) })
        plans = normalized
        pending = emptyMap()
        refreshLists(today, tasks, completedTaskIds)
    }

    fun refreshLists(today: String, tasks: List<FocusTask>, completedTaskIds: Set<String>) {
        val result = core.planDay(today, tasks, completedTaskIds, plans, change = null)
        todayList = result.today
        laterList = result.later
    }

    suspend fun bindIncarnation(accountIncarnation: String) {
        if (scope.isEmpty()) return
        val current = meta.incarnation
        if (current == accountIncarnation) return
        if (current != null) {
            dao.clearTaskPlanScope(scope)
            plans = emptyList()
            pending = emptyMap()
        }
        val next = meta.copy(incarnation = accountIncarnation)
        dao.upsertTaskPlanMeta(next)
        meta = next
    }

    fun uploadRequest(serverTaskIds: Set<String>): TaskPlanRequest {
        val batch = pending.values.asSequence()
            .filter { it.taskId in serverTaskIds }
            .take(MaxBatchSize)
            .toList()
        return TaskPlanRequest(batch)
    }

    suspend fun receiveSync(
        sent: TaskPlanRequest,
        response: TaskPlanResponse,
        activeTaskIds: Set<String>,
        serverTaskIds: Set<String>,
        today: String,
        tasks: List<FocusTask>,
        completedTaskIds: Set<String>,
        nowMs: Long,
    ): Boolean {
        if (scope.isEmpty()) return false
        val returnedById = response.plans.associateBy { it.taskId }
        val confirmedIds = sent.changes
            .filter { it.taskId in returnedById && pending[it.taskId] == it }
            .map { it.taskId }
            .toSet()
        val droppedIds = pending.keys.filter { it !in activeTaskIds && it !in serverTaskIds }.toSet()
        val remainingPending = pending - confirmedIds - droppedIds
        val unionIds = (activeTaskIds + serverTaskIds + response.plans.map { it.taskId } + remainingPending.keys)
            .toList()
        val merged = mergeWithPending(unionIds, response.plans, remainingPending.values.toList(), nowMs)
        dao.commitDayPlanSync(
            scope = scope,
            mergedPlans = merged.map { TaskPlanEntity.from(scope, it) },
            removedPendingTaskIds = (confirmedIds + droppedIds).toList(),
        )
        plans = merged
        pending = remainingPending
        refreshLists(today, tasks, completedTaskIds)
        return sent.changes.size == MaxBatchSize &&
            sent.changes.none { it.taskId in remainingPending } &&
            remainingPending.keys.any { it in serverTaskIds }
    }

    suspend fun clear() {
        if (scope.isNotEmpty()) dao.clearTaskPlanScope(scope)
        scope = ""
        meta = TaskPlanMetaEntity(scope = "")
        plans = emptyList()
        pending = emptyMap()
        todayList = emptyList()
        laterList = emptyList()
    }

    private suspend fun adoptLegacyBoard(
        workspace: String,
        today: String,
        tasks: List<FocusTask>,
        completedTaskIds: Set<String>,
        nowMs: Long,
    ) {
        val taskIds = tasks.map { it.id }.toSet()
        val action = readLegacyAdoption(workspace, today, taskIds)
        val change = if (action.planned.isEmpty() && action.estimates.isEmpty()) null
        else DayPlanChange(UUID.randomUUID().toString(), nowMs, action)
        val result = core.planDay(today, tasks, completedTaskIds, plans, change)
        commitOutput(result, nextMeta = meta.copy(adopted = true))
    }

    private fun readLegacyAdoption(workspace: String, today: String, taskIds: Set<String>): DayPlanAction.Adopt {
        val order = legacyPreferences.getString("order:$workspace", legacyPreferences.getString("order", null))
            ?.split(",")
            .orEmpty()
        val pinned = legacyPreferences.getStringSet("today:$workspace", null).orEmpty()
            .takeIf { legacyPreferences.getString("day:$workspace", null) == today }
            .orEmpty()
            .filter { it in taskIds }
        val rank = order.withIndex().associate { it.value to it.index }
        val orderedPlanned = pinned.sortedBy { rank[it] ?: Int.MAX_VALUE }
        val estimates = taskIds.mapNotNull { id ->
            val value = legacyPreferences.getInt("estimate:$workspace:$id", 0)
            if (value in 1..12) id to value else null
        }.toMap()
        return DayPlanAction.Adopt(orderedPlanned, estimates)
    }

    private suspend fun commitOutput(result: CorePlanDayOutput, nextMeta: TaskPlanMetaEntity?) {
        val planEntities = result.plans.map { TaskPlanEntity.from(scope, it) }
        val editEntities = result.edits.map { PendingTaskPlanEntity.from(scope, it) }
        dao.commitDayPlanMutation(scope, planEntities, editEntities, nextMeta)
        plans = result.plans
        pending = pending + result.edits.associateBy { it.taskId }
        if (nextMeta != null) meta = nextMeta
        todayList = result.today
        laterList = result.later
    }

    private fun mergeWithPending(
        taskIds: List<String>,
        serverPlans: List<TaskPlanRecord>,
        localEdits: List<TaskPlanRecord>,
        nowMs: Long,
    ): List<TaskPlanRecord> {
        if (localEdits.isEmpty()) return serverPlans
        val mergeNowMs = maxOf(nowMs, localEdits.maxOf { it.updatedAtMs })
            .coerceIn(1L, SyncWireBounds.MaxSafeInteger)
        var current = serverPlans
        localEdits.chunked(MaxBatchSize).forEach { chunk ->
            current = core.mergePlans(taskIds, current, chunk, mergeNowMs)
        }
        return current
    }

    internal companion object {
        const val MaxBatchSize = 256
    }
}
