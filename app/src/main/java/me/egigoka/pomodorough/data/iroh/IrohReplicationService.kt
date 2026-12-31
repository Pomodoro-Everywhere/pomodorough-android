package me.egigoka.pomodorough.data.iroh

import kotlin.math.min
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import me.egigoka.pomodorough.data.CoreJsonCaller
import me.egigoka.pomodorough.data.IrohEventLogDelta
import me.egigoka.pomodorough.data.IrohEventLogHello
import me.egigoka.pomodorough.data.local.IrohPeerEntity

interface IrohReplicationStore {
    suspend fun upsertPeer(peer: IrohPeerEntity)
    suspend fun inventory(
        roomId: String,
        after: String?,
        limit: Int,
    ): Pair<List<IrohInventoryEntry>, String?>
    suspend fun inventory(
        roomId: String,
        after: String?,
        limit: Int,
        includeTaskPlans: Boolean,
    ): Pair<List<IrohInventoryEntry>, String?> = inventory(roomId, after, limit).let { (entries, next) ->
        if (includeTaskPlans) entries to next
        else entries.filter { it.domain != IrohDomain.taskPlan } to next
    }
    suspend fun operations(
        roomId: String,
        references: List<IrohInventoryReference>,
    ): List<IrohOperationRecord>
    suspend fun peers(roomId: String): List<IrohPeerEntity>
    suspend fun snapshot(roomId: String): IrohNetworkState
    suspend fun hasGenesis(roomId: String): Boolean
    suspend fun missingReferences(
        roomId: String,
        remote: List<IrohInventoryEntry>,
    ): List<IrohInventoryReference>
    suspend fun insertRemoteRecords(roomId: String, records: List<IrohOperationRecord>)
    suspend fun refreshProjection(roomId: String): IrohRoomProjection
    suspend fun activateJoinedRoom(roomId: String, copy: IrohEventLogDelta): IrohRoomProjection
    suspend fun roomLogHello(roomId: String, keyEpoch: Long): IrohEventLogHello
    suspend fun roomLogDelta(roomId: String, remote: IrohEventLogHello, keyEpoch: Long): IrohEventLogDelta

    /** [onStored] runs before the workspace lock opens and has to load the workspace again. */
    suspend fun applyRoomLogDelta(roomId: String, delta: IrohEventLogDelta, onStored: suspend () -> Unit)
}

data class IrohServiceContext(
    val roomId: String,
    val roomSecret: ByteArray,
    val deviceId: String,
    val displayName: String?,
)

