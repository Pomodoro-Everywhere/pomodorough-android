package me.egigoka.pomodorough.data.local

import androidx.room.Dao
import androidx.room.Transaction
import me.egigoka.pomodorough.data.iroh.IrohDomain
import me.egigoka.pomodorough.data.iroh.IrohProtocolV1

interface WorkspaceSnapshotDao : TimerWorkspaceDao, BootstrapDao {
    @Transaction
    suspend fun localWorkspaceSnapshot(): LocalWorkspaceSnapshot {
        val local = checkNotNull(localState()) { "Local workspace is not initialized" }
        return LocalWorkspaceSnapshot(
            local = local,
            commands = loadCommandsBounded(),
            taskOperations = loadTaskOperationsBounded(),
            durationOperations = loadDurationOperationsBounded(),
            autoStartOperations = loadAutoStartOperationsBounded(),
            selectedTaskOperations = loadSelectedTaskOperationsBounded(),
            bootstrapResolution = pendingBootstrapResolution(),
        )
    }

    @Transaction
    suspend fun replaceWorkspace(snapshot: LocalWorkspaceSnapshot) {
        insertState(snapshot.local)
        deleteAllCommands()
        if (snapshot.commands.isNotEmpty()) insertCommands(snapshot.commands)
        deleteAllTaskOperations()
        if (snapshot.taskOperations.isNotEmpty()) insertTaskOperations(snapshot.taskOperations)
        deleteAllDurationOperations()
        if (snapshot.durationOperations.isNotEmpty()) {
            upsertDurationOperations(snapshot.durationOperations)
        }
        deleteAllAutoStartOperations()
        if (snapshot.autoStartOperations.isNotEmpty()) {
            insertAutoStartOperations(snapshot.autoStartOperations)
        }
        deleteAllSelectedTaskOperations()
        snapshot.selectedTaskOperations.forEach { insertSelectedTaskOperation(it) }
        deleteBootstrapResolution()
        snapshot.bootstrapResolution?.let { upsertBootstrapResolution(it) }
        deleteProjectionCheckpoint()
    }
}

@Dao
interface IrohRoomTransactionsDao : IrohRoomMetadataDao, IrohPeersDao {
    @Transaction
    suspend fun prepareJoinedIrohRoom(
        room: IrohRoomEntity,
        peer: IrohPeerEntity,
    ) {
        insertIrohRoom(room)
        upsertIrohPeer(peer)
    }

    @Transaction
    suspend fun prepareExistingJoinedIrohRoom(
        room: IrohRoomEntity,
        peer: IrohPeerEntity,
    ) {
        updateIrohRoom(room)
        upsertIrohPeerBounded(peer, 64)
    }

    @Transaction
    suspend fun upsertIrohPeerBounded(peer: IrohPeerEntity, maximum: Int) {
        val existing = irohPeersCapped(peer.roomId, maximum + 1).firstOrNull { it.endpointId == peer.endpointId }
        if (existing != null && peer.lastSeenAtMs == null && existing.lastSeenAtMs != null) return
        check(existing != null || irohPeerCount(peer.roomId) < maximum) {
            "Iroh room address book contains $maximum peers"
        }
        val preserved = if (existing != null && peer.displayName == null) {
            peer.copy(displayName = existing.displayName)
        } else {
            peer
        }
        upsertIrohPeer(preserved)
    }
}

