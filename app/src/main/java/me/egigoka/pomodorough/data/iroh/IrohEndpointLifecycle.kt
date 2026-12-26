package me.egigoka.pomodorough.data.iroh

import computer.iroh.Endpoint
import computer.iroh.EndpointBuilder
import computer.iroh.EndpointTicket
import computer.iroh.SecretKey
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.egigoka.pomodorough.crash.CrashReporter

internal data class IrohEndpointSession(
    val endpoint: Endpoint,
    val context: IrohServiceContext,
    val endpointTicket: String,
    val owner: Long,
)

internal interface IrohEndpointSessionSource {
    fun session(): IrohEndpointSession?
    fun generation(): Long
}

internal sealed interface IrohEndpointEvent {
    data class Status(
        val status: IrohConnectionStatus,
        val roomId: String? = null,
        val endpointMark: String? = null,
        val failure: IrohRouteFailure? = null,
    ) : IrohEndpointEvent

    data class RecoveryRequired(
        val kind: IrohIdentityRecoveryKind,
        val roomId: String?,
    ) : IrohEndpointEvent

    data class TicketRefreshed(
        val roomId: String,
        val endpointTicket: String,
    ) : IrohEndpointEvent

    data object Stopped : IrohEndpointEvent
}

internal class IrohEndpointLifecycle(
    private val binding: IrohEndpointBinding,
    private val onEvent: suspend (IrohEndpointEvent) -> Unit,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val initialOnlineTimeoutMs: Long = InitialOnlineTimeoutMs,
    private val lateRelayTimeoutMs: Long = LateRelayTimeoutMs,
) : IrohEndpointSessionSource {
    constructor(vault: IrohSecretVault, onEvent: suspend (IrohEndpointEvent) -> Unit) :
        this(IrohNativeEndpointBinding(vault), onEvent)

    private val lifecycleJob: Job = SupervisorJob()
    private val scope = CoroutineScope(lifecycleJob + dispatcher)
    private val mutex = Mutex()
    private val closed = AtomicBoolean(false)
    private var teardownComplete = false
    private val owner = AtomicLong()

    private var endpoint: Endpoint? = null
    private var context: IrohServiceContext? = null
    private var endpointTicket: String? = null
    private var publishedTicket: String? = null
    private var acceptJob: Job? = null
    private var syncJob: Job? = null
    private var relayWatchJob: Job? = null

    override fun session(): IrohEndpointSession? {
        val activeEndpoint = endpoint ?: return null
        val activeContext = context ?: return null
        val ticket = endpointTicket ?: return null
        return IrohEndpointSession(activeEndpoint, activeContext, ticket, owner.get())
    }

    override fun generation(): Long = owner.get()

    suspend fun start(
        nextContext: IrohServiceContext,
        startPeriodicSync: Boolean,
        acceptLoop: suspend (Endpoint, Long) -> Unit,
        periodicSync: suspend (Long) -> Unit,
    ): String = mutex.withLock {
        check(!closed.get()) { "Iroh endpoint lifecycle is closed" }
        reuse(nextContext, startPeriodicSync, periodicSync)?.let { return it }
        stopLocked()
        onEvent(IrohEndpointEvent.Status(IrohConnectionStatus.STARTING, nextContext.roomId))
        val bound = bindEndpoint(nextContext)
        val ticket = createTicketOrClose(bound, nextContext)
        activate(bound, nextContext, ticket, startPeriodicSync, acceptLoop, periodicSync)
        ticket
    }

    suspend fun stop() = mutex.withLock { stopLocked() }

    suspend fun replaceEndpointIdentity() = mutex.withLock {
        stopLocked()
        binding.replaceEndpointIdentity()
    }

    suspend fun beginIdentityReset() = mutex.withLock {
        stopLocked()
        binding.beginIdentityReset()
    }

    suspend fun completeIdentityReset() = mutex.withLock {
        stopLocked()
        binding.completeIdentityReset()
    }

    suspend fun close() {
        closed.set(true)
        // Closing blocks new work immediately; every caller waits for teardown,
        // even when already cancelled or racing another close.
        withContext(NonCancellable) {
            try {
                mutex.withLock {
                    if (!teardownComplete) {
                        stopLocked()
                        teardownComplete = true
                    }
                }
            } finally {
                lifecycleJob.cancelAndJoin()
            }
        }
        currentCoroutineContext().ensureActive()
    }

    suspend fun stopIf(condition: () -> Boolean) = mutex.withLock {
        if (condition()) stopLocked()
    }

    suspend fun currentEndpointTicket(): String {
        val current = endpoint?.takeUnless(Endpoint::isClosed)
            ?: throw IllegalStateException("Iroh endpoint is not running")
        return binding.ticket(current).also { endpointTicket = it }
    }

    fun pendingIdentityRecovery(): IrohIdentityRecoveryKind? = binding.pendingIdentityRecovery()

    fun quarantine(roomId: String, quarantineOwner: Long) {
        if (closed.get()) return
        scope.launch {
            mutex.withLock {
                if (quarantineOwner != owner.get() || context?.roomId != roomId) return@withLock
                stopLocked()
                onEvent(IrohEndpointEvent.Status(IrohConnectionStatus.CONFLICT, roomId))
            }
        }
    }

    private suspend fun reuse(
        nextContext: IrohServiceContext,
        startPeriodicSync: Boolean,
        periodicSync: suspend (Long) -> Unit,
    ): String? {
        val currentEndpoint = endpoint
        if (context?.roomId != nextContext.roomId || currentEndpoint?.isClosed() != false ||
            acceptJob?.isActive != true
        ) return null
        nextContext.roomSecret.fill(0)
        if (startPeriodicSync && syncJob?.isActive != true) {
            syncJob?.cancelAndJoin()
            currentCoroutineContext().ensureActive()
            check(!closed.get()) { "Iroh endpoint lifecycle is closed" }
            val currentOwner = owner.get()
            syncJob = scope.launch { periodicSync(currentOwner) }
        }
        if (!binding.hasRelayUrl(currentEndpoint)) {
            binding.awaitOnline(currentEndpoint, initialOnlineTimeoutMs)
            val refreshed = binding.ticket(currentEndpoint)
            endpointTicket = refreshed
            if (binding.hasRelayUrl(currentEndpoint) && refreshed != publishedTicket) {
                publishedTicket = refreshed
                onEvent(IrohEndpointEvent.TicketRefreshed(nextContext.roomId, refreshed))
            }
            return refreshed
        }
        return endpointTicket ?: binding.ticket(currentEndpoint).also { endpointTicket = it }
    }

    private suspend fun bindEndpoint(nextContext: IrohServiceContext): Endpoint {
        return try {
            binding.bind()
        } catch (error: IrohSecretVaultException) {
            // expected-silent: vault recovery is reported through the recovery UI, not a crash.
            onEvent(IrohEndpointEvent.RecoveryRequired(error.recoveryKind, nextContext.roomId))
            throw error
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            CrashReporter.report(error)
            onEvent(IrohEndpointEvent.Status(
                IrohConnectionStatus.UNAVAILABLE,
                nextContext.roomId,
                failure = IrohRouteFailure.ENDPOINT_START,
            ))
            throw error
        }
    }

    private suspend fun createTicketOrClose(
        bound: Endpoint,
        nextContext: IrohServiceContext,
    ): String = try {
        if (!binding.hasRelayUrl(bound)) {
            binding.awaitOnline(bound, initialOnlineTimeoutMs)
        }
        binding.ticket(bound)
    } catch (error: CancellationException) {
        closeDiscardedEndpoint(bound)
        throw error
    } catch (error: Exception) {
        CrashReporter.report(error)
        closeDiscardedEndpoint(bound)
        onEvent(IrohEndpointEvent.Status(
            IrohConnectionStatus.UNAVAILABLE,
            nextContext.roomId,
            failure = IrohRouteFailure.ENDPOINT_TICKET,
        ))
        throw error
    }

    private suspend fun closeDiscardedEndpoint(bound: Endpoint) {
        withContext(NonCancellable) {
            // expected-silent: shutdown is best-effort cleanup of a discarded
            // endpoint; close() always runs next so a shutdown failure carries
            // no new signal.
            runCatching { bound.shutdown() }
            bound.close()
        }
    }

    private suspend fun activate(
        bound: Endpoint,
        nextContext: IrohServiceContext,
        ticket: String,
        startPeriodicSync: Boolean,
        acceptLoop: suspend (Endpoint, Long) -> Unit,
        periodicSync: suspend (Long) -> Unit,
    ) {
        endpoint = bound
        context = nextContext
        endpointTicket = ticket
        publishedTicket = ticket
        val currentOwner = owner.incrementAndGet()
        acceptJob = scope.launch { acceptLoop(bound, currentOwner) }
        if (startPeriodicSync) syncJob = scope.launch { periodicSync(currentOwner) }
        if (!binding.hasRelayUrl(bound)) {
            relayWatchJob = scope.launch { watchLateRelayTicket(bound, nextContext.roomId, currentOwner) }
        }
        val mark = bound.id().use { it.fmtShort() }
        onEvent(IrohEndpointEvent.Status(
            IrohConnectionStatus.LISTENING,
            nextContext.roomId,
            endpointMark = mark,
        ))
    }

    private suspend fun watchLateRelayTicket(bound: Endpoint, roomId: String, currentOwner: Long) {
        try {
            binding.awaitOnline(bound, lateRelayTimeoutMs)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // expected-silent: late relay discovery is best-effort; direct addresses remain usable.
            return
        }
        if (currentOwner != owner.get() || closed.get() || bound.isClosed() || !binding.hasRelayUrl(bound)) {
            return
        }
        val refreshed = runCatching { binding.ticket(bound) }.getOrNull() ?: return
        mutex.withLock {
            if (currentOwner != owner.get() || endpoint !== bound || bound.isClosed()) return@withLock
            if (refreshed == publishedTicket) return@withLock
            endpointTicket = refreshed
            publishedTicket = refreshed
            onEvent(IrohEndpointEvent.TicketRefreshed(roomId, refreshed))
        }
    }

    private suspend fun stopLocked() {
        // A65: propagate caller cancellation deterministically on every stop
        // path, including the trivial stop (both jobs null) which otherwise
        // has no suspension point after the mutex. Pre-lock cancel already
        // propagates via mutex.withLock; the trailing check covers in-lock
        // cancel that arrives mid-teardown.
        currentCoroutineContext().ensureActive()
        owner.incrementAndGet()
        val accepting = acceptJob
        val syncing = syncJob
        val watchingRelay = relayWatchJob
        acceptJob = null
        syncJob = null
        relayWatchJob = null
        accepting?.cancel()
        syncing?.cancel()
        watchingRelay?.cancel()
        cancelAndJoinBestEffort(accepting)
        cancelAndJoinBestEffort(syncing)
        cancelAndJoinBestEffort(watchingRelay)
        val closing = endpoint
        context?.roomSecret?.fill(0)
        endpoint = null
        endpointTicket = null
        publishedTicket = null
        context = null
        if (closing != null) {
            // expected-silent: stop is routine lifecycle teardown. Shutdown is
            // best-effort and close() always runs next, so a shutdown failure
            // here carries no new signal beyond the stop itself.
            runCatching { closing.shutdown() }
            closing.close()
        }
        // A65: unconditional propagation (see entry check above). The check
        // after onEvent covers cancel that lands during the Stopped dispatch
        // itself; teardown (close + Stopped) always runs first, then cancel
        // propagates to the caller.
        currentCoroutineContext().ensureActive()
        onEvent(IrohEndpointEvent.Stopped)
        currentCoroutineContext().ensureActive()
    }

    // A58: child join cancellation is ordinary teardown (we just cancelled
    // the child), so swallow it best-effort. Only caller cancellation propagates.
    private suspend fun cancelAndJoinBestEffort(job: Job?) {
        if (job == null) return
        runCatching { job.cancelAndJoin() }
        currentCoroutineContext().ensureActive()
    }

    companion object {
        const val InitialOnlineTimeoutMs = 6_000L
        const val LateRelayTimeoutMs = 30_000L
    }
}

