package me.egigoka.pomodorough.data.iroh

import java.security.SecureRandom
import kotlinx.serialization.encodeToString
import me.egigoka.pomodorough.data.CorruptStateCategory
import me.egigoka.pomodorough.data.CorruptStateReporter
import me.egigoka.pomodorough.data.IrohEventLogDelta
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.local.IrohConflictsDao
import me.egigoka.pomodorough.data.local.IrohPeerEntity
import me.egigoka.pomodorough.data.local.IrohPersistenceDao
import me.egigoka.pomodorough.data.local.IrohRoomEntity
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.LocalWorkspaceCoordinator
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot
import me.egigoka.pomodorough.data.local.ReplicationSettingsEntity
import me.egigoka.pomodorough.data.local.loadRoomsBounded

internal class IrohRoomMetadataPersistence(
    private val dao: IrohPersistenceDao,
    private val conflicts: IrohConflictsDao,
    private val vault: IrohSecretVault,
    private val peerRegistry: IrohPeerRegistryPersistence,
    private val projection: IrohRoomProjectionPersistence,
    private val workspaceCoordinator: LocalWorkspaceCoordinator,
    private val random: SecureRandom,
    private val currentTimeMillis: () -> Long,
    private val taskPlanSync: IrohTaskPlanSync? = null,
    private val roomLog: RoomLogPersistence? = null,
) {
    suspend fun replicationSettings(): ReplicationSettingsEntity =
        dao.replicationSettings() ?: ReplicationSettingsEntity(mode = ReplicationMode.CENTRALIZED.name)
            .also { dao.upsertReplicationSettings(it) }

    suspend fun activeRoom(): IrohRoomEntity? = replicationSettings().activeRoomId?.let { roomId ->
        dao.irohRoom(roomId)
    }

    suspend fun activeRoomSecret(): ByteArray? = activeRoom()?.let { room ->
        vault.decryptRoomSecret(room.roomId, room.encryptedRoomSecret)
    }

    suspend fun validateRoomSecrets() {
        dao.loadRoomsBounded().forEach { room ->
            vault.decryptRoomSecret(room.roomId, room.encryptedRoomSecret).fill(0)
        }
    }

    suspend fun resetIdentityData() = workspaceCoordinator.withLock {
        val settings = replicationSettings()
        val rooms = dao.loadRoomsBounded()
        val restored = identityResetWorkspace(settings, rooms)
        dao.resetIrohIdentity(
            rooms.map(IrohRoomEntity::roomId),
            restored,
            ReplicationSettingsEntity(mode = ReplicationMode.OFFLINE.name),
        )
    }

    private suspend fun identityResetWorkspace(
        settings: ReplicationSettingsEntity,
        rooms: List<IrohRoomEntity>,
    ): LocalWorkspaceSnapshot {
        val activeRoom = rooms.singleOrNull { it.roomId == settings.activeRoomId }
        if (settings.mode == ReplicationMode.IROH.name) {
            return WorkspaceCodec.decode(
                checkNotNull(activeRoom) { "Active Iroh room is missing" }.returnStateJson,
            )
        }
        return dao.localWorkspaceSnapshot()
    }

    suspend fun discardIncompleteRooms() {
        val activeRoomId = replicationSettings().activeRoomId
        val incomplete = dao.irohRoomsWithoutGenesis().filterNot { room ->
            room.hasStoredEventLog() || (room.roomId == activeRoomId && activeWorkspaceIsRoomLog())
        }
        val activeRoomIsMissing = activeRoomId != null && dao.irohRoom(activeRoomId) == null
        if (activeRoomIsMissing || incomplete.any { it.roomId == activeRoomId }) {
            dao.upsertReplicationSettings(ReplicationSettingsEntity(mode = ReplicationMode.OFFLINE.name))
        }
        incomplete.forEach { dao.deleteIrohRoom(it.roomId) }
    }

    // The open workspace is newer than the state its room was opened with.
    private suspend fun activeWorkspaceIsRoomLog(): Boolean =
        RoomEventLog.isStoredRoomLog(dao.localWorkspaceSnapshot().local.eventLogStateJson)

    private suspend fun openRoom(): IrohRoomEntity? =
        replicationSettings().takeIf { it.mode == ReplicationMode.IROH.name }?.activeRoomId?.let { dao.irohRoom(it) }

    // The workspace of an open room is not one to return to: the room holds the one it was opened from.
    private suspend fun workspaceToReturnTo(): String =
        openRoom()?.returnStateJson ?: WorkspaceCodec.encodeReturnState(dao.localWorkspaceSnapshot())

    // Edits of a room with an event log reach its stored state only when the room is closed.
    private suspend fun saveOpenRoomLog() {
        if (!activeWorkspaceIsRoomLog()) return
        val room = openRoom() ?: return
        dao.updateIrohRoom(room.copy(roomStateJson = WorkspaceCodec.encodeRoomState(dao.localWorkspaceSnapshot())))
    }

    private fun IrohRoomEntity.hasStoredEventLog(): Boolean = runCatching {
        RoomEventLog.isStoredRoomLog(WorkspaceCodec.decode(roomStateJson).local.eventLogStateJson)
    }.onFailure { CorruptStateReporter.report(CorruptStateCategory.Decoding) }.getOrDefault(false)

    suspend fun createRoom(name: String?): Pair<IrohRoomEntity, IrohRoomProjection> =
        workspaceCoordinator.withLock { createRoomLocked(name) }

    private suspend fun createRoomLocked(name: String?): Pair<IrohRoomEntity, IrohRoomProjection> {
        require(IrohProtocolV1.isDisplayName(name)) {
            "Room name must contain 1 through 64 Unicode scalars"
        }
        validateRoomSecrets()
        val shown = dao.localWorkspaceSnapshot()
        val secret = ByteArray(32).also(random::nextBytes)
        val roomId = IrohProtocolV1.roomId(secret)
        return try {
            val genesis = projection.genesis(shown)
            val genesisRecord = IrohOperationRecord.genesis(shown.local.deviceId, genesis).also {
                it.validate()
            }
            val roomState = projection.makeGenesisState(shown, genesis)
            val room = IrohRoomEntity(
                roomId = roomId,
                roomName = name,
                encryptedRoomSecret = vault.encryptRoomSecret(roomId, secret),
                returnStateJson = workspaceToReturnTo(),
                roomStateJson = WorkspaceCodec.encodeRoomState(roomState),
                createdAtMs = currentTimeMillis(),
                activated = true,
            )
            saveOpenRoomLog()
            dao.createIrohRoom(
                room,
                genesisRecord.toIrohEntity(roomId),
                ReplicationSettingsEntity(mode = ReplicationMode.IROH.name, activeRoomId = roomId),
                roomState,
            )
            room to IrohRoomProjection(roomState, 1)
        } finally {
            secret.fill(0)
        }
    }

    suspend fun prepareJoinedRoom(
        invite: IrohRoomInvite,
        endpointId: String,
    ): Pair<IrohRoomEntity, Boolean> = workspaceCoordinator.withLock {
        val peer = peerRegistry.joinedRoomPeer(invite, endpointId)
        val existing = dao.irohRoom(invite.roomId)
        if (existing != null) return@withLock prepareExistingJoinedRoom(existing, invite, peer)
        validateRoomSecrets()
        val roomState = projection.makeRoomDeviceState(dao.localWorkspaceSnapshot())
        val room = IrohRoomEntity(
            roomId = invite.roomId,
            roomName = invite.roomName,
            encryptedRoomSecret = vault.encryptRoomSecret(invite.roomId, invite.roomSecret),
            returnStateJson = workspaceToReturnTo(),
            roomStateJson = WorkspaceCodec.encodeRoomState(roomState),
            createdAtMs = currentTimeMillis(),
            activated = false,
        )
        peerRegistry.prepareJoinedRoom(room, peer)
        room to true
    }

    private suspend fun prepareExistingJoinedRoom(
        existing: IrohRoomEntity,
        invite: IrohRoomInvite,
        peer: IrohPeerEntity,
    ): Pair<IrohRoomEntity, Boolean> {
        val savedSecret = vault.decryptRoomSecret(existing.roomId, existing.encryptedRoomSecret)
        try {
            require(savedSecret.contentEquals(invite.roomSecret)) {
                "Saved Iroh room credentials do not match invite"
            }
        } finally {
            savedSecret.fill(0)
        }
        val prepared = if (existing.activated) {
            existing.copy(returnStateJson = workspaceToReturnTo())
        } else {
            existing
        }
        peerRegistry.prepareExistingJoinedRoom(prepared, peer)
        return prepared to false
    }

    suspend fun activateJoinedRoom(roomId: String): IrohRoomProjection =
        workspaceCoordinator.withLock { activateRoomLocked(roomId) }

    /** Opens a joined room with what this device already had of it and the peer's [copy]. */
    suspend fun activateJoinedRoom(roomId: String, copy: IrohEventLogDelta): IrohRoomProjection =
        workspaceCoordinator.withLock {
            saveOpenRoomLog()
            val room = checkNotNull(dao.irohRoom(roomId)) { "Iroh room is missing" }
            // Before this line fails nothing is saved, so a refused copy leaves the room closed.
            val snapshot = checkNotNull(roomLog).joined(roomId, storedRoomWorkspace(room).snapshot, copy)
            dao.activateJoinedRoomLog(
                room = room.copy(
                    returnStateJson = workspaceToReturnTo(),
                    roomStateJson = WorkspaceCodec.encodeRoomState(snapshot),
                    activated = true,
                ),
                settings = ReplicationSettingsEntity(mode = ReplicationMode.IROH.name, activeRoomId = roomId),
                snapshot = snapshot,
            )
            IrohRoomProjection(snapshot, 0)
        }

    private suspend fun activateRoomLocked(roomId: String): IrohRoomProjection {
        // Before reading the room: opening the open room again must not replace its workspace.
        saveOpenRoomLog()
        val room = checkNotNull(dao.irohRoom(roomId)) { "Iroh room is missing" }
        val projected = storedRoomWorkspace(room)
        val updated = room.copy(
            returnStateJson = workspaceToReturnTo(),
            roomStateJson = WorkspaceCodec.encodeRoomState(projected.snapshot),
            activated = true,
        )
        dao.activateIrohWorkspace(
            room = updated,
            settings = ReplicationSettingsEntity(mode = ReplicationMode.IROH.name, activeRoomId = roomId),
            snapshot = projected.snapshot,
        )
        mergeStoredRoomTaskPlans(roomId, projected.snapshot)
        return projected
    }

    suspend fun activateExistingRoom(roomId: String): IrohRoomProjection =
        workspaceCoordinator.withLock { activateExistingRoomLocked(roomId) }

    private suspend fun activateExistingRoomLocked(roomId: String): IrohRoomProjection {
        checkNotNull(dao.irohRoom(roomId)) { "Iroh room is missing" }
        return activateRoomLocked(roomId)
    }

    /**
     * The saved workspace, once the room has a log. A room without records has nothing to project,
     * and records in conflict cannot be: their room keeps what it showed last.
     */
    private suspend fun storedRoomWorkspace(room: IrohRoomEntity): IrohRoomProjection =
        if (room.hasStoredEventLog() || !hasGenesis(room.roomId) || conflicts.irohConflict(room.roomId) != null) {
            IrohRoomProjection(WorkspaceCodec.decode(room.roomStateJson), 0)
        } else {
            projection.project(room.roomId)
        }

    private suspend fun mergeStoredRoomTaskPlans(roomId: String, snapshot: LocalWorkspaceSnapshot) {
        // The event log holds the plans itself.
        if (RoomEventLog.isStoredRoomLog(snapshot.local.eventLogStateJson)) return
        val sync = taskPlanSync ?: return
        val records = dao.irohOperationsByDomain(roomId, IrohDomain.taskPlan.name)
            .map { it.toIrohRecord().also(IrohOperationRecord::validate) }
        if (records.isNotEmpty()) sync.mergeRemoteRecords(roomId, records, snapshot)
    }

    suspend fun leaveActiveRoom(): LocalWorkspaceSnapshot = workspaceCoordinator.withLock {
        val settings = replicationSettings()
        val roomId = checkNotNull(settings.activeRoomId) { "No Iroh room is active" }
        val room = checkNotNull(dao.irohRoom(roomId)) { "Active Iroh room is missing" }
        val restored = WorkspaceCodec.decode(room.returnStateJson)
        val updated = room.copy(roomStateJson = WorkspaceCodec.encodeRoomState(dao.localWorkspaceSnapshot()))
        dao.restoreFromIrohWorkspace(
            room = updated,
            settings = ReplicationSettingsEntity(mode = ReplicationMode.OFFLINE.name),
            snapshot = restored,
        )
        restored
    }

    suspend fun setMode(mode: ReplicationMode): LocalWorkspaceSnapshot? =
        workspaceCoordinator.withLock {
            val current = replicationSettings()
            if (mode == ReplicationMode.IROH) {
                val roomId = current.activeRoomId ?: dao.preferredIrohRoom()?.roomId
                    ?: throw IllegalStateException("Create or join an Iroh room before selecting Iroh mode")
                return@withLock activateExistingRoomLocked(roomId).snapshot
            }
            if (current.mode == ReplicationMode.IROH.name && current.activeRoomId != null) {
                val room = checkNotNull(dao.irohRoom(current.activeRoomId)) { "Active Iroh room is missing" }
                val restored = WorkspaceCodec.decode(room.returnStateJson)
                val updated = room.copy(roomStateJson = WorkspaceCodec.encodeRoomState(dao.localWorkspaceSnapshot()))
                dao.restoreFromIrohWorkspace(
                    room = updated,
                    settings = ReplicationSettingsEntity(mode = mode.name),
                    snapshot = restored,
                )
                return@withLock restored
            }
            dao.upsertReplicationSettings(ReplicationSettingsEntity(mode = mode.name))
            null
        }

    suspend fun hasGenesis(roomId: String): Boolean = dao.hasIrohGenesis(roomId) == 1

    suspend fun discardIncompleteInactiveRoom(roomId: String) {
        require(replicationSettings().activeRoomId != roomId) { "Active Iroh room cannot be discarded" }
        val room = dao.irohRoom(roomId) ?: return
        if (!hasGenesis(roomId) && !room.hasStoredEventLog() && conflicts.irohConflict(roomId) == null) {
            dao.deleteIrohRoom(roomId)
        }
    }

    suspend fun clearAccountData() = workspaceCoordinator.withLock {
        val stored = dao.localWorkspaceSnapshot()
        val current = stored.withoutIrohAccount()
        val malformedRoomIds = mutableListOf<String>()
        val clearedRooms = dao.loadRoomsBounded().mapNotNull { room ->
            runCatching {
                val returned = WorkspaceCodec.decode(room.returnStateJson)
                val roomState = WorkspaceCodec.decode(room.roomStateJson)
                room.copy(
                    returnStateJson = WorkspaceCodec.encodeReturnState(
                        returned.withoutIrohAccount(),
                    ),
                    roomStateJson = WorkspaceCodec.encodeRoomState(
                        roomState.withoutIrohAccount(),
                    ),
                )
            }.getOrElse {
                malformedRoomIds += room.roomId
                null
            }
        }
        val storedSettings = replicationSettings()
        val clearedSettings = if (storedSettings.activeRoomId in malformedRoomIds) {
            ReplicationSettingsEntity(mode = ReplicationMode.OFFLINE.name)
        } else {
            storedSettings
        }
        dao.clearIrohAccountData(
            rooms = clearedRooms,
            malformedRoomIds = malformedRoomIds,
            snapshot = current,
            settings = clearedSettings,
        )
    }

    // A78 product decision: account DELETION wipes rooms, peers,
    // operations, conflicts, and the Iroh vault (endpoint secret +
    // Keystore key). LOGOUT keeps device-local P2P rows and secrets
    // (clearAccountData scrubs account fields only) so signing back in
    // on the same device restores rooms; deletion is irreversible so it
    // must not leave join-capable secrets behind.
    suspend fun scrubDeletedAccount() = workspaceCoordinator.withLock {
        vault.clearAccountSecrets()
        dao.scrubDeletedIrohWorkspace(
            ReplicationSettingsEntity(mode = ReplicationMode.OFFLINE.name),
        )
    }
}

