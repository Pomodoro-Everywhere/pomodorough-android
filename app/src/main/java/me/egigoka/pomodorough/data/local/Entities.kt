package me.egigoka.pomodorough.data.local

import androidx.room.Entity
import androidx.room.ColumnInfo
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import me.egigoka.pomodorough.data.AutoStartOperation
import me.egigoka.pomodorough.data.DurationOperation
import me.egigoka.pomodorough.data.SelectedTaskOperation
import me.egigoka.pomodorough.data.TaskOperation
import me.egigoka.pomodorough.data.TimerCommand

@Entity(tableName = "local_state")
data class LocalStateEntity(
    @PrimaryKey val id: Int = 0,
    val deviceId: String,
    val deviceSequence: Long = 0,
    val hlcWallMs: Long = 0,
    val hlcCounter: Long = 0,
    val revision: Long = 0,
    val canonicalTimerJson: String? = null,
    val historyJson: String = "[]",
    val settingsJson: String,
    val userJson: String? = null,
    val ownerUserId: String? = null,
    val tasksJson: String = "[]",
    val knownTasksJson: String = "[]",
    val selectedTaskId: String? = null,
    val canonicalAutoStartBreaks: Boolean = false,
    val ownedTimerId: String? = null,
    val serverClockOffsetMs: Long? = null,
    val serverClockUncertaintyMs: Long? = null,
    val serverClockSamplePhysicalMs: Long? = null,
    val serverClockSampleElapsedRealtimeMs: Long? = null,
    val serverClockBootId: String? = null,
    val lastUuidV7: String? = null,
    val accountDeletionState: String? = null,
    // R43-A03: canonical projection inputs plus covering HLC, kept apart
    // from optimistic settings and retained queues for safe rebuilds.
    val safeBaseDurationsJson: String? = null,
    val safeBaseSelectedTaskId: String? = null,
    val safeCanonicalHeadWallMs: Long? = null,
    val safeCanonicalHeadCounter: Long? = null,
    @ColumnInfo(defaultValue = "'commands'") val syncNextDomain: String = "commands",
    val legacyDependencyInputJson: String? = null,
    val legacyDependencyResultJson: String? = null,
    val eventLogStateJson: String? = null,
)

@Entity(tableName = "pending_bootstrap_resolution")
data class PendingBootstrapResolutionEntity(
    @PrimaryKey val id: Int = 0,
    val requestId: String,
    val deviceId: String,
    val expectedRevision: Long,
    val strategy: String,
    val commandsJson: String,
    val taskOperationsJson: String,
    val durationOperationsJson: String,
    val ownerUserId: String,
    val userJson: String,
    val autoStartOperationsJson: String? = null,
    val selectedTaskOperationsJson: String? = null,
)

@Entity(
    tableName = "pending_commands",
    indices = [Index(value = ["deviceSequence"], unique = true)],
)
data class PendingCommandEntity(
    @PrimaryKey val id: String,
    val deviceSequence: Long,
    val timerId: String,
    val type: String,
    val phase: String,
    val plannedDurationMs: Long,
    val occurredAt: String,
    val hlcWallMs: Long,
    val hlcCounter: Long,
    val observedElapsedMs: Long,
    val taskId: String? = null,
    val generatedByFinishCommandId: String? = null,
    val physicalOccurredAt: String? = null,
    val neverSent: Boolean = false,
    @ColumnInfo(defaultValue = "0") val openEnded: Boolean = false,
) {
    fun toModel() = TimerCommand(
        id = id,
        deviceSequence = deviceSequence,
        timerId = timerId,
        type = type,
        phase = phase,
        plannedDurationMs = plannedDurationMs,
        occurredAt = occurredAt,
        hlcWallMs = hlcWallMs,
        hlcCounter = hlcCounter,
        observedElapsedMs = observedElapsedMs,
        taskId = taskId,
        physicalOccurredAt = physicalOccurredAt,
        openEnded = if (openEnded) true else null,
    )

    companion object {
        fun from(
            command: TimerCommand,
            generatedByFinishCommandId: String? = null,
            neverSent: Boolean = true,
        ) = PendingCommandEntity(
            id = command.id,
            deviceSequence = command.deviceSequence,
            timerId = command.timerId,
            type = command.type,
            phase = command.phase,
            plannedDurationMs = command.plannedDurationMs,
            occurredAt = command.occurredAt,
            hlcWallMs = command.hlcWallMs,
            hlcCounter = command.hlcCounter,
            observedElapsedMs = command.observedElapsedMs,
            taskId = command.taskId,
            generatedByFinishCommandId = generatedByFinishCommandId,
            physicalOccurredAt = command.physicalOccurredAt,
            neverSent = neverSent,
            openEnded = command.openEnded == true,
        )
    }
}

