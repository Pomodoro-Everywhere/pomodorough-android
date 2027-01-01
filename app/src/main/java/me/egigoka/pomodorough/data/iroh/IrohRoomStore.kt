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
        vault = vault,
        peerRegistry = peerRegistry,
        projection = projection,
        workspaceCoordinator = workspaceCoordinator,
        random = random,
        currentTimeMillis = currentTimeMillis,
        roomLog = roomLog,
    )

    internal val coordinator: LocalWorkspaceCoordinator
        get() = workspaceCoordinator

    suspend fun replicationSettings(): ReplicationSettingsEntity = metadata.replicationSettings()

    suspend fun activeRoom(): IrohRoomEntity? = metadata.activeRoom()

    suspend fun activeRoomSecret(): ByteArray? = metadata.activeRoomSecret()

    suspend fun validateRoomSecrets() = metadata.validateRoomSecrets()

    suspend fun resetIdentityData() = metadata.resetIdentityData()

    suspend fun discardIncompleteRooms() = metadata.discardIncompleteRooms()

    suspend fun createRoom(name: String?): IrohRoomEntity =
        metadata.createRoom(name)

    suspend fun prepareJoinedRoom(
        invite: IrohRoomInvite,
        endpointId: String,
    ): Pair<IrohRoomEntity, Boolean> = metadata.prepareJoinedRoom(invite, endpointId)

    override suspend fun activateJoinedRoom(roomId: String, copy: IrohEventLogDelta): LocalWorkspaceSnapshot =
        metadata.activateJoinedRoom(roomId, copy)

    /** Makes sure that the open room has an event log: an older version may have left it without one. */
    suspend fun openRoomLog(onStored: suspend () -> Unit = {}) {
        val roomId = checkNotNull(replicationSettings().activeRoomId) { "No Iroh room is active" }
        roomLog.start(roomId, onStored)
    }

    override suspend fun roomLogHello(roomId: String, keyEpoch: Long): IrohEventLogHello =
        roomLog.hello(roomId, keyEpoch)

    override suspend fun roomLogDelta(roomId: String, remote: IrohEventLogHello, keyEpoch: Long): IrohEventLogDelta =
        roomLog.delta(roomId, remote, keyEpoch)

    override suspend fun applyRoomLogDelta(roomId: String, delta: IrohEventLogDelta, onStored: suspend () -> Unit) =
        roomLog.apply(roomId, delta, onStored)

    suspend fun activateExistingRoom(roomId: String): LocalWorkspaceSnapshot =
        metadata.activateExistingRoom(roomId)

    suspend fun leaveActiveRoom(): LocalWorkspaceSnapshot = metadata.leaveActiveRoom()

    suspend fun setMode(mode: ReplicationMode): LocalWorkspaceSnapshot? = metadata.setMode(mode)

    override suspend fun upsertPeer(peer: IrohPeerEntity) = peerRegistry.upsertPeer(peer)

    override suspend fun peers(roomId: String): List<IrohPeerEntity> = peerRegistry.peers(roomId)

    override suspend fun snapshot(roomId: String): IrohNetworkState = metadata.snapshot(roomId)

    suspend fun discardIncompleteInactiveRoom(roomId: String) =
        metadata.discardIncompleteInactiveRoom(roomId)

    suspend fun clearAccountData() = metadata.clearAccountData()

    suspend fun scrubDeletedAccount() = metadata.scrubDeletedAccount()
}
