package me.egigoka.pomodorough.data.local

import androidx.room.Dao
import androidx.room.Transaction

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
    IrohRoomMetadataDao {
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
        settings: ReplicationSettingsEntity,
        snapshot: LocalWorkspaceSnapshot,
    ) {
        insertIrohRoom(room)
        upsertReplicationSettings(settings)
        replaceWorkspace(snapshot)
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
}

@Dao
interface IrohPersistenceDao :
    IrohRoomTransactionsDao,
    IrohWorkspaceTransactionsDao,
    IrohRecordsDao {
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
