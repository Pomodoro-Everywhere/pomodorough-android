package me.egigoka.pomodorough.data.iroh

import java.security.MessageDigest
import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import me.egigoka.pomodorough.data.AutoStartOperation
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.CommandType
import me.egigoka.pomodorough.data.CoreProjectionBase
import me.egigoka.pomodorough.data.CoreProjectionPending
import me.egigoka.pomodorough.data.DeviceOperation
import me.egigoka.pomodorough.data.DurationOperation
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.SelectedTaskOperation
import me.egigoka.pomodorough.data.TaskOperation
import me.egigoka.pomodorough.data.TaskOperationType
import me.egigoka.pomodorough.data.TimerCommand
import me.egigoka.pomodorough.data.local.IrohOperationEntity
import me.egigoka.pomodorough.data.local.IrohRoomCheckpointEntity

internal data class IrohRoomFrontier(
    val wallMs: Long,
    val counter: Long,
    val deviceId: String,
    val operationId: String,
) {
    fun compareRecord(record: IrohOperationRecord): Int = compareTuple(
        record.hlcWallMs,
        record.hlcCounter,
        record.deviceId,
        record.id,
    )

    fun compareEntity(entity: IrohOperationEntity): Int = compareTuple(
        entity.hlcWallMs,
        entity.hlcCounter,
        entity.originDeviceId,
        entity.operationId,
    )

    private fun compareTuple(
        otherWallMs: Long,
        otherCounter: Long,
        otherDeviceId: String,
        otherOperationId: String,
    ): Int = otherWallMs.compareTo(wallMs).takeUnless { it == 0 }
        ?: otherCounter.compareTo(counter).takeUnless { it == 0 }
        ?: IrohProtocolV1.utf8Compare(otherDeviceId, deviceId).takeUnless { it == 0 }
        ?: IrohProtocolV1.utf8Compare(otherOperationId, operationId)

    companion object {
        fun of(record: IrohOperationRecord) = IrohRoomFrontier(
            wallMs = record.hlcWallMs,
            counter = record.hlcCounter,
            deviceId = record.deviceId,
            operationId = record.id,
        )
    }
}

@Serializable
internal data class IrohKeptOperationKey(
    val domain: String,
    val operationId: String,
)

internal data class IrohRoomCheckpoint(
    val roomId: String,
    val base: CoreProjectionBase,
    val frontier: IrohRoomFrontier,
    val latestFoldedOccurredAt: Instant?,
    val foldedTimerIds: Set<String>,
    val keptKeys: List<IrohKeptOperationKey>,
    val knownTasks: List<FocusTask>,
    val foldedCount: Int,
    val foldedChainDigest: String,
    val sourceSelectedTaskId: String?,
    val foldedSelectedTask: Boolean,
) {
    fun verificationToken(): String = "$foldedCount:$foldedChainDigest"
}

/**
 * R55-AV26: strict codec and helpers for `iroh_room_checkpoints`.
 */
internal object IrohRoomCheckpointCodec {
    private val json = Json { encodeDefaults = true; explicitNulls = true }
    private val baseFields = CoreProjectionBase.serializer().descriptor.let { descriptor ->
        (0 until descriptor.elementsCount).mapTo(HashSet()) { descriptor.getElementName(it) }
    }
    private val stringListSerializer = ListSerializer(String.serializer())
    private val keptListSerializer = ListSerializer(IrohKeptOperationKey.serializer())
    private val taskListSerializer = ListSerializer(FocusTask.serializer())

    const val InitialChainDigestHex =
        "0000000000000000000000000000000000000000000000000000000000000000"

    fun encode(checkpoint: IrohRoomCheckpoint) = IrohRoomCheckpointEntity(
        roomId = checkpoint.roomId,
        baseJson = json.encodeToString(CoreProjectionBase.serializer(), checkpoint.base),
        frontierWallMs = checkpoint.frontier.wallMs,
        frontierCounter = checkpoint.frontier.counter,
        frontierDeviceId = checkpoint.frontier.deviceId,
        frontierOperationId = checkpoint.frontier.operationId,
        latestFoldedOccurredAt = checkpoint.latestFoldedOccurredAt?.toString(),
        foldedTimerIdsJson = json.encodeToString(stringListSerializer, checkpoint.foldedTimerIds.sorted()),
        keptIdsJson = json.encodeToString(keptListSerializer, checkpoint.keptKeys),
        knownTasksJson = json.encodeToString(taskListSerializer, checkpoint.knownTasks),
        foldedCount = checkpoint.foldedCount,
        foldedChainDigest = checkpoint.foldedChainDigest,
        sourceSelectedTaskId = checkpoint.sourceSelectedTaskId,
        foldedSelectedTask = checkpoint.foldedSelectedTask,
    )