@Entity(tableName = "pending_task_operations")
data class PendingTaskOperationEntity(
    @PrimaryKey val id: String,
    val taskId: String,
    val type: String,
    val title: String?,
    val occurredAt: String,
    val hlcWallMs: Long,
    val hlcCounter: Long,
    val neverSent: Boolean = false,
) {
    fun toModel() = TaskOperation(
        id = id,
        taskId = taskId,
        type = type,
        title = title,
        occurredAt = occurredAt,
        hlcWallMs = hlcWallMs,
        hlcCounter = hlcCounter,
    )

    companion object {
        fun from(operation: TaskOperation, neverSent: Boolean = true) = PendingTaskOperationEntity(
            id = operation.id,
            taskId = operation.taskId,
            type = operation.type,
            title = operation.title,
            occurredAt = operation.occurredAt,
            hlcWallMs = operation.hlcWallMs,
            hlcCounter = operation.hlcCounter,
            neverSent = neverSent,
        )
    }
}

@Entity(
    tableName = "pending_duration_operations",
    indices = [Index(value = ["id"], unique = true)],
)
data class PendingDurationOperationEntity(
    @PrimaryKey val phase: String,
    val id: String,
    val durationMs: Long,
    val occurredAt: String,
    val hlcWallMs: Long,
    val hlcCounter: Long,
    val neverSent: Boolean = false,
) {
    fun toModel() = DurationOperation(
        id = id,
        phase = phase,
        durationMs = durationMs,
        occurredAt = occurredAt,
        hlcWallMs = hlcWallMs,
        hlcCounter = hlcCounter,
    )

    companion object {
        fun from(operation: DurationOperation, neverSent: Boolean = true) = PendingDurationOperationEntity(
            phase = operation.phase,
            id = operation.id,
            durationMs = operation.durationMs,
            occurredAt = operation.occurredAt,
            hlcWallMs = operation.hlcWallMs,
            hlcCounter = operation.hlcCounter,
            neverSent = neverSent,
        )
    }
}

@Entity(tableName = "pending_auto_start_operations")
data class PendingAutoStartOperationEntity(
    @PrimaryKey val id: String,
    val deviceId: String,
    val enabled: Boolean,
    val occurredAt: String,
    val hlcWallMs: Long,
    val hlcCounter: Long,
    val neverSent: Boolean = false,
) {
    fun toModel() = AutoStartOperation(
        id = id,
        deviceId = deviceId,
        enabled = enabled,
        occurredAt = occurredAt,
        hlcWallMs = hlcWallMs,
        hlcCounter = hlcCounter,
    )

    companion object {
        fun from(operation: AutoStartOperation, neverSent: Boolean = true) = PendingAutoStartOperationEntity(
            id = operation.id,
            deviceId = operation.deviceId,
            enabled = operation.enabled,
            occurredAt = operation.occurredAt,
            hlcWallMs = operation.hlcWallMs,
            hlcCounter = operation.hlcCounter,
            neverSent = neverSent,
        )
    }
}

@Entity(tableName = "pending_selected_task_operations")
data class PendingSelectedTaskOperationEntity(
    @PrimaryKey val id: String,
    val taskId: String?,
    val occurredAt: String,
    val hlcWallMs: Long,
    val hlcCounter: Long,
    val neverSent: Boolean = false,
) {
    fun toModel() = SelectedTaskOperation(id, taskId, occurredAt, hlcWallMs, hlcCounter)

    companion object {
        fun from(operation: SelectedTaskOperation, neverSent: Boolean = true) = PendingSelectedTaskOperationEntity(
            operation.id,
            operation.taskId,
            operation.occurredAt,
            operation.hlcWallMs,
            operation.hlcCounter,
            neverSent,
        )
    }
}