@Dao
interface IrohWorkspaceTransactionsDao :
    WorkspaceSnapshotDao,
    ReplicationSettingsDao,
    IrohRoomMetadataDao,
    IrohRecordsDao,
    IrohRoomCheckpointsDao {
    @Transaction
    suspend fun resetIrohIdentity(
        roomIds: List<String>,
        snapshot: LocalWorkspaceSnapshot,
        settings: ReplicationSettingsEntity,
    ) {
        roomIds.forEach { deleteIrohRoom(it) }
        upsertReplicationSettings(settings)
        replaceWorkspace(snapshot)
    }

    @Transaction
    suspend fun clearIrohAccountData(
        rooms: List<IrohRoomEntity>,
        malformedRoomIds: List<String>,
        snapshot: LocalWorkspaceSnapshot,
        settings: ReplicationSettingsEntity,
    ) {
        malformedRoomIds.forEach { deleteIrohRoom(it) }
        rooms.forEach { updateIrohRoom(it) }
        upsertReplicationSettings(settings)
        replaceWorkspace(snapshot)
    }

    @Transaction
    suspend fun createIrohRoom(
        room: IrohRoomEntity,
        genesis: IrohOperationEntity,
        settings: ReplicationSettingsEntity,
        snapshot: LocalWorkspaceSnapshot,
    ) {
        insertIrohRoom(room)
        check(insertIrohOperations(listOf(genesis)).single() != -1L)
        upsertReplicationSettings(settings)
        replaceWorkspace(snapshot)
    }

    @Transaction
    suspend fun insertIrohRecordsAtomically(
        room: IrohRoomEntity,
        operations: List<IrohOperationEntity>,
    ): List<Long> {
        invalidateRoomCheckpointIfAtOrBeforeFrontier(room.roomId, operations)
        val inserted = insertIrohOperations(operations)
        updateIrohRoom(room)
        return inserted
    }

    @Transaction
    suspend fun insertIrohRecordsAtomically(
        operations: List<IrohOperationEntity>,
    ) {
        operations.groupBy(IrohOperationEntity::roomId).forEach { (roomId, roomOps) ->
            invalidateRoomCheckpointIfAtOrBeforeFrontier(roomId, roomOps)
        }
        insertNewIrohOperations(operations)
    }

    @Transaction
    suspend fun insertIrohRecordsAndActivate(
        room: IrohRoomEntity,
        operations: List<IrohOperationEntity>,
        snapshot: LocalWorkspaceSnapshot,
    ): List<Long> {
        invalidateRoomCheckpointIfAtOrBeforeFrontier(room.roomId, operations)
        val inserted = insertIrohOperations(operations)
        updateIrohRoom(room)
        replaceWorkspace(snapshot)
        return inserted
    }

    @Transaction
    suspend fun insertRemoteIrohRecordsAndActivate(
        room: IrohRoomEntity,
        operations: List<IrohOperationEntity>,
        snapshot: LocalWorkspaceSnapshot,
    ): List<Long> {
        check(
            pendingCommandCount() == 0 && pendingTaskOperationCount() == 0 &&
                pendingDurationOperationCount() == 0 && pendingAutoStartOperationCount() == 0 &&
                pendingSelectedTaskOperationCount() == 0,
        ) { "Local Iroh operations must be captured before applying remote records" }
        return insertIrohRecordsAndActivate(room, operations, snapshot)
    }

    @Transaction
    suspend fun activateIrohWorkspace(
        room: IrohRoomEntity,
        settings: ReplicationSettingsEntity,
        snapshot: LocalWorkspaceSnapshot,
    ) {
        updateIrohRoom(room)
        upsertReplicationSettings(settings)
        replaceWorkspace(snapshot)
    }

    @Transaction
    suspend fun restoreFromIrohWorkspace(
        room: IrohRoomEntity,
        settings: ReplicationSettingsEntity,
        snapshot: LocalWorkspaceSnapshot,
    ) {
        activateIrohWorkspace(room, settings, snapshot)
    }

    @Transaction
    suspend fun captureIrohOperations(
        room: IrohRoomEntity,
        operations: List<IrohOperationEntity>,
        snapshot: LocalWorkspaceSnapshot,
    ) {
        invalidateRoomCheckpointIfAtOrBeforeFrontier(room.roomId, operations)
        insertNewIrohOperations(operations)
        updateIrohRoom(room)
        replaceWorkspace(snapshot)
    }

    suspend fun invalidateRoomCheckpointIfAtOrBeforeFrontier(
        roomId: String,
        operations: List<IrohOperationEntity>,
    ) {
        if (operations.isEmpty()) return
        val checkpoint = irohRoomCheckpoint(roomId) ?: return
        if (operations.any { it.isAtOrBeforeFrontier(checkpoint) }) {
            deleteIrohRoomCheckpoint(roomId)
        }
    }
}