internal interface IrohEndpointBinding {
    suspend fun bind(): Endpoint
    fun ticket(endpoint: Endpoint): String
    suspend fun awaitOnline(endpoint: Endpoint, timeoutMs: Long) {}
    fun hasRelayUrl(endpoint: Endpoint): Boolean = true
    fun replaceEndpointIdentity() {
        throw UnsupportedOperationException("Iroh endpoint identity repair is unavailable")
    }
    fun beginIdentityReset() {
        throw UnsupportedOperationException("Iroh identity reset is unavailable")
    }
    fun completeIdentityReset() {
        throw UnsupportedOperationException("Iroh identity reset is unavailable")
    }
    fun pendingIdentityRecovery(): IrohIdentityRecoveryKind? = null
}

internal class IrohNativeEndpointBinding(private val vault: IrohSecretVault) : IrohEndpointBinding {
    override suspend fun bind(): Endpoint {
        val builder = EndpointBuilder()
        return try {
            val secret = endpointSecret()
            try {
                builder.applyN0()
                builder.alpns(listOf(IrohProtocolV1.Alpn))
                builder.secretKey(secret)
                builder.bind()
            } finally {
                secret.fill(0)
            }
        } finally {
            builder.close()
        }
    }

    private fun endpointSecret(): ByteArray = vault.endpointSecret() ?: generateEndpointSecret(
        vault::writeEndpointSecret,
    )

    override fun replaceEndpointIdentity() {
        generateEndpointSecret(vault::replaceEndpointSecret).fill(0)
    }

    override fun beginIdentityReset() = vault.beginIdentityReset()

    override fun completeIdentityReset() = vault.completeIdentityReset()

    override fun pendingIdentityRecovery(): IrohIdentityRecoveryKind? = vault.pendingIdentityRecovery()

    private fun generateEndpointSecret(persist: (ByteArray) -> Unit): ByteArray {
        val key = SecretKey.generate()
        return try {
            val generated = key.toBytes()
            try {
                persist(generated)
                generated
            } catch (error: Exception) {
                generated.fill(0)
                throw error
            }
        } finally {
            key.close()
        }
    }

    override suspend fun awaitOnline(endpoint: Endpoint, timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs) { endpoint.online() }
    }

    override fun hasRelayUrl(endpoint: Endpoint): Boolean = endpoint.addr().use { addr ->
        !addr.relayUrl().isNullOrBlank()
    }

    override fun ticket(endpoint: Endpoint): String {
        val address = endpoint.addr()
        return try {
            EndpointTicket.fromAddr(address).use(Any::toString)
        } finally {
            address.close()
        }
    }
}