class IrohReplicationService internal constructor(
    private val store: IrohReplicationStore,
    binding: IrohEndpointBinding,
    onProjection: suspend () -> Unit,
    random: Random = Random.Default,
    coreCall: CoreJsonCaller = { operation, _ -> error("$operation is unavailable") },
    internal val reloadWorkspace: suspend () -> Unit = onProjection,
) {
    constructor(
        store: IrohRoomStore,
        vault: IrohSecretVault,
        coreCall: CoreJsonCaller,
        reloadWorkspace: suspend () -> Unit,
        onProjection: suspend () -> Unit,
        random: Random = Random.Default,
    ) : this(
        store,
        IrohNativeEndpointBinding(vault),
        onProjection,
        random,
        coreCall,
        reloadWorkspace,
    )

    private val _state = MutableStateFlow(IrohNetworkState())
    val state: StateFlow<IrohNetworkState> = _state.asStateFlow()
    private val _endpointTicket = MutableStateFlow<Pair<String, String>?>(null)
    val endpointTicket: StateFlow<Pair<String, String>?> = _endpointTicket.asStateFlow()

    private val transport = IrohEndpointTransport()
    private val lifecycle = IrohEndpointLifecycle(binding, ::handleEndpointEvent)
    private val ticketIdentity = IrohEndpointTicketIdentity(transport::endpointIdForTicket)
    private val connector = RoomLogConnector(
        transport = transport,
        ticketIdentity = ticketIdentity,
        store = store,
        localTicket = { lifecycle.session()?.endpointTicket },
        coreCall = coreCall,
        reloadWorkspace = reloadWorkspace,
    )
    private val authorization = IrohPeerAuthorization(ticketIdentity)
    private val authentication = IrohPeerAuthentication(
        transport = transport,
        authorization = authorization,
        endpointTicket = { lifecycle.session()?.endpointTicket },
        rememberPeer = store::upsertPeer,
    )
    private val incomingRpc = IrohIncomingRpcHandler(
        sessions = lifecycle,
        authentication = authentication,
        transport = transport,
        dependencies = IrohIncomingRpcDependencies(
            inventory = store::inventory,
            operations = store::operations,
            inventoryFiltered = store::inventory,
            peers = store::peers,
        ),
        onEvent = ::handleIncomingEvent,
        answerPeer = { connection, context ->
            connector.answer(connection, context)
            handleSyncEvent(IrohPeerSyncEvent.Status(IrohConnectionStatus.LISTENING, context.roomId))
        },
    )
    private val synchronization = IrohPeerSynchronization(
        sessions = lifecycle,
        transport = transport,
        authentication = authentication,
        incomingRpc = incomingRpc,
        dependencies = IrohPeerSyncDependencies(
            peers = store::peers,
            snapshot = store::snapshot,
            hasGenesis = store::hasGenesis,
            missingReferences = store::missingReferences,
            insertRemoteRecords = store::insertRemoteRecords,
            refreshProjection = store::refreshProjection,
            onProjection = onProjection,
            upsertPeer = store::upsertPeer,
        ),
        onEvent = ::handleSyncEvent,
        random = random,
        exchangePeer = { endpoint, context, _, peer ->
            val mark = peer.endpointId.takeLast(6)
            handleSyncEvent(IrohPeerSyncEvent.Status(IrohConnectionStatus.SYNCING, context.roomId, mark))
            connector.sync(endpoint, context, peer)
        },
    )
    private val roomJoin = IrohRoomJoinTransport(
        sessions = lifecycle,
        connector = connector,
        activateRoom = store::activateJoinedRoom,
        onProjection = onProjection,
    )

    internal fun replaceState(value: IrohNetworkState) {
        _state.value = value
    }

    // R54-A10: compare-and-set, so a change computed from the current state never overwrites a
    // newer one.
    internal fun transformState(transform: (IrohNetworkState) -> IrohNetworkState) {
        _state.update(transform)
    }

    suspend fun start(nextContext: IrohServiceContext, startPeriodicSync: Boolean = true): String =
        lifecycle.start(
            nextContext,
            startPeriodicSync,
            incomingRpc::acceptLoop,
            synchronization::periodicSyncLoop,
        )

    suspend fun stop() = lifecycle.stop()

    suspend fun replaceEndpointIdentity() = lifecycle.replaceEndpointIdentity()

    suspend fun beginIdentityReset() = lifecycle.beginIdentityReset()

    suspend fun completeIdentityReset() = lifecycle.completeIdentityReset()

    suspend fun close() = lifecycle.close()

    suspend fun stopIf(condition: () -> Boolean) = lifecycle.stopIf(condition)

    suspend fun currentEndpointTicket(): String = lifecycle.currentEndpointTicket()

    fun pendingIdentityRecovery(): IrohIdentityRecoveryKind? = lifecycle.pendingIdentityRecovery()

    suspend fun join(invite: IrohRoomInvite): IrohRoomProjection = roomJoin.join(invite)

    fun endpointIdForTicket(value: String): String = transport.endpointIdForTicket(value)

    suspend fun syncNow() = synchronization.syncNow()

    private suspend fun handleEndpointEvent(event: IrohEndpointEvent) {
        when (event) {
            is IrohEndpointEvent.Status -> updateState(
                event.status,
                event.roomId,
                event.endpointMark ?: _state.value.endpointMark,
                event.failure,
            )
            is IrohEndpointEvent.RecoveryRequired -> {
                _state.value = _state.value.copy(
                    status = IrohConnectionStatus.UNAVAILABLE,
                    roomId = event.roomId,
                    endpointMark = null,
                    failure = null,
                    transitioning = false,
                    identityRecovery = event.kind,
                    recoveryAttemptFailed = false,
                )
            }
            is IrohEndpointEvent.TicketRefreshed -> {
                _endpointTicket.value = event.roomId to event.endpointTicket
            }
            IrohEndpointEvent.Stopped -> {
                _endpointTicket.value = null
                _state.value = _state.value.copy(
                    status = if (_state.value.identityRecovery == null) {
                        IrohConnectionStatus.STOPPED
                    } else {
                        IrohConnectionStatus.UNAVAILABLE
                    },
                    endpointMark = null,
                )
            }
        }
    }

    private suspend fun handleIncomingEvent(event: IrohIncomingRpcEvent) {
        when (event) {
            is IrohIncomingRpcEvent.Unavailable -> updateState(
                IrohConnectionStatus.UNAVAILABLE,
                failure = event.failure,
            )
        }
    }

    private suspend fun handleSyncEvent(event: IrohPeerSyncEvent) {
        when (event) {
            is IrohPeerSyncEvent.Status -> updateState(
                event.status,
                event.roomId,
                event.endpointMark ?: _state.value.endpointMark,
                event.failure,
            )
            is IrohPeerSyncEvent.Conflict -> {
                updateState(IrohConnectionStatus.CONFLICT, event.roomId)
                lifecycle.quarantine(event.roomId, event.owner)
            }
        }
    }

    internal suspend fun updateState(
        status: IrohConnectionStatus,
        roomId: String? = lifecycle.session()?.context?.roomId,
        endpointMark: String? = _state.value.endpointMark,
        failure: IrohRouteFailure? = null,
    ) {
        // expected-silent: snapshot failure keeps the last published state and
        // still publishes the new status event; storage errors surface through
        // the repository sync-failure UI, not a second crash here.
        // Cancellation still propagates via the getOrElse guard below.
        val snapshot = roomId?.let {
            runCatching { store.snapshot(it) }.getOrElse { error ->
                if (error is CancellationException) throw error
                null
            }
        }
        transformState { current ->
            (snapshot ?: current).copy(
                status = if (snapshot?.conflict != null) IrohConnectionStatus.CONFLICT else status,
                roomId = roomId,
                endpointMark = endpointMark,
                failure = failure,
                transitioning = current.transitioning,
                identityRecovery = current.identityRecovery,
                recoveryAttemptFailed = current.recoveryAttemptFailed,
            )
        }
    }
}

internal fun cappedRetryDelayMs(baseMs: Long, jitterMs: Long): Long {
    require(baseMs >= 0L && jitterMs >= 0L)
    return min(60_000L, baseMs + jitterMs)
}
