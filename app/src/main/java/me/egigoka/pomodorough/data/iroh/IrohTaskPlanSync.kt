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

    suspend fun prepareMergedPlans(
        roomId: String,
        records: List<IrohOperationRecord>,
        snapshot: LocalWorkspaceSnapshot,
    ): Pair<String, List<TaskPlanEntity>>? {
        val planDao = dao ?: return null
        val incoming = records.asSequence()
            .filter { it.domain == IrohDomain.taskPlan }
            .map(IrohOperationRecord::decodeTaskPlan)
            .toList()
        if (incoming.isEmpty()) return null
        val scope = roomScope(roomId)
        val existing = planDao.taskPlans(scope).map { it.toModel() }
        val merged = mergeViaCore(snapshot, existing, incoming)
        return scope to merged.map { TaskPlanEntity.from(scope, it) }
    }

    suspend fun commitMergedPlans(scope: String, entities: List<TaskPlanEntity>) {
        val planDao = dao ?: return
        planDao.commitDayPlanSync(scope, entities, emptyList())
        if (planDao.taskPlanMeta(scope) == null) {
            planDao.upsertTaskPlanMeta(TaskPlanMetaEntity(scope = scope, adopted = true))
        }
    }

    suspend fun mergeRemoteRecords(
        roomId: String,
        records: List<IrohOperationRecord>,
        snapshot: LocalWorkspaceSnapshot,
    ) {
        val prepared = prepareMergedPlans(roomId, records, snapshot) ?: return
        commitMergedPlans(prepared.first, prepared.second)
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
        partitionSingleEditPerTask(incoming, TaskPlanStore.MaxBatchSize).forEach { batch ->
            current = core.mergePlans(taskIds, current, batch, maxUpdated)
        }
        return current
    }

    private fun partitionSingleEditPerTask(
        records: List<TaskPlanRecord>,
        maxBatchSize: Int,
    ): List<List<TaskPlanRecord>> {
        val batches = mutableListOf<List<TaskPlanRecord>>()
        var remaining = records
        while (remaining.isNotEmpty()) {
            val batch = mutableListOf<TaskPlanRecord>()
            val seenTaskIds = HashSet<String>()
            val deferred = mutableListOf<TaskPlanRecord>()
            for (record in remaining) {
                if (batch.size < maxBatchSize && seenTaskIds.add(record.taskId)) {
                    batch.add(record)
                } else {
                    deferred.add(record)
                }
            }
            batches.add(batch)
            remaining = deferred
        }
        return batches
    }

    internal fun roomScope(roomId: String) = "room:$roomId"
}