@Dao
interface IrohTaskPlanCommitDao : IrohWorkspaceTransactionsDao, TaskPlanDao {
    @Transaction
    suspend fun insertRemoteIrohRecordsWithTaskPlans(
        room: IrohRoomEntity,
        operations: List<IrohOperationEntity>,
        snapshot: LocalWorkspaceSnapshot,
        active: Boolean,
        planScope: String,
        planEntities: List<TaskPlanEntity>,
    ) {
        if (active) {
            insertRemoteIrohRecordsAndActivate(room, operations, snapshot)
        } else {
            insertIrohRecordsAtomically(room, operations)
        }
        commitDayPlanSync(planScope, planEntities, emptyList())
        if (taskPlanMeta(planScope) == null) {
            upsertTaskPlanMeta(TaskPlanMetaEntity(scope = planScope, adopted = true))
        }
    }

    @Transaction
    suspend fun captureIrohOperationsWithTaskPlans(
        room: IrohRoomEntity,
        operations: List<IrohOperationEntity>,
        snapshot: LocalWorkspaceSnapshot,
        hadRecords: Boolean,
        planScope: String,
        capturedPlanTaskIds: List<String>,
    ) {
        if (hadRecords) {
            captureIrohOperations(room, operations, snapshot)
        } else {
            val settings = ReplicationSettingsEntity(
                mode = me.egigoka.pomodorough.data.iroh.ReplicationMode.IROH.name,
                activeRoomId = room.roomId,
            )
            activateIrohWorkspace(room, settings, snapshot)
        }
        capturedPlanTaskIds.chunked(200).forEach { chunk ->
            deletePendingTaskPlansForTasks(planScope, chunk)
        }
    }
}

@Dao
interface IrohPersistenceDao :
    IrohRoomTransactionsDao,
    IrohWorkspaceTransactionsDao,
    IrohInventoryDao,
    IrohTaskPlanRecordsDao,
    IrohConflictsDao {
    /** The log replaces the records of the room: its queues go, and their conflict with them. */
    @Transaction
    suspend fun openRoomLog(roomId: String, snapshot: LocalWorkspaceSnapshot) {
        replaceWorkspace(snapshot)
        deleteIrohConflict(roomId)
    }

    /** Opens a joined room with its log at once: a room never stays open without the peer's copy. */
    @Transaction
    suspend fun activateJoinedRoomLog(
        room: IrohRoomEntity,
        settings: ReplicationSettingsEntity,
        snapshot: LocalWorkspaceSnapshot,
    ) {
        activateIrohWorkspace(room, settings, snapshot)
        deleteIrohConflict(room.roomId)
    }

    @Transaction
    suspend fun scrubDeletedIrohWorkspace(settings: ReplicationSettingsEntity) {
        deleteAllIrohRoomCheckpoints()
        deleteAllIrohOperations()
        deleteAllIrohPeers()
        deleteAllIrohConflicts()
        deleteAllIrohRooms()
        upsertReplicationSettings(settings)
    }
}

internal fun IrohOperationEntity.isAtOrBeforeFrontier(checkpoint: IrohRoomCheckpointEntity): Boolean {
    if (domain == IrohDomain.taskPlan.name) return false
    if (domain == IrohDomain.genesis.name) return true
    val wall = hlcWallMs.compareTo(checkpoint.frontierWallMs)
    if (wall != 0) return wall < 0
    val counter = hlcCounter.compareTo(checkpoint.frontierCounter)
    if (counter != 0) return counter < 0
    val device = IrohProtocolV1.utf8Compare(originDeviceId, checkpoint.frontierDeviceId)
    if (device != 0) return device < 0
    return IrohProtocolV1.utf8Compare(operationId, checkpoint.frontierOperationId) <= 0
}
