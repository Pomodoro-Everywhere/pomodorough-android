package me.egigoka.pomodorough.data.iroh

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import me.egigoka.pomodorough.data.CoreJsonCaller
import me.egigoka.pomodorough.data.CorruptStateCategory
import me.egigoka.pomodorough.data.CorruptStateReporter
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

/** The peer asked for a room this device does not have open, or whose log has not started yet. */
internal class RoomLogUnavailableException(message: String) : IllegalStateException(message)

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

    /**
     * Makes sure that the open room has a log: the one it was last saved with, or a new one from
     * the state its records show. An open log stays. [onStored] is as in [apply].
     */
    suspend fun start(roomId: String, onStored: suspend () -> Unit = {}) = workspaceCoordinator.withLock {
        if (storedLog(openRoom(roomId), roomId) != null) return@withLock
        val stored = savedWithLog(roomId) ?: dao.localWorkspaceSnapshot()
        val opened = opened(roomId, stored)
        withContext(NonCancellable) {
            dao.replaceWorkspace(opened)
            onStored()
        }
    }

    /** The workspace of a joined room: [stored], what this device last had of it, and the peer's [copy]. */
    suspend fun joined(
        roomId: String,
        stored: LocalWorkspaceSnapshot,
        copy: IrohEventLogDelta,
    ): LocalWorkspaceSnapshot = opened(roomId, stored) { applied(it, copy) }

    /** The workspace of a new room, which starts with what [state] shows. */
    suspend fun created(roomId: String, state: LocalWorkspaceSnapshot): LocalWorkspaceSnapshot =
        LocalWorkspaceSnapshot(showing(state.local, seeded(roomId, state)))

    /** What this device last had of a room, with a log when an older version saved it without one. */
    suspend fun withLog(roomId: String, stored: LocalWorkspaceSnapshot): LocalWorkspaceSnapshot =
        if (storedLog(stored.local, roomId) != null) stored else opened(roomId, stored)

    private suspend fun opened(
        roomId: String,
        stored: LocalWorkspaceSnapshot,
        change: (PersistedEventLogState) -> PersistedEventLogState = { it },
    ): LocalWorkspaceSnapshot {
        val log = storedLog(stored.local, roomId)
        if (log == null && dao.hasIrohGenesis(roomId) == 0) {
            // This device never had the room's state: what it shows belongs to another workspace.
            return LocalWorkspaceSnapshot(shown(stored.local, change(emptyLog(roomId, stored.local.deviceId))))
        }
        return LocalWorkspaceSnapshot(showing(stored.local, change(log ?: seeded(roomId, stored))))
    }

    /** The room's saved state still has the log after the open workspace lost it. */
    private suspend fun savedWithLog(roomId: String): LocalWorkspaceSnapshot? = try {
        dao.irohRoom(roomId)?.let { WorkspaceCodec.decode(it.roomStateJson) }
            ?.takeIf { storedLog(it.local, roomId) != null }
    } catch (_: IllegalArgumentException) {
        CorruptStateReporter.report(CorruptStateCategory.Decoding)
        null
    }

    private suspend fun openRoom(roomId: String): LocalStateEntity {
        val settings = dao.replicationSettings()
        if (settings?.mode != ReplicationMode.IROH.name || settings.activeRoomId != roomId) {
            throw RoomLogUnavailableException("Iroh room is not open")
        }
        return checkNotNull(dao.localState()) { "Local workspace is missing" }
    }

    private suspend fun openLog(roomId: String): Pair<LocalStateEntity, PersistedEventLogState> {
        val local = openRoom(roomId)
        val log = storedLog(local, roomId)
            ?: throw RoomLogUnavailableException("The open Iroh room has no event log")
        return local to log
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
        return projection.followingPeerClear(local, shown(local, log))
    }

    private fun shown(local: LocalStateEntity, log: PersistedEventLogState): LocalStateEntity {
        val shown = EventLogRuntime.withOwnedSessionOpen(
            log, EventLogRuntime.reduceProjection(log, coreCall, currentTimeMillis()), local.ownedTimerId, coreCall,
        )
        val settings = json.decodeFromString<TimerSettings>(local.settingsJson)
        return EventLogRuntime.applyProjectionToLocal(local, log, shown, settings, json).first
    }

    private suspend fun seeded(roomId: String, stored: LocalWorkspaceSnapshot): PersistedEventLogState {
        val scope = RoomEventLog.ownerId(roomId)
        val state = projection.eventLogSeed(stored, roomCompletions(scope), roomPlans(scope))
        return RoomEventLog.seed(roomId, stored.local.deviceId, state, coreCall)
    }

    private suspend fun roomPlans(scope: String): List<TaskPlanRecord> {
        val plans = dao as? TaskPlanDao ?: return emptyList()
        val saved = plans.taskPlans(scope).map { it.toModel() } + plans.pendingTaskPlans(scope).map { it.toModel() }
        return saved.associateBy { it.taskId }.values.toList()
    }

    private fun emptyLog(roomId: String, deviceId: String) =
        PersistedEventLogState(ownerId = RoomEventLog.ownerId(roomId), active = true, deviceId = deviceId)
}