private fun LocalWorkspaceSnapshot.withoutIrohAccount(): LocalWorkspaceSnapshot {
    // A room with an event log belongs to the room, not to the account that is signed in.
    val preserveDomain = local.ownerUserId == null || RoomEventLog.isStoredRoomLog(local.eventLogStateJson)
    return withoutIrohAccount(preserveDomain)
}

private fun LocalWorkspaceSnapshot.withoutIrohAccount(preserveDomain: Boolean): LocalWorkspaceSnapshot = copy(
    local = local.withoutIrohAccount(preserveDomain),
    commands = commands.takeIf { preserveDomain }.orEmpty(),
    taskOperations = taskOperations.takeIf { preserveDomain }.orEmpty(),
    durationOperations = durationOperations.takeIf { preserveDomain }.orEmpty(),
    autoStartOperations = autoStartOperations.takeIf { preserveDomain }.orEmpty(),
    selectedTaskOperations = selectedTaskOperations.takeIf { preserveDomain }.orEmpty(),
    bootstrapResolution = null,
)

private fun LocalStateEntity.withoutIrohAccount(preserveDomain: Boolean): LocalStateEntity {
    val clearedSettings = TimerSettings()
        .withDurations(me.egigoka.pomodorough.data.DurationsMs())
        .copy(autoStartBreaks = false)
    return copy(
        revision = 0,
        canonicalTimerJson = canonicalTimerJson.takeIf { preserveDomain },
        historyJson = historyJson.takeIf { preserveDomain } ?: "[]",
        settingsJson = if (preserveDomain) settingsJson else IrohJson.strict.encodeToString(clearedSettings),
        userJson = null,
        ownerUserId = null,
        tasksJson = tasksJson.takeIf { preserveDomain } ?: "[]",
        knownTasksJson = knownTasksJson.takeIf { preserveDomain } ?: "[]",
        selectedTaskId = selectedTaskId.takeIf { preserveDomain },
        canonicalAutoStartBreaks = canonicalAutoStartBreaks.takeIf { preserveDomain } ?: false,
        ownedTimerId = ownedTimerId.takeIf { preserveDomain },
        serverClockOffsetMs = null,
        serverClockUncertaintyMs = null,
        serverClockSamplePhysicalMs = null,
        serverClockSampleElapsedRealtimeMs = null,
        serverClockBootId = null,
        // The safe base describes the retained canonical domain, so a cleared domain drops it.
        safeBaseDurationsJson = safeBaseDurationsJson.takeIf { preserveDomain },
        safeBaseSelectedTaskId = safeBaseSelectedTaskId.takeIf { preserveDomain },
        safeCanonicalHeadWallMs = safeCanonicalHeadWallMs.takeIf { preserveDomain },
        safeCanonicalHeadCounter = safeCanonicalHeadCounter.takeIf { preserveDomain },
        eventLogStateJson = eventLogStateJson.takeIf { RoomEventLog.isStoredRoomLog(it) },
        // The markers describe the retained queue, so they go with it.
        legacyDependencyInputJson = legacyDependencyInputJson.takeIf { preserveDomain },
        legacyDependencyResultJson = legacyDependencyResultJson.takeIf { preserveDomain },
    )
}
