package me.egigoka.pomodorough.data.iroh

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import me.egigoka.pomodorough.data.CoreJsonCaller
import me.egigoka.pomodorough.data.EventLogRuntime
import me.egigoka.pomodorough.data.EventLogSyncEngine
import me.egigoka.pomodorough.data.IrohEventLogDelta
import me.egigoka.pomodorough.data.IrohEventLogHello
import me.egigoka.pomodorough.data.PersistedEventLogState
import me.egigoka.pomodorough.data.TaskCompletion
import me.egigoka.pomodorough.data.TaskPlanRecord
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.local.IrohPersistenceDao
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.LocalWorkspaceCoordinator
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot
import me.egigoka.pomodorough.data.local.TaskPlanDao

/**
 * The stored event log of the open room, as the exchanges with its peers read and change it. The
 * log and the workspace it shows are always saved together, under the workspace lock.
 */
internal class RoomLogPersistence(
    private val dao: IrohPersistenceDao,
    private val projection: IrohRoomProjectionPersistence,
    sharedCoreDispatch: (String, String) -> JsonElement,
    private val workspaceCoordinator: LocalWorkspaceCoordinator,
    private val currentTimeMillis: () -> Long,
    private val roomCompletions: (scope: String) -> List<TaskCompletion>,
) {
    private val coreCall: CoreJsonCaller = { operation, input -> sharedCoreDispatch(operation, input).toString() }
    private val json = IrohJson.strict

    suspend fun hello(roomId: String, keyEpoch: Long): IrohEventLogHello = workspaceCoordinator.withLock {
        engine(openLog(roomId).second).buildIrohHello(roomId, keyEpoch)
    }

    suspend fun delta(roomId: String, remote: IrohEventLogHello, keyEpoch: Long): IrohEventLogDelta =
        workspaceCoordinator.withLock { engine(openLog(roomId).second).buildIrohDelta(roomId, remote, keyEpoch) }

    /**
     * [onStored] has to load the workspace again. It runs before the lock opens: an edit made from
     * the state in memory would otherwise replace the stored log and lose what the peer sent.
     * A delta without events can still bring a snapshot. A delta with nothing new only saves when
     * the peer was seen, which compaction needs, and leaves the shown workspace alone.
     */
    suspend fun apply(roomId: String, delta: IrohEventLogDelta, onStored: suspend () -> Unit) =
        workspaceCoordinator.withLock {
            val (local, log) = openLog(roomId)
            val next = applied(log, delta)
            if (next.copy(peerCursors = log.peerCursors) == log) {
                dao.updateState(local.copy(eventLogStateJson = EventLogRuntime.encodeState(next)))
                return@withLock
            }
            val shown = showing(local, next)
            withContext(NonCancellable) {
                dao.updateState(shown)
                onStored()
            }
        }

    /** Starts the log of the open room from the state its records show. An open log stays. */
    suspend fun start(roomId: String) = workspaceCoordinator.withLock {
        val local = openRoom(roomId)
        if (storedLog(local, roomId) == null) save(roomId, local, seeded(roomId, local.deviceId))
    }

    /** Opens the log of a joined room with what the peer sent. */
    suspend fun join(roomId: String, delta: IrohEventLogDelta) = workspaceCoordinator.withLock {
        val local = openRoom(roomId)
        val log = storedLog(local, roomId)
            ?: if (dao.hasIrohGenesis(roomId) > 0) seeded(roomId, local.deviceId) else emptyLog(roomId, local.deviceId)
        save(roomId, local, applied(log, delta))
    }

    private suspend fun openRoom(roomId: String): LocalStateEntity {
        val settings = dao.replicationSettings()
        check(settings?.mode == ReplicationMode.IROH.name && settings.activeRoomId == roomId) {
            "Iroh room is not open"
        }
        return checkNotNull(dao.localState()) { "Local workspace is missing" }
    }

    private suspend fun openLog(roomId: String): Pair<LocalStateEntity, PersistedEventLogState> {
        val local = openRoom(roomId)
        return local to checkNotNull(storedLog(local, roomId)) { "The open Iroh room has no event log" }
    }

    private fun storedLog(local: LocalStateEntity, roomId: String): PersistedEventLogState? =
        EventLogRuntime.parseState(local)?.takeIf { it.ownerId == RoomEventLog.ownerId(roomId) }

    private fun engine(log: PersistedEventLogState) = EventLogSyncEngine.fromPersisted(log, coreCall)

    private fun applied(log: PersistedEventLogState, delta: IrohEventLogDelta): PersistedEventLogState {
        val engine = engine(log)
        engine.applyIrohDelta(delta, currentTimeMillis())
        engine.maybeCompactLocal(currentTimeMillis())
        return engine.toPersisted(
            log.ownerId, active = true, cutoverRevision = null, healingStaging = log.healingStaging,
        )
    }

    private fun showing(local: LocalStateEntity, log: PersistedEventLogState): LocalStateEntity {
        val shown = EventLogRuntime.withOwnedSessionOpen(
            log, EventLogRuntime.reduceProjection(log, coreCall, currentTimeMillis()), local.ownedTimerId, coreCall,
        )
        val settings = json.decodeFromString<TimerSettings>(local.settingsJson)
        val next = EventLogRuntime.applyProjectionToLocal(local, log, shown, settings, json).first
        return projection.followingPeerClear(local, IrohRoomProjection(LocalWorkspaceSnapshot(next), 0)).snapshot.local
    }

    // The seed holds the queued edits, and a conflict of the records has no meaning for the log.
    private suspend fun save(roomId: String, local: LocalStateEntity, log: PersistedEventLogState) {
        dao.openRoomLog(roomId, LocalWorkspaceSnapshot(showing(local, log)))
    }

    private suspend fun seeded(roomId: String, deviceId: String): PersistedEventLogState {
        val scope = RoomEventLog.ownerId(roomId)
        val state = projection.eventLogSeed(dao.localWorkspaceSnapshot(), roomCompletions(scope), roomPlans(scope))
        return RoomEventLog.seed(roomId, deviceId, state, coreCall)
    }

    private suspend fun roomPlans(scope: String): List<TaskPlanRecord> {
        val plans = dao as? TaskPlanDao ?: return emptyList()
        val saved = plans.taskPlans(scope).map { it.toModel() } + plans.pendingTaskPlans(scope).map { it.toModel() }
        return saved.associateBy { it.taskId }.values.toList()
    }

    private fun emptyLog(roomId: String, deviceId: String) =
        PersistedEventLogState(ownerId = RoomEventLog.ownerId(roomId), active = true, deviceId = deviceId)
}
