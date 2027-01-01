package me.egigoka.pomodorough.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import me.egigoka.pomodorough.data.TaskPlanRecord

@Entity(tableName = "task_plans", primaryKeys = ["scope", "taskId"])
data class TaskPlanEntity(
    val scope: String,
    val taskId: String,
    val day: String?,
    val rank: Long,
    val estimate: Int?,
    val editId: String,
    val updatedAtMs: Long,
) {
    fun toModel() = TaskPlanRecord(
        taskId = taskId,
        day = day,
        rank = rank,
        estimate = estimate,
        editId = editId,
        updatedAtMs = updatedAtMs,
    )

    companion object {
        fun from(scope: String, record: TaskPlanRecord) = TaskPlanEntity(
            scope = scope,
            taskId = record.taskId,
            day = record.day,
            rank = record.rank,
            estimate = record.estimate,
            editId = record.editId,
            updatedAtMs = record.updatedAtMs,
        )
    }
}

@Entity(tableName = "pending_task_plans", primaryKeys = ["scope", "taskId"])
data class PendingTaskPlanEntity(
    val scope: String,
    val taskId: String,
    val day: String?,
    val rank: Long,
    val estimate: Int?,
    val editId: String,
    val updatedAtMs: Long,
) {
    fun toModel() = TaskPlanRecord(
        taskId = taskId,
        day = day,
        rank = rank,
        estimate = estimate,
        editId = editId,
        updatedAtMs = updatedAtMs,
    )

    companion object {
        fun from(scope: String, record: TaskPlanRecord) = PendingTaskPlanEntity(
            scope = scope,
            taskId = record.taskId,
            day = record.day,
            rank = record.rank,
            estimate = record.estimate,
            editId = record.editId,
            updatedAtMs = record.updatedAtMs,
        )
    }
}

@Entity(tableName = "task_plan_meta")
data class TaskPlanMetaEntity(
    @PrimaryKey val scope: String,
    val incarnation: String? = null,
    val adopted: Boolean = false,
)
