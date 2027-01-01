package me.egigoka.pomodorough.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
interface TaskPlanDao {
    @Query("SELECT * FROM task_plans WHERE scope = :scope ORDER BY taskId")
    suspend fun taskPlans(scope: String): List<TaskPlanEntity>

    @Query("SELECT * FROM pending_task_plans WHERE scope = :scope ORDER BY updatedAtMs, editId")
    suspend fun pendingTaskPlans(scope: String): List<PendingTaskPlanEntity>

    @Query("SELECT * FROM task_plan_meta WHERE scope = :scope")
    suspend fun taskPlanMeta(scope: String): TaskPlanMetaEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTaskPlans(rows: List<TaskPlanEntity>)

    @Query("DELETE FROM task_plans WHERE scope = :scope")
    suspend fun deleteTaskPlans(scope: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPendingTaskPlans(rows: List<PendingTaskPlanEntity>)

    @Query("DELETE FROM pending_task_plans WHERE scope = :scope AND taskId IN (:taskIds)")
    suspend fun deletePendingTaskPlansForTasks(scope: String, taskIds: List<String>)

    @Query("DELETE FROM pending_task_plans WHERE scope = :scope")
    suspend fun deletePendingTaskPlans(scope: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTaskPlanMeta(meta: TaskPlanMetaEntity)

    @Query("DELETE FROM task_plan_meta WHERE scope = :scope")
    suspend fun deleteTaskPlanMeta(scope: String)

    @Transaction
    suspend fun commitDayPlanMutation(
        scope: String,
        plans: List<TaskPlanEntity>,
        edits: List<PendingTaskPlanEntity>,
        meta: TaskPlanMetaEntity? = null,
    ) {
        deleteTaskPlans(scope)
        if (plans.isNotEmpty()) upsertTaskPlans(plans)
        if (edits.isNotEmpty()) upsertPendingTaskPlans(edits)
        if (meta != null) upsertTaskPlanMeta(meta)
    }

    @Transaction
    suspend fun commitDayPlanSync(
        scope: String,
        mergedPlans: List<TaskPlanEntity>,
        removedPendingTaskIds: List<String>,
    ) {
        deleteTaskPlans(scope)
        if (mergedPlans.isNotEmpty()) upsertTaskPlans(mergedPlans)
        if (removedPendingTaskIds.isNotEmpty()) {
            removedPendingTaskIds.chunked(200).forEach { chunk ->
                deletePendingTaskPlansForTasks(scope, chunk)
            }
        }
    }

    @Transaction
    suspend fun clearTaskPlanScope(scope: String) {
        deleteTaskPlans(scope)
        deletePendingTaskPlans(scope)
        deleteTaskPlanMeta(scope)
    }

    @Transaction
    suspend fun replaceEventLogPlans(scope: String, plans: List<TaskPlanEntity>) {
        deleteTaskPlans(scope)
        if (plans.isNotEmpty()) upsertTaskPlans(plans)
        deletePendingTaskPlans(scope)
    }

    @Transaction
    suspend fun adoptDevicePlanScope(fromScope: String, toScope: String) {
        val plans = taskPlans(fromScope).map { it.copy(scope = toScope) }
        val pending = pendingTaskPlans(fromScope).map { it.copy(scope = toScope) }
        val meta = taskPlanMeta(fromScope)?.copy(scope = toScope, incarnation = null)
            ?: TaskPlanMetaEntity(scope = toScope)
        deleteTaskPlans(toScope)
        deletePendingTaskPlans(toScope)
        if (plans.isNotEmpty()) upsertTaskPlans(plans)
        if (pending.isNotEmpty()) upsertPendingTaskPlans(pending)
        upsertTaskPlanMeta(meta)
        clearTaskPlanScope(fromScope)
    }
}