@Entity(tableName = "replication_settings")
data class ReplicationSettingsEntity(
    @PrimaryKey val id: Int = 0,
    val mode: String,
    val activeRoomId: String? = null,
)

@Entity(tableName = "iroh_rooms")
data class IrohRoomEntity(
    @PrimaryKey val roomId: String,
    val roomName: String?,
    val encryptedRoomSecret: ByteArray,
    val returnStateJson: String,
    val roomStateJson: String,
    val createdAtMs: Long,
    val activated: Boolean = false,
)

@Entity(
    tableName = "iroh_peers",
    primaryKeys = ["roomId", "endpointId"],
    indices = [Index(value = ["roomId"])],
    foreignKeys = [
        ForeignKey(
            entity = IrohRoomEntity::class,
            parentColumns = ["roomId"],
            childColumns = ["roomId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class IrohPeerEntity(
    val roomId: String,
    val endpointId: String,
    val endpointTicket: String,
    val deviceId: String?,
    val displayName: String?,
    val lastSeenAtMs: Long?,
)

@Entity(
    tableName = "iroh_operations",
    primaryKeys = ["roomId", "domain", "operationId"],
    indices = [
        Index(value = ["roomId"]),
        Index(
            value = ["roomId", "originDeviceId", "deviceSequence"],
            unique = true,
        ),
        Index(
            value = ["roomId", "hlcWallMs", "hlcCounter", "originDeviceId", "operationId"],
        ),
    ],
    foreignKeys = [
        ForeignKey(
            entity = IrohRoomEntity::class,
            parentColumns = ["roomId"],
            childColumns = ["roomId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class IrohOperationEntity(
    val roomId: String,
    val domain: String,
    val operationId: String,
    val originDeviceId: String,
    val operationJson: String,
    val digest: String,
    val hlcWallMs: Long,
    val hlcCounter: Long,
    val deviceSequence: Long?,
)

@Entity(
    tableName = "iroh_conflicts",
    foreignKeys = [
        ForeignKey(
            entity = IrohRoomEntity::class,
            parentColumns = ["roomId"],
            childColumns = ["roomId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class IrohConflictEntity(
    @PrimaryKey val roomId: String,
    val domain: String,
    val operationId: String,
    val localDigest: String,
    val receivedDigest: String,
    val detectedAtMs: Long,
)

/**
 * R55-AV18: one Shared Core projection checkpoint for a signed-out queue.
 *
 * The pending tables keep every row for upload and bootstrap. This row names
 * the rows that `checkpointBaseJson` already contains, so projections replay
 * only the rest. Startup drops the row when a named row is missing or its
 * content no longer matches `itemsSha256`.
 */
@Entity(tableName = "projection_checkpoint")
data class ProjectionCheckpointEntity(
    @PrimaryKey val id: Int = 0,
    val sourceBaseJson: String,
    val checkpointBaseJson: String,
    val itemIdsJson: String,
    val itemsSha256: String,
)

/**
 * R55-AV26: one Shared Core projection checkpoint per Iroh room.
 *
 * Folded rows remain in `iroh_operations` for replication and bootstrap. This
 * row caches the folded checkpoint base, canonical frontier, AV18 premise
 * summaries, known tasks, and SHA-256 chain digest over folded rows so room
 * projection replays only rows after the frontier.
 */
@Entity(
    tableName = "iroh_room_checkpoints",
    foreignKeys = [
        ForeignKey(
            entity = IrohRoomEntity::class,
            parentColumns = ["roomId"],
            childColumns = ["roomId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class IrohRoomCheckpointEntity(
    @PrimaryKey val roomId: String,
    val baseJson: String,
    val frontierWallMs: Long,
    val frontierCounter: Long,
    val frontierDeviceId: String,
    val frontierOperationId: String,
    val latestFoldedOccurredAt: String?,
    val foldedTimerIdsJson: String,
    val keptIdsJson: String,
    val knownTasksJson: String,
    val foldedCount: Int,
    val foldedChainDigest: String,
    val sourceSelectedTaskId: String?,
    val foldedSelectedTask: Boolean,
)
