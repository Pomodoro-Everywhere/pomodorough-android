package me.egigoka.pomodorough.data.iroh

import computer.iroh.Connection
import computer.iroh.Endpoint
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.data.iroh.protocol.IrohRetargetCapability
import me.egigoka.pomodorough.data.local.IrohPeerEntity

internal data class IrohPeerSyncDependencies(
    val peers: suspend (String) -> List<IrohPeerEntity>,
    val snapshot: suspend (String) -> IrohNetworkState,
    val hasGenesis: suspend (String) -> Boolean,
    val missingReferences: suspend (
        String,
        List<IrohInventoryEntry>,
    ) -> List<IrohInventoryReference>,
    val insertRemoteRecords: suspend (String, List<IrohOperationRecord>) -> Unit,
    val refreshProjection: suspend (String) -> IrohRoomProjection,
    val onProjection: suspend () -> Unit,
    val upsertPeer: (suspend (IrohPeerEntity) -> Unit)? = null,
)

internal sealed interface IrohPeerSyncEvent {
    data class Status(
        val status: IrohConnectionStatus,
        val roomId: String? = null,
        val endpointMark: String? = null,
        val failure: IrohRouteFailure? = null,
    ) : IrohPeerSyncEvent

    data class Conflict(val roomId: String, val owner: Long) : IrohPeerSyncEvent
}