    fun decode(entity: IrohRoomCheckpointEntity): IrohRoomCheckpoint = IrohRoomCheckpoint(
        roomId = entity.roomId,
        base = decodeBase(entity.baseJson),
        frontier = IrohRoomFrontier(
            wallMs = entity.frontierWallMs,
            counter = entity.frontierCounter,
            deviceId = entity.frontierDeviceId,
            operationId = entity.frontierOperationId,
        ),
        latestFoldedOccurredAt = entity.latestFoldedOccurredAt?.let(Instant::parse),
        foldedTimerIds = json.decodeFromString(stringListSerializer, entity.foldedTimerIdsJson).toSet(),
        keptKeys = json.decodeFromString(keptListSerializer, entity.keptIdsJson),
        knownTasks = json.decodeFromString(taskListSerializer, entity.knownTasksJson),
        foldedCount = entity.foldedCount,
        foldedChainDigest = entity.foldedChainDigest,
        sourceSelectedTaskId = entity.sourceSelectedTaskId,
        foldedSelectedTask = entity.foldedSelectedTask,
    )

    fun advanceChainDigest(previousHex: String, records: List<IrohOperationRecord>): String {
        var current = previousHex
        val md = MessageDigest.getInstance("SHA-256")
        for (record in records) {
            md.reset()
            md.update(current.toByteArray(Charsets.UTF_8))
            md.update(0)
            md.update(record.domain.name.toByteArray(Charsets.UTF_8))
            md.update(0)
            md.update(record.id.toByteArray(Charsets.UTF_8))
            md.update(0)
            md.update(record.digest().toByteArray(Charsets.UTF_8))
            current = md.digest().joinToString("") { "%02x".format(it) }
        }
        return current
    }

    fun pendingFromRecords(records: List<IrohOperationRecord>): CoreProjectionPending {
        val commands = mutableListOf<DeviceOperation<TimerCommand>>()
        val tasks = mutableListOf<DeviceOperation<TaskOperation>>()
        val durations = mutableListOf<DeviceOperation<DurationOperation>>()
        val autoStarts = mutableListOf<DeviceOperation<AutoStartOperation>>()
        val selections = mutableListOf<DeviceOperation<SelectedTaskOperation>>()
        for (record in records) {
            when (record.domain) {
                IrohDomain.timer -> commands += DeviceOperation(record.deviceId, record.decodeOperation())
                IrohDomain.task -> tasks += DeviceOperation(record.deviceId, record.decodeOperation())
                IrohDomain.duration -> durations += DeviceOperation(record.deviceId, record.decodeOperation())
                IrohDomain.autoStart -> autoStarts += DeviceOperation(record.deviceId, record.decodeAutoStart())
                IrohDomain.selectedTask -> selections += DeviceOperation(record.deviceId, record.decodeOperation())
                IrohDomain.genesis, IrohDomain.taskPlan -> Unit
            }
        }
        return CoreProjectionPending(commands, tasks, durations, autoStarts, selections)
    }

    fun recordOccurredAt(record: IrohOperationRecord): Instant? = when (record.domain) {
        IrohDomain.timer -> Instant.parse(record.decodeOperation<TimerCommand>().occurredAt)
        IrohDomain.task -> Instant.parse(record.decodeOperation<TaskOperation>().occurredAt)
        else -> null
    }

    fun updateKnownTasks(initial: List<FocusTask>, records: List<IrohOperationRecord>): List<FocusTask> {
        val tasks = initial.associateByTo(linkedMapOf(), FocusTask::id)
        for (record in records) {
            if (record.domain != IrohDomain.task) continue
            val operation = record.decodeOperation<TaskOperation>()
            if (operation.type == TaskOperationType.Upsert) {
                tasks[operation.taskId] = FocusTask(operation.taskId, checkNotNull(operation.title))
            }
        }
        return tasks.values.toList()
    }

    fun applyTimerProvenance(
        timer: CanonicalTimer?,
        previousTimer: CanonicalTimer?,
        genesisDeviceId: String?,
        genesisHistory: List<me.egigoka.pomodorough.data.HistoryItem>,
        commands: List<DeviceOperation<TimerCommand>>,
    ): CanonicalTimer? {
        if (timer == null) return null
        val starters = buildMap {
            if (genesisDeviceId != null) {
                genesisHistory.forEach { put(it.timerId, genesisDeviceId) }
            }
            previousTimer?.let { prev ->
                (prev.startedByDeviceId ?: genesisDeviceId)?.let { put(prev.id, it) }
            }
            commands.forEach { op ->
                if (op.value.type == CommandType.Start) put(op.value.timerId, op.deviceId)
            }
        }
        val devices = buildMap {
            previousTimer?.lastIntent?.let { intent ->
                intent.deviceId?.let { put(intent.commandId, it) }
            }
            commands.forEach { op -> put(op.value.id, op.deviceId) }
        }
        return timer.copy(
            startedByDeviceId = timer.startedByDeviceId ?: starters[timer.id],
            lastIntent = timer.lastIntent?.let { intent ->
                intent.copy(deviceId = intent.deviceId ?: devices[intent.commandId])
            },
        )
    }

    fun historyKeys(base: CoreProjectionBase): Set<String> = buildSet(base.history.size * 2) {
        base.history.forEach { item ->
            add(item.timerId)
            add(item.id)
        }
    }

    private fun decodeBase(text: String): CoreProjectionBase {
        val element = json.parseToJsonElement(text)
        require(element is JsonObject && element.keys.containsAll(baseFields)) {
            "stored room projection checkpoint base is malformed"
        }
        return json.decodeFromJsonElement(CoreProjectionBase.serializer(), element)
    }
}
