package me.egigoka.pomodorough.data.iroh

import kotlinx.serialization.json.JsonElement
import me.egigoka.pomodorough.data.CoreTaskPlanDispatcher
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.SyncWireBounds
import me.egigoka.pomodorough.data.TaskPlanRecord
import me.egigoka.pomodorough.data.TaskPlanStore
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot
import me.egigoka.pomodorough.data.local.TaskPlanDao
import me.egigoka.pomodorough.data.local.TaskPlanEntity
import me.egigoka.pomodorough.data.local.TaskPlanMetaEntity

internal class IrohTaskPlanSync(
    private val dao: TaskPlanDao?,
    sharedCoreDispatch: (String, String) -> JsonElement,
    private val currentTimeMillis: () -> Long,
) {
    private val core = CoreTaskPlanDispatcher(sharedCoreDispatch)

    suspend fun pendingRecords(roomId: String, deviceId: String): Pair<List<IrohOperationRecord>, List<String>> {
        val planDao = dao ?: return emptyList<IrohOperationRecord>() to emptyList()
        val pending = planDao.pendingTaskPlans(roomScope(roomId))
        if (pending.isEmpty()) return emptyList<IrohOperationRecord>() to emptyList()
        val records = pending.map { IrohOperationRecord.taskPlan(deviceId, it.toModel()) }
        return records to pending.map { it.taskId }
    }

    suspend fun clearCapturedPending(roomId: String, taskIds: List<String>) {
        val planDao = dao ?: return
        if (taskIds.isEmpty()) return
        val scope = roomScope(roomId)
        taskIds.chunked(200).forEach { chunk -> planDao.deletePendingTaskPlansForTasks(scope, chunk) }
    }

    suspend fun mergeRemoteRecords(
        roomId: String,
        records: List<IrohOperationRecord>,
        snapshot: LocalWorkspaceSnapshot,
    ) {
        val planDao = dao ?: return
        val incoming = records.asSequence()
            .filter { it.domain == IrohDomain.taskPlan }
            .map(IrohOperationRecord::decodeTaskPlan)
            .toList()
        if (incoming.isEmpty()) return
        val scope = roomScope(roomId)
        val existing = planDao.taskPlans(scope).map { it.toModel() }
        val merged = mergeViaCore(snapshot, existing, incoming)
        planDao.commitDayPlanSync(scope, merged.map { TaskPlanEntity.from(scope, it) }, emptyList())
        if (planDao.taskPlanMeta(scope) == null) {
            planDao.upsertTaskPlanMeta(TaskPlanMetaEntity(scope = scope, adopted = true))
        }
    }

    private fun mergeViaCore(
        snapshot: LocalWorkspaceSnapshot,
        existing: List<TaskPlanRecord>,
        incoming: List<TaskPlanRecord>,
    ): List<TaskPlanRecord> {
        val tasks = IrohJson.strict.decodeFromString<List<FocusTask>>(snapshot.local.tasksJson)
        val taskIds = (tasks.map(FocusTask::id) + existing.map(TaskPlanRecord::taskId) + incoming.map(TaskPlanRecord::taskId))
            .distinct()
        val maxUpdated = maxOf(
            currentTimeMillis(),
            incoming.maxOf(TaskPlanRecord::updatedAtMs),
            existing.maxOfOrNull(TaskPlanRecord::updatedAtMs) ?: 0L,
        ).coerceIn(1L, SyncWireBounds.MaxSafeInteger)
        var current = existing
        incoming.chunked(TaskPlanStore.MaxBatchSize).forEach { chunk ->
            current = core.mergePlans(taskIds, current, chunk, maxUpdated)
        }
        return current
    }

    private fun roomScope(roomId: String) = "room:$roomId"
}
