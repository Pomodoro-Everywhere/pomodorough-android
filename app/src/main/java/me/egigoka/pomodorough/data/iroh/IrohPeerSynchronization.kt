package me.egigoka.pomodorough.data.iroh

import computer.iroh.Endpoint
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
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
import me.egigoka.pomodorough.data.local.IrohPeerEntity

internal sealed interface IrohPeerSyncEvent {
    data class Status(
        val status: IrohConnectionStatus,
        val roomId: String? = null,
        val endpointMark: String? = null,
        val failure: IrohRouteFailure? = null,
    ) : IrohPeerSyncEvent
}

internal class IrohPeerSynchronization(
    private val sessions: IrohEndpointSessionSource,
    private val savedPeers: suspend (String) -> List<IrohPeerEntity>,
    private val onEvent: suspend (IrohPeerSyncEvent) -> Unit,
    private val random: Random,
    private val exchangePeer: suspend (Endpoint, IrohServiceContext, IrohPeerEntity) -> Unit,
    private val maxConcurrentPeers: Int = MaxConcurrentPeerSyncs,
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

    private suspend fun syncKnownPeers(context: IrohServiceContext, owner: Long): Boolean {
        val endpoint = sessions.session()?.endpoint ?: return false
        val peers = knownPeers(context.roomId) ?: return false
        if (peers.isEmpty()) {
            onEvent(IrohPeerSyncEvent.Status(
                IrohConnectionStatus.WAITING_FOR_PEERS,
                context.roomId,
            ))
            return true
        }
        val synchronized = syncPeers(endpoint, context, owner, peers) ?: return false
        onEvent(IrohPeerSyncEvent.Status(
            if (synchronized) IrohConnectionStatus.LISTENING else
                IrohConnectionStatus.WAITING_FOR_PEERS,
            context.roomId,
        ))
        return synchronized
    }

    private suspend fun knownPeers(roomId: String): List<IrohPeerEntity>? {
        return runCatching { savedPeers(roomId) }.getOrElse { error ->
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
        val fatalCancel = AtomicReference<CancellationException?>(null)
        fun shouldStop(owner: Long, generation: Long): Boolean =
            owner != generation || fatalCancel.get() != null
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
                    syncOnePeer(passJob, endpoint, context, peer, state)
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
        peer: IrohPeerEntity,
        state: PeerSyncPassState,
    ) {
        try {
            syncPeer(endpoint, context, peer)
            state.synchronized.set(true)
        } catch (error: Exception) {
            // A49 pinned: TimeoutCancellationException from syncPeer withTimeout(45s)
            // is a per-peer deadline, intentionally swallowed to continue across peers.
            // Plain CancellationException (outer scope cancel/generation change) must
            // propagate unchanged. See IrohPeerSynchronizationTimeoutTest.
            // expected-silent: per-peer failure continues across peers with status events, not a crash.
            if (error is CancellationException && error !is TimeoutCancellationException) {
                state.fatalCancel.compareAndSet(null, error)
                passJob.cancel()
                throw error
            }
        }
    }

    private suspend fun syncPeer(
        endpoint: Endpoint,
        context: IrohServiceContext,
        peer: IrohPeerEntity,
    ) = withTimeout(45_000L) { exchangePeer(endpoint, context, peer) }

    companion object {
        const val MaxConcurrentPeerSyncs = 4
    }
}