internal class IrohPeerSynchronization(
    private val sessions: IrohEndpointSessionSource,
    private val transport: IrohEndpointTransport,
    private val authentication: IrohPeerAuthentication,
    private val incomingRpc: IrohIncomingRpcHandler,
    private val dependencies: IrohPeerSyncDependencies,
    private val onEvent: suspend (IrohPeerSyncEvent) -> Unit,
    private val random: Random,
    private val exchangePeer: (suspend (Endpoint, IrohServiceContext, Long, IrohPeerEntity) -> Unit)? = null,
    private val maxConcurrentPeers: Int = MaxConcurrentPeerSyncs,
    private val ticketIdentity: IrohEndpointTicketIdentity = IrohEndpointTicketIdentity(transport::endpointIdForTicket),
) {
    private val mutex = Mutex()

    suspend fun syncNow() {
        val session = sessions.session() ?: return
        withTimeout(60_000L) {
            mutex.withLock { syncKnownPeers(session.context, sessions.generation()) }
        }
    }

    suspend fun periodicSyncLoop(owner: Long) {
        var retryMs = 2_000L
        while (owner == sessions.generation()) {
            val context = sessions.session()?.context ?: return
            val success = mutex.withLock { syncKnownPeers(context, owner) }
            retryMs = if (success) 15_000L else min(60_000L, retryMs * 2)
            val jitterMs = random.nextLong(0, retryMs / 5 + 1)
            delay(cappedRetryDelayMs(retryMs, jitterMs))
        }
    }

    suspend fun pullWhileServing(
        connection: Connection,
        context: IrohServiceContext,
        owner: Long,
        includeTaskPlans: Boolean = true,
        supportsPeerGossip: Boolean = false,
        drainAfterPull: Boolean = true,
    ) = coroutineScope {
        val pullFinished = AtomicBoolean(false)
        val serving = launch {
            try {
                incomingRpc.serveAuthenticatedRequests(
                    connection = connection,
                    context = context,
                    owner = owner,
                    includeTaskPlans = includeTaskPlans,
                    idleTimeoutMs = if (drainAfterPull) IrohIncomingRpcHandler.DrainIdleTimeoutMs else
                        IrohIncomingRpcHandler.DefaultServingTimeoutMs,
                    keepWaiting = { !pullFinished.get() },
                )
            } catch (error: CancellationException) {
                throw error
            } catch (_: IOException) {
                // expected-silent: responder closed the connection during post-pull drain.
            } catch (_: IllegalArgumentException) {
                // expected-silent: responder sent a malformed reverse frame during drain.
            }
        }
        try {
            pullUntilConverged(connection, context)
            if (supportsPeerGossip) pullPeersBestEffort(connection, context)
            pullFinished.set(true)
            if (drainAfterPull) serving.join()
        } finally {
            pullFinished.set(true)
            serving.cancelAndJoin()
        }
    }

    suspend fun exchangeIncoming(
        connection: Connection,
        context: IrohServiceContext,
        peerHello: IrohHello,
        owner: Long,
    ) = coroutineScope {
        val includeTaskPlans = IrohRetargetCapability.supportsTaskPlans(peerHello)
        val supportsPeerGossip = IrohRetargetCapability.supportsPeerGossip(peerHello)
        val pullFinished = AtomicBoolean(false)
        val pulling = launch {
            try {
                runIncomingPull(connection, context, owner, supportsPeerGossip)
            } finally {
                pullFinished.set(true)
            }
        }
        try {
            incomingRpc.serveAuthenticatedRequests(
                connection = connection,
                context = context,
                owner = owner,
                includeTaskPlans = includeTaskPlans,
                idleTimeoutMs = IrohIncomingRpcHandler.DefaultServingTimeoutMs,
                keepWaiting = { !pullFinished.get() },
            )
            pulling.join()
        } finally {
            pulling.cancelAndJoin()
        }
    }

    private suspend fun runIncomingPull(
        connection: Connection,
        context: IrohServiceContext,
        owner: Long,
        supportsPeerGossip: Boolean,
    ) {
        try {
            pullUntilConverged(connection, context)
            if (supportsPeerGossip) pullPeersBestEffort(connection, context)
            if (!quarantineIfConflicted(context.roomId, owner)) {
                onEvent(IrohPeerSyncEvent.Status(IrohConnectionStatus.LISTENING, context.roomId))
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: IOException) {
            // expected-silent: incoming peer closed the connection before reverse pull finished.
        } catch (_: IllegalArgumentException) {
            // expected-silent: incoming peer returned an invalid reverse-pull response.
        } catch (error: Exception) {
            if (!quarantineIfConflicted(context.roomId, owner)) CrashReporter.report(error)
        }
    }

    private suspend fun syncKnownPeers(context: IrohServiceContext, owner: Long): Boolean {
        val endpoint = sessions.session()?.endpoint ?: return false
        if (quarantineIfConflicted(context.roomId, owner)) return false
        val peers = knownPeers(context.roomId) ?: return false
        if (peers.isEmpty()) {
            onEvent(IrohPeerSyncEvent.Status(
                IrohConnectionStatus.WAITING_FOR_PEERS,
                context.roomId,
            ))
            return true
        }
        val synchronized = syncPeers(endpoint, context, owner, peers) ?: return false
        if (quarantineIfConflicted(context.roomId, owner)) return false
        onEvent(IrohPeerSyncEvent.Status(
            if (synchronized) IrohConnectionStatus.LISTENING else
                IrohConnectionStatus.WAITING_FOR_PEERS,
            context.roomId,
        ))
        return synchronized
    }

    private suspend fun knownPeers(roomId: String): List<IrohPeerEntity>? {
        return runCatching { dependencies.peers(roomId) }.getOrElse { error ->
            if (error is CancellationException) throw error
            // expected-silent: a peer storage failure ends this pass with an UNAVAILABLE status and
            // the periodic loop retries. R54-A13: the status carries bounded text, never the error's.
            onEvent(IrohPeerSyncEvent.Status(
                IrohConnectionStatus.UNAVAILABLE,
                roomId = roomId,
                failure = IrohRouteFailure.SAVED_PEERS_READ,
            ))
            null
        }
    }

    private class PeerSyncPassState(val permits: Semaphore) {
        val synchronized = AtomicBoolean(false)
        val aborted = AtomicBoolean(false)
        val fatalCancel = AtomicReference<CancellationException?>(null)
        fun shouldStop(owner: Long, generation: Long): Boolean =
            owner != generation || aborted.get() || fatalCancel.get() != null
    }

    private suspend fun syncPeers(
        endpoint: Endpoint,
        context: IrohServiceContext,
        owner: Long,
        peers: List<IrohPeerEntity>,
    ): Boolean? {
        val state = PeerSyncPassState(Semaphore(maxConcurrentPeers.coerceAtLeast(1)))
        supervisorScope {
            val passJob = Job(coroutineContext.job)
            val passScope = CoroutineScope(coroutineContext + passJob)
            try {
                launchPeerSyncs(passScope, passJob, endpoint, context, owner, peers, state)
            } finally {
                if (state.shouldStop(owner, sessions.generation())) passJob.cancel()
                passJob.children.forEach { it.join() }
                passJob.complete()
            }
        }
        state.fatalCancel.get()?.let { throw it }
        if (owner != sessions.generation()) return null
        return state.synchronized.get()
    }

    private suspend fun launchPeerSyncs(
        passScope: CoroutineScope,
        passJob: Job,
        endpoint: Endpoint,
        context: IrohServiceContext,
        owner: Long,
        peers: List<IrohPeerEntity>,
        state: PeerSyncPassState,
    ) {
        for (peer in peers) {
            currentCoroutineContext().ensureActive()
            if (state.shouldStop(owner, sessions.generation())) break
            state.permits.acquire()
            if (state.shouldStop(owner, sessions.generation())) {
                state.permits.release()
                break
            }
            passScope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    syncOnePeer(passJob, endpoint, context, owner, peer, state)
                } finally {
                    state.permits.release()
                }
            }
        }
    }

    private suspend fun syncOnePeer(
        passJob: Job,
        endpoint: Endpoint,
        context: IrohServiceContext,
        owner: Long,
        peer: IrohPeerEntity,
        state: PeerSyncPassState,
    ) {
        try {
            syncPeer(endpoint, context, owner, peer)
            state.synchronized.set(true)
        } catch (error: Exception) {
            // A49 pinned: TimeoutCancellationException from syncPeer withTimeout(45s)
            // is a per-peer deadline, intentionally swallowed to continue across peers.
            // Plain CancellationException (outer scope cancel/generation change) must
            // propagate unchanged. See IrohPeerSynchronizationTimeoutTest.
            // expected-silent: per-peer failure continues across peers with status events, not a crash.
            if (error is CancellationException && error !is TimeoutCancellationException) {
                if (!state.aborted.get()) {
                    state.fatalCancel.compareAndSet(null, error)
                    passJob.cancel()
                }
                throw error
            }
            if (conflictDetected(context.roomId, state, passJob)) {
                state.aborted.set(true)
                passJob.cancel()
            }
        }
    }

    private suspend fun conflictDetected(
        roomId: String,
        state: PeerSyncPassState,
        passJob: Job,
    ): Boolean = runCatching { dependencies.snapshot(roomId).conflict != null }.getOrElse { error ->
        // A56: the conflict re-read is a fresh suspension point, so plain cancellation propagates.
        if (error is CancellationException && error !is TimeoutCancellationException) {
            if (!state.aborted.get()) {
                state.fatalCancel.compareAndSet(null, error)
                passJob.cancel()
            }
            throw error
        }
        false
    }

    private suspend fun syncPeer(
        endpoint: Endpoint,
        context: IrohServiceContext,
        owner: Long,
        peer: IrohPeerEntity,
    ) = withTimeout(45_000L) {
        val exchange = exchangePeer ?: ::exchangeWithPeer
        exchange(endpoint, context, owner, peer)
    }

    private suspend fun exchangeWithPeer(
        endpoint: Endpoint,
        context: IrohServiceContext,
        owner: Long,
        peer: IrohPeerEntity,
    ) {
        transport.withParsedTicket(peer.endpointTicket) { endpointId, ticket ->
            require(endpointId == peer.endpointId) { "Saved endpoint ticket identity changed" }
            onEvent(IrohPeerSyncEvent.Status(
                IrohConnectionStatus.SYNCING,
                context.roomId,
                endpointMark = endpointId.takeLast(6),
            ))
            val connection = ticket.endpointAddr().use { address ->
                endpoint.connect(address, IrohProtocolV1.Alpn)
            }
            try {
                require(connection.remoteId().use(Any::toString) == peer.endpointId)
                val peerHello = authentication.performHello(connection, context)
                pullWhileServing(
                    connection,
                    context,
                    owner,
                    includeTaskPlans = IrohRetargetCapability.supportsTaskPlans(peerHello),
                    supportsPeerGossip = IrohRetargetCapability.supportsPeerGossip(peerHello),
                    drainAfterPull = true,
                )
            } finally {
                transport.closeConnection(connection, "sync complete")
            }
        }
    }

    private suspend fun quarantineIfConflicted(roomId: String, owner: Long): Boolean {
        if (dependencies.snapshot(roomId).conflict == null) return false
        onEvent(IrohPeerSyncEvent.Conflict(roomId, owner))
        return true
    }

    private suspend fun pullUntilConverged(
        connection: Connection,
        context: IrohServiceContext,
    ) {
        if (!dependencies.hasGenesis(context.roomId)) pullGenesis(connection, context)
        var foundChanges: Boolean
        do {
            foundChanges = pullInventoryPass(connection, context)
            if (foundChanges) {
                dependencies.refreshProjection(context.roomId)
                dependencies.onProjection()
            }
        } while (foundChanges)
    }

    private suspend fun pullGenesis(connection: Connection, context: IrohServiceContext) {
        val requestId = IrohProtocolV1.requestId()
        val response = transport.request(
            IrohRpcMessage.Operations(IrohOperationsRequest(
                IrohProtocolV1.Version,
                context.roomId,
                requestId,
                "operations",
                listOf(IrohInventoryReference(IrohDomain.genesis, "genesis")),
            )),
            connection,
            context.roomSecret,
        )
        val result = (response as? IrohRpcMessage.OperationsResult)?.value
            ?: throw IllegalArgumentException("Peer returned no room genesis")
        require(
            result.requestId == requestId && result.roomId == context.roomId &&
                result.records.size == 1 &&
                result.records.single().domain == IrohDomain.genesis &&
                result.records.single().id == "genesis",
        ) { "Peer returned an invalid room genesis" }
        dependencies.insertRemoteRecords(context.roomId, result.records)
    }

    private suspend fun pullInventoryPass(
        connection: Connection,
        context: IrohServiceContext,
    ): Boolean {
        var foundChanges = false
        var cursor: String? = null
        do {
            val page = requestInventoryPage(connection, context, cursor)
            val missing = dependencies.missingReferences(context.roomId, page.entries)
            if (missing.isNotEmpty()) {
                pullMissingOperations(connection, context, missing, page.entries)
                foundChanges = true
            }
            cursor = page.next
        } while (cursor != null)
        return foundChanges
    }

    private suspend fun requestInventoryPage(
        connection: Connection,
        context: IrohServiceContext,
        cursor: String?,
    ): IrohInventoryResult {
        val requestId = IrohProtocolV1.requestId()
        val response = transport.request(
            IrohRpcMessage.Inventory(IrohInventoryRequest(
                IrohProtocolV1.Version,
                context.roomId,
                requestId,
                "inventory",
                cursor,
                IrohProtocolV1.MaxInventoryEntries,
            )),
            connection,
            context.roomSecret,
        )
        val inventory = (response as? IrohRpcMessage.InventoryResult)?.value
            ?: throw IllegalArgumentException("Peer returned wrong inventory response")
        require(inventory.requestId == requestId && inventory.roomId == context.roomId)
        validateInventoryCursor(cursor, inventory)
        return inventory
    }

    private fun validateInventoryCursor(cursor: String?, inventory: IrohInventoryResult) {
        val afterReference = cursor?.let(::cursorReference)
        require(afterReference == null || inventory.entries.all { entry ->
            IrohMessageCodec.referenceComparator.compare(afterReference, entry.reference) < 0
        }) { "Peer inventory did not advance past cursor" }
        require(inventory.next == null || inventory.entries.lastOrNull()?.let(::cursor) == inventory.next) {
            "Peer inventory cursor is inconsistent"
        }
    }

    private suspend fun pullMissingOperations(
        connection: Connection,
        context: IrohServiceContext,
        missing: List<IrohInventoryReference>,
        entries: List<IrohInventoryEntry>,
    ) {
        val advertised = entries.associateBy(IrohInventoryEntry::reference)
        missing.chunked(IrohProtocolV1.MaxOperationReferences).forEach { references ->
            val result = requestOperations(connection, context, references)
            require(
                result.records.size == references.size &&
                    result.records.map { IrohInventoryReference(it.domain, it.id) }.toSet() ==
                    references.toSet(),
            ) { "Peer returned partial operation set" }
            require(result.records.all { record ->
                advertised[IrohInventoryReference(record.domain, record.id)]?.digest == record.digest()
            }) { "Peer operation digest does not match inventory" }
            dependencies.insertRemoteRecords(context.roomId, result.records)
        }
    }

    private suspend fun requestOperations(
        connection: Connection,
        context: IrohServiceContext,
        references: List<IrohInventoryReference>,
    ): IrohOperationsResult {
        val requestId = IrohProtocolV1.requestId()
        val response = transport.request(
            IrohRpcMessage.Operations(IrohOperationsRequest(
                IrohProtocolV1.Version,
                context.roomId,
                requestId,
                "operations",
                references,
            )),
            connection,
            context.roomSecret,
        )
        val result = (response as? IrohRpcMessage.OperationsResult)?.value
            ?: throw IllegalArgumentException("Peer returned wrong operations response")
        require(result.requestId == requestId && result.roomId == context.roomId)
        return result
    }

    internal suspend fun pullPeersBestEffort(
        connection: Connection,
        context: IrohServiceContext,
    ) {
        if (dependencies.upsertPeer == null) return
        try {
            pullPeers(connection, context)
        } catch (_: TimeoutCancellationException) {
            // expected-silent: peer gossip timeout is best-effort and must not fail record sync or join.
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // expected-silent: peer gossip is best-effort and must not fail record sync.
        }
    }

    internal suspend fun pullPeers(connection: Connection, context: IrohServiceContext) {
        val upsert = dependencies.upsertPeer ?: return
        val requestId = IrohProtocolV1.requestId()
        val response = transport.request(
            IrohRpcMessage.Peers(IrohPeersRequest(
                IrohProtocolV1.Version,
                context.roomId,
                requestId,
                "peers",
            )),
            connection,
            context.roomSecret,
        )
        val result = (response as? IrohRpcMessage.PeersResult)?.value
            ?: throw IllegalArgumentException("Peer returned wrong peers response")
        require(result.requestId == requestId && result.roomId == context.roomId)
        mergeGossipedPeers(context.roomId, result.peers, upsert)
    }

    private suspend fun mergeGossipedPeers(
        roomId: String,
        peers: List<IrohPeerInfo>,
        upsert: suspend (IrohPeerEntity) -> Unit,
    ) {
        val localEndpointId = localEndpointId()
        val existingByEndpoint = dependencies.peers(roomId).associateBy(IrohPeerEntity::endpointId)
        for (peer in peers.take(IrohProtocolV1.MaxPeers)) {
            if (peer.endpointId == localEndpointId) continue
            val ticketId = runCatching { ticketIdentity.endpointId(peer.endpointTicket) }.getOrNull()
            if (ticketId != peer.endpointId) continue
            val existing = existingByEndpoint[peer.endpointId]
            if (existing?.lastSeenAtMs != null) continue
            val merged = IrohPeerEntity(
                roomId = roomId,
                endpointId = peer.endpointId,
                endpointTicket = peer.endpointTicket,
                deviceId = peer.deviceId,
                displayName = peer.displayName ?: existing?.displayName,
                lastSeenAtMs = null,
            )
            // expected-silent: address-book cap (64 peers) skips unknown peers without blocking updates to saved ones.
            runCatching { upsert(merged) }.onFailure { error ->
                if (error is CancellationException) throw error
                continue
            }
        }
    }

    private fun localEndpointId(): String? {
        val session = sessions.session() ?: return null
        return runCatching { ticketIdentity.endpointId(session.endpointTicket) }.getOrNull()
            ?: runCatching { session.endpoint.id().use(Any::toString) }.getOrNull()
    }

    private fun cursor(entry: IrohInventoryEntry) = entry.domain.name + "\u0000" + entry.id

    private fun cursorReference(value: String): IrohInventoryReference {
        val split = value.split('\u0000')
        require(split.size == 2)
        return IrohInventoryReference(IrohDomain.valueOf(split[0]), split[1])
    }

    companion object {
        const val MaxConcurrentPeerSyncs = 4
    }
}
