package me.egigoka.pomodorough.data.iroh

import android.database.sqlite.SQLiteConstraintException
import kotlinx.serialization.json.jsonObject
import me.egigoka.pomodorough.data.local.IrohConflictEntity
import me.egigoka.pomodorough.data.local.IrohConflictsDao
import me.egigoka.pomodorough.data.local.IrohOperationEntity
import me.egigoka.pomodorough.data.local.IrohRoomEntity
import me.egigoka.pomodorough.data.local.IrohTaskPlanCommitDao
import me.egigoka.pomodorough.data.local.IrohTaskPlanRecordsDao
import me.egigoka.pomodorough.data.local.IrohWorkspaceTransactionsDao
import me.egigoka.pomodorough.data.local.LocalWorkspaceCoordinator
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot
import me.egigoka.pomodorough.data.local.ReplicationSettingsEntity

internal class IrohCanonicalRecordPersistence(
    private val dao: IrohWorkspaceTransactionsDao,
    private val conflicts: IrohConflictsDao,
    private val metadata: IrohRoomMetadataPersistence,
    private val projection: IrohRoomProjectionPersistence,
    private val workspaceCoordinator: LocalWorkspaceCoordinator,
    private val currentTimeMillis: () -> Long,
    private val taskPlanSync: IrohTaskPlanSync? = null,
) {
    suspend fun captureLocalOperations(): IrohRoomProjection {
        return workspaceCoordinator.withLock { captureLocalOperationsLocked() }
    }

    private suspend fun captureLocalOperationsLocked(): IrohRoomProjection {
        val room = checkNotNull(metadata.activeRoom()) { "No Iroh room is active" }
        require(conflicts.irohConflict(room.roomId) == null) { "Iroh room requires repair" }
        val current = dao.localWorkspaceSnapshot()
        // Edits of a room with an event log are already in the log.
        if (RoomEventLog.isStoredRoomLog(current.local.eventLogStateJson)) return IrohRoomProjection(current, 0)
        val pendingCommands = projection.eligibleRoomCommands(current)
        val (planRecords, capturedPlanTaskIds) = taskPlanSync?.pendingRecords(room.roomId, current.local.deviceId)
            ?: (emptyList<IrohOperationRecord>() to emptyList())
        val records = roomRecords(current, pendingCommands, planRecords)
        val capturedIds = pendingCommands.mapTo(mutableSetOf()) { it.id }
        val cleared = current.copy(
            commands = current.commands.filterNot { it.id in capturedIds },
            taskOperations = emptyList(),
            durationOperations = emptyList(),
            autoStartOperations = emptyList(),
            selectedTaskOperations = emptyList(),
            bootstrapResolution = null,
        )
        val newEntities = newRoomEntities(room.roomId, records)
        val captured = projection.projectWithPending(room.roomId, newEntities, cleared)
        // With no command of its own, only a peer can have cleared the timer this device still shows.
        val projected = if (current.commands.isEmpty()) {
            projection.followingPeerClear(current.local, captured)
        } else {
            captured
        }
        persistCapturedProjection(room, records.isNotEmpty(), newEntities, projected, capturedPlanTaskIds)
        projection.maybeFoldCheckpoint(room.roomId, projected.snapshot)
        return if (projection.eligibleRoomCommands(projected.snapshot).isNotEmpty()) {
            captureLocalOperationsLocked()
        } else {
            projected
        }
    }

    private fun roomRecords(
        snapshot: LocalWorkspaceSnapshot,
        commands: List<me.egigoka.pomodorough.data.local.PendingCommandEntity>,
        planRecords: List<IrohOperationRecord>,
    ): List<IrohOperationRecord> = buildList {
        val deviceId = snapshot.local.deviceId
        commands.forEach { add(IrohOperationRecord.timer(deviceId, it.toModel())) }
        snapshot.taskOperations.forEach { add(IrohOperationRecord.task(deviceId, it.toModel())) }
        snapshot.durationOperations.forEach { add(IrohOperationRecord.duration(deviceId, it.toModel())) }
        snapshot.autoStartOperations.forEach { add(IrohOperationRecord.autoStart(deviceId, it.toModel())) }
        snapshot.selectedTaskOperations.forEach {
            add(IrohOperationRecord.selectedTask(deviceId, it.toModel()))
        }
        addAll(planRecords)
    }.onEach(IrohOperationRecord::validate)

    private suspend fun newRoomEntities(
        roomId: String,
        records: List<IrohOperationRecord>,
    ): List<IrohOperationEntity> = records.map { it.toIrohEntity(roomId) }.filter { candidate ->
        val stored = dao.irohOperation(roomId, candidate.domain, candidate.operationId)
            ?: return@filter true
        if (stored.digest != candidate.digest) {
            saveConflict(roomId, stored, candidate.digest)
            throw IllegalStateException("Immutable Iroh operation conflict")
        }
        false
    }

    private suspend fun persistCapturedProjection(
        room: IrohRoomEntity,
        hadRecords: Boolean,
        newEntities: List<IrohOperationEntity>,
        projected: IrohRoomProjection,
        capturedPlanTaskIds: List<String>,
    ) {
        val updatedRoom = room.copy(roomStateJson = WorkspaceCodec.encodeRoomState(projected.snapshot))
        val commitDao = dao as? IrohTaskPlanCommitDao
        val planSync = taskPlanSync
        if (commitDao != null && planSync != null && capturedPlanTaskIds.isNotEmpty()) {
            commitDao.captureIrohOperationsWithTaskPlans(
                room = updatedRoom,
                operations = newEntities,
                snapshot = projected.snapshot,
                hadRecords = hadRecords,
                planScope = planSync.roomScope(room.roomId),
                capturedPlanTaskIds = capturedPlanTaskIds,
            )
            return
        }
        if (hadRecords) {
            dao.captureIrohOperations(updatedRoom, newEntities, projected.snapshot)
        } else {
            val settings = ReplicationSettingsEntity(
                mode = ReplicationMode.IROH.name, activeRoomId = room.roomId,
            )
            dao.activateIrohWorkspace(updatedRoom, settings, projected.snapshot)
        }
        planSync?.clearCapturedPending(room.roomId, capturedPlanTaskIds)
    }

    suspend fun insertRemoteRecords(roomId: String, records: List<IrohOperationRecord>) =
        workspaceCoordinator.withLock {
            val newEntities = validateAndFilterRemoteRecords(roomId, records)
            if (newEntities.isEmpty()) return@withLock
            val settings = metadata.replicationSettings()
            val active = settings.mode == ReplicationMode.IROH.name && settings.activeRoomId == roomId
            val base = if (active) captureLocalOperationsLocked().snapshot else null
            val room = checkNotNull(dao.irohRoom(roomId)) { "Iroh room is missing" }
            val before = base ?: WorkspaceCodec.decode(room.roomStateJson)
            val projected = projection.followingPeerClear(
                before.local, projection.projectWithPending(roomId, newEntities, base),
            )
            val updated = room.copy(roomStateJson = WorkspaceCodec.encodeRoomState(projected.snapshot))
            val mergedPlans = taskPlanSync?.prepareMergedPlans(roomId, records, projected.snapshot)
            persistRemoteRecords(updated, newEntities, projected.snapshot, active, mergedPlans)
            projection.maybeFoldCheckpoint(roomId, projected.snapshot)
        }

    private suspend fun persistRemoteRecords(
        updated: IrohRoomEntity,
        newEntities: List<IrohOperationEntity>,
        snapshot: LocalWorkspaceSnapshot,
        active: Boolean,
        mergedPlans: Pair<String, List<me.egigoka.pomodorough.data.local.TaskPlanEntity>>?,
    ) {
        val commitDao = dao as? IrohTaskPlanCommitDao
        try {
            if (commitDao != null && mergedPlans != null) {
                commitDao.insertRemoteIrohRecordsWithTaskPlans(
                    room = updated,
                    operations = newEntities,
                    snapshot = snapshot,
                    active = active,
                    planScope = mergedPlans.first,
                    planEntities = mergedPlans.second,
                )
            } else {
                if (active) {
                    dao.insertRemoteIrohRecordsAndActivate(updated, newEntities, snapshot)
                } else {
                    dao.insertIrohRecordsAtomically(updated, newEntities)
                }
                if (mergedPlans != null) {
                    taskPlanSync?.commitMergedPlans(mergedPlans.first, mergedPlans.second)
                }
            }
        } catch (error: SQLiteConstraintException) {
            throw IllegalArgumentException("Iroh device sequence is reused", error)
        }
    }

    private suspend fun validateAndFilterRemoteRecords(
        roomId: String,
        records: List<IrohOperationRecord>,
    ): List<IrohOperationEntity> {
        require(records.isNotEmpty() && records.size <= IrohProtocolV1.MaxOperationReferences) {
            "Iroh operation batch is invalid"
        }
        require(records.map { it.domain to it.id }.toSet().size == records.size) {
            "Iroh operation batch contains duplicate references"
        }
        records.forEach(IrohOperationRecord::validate)
        checkNotNull(dao.irohRoom(roomId)) { "Iroh room is missing" }
        require(conflicts.irohConflict(roomId) == null) { "Iroh room requires repair" }
        val existing = records.mapNotNull { record ->
            dao.irohOperation(roomId, record.domain.name, record.id)?.let { entity ->
                (record.domain.name to record.id) to entity
            }
        }.toMap()
        for (record in records) {
            val stored = existing[record.domain.name to record.id] ?: continue
            if (stored.digest != record.digest()) {
                saveConflict(roomId, stored, record.digest())
                throw IllegalStateException("Immutable Iroh operation conflict")
            }
        }
        return records.filter { (it.domain.name to it.id) !in existing }.map { it.toIrohEntity(roomId) }
    }

    suspend fun refreshProjection(roomId: String): IrohRoomProjection =
        workspaceCoordinator.withLock {
            val settings = metadata.replicationSettings()
            val active = settings.mode == ReplicationMode.IROH.name && settings.activeRoomId == roomId
            if (active) {
                val projected = captureLocalOperationsLocked()
                replayStoredTaskPlans(roomId, projected.snapshot)
                return@withLock projected
            }
            val projected = projection.project(roomId)
            val room = checkNotNull(dao.irohRoom(roomId)) { "Iroh room is missing" }
            val updated = room.copy(roomStateJson = WorkspaceCodec.encodeRoomState(projected.snapshot))
            dao.updateIrohRoom(updated)
            replayStoredTaskPlans(roomId, projected.snapshot)
            projection.maybeFoldCheckpoint(roomId, projected.snapshot)
            projected
        }

    private suspend fun replayStoredTaskPlans(roomId: String, snapshot: LocalWorkspaceSnapshot) {
        val sync = taskPlanSync ?: return
        val recordsDao = dao as? IrohTaskPlanRecordsDao ?: return
        val stored = recordsDao.irohOperationsByDomain(roomId, IrohDomain.taskPlan.name)
            .map { it.toIrohRecord().also(IrohOperationRecord::validate) }
        if (stored.isNotEmpty()) sync.mergeRemoteRecords(roomId, stored, snapshot)
    }

    suspend fun saveConflict(
        roomId: String,
        stored: IrohOperationEntity,
        receivedDigest: String,
    ) {
        conflicts.upsertIrohConflict(
            IrohConflictEntity(
                roomId = roomId,
                domain = stored.domain,
                operationId = stored.operationId,
                localDigest = stored.digest,
                receivedDigest = receivedDigest,
                detectedAtMs = currentTimeMillis(),
            ),
        )
    }
}

internal fun IrohOperationRecord.toIrohEntity(roomId: String) = IrohOperationEntity(
    roomId = roomId,
    domain = domain.name,
    operationId = id,
    originDeviceId = deviceId,
    operationJson = operation.toString(),
    digest = digest(),
    hlcWallMs = hlcWallMs,
    hlcCounter = hlcCounter,
    deviceSequence = deviceSequence,
)

internal fun IrohOperationEntity.toIrohRecord() = IrohOperationRecord(
    domain = IrohDomain.valueOf(domain),
    deviceId = originDeviceId,
    operation = IrohJson.strict.parseToJsonElement(operationJson).jsonObject,
).also { record ->
    require(record.id == operationId && record.digest() == digest) { "Saved Iroh operation is corrupted" }
}
