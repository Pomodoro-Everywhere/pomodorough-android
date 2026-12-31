package me.egigoka.pomodorough.data.iroh

import java.security.SecureRandom
import kotlinx.serialization.json.JsonElement
import me.egigoka.pomodorough.data.IrohEventLogDelta
import me.egigoka.pomodorough.data.IrohEventLogHello
import me.egigoka.pomodorough.data.TaskCompletion
import me.egigoka.pomodorough.data.local.IrohPeerEntity
import me.egigoka.pomodorough.data.local.IrohPersistenceDao
import me.egigoka.pomodorough.data.local.IrohRoomEntity
import me.egigoka.pomodorough.data.local.LocalWorkspaceCoordinator
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot
import me.egigoka.pomodorough.data.local.ReplicationSettingsEntity
import me.egigoka.pomodorough.data.local.TaskPlanDao

data class IrohRoomProjection(
    val snapshot: LocalWorkspaceSnapshot,
    val operationCount: Int,
)

class IrohRoomStore(
    private val dao: IrohPersistenceDao,
    vault: IrohSecretVault,
    sharedCoreDispatch: (String, String) -> JsonElement,
    private val workspaceCoordinator: LocalWorkspaceCoordinator = LocalWorkspaceCoordinator(),
    random: SecureRandom = SecureRandom(),
    currentTimeMillis: () -> Long = System::currentTimeMillis,
    roomCompletions: (scope: String) -> List<TaskCompletion> = { emptyList() },
) : IrohReplicationStore {
    private val projection = IrohRoomProjectionPersistence(
        rooms = dao,
        records = dao,
        sharedCoreDispatch = sharedCoreDispatch,
        currentTimeMillis = currentTimeMillis,
        checkpoints = dao,
    )
    private val taskPlanSync = IrohTaskPlanSync(
        dao = dao as? TaskPlanDao,
        sharedCoreDispatch = sharedCoreDispatch,
        currentTimeMillis = currentTimeMillis,
    )
    internal val roomLog = RoomLogPersistence(
        dao = dao,
        projection = projection,
        sharedCoreDispatch = sharedCoreDispatch,
        workspaceCoordinator = workspaceCoordinator,
        currentTimeMillis = currentTimeMillis,
        roomCompletions = roomCompletions,
    )

    private val peerRegistry = IrohPeerRegistryPersistence(dao)
    private val metadata = IrohRoomMetadataPersistence(
        dao = dao,
        conflicts = dao,
        vault = vault,
        peerRegistry = peerRegistry,
        projection = projection,
        workspaceCoordinator = workspaceCoordinator,
        random = random,
        currentTimeMillis = currentTimeMillis,
        taskPlanSync = taskPlanSync,
        roomLog = roomLog,
    )
    private val canonicalRecords = IrohCanonicalRecordPersistence(
        dao = dao,
        conflicts = dao,
        metadata = metadata,
        projection = projection,
        workspaceCoordinator = workspaceCoordinator,
        currentTimeMillis = currentTimeMillis,
        taskPlanSync = taskPlanSync,
    )
    private val inventoryReferences = IrohInventoryReferencePersistence(
        inventory = dao,
        rooms = dao,
        records = dao,
        conflicts = dao,
        peers = dao,
        metadata = metadata,
        canonicalRecords = canonicalRecords,
    )

    internal val coordinator: LocalWorkspaceCoordinator
        get() = workspaceCoordinator

    suspend fun replicationSettings(): ReplicationSettingsEntity = metadata.replicationSettings()

    suspend fun activeRoom(): IrohRoomEntity? = metadata.activeRoom()

    suspend fun activeRoomSecret(): ByteArray? = metadata.activeRoomSecret()

    suspend fun validateRoomSecrets() = metadata.validateRoomSecrets()

    suspend fun resetIdentityData() = metadata.resetIdentityData()

    suspend fun discardIncompleteRooms() = metadata.discardIncompleteRooms()

    suspend fun createRoom(name: String?): Pair<IrohRoomEntity, IrohRoomProjection> =
        metadata.createRoom(name)

    suspend fun prepareJoinedRoom(
        invite: IrohRoomInvite,
        endpointId: String,
    ): Pair<IrohRoomEntity, Boolean> = metadata.prepareJoinedRoom(invite, endpointId)

    suspend fun activateJoinedRoom(roomId: String): IrohRoomProjection =
        metadata.activateJoinedRoom(roomId)

    override suspend fun activateJoinedRoom(roomId: String, copy: IrohEventLogDelta): IrohRoomProjection =
        metadata.activateJoinedRoom(roomId, copy)

    /** Makes sure that the open room has an event log, which includes the edits still in the queues. */
    suspend fun openRoomLog(onStored: suspend () -> Unit = {}): IrohRoomProjection {
        val roomId = checkNotNull(replicationSettings().activeRoomId) { "No Iroh room is active" }
        roomLog.start(roomId, onStored)
        return IrohRoomProjection(dao.localWorkspaceSnapshot(), snapshot(roomId).operationCount)
    }

    override suspend fun roomLogHello(roomId: String, keyEpoch: Long): IrohEventLogHello =
        roomLog.hello(roomId, keyEpoch)

    override suspend fun roomLogDelta(roomId: String, remote: IrohEventLogHello, keyEpoch: Long): IrohEventLogDelta =
        roomLog.delta(roomId, remote, keyEpoch)

    override suspend fun applyRoomLogDelta(roomId: String, delta: IrohEventLogDelta, onStored: suspend () -> Unit) =
        roomLog.apply(roomId, delta, onStored)

    suspend fun activateExistingRoom(roomId: String): IrohRoomProjection =
        metadata.activateExistingRoom(roomId)

    suspend fun leaveActiveRoom(): LocalWorkspaceSnapshot = metadata.leaveActiveRoom()

    suspend fun setMode(mode: ReplicationMode): LocalWorkspaceSnapshot? = metadata.setMode(mode)

    suspend fun captureLocalOperations(): IrohRoomProjection = canonicalRecords.captureLocalOperations()

    override suspend fun insertRemoteRecords(roomId: String, records: List<IrohOperationRecord>) =
        canonicalRecords.insertRemoteRecords(roomId, records)

    override suspend fun refreshProjection(roomId: String): IrohRoomProjection =
        canonicalRecords.refreshProjection(roomId)

    override suspend fun inventory(
        roomId: String,
        after: String?,
        limit: Int,
    ): Pair<List<IrohInventoryEntry>, String?> = inventoryReferences.inventory(roomId, after, limit)

    override suspend fun inventory(
        roomId: String,
        after: String?,
        limit: Int,
        includeTaskPlans: Boolean,
    ): Pair<List<IrohInventoryEntry>, String?> =
        inventoryReferences.inventory(roomId, after, limit, includeTaskPlans)

    override suspend fun operations(
        roomId: String,
        references: List<IrohInventoryReference>,
    ): List<IrohOperationRecord> = inventoryReferences.operations(roomId, references)

    override suspend fun missingReferences(
        roomId: String,
        remote: List<IrohInventoryEntry>,
    ): List<IrohInventoryReference> = inventoryReferences.missingReferences(roomId, remote)

    override suspend fun upsertPeer(peer: IrohPeerEntity) = peerRegistry.upsertPeer(peer)

    override suspend fun peers(roomId: String): List<IrohPeerEntity> = peerRegistry.peers(roomId)

    override suspend fun hasGenesis(roomId: String): Boolean = metadata.hasGenesis(roomId)

    override suspend fun snapshot(roomId: String): IrohNetworkState = inventoryReferences.snapshot(roomId)

    suspend fun discardIncompleteInactiveRoom(roomId: String) =
        metadata.discardIncompleteInactiveRoom(roomId)

    suspend fun clearAccountData() = metadata.clearAccountData()

    suspend fun scrubDeletedAccount() = metadata.scrubDeletedAccount()
}
