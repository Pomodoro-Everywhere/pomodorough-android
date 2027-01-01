package me.egigoka.pomodorough.data

import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import me.egigoka.pomodorough.data.api.ApiException
import me.egigoka.pomodorough.data.auth.AuthenticationRequired
import me.egigoka.pomodorough.core.SharedCoreException
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener

internal data class CentralizedSyncRuntimeSnapshot(
    val signedIn: Boolean,
    val centralized: Boolean,
    val resolutionPending: Boolean,
    val accountSwitchPending: Boolean,
    val terminalSyncError: Boolean,
    val pendingQueuesEmpty: Boolean,
    val localRevision: Long,
    // The retained queue still waits for its Core decision, so it cannot sync yet.
    val legacyAdoptionPending: Boolean = false,
    val eventLogPresent: Boolean = false,
    val eventLogActive: Boolean = false,
    val eventLogEpoch: Long = 1L,
    val eventLogLastSeq: Long = 0L,
)

internal enum class SyncPauseReason { WorkspaceTransition, Unavailable, NoPending }

internal sealed interface CentralizedSyncRuntimeEvent {
    data class Paused(
        val accountGeneration: Long,
        val reason: SyncPauseReason,
    ) : CentralizedSyncRuntimeEvent

    data class SyncResponseReady(
        val attempt: SyncAttempt,
        val response: SyncResponse,
        val receivedPhysicalMs: Long,
        val receivedElapsedRealtimeMs: Long,
    ) : CentralizedSyncRuntimeEvent

    data class EventLogSyncResponseReady(
        val attempt: EventLogSyncAttempt,
        val response: SyncV2Response,
        val receivedPhysicalMs: Long,
        val receivedElapsedRealtimeMs: Long,
        val historySegments: Map<String, JsonObject> = emptyMap(),
    ) : CentralizedSyncRuntimeEvent

    data class AuthenticationExpired(val identity: SyncAttemptIdentity) : CentralizedSyncRuntimeEvent

    data class TerminalFailure(
        val identity: SyncAttemptIdentity,
        val error: Throwable,
    ) : CentralizedSyncRuntimeEvent

    data class Retrying(
        val identity: SyncAttemptIdentity,
        val delayMs: Long,
    ) : CentralizedSyncRuntimeEvent

    data class LocalFailure(
        val identity: SyncAttemptIdentity,
        val error: Throwable,
    ) : CentralizedSyncRuntimeEvent

    data class RevisionAuthenticationExpired(
        val accountGeneration: Long,
    ) : CentralizedSyncRuntimeEvent
}

internal interface CentralizedSyncRuntimeHost {
    fun snapshot(): CentralizedSyncRuntimeSnapshot

    fun accountGeneration(): Long

    fun revisionStreamAdmission(): RevisionStreamAdmission

    suspend fun prepareSyncAttempt(identity: SyncAttemptIdentity): SyncAttempt?

    suspend fun prepareEventLogSyncAttempt(identity: SyncAttemptIdentity): EventLogSyncAttempt? = null

    suspend fun adoptEventLog(identity: SyncAttemptIdentity): Boolean = false

    suspend fun accept(event: CentralizedSyncRuntimeEvent) {
        throw UnsupportedOperationException("Centralized sync runtime events require a host")
    }
}

internal data class CentralizedNetworkTransition(
    val online: Boolean,
    val restored: Boolean,
)

internal class CentralizedSyncRuntime(
    private val initialized: Deferred<Unit>,
    private val initialRetryDelayMs: Long,
    private val remoteSyncIntervalMs: Long,
    private val currentTimeMillis: () -> Long,
    private val elapsedRealtimeMillis: () -> Long,
    initialOnline: Boolean,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    json: Json,
    private val host: CentralizedSyncRuntimeHost,
    private val executeSync: suspend (SyncRequest) -> SyncResponse,
    openRevisionStream: suspend (EventSourceListener) -> EventSource,
    revisionReconnectDelayMs: Long = 5_000,
    private val newAttemptId: () -> String = { UUID.randomUUID().toString() },
    private val executeSyncV2: (suspend (SyncV2Request) -> SyncV2Response)? = null,
    private val openEventLogStream: (suspend (EventSourceListener) -> EventSource)? = null,
    private val fetchHistorySegment: (suspend (String) -> JsonObject)? = null,
) {
    private val runtimeJob: Job = SupervisorJob()
    private val scope = CoroutineScope(runtimeJob + dispatcher)
    private val syncSignals = Channel<Unit>(Channel.CONFLATED)
    private val syncPassMutex = Mutex()
    private val forceSync = java.util.concurrent.atomic.AtomicBoolean(false)
    private val hintLock = Any()
    private var syncInFlight = false
    private var pendingHint: RevisionHint? = null
    private var requeuedHint: RevisionHint? = null
    private val revisionLifecycle = RevisionStreamLifecycle(
        scope = scope,
        initialized = initialized,
        json = json,
        reconnectDelayMs = revisionReconnectDelayMs,
        initialOnline = initialOnline,
        admission = host::revisionStreamAdmission,
        open = { listener ->
            if (host.snapshot().eventLogActive && openEventLogStream != null) {
                openEventLogStream.invoke(listener)
            } else {
                openRevisionStream(listener)
            }
        },
        emit = ::acceptRevisionEvent,
        expireAuthentication = { accountGeneration ->
            host.accept(CentralizedSyncRuntimeEvent.RevisionAuthenticationExpired(accountGeneration))
        },
    )

    val foreground: Boolean get() = revisionLifecycle.foreground
    val online: Boolean get() = revisionLifecycle.online

    init {
        require(remoteSyncIntervalMs > 0) { "Remote sync interval must be positive" }
        scope.launch { syncLoop() }
        scope.launch { periodicSyncLoop() }
    }

    fun requestSync(force: Boolean = false) {
        if (!host.snapshot().centralized) return
        if (force) forceSync.set(true)
        syncSignals.trySend(Unit)
    }

    suspend fun runBackgroundSyncPass(): Boolean {
        if (!host.snapshot().centralized) return true
        forceSync.set(true)
        return runSyncSignal(maxRetries = 1)
    }

    fun markForeground(value: Boolean) {
        revisionLifecycle.markForeground(value)
    }

    fun resumeForeground() {
        revisionLifecycle.requestOpen()
        if (host.snapshot().centralized) requestSync(force = true)
    }

    fun resumeBackground() = revisionLifecycle.requestClose()

    fun updateOnlineState(value: Boolean): CentralizedNetworkTransition {
        val restored = !online && value
        revisionLifecycle.setOnline(value)
        return CentralizedNetworkTransition(value, restored)
    }

    fun resumeNetworkTransition(transition: CentralizedNetworkTransition) {
        if (transition.restored) {
            requestSync(force = true)
            revisionLifecycle.requestOpen()
        } else if (!transition.online) {
            revisionLifecycle.requestClose()
        }
    }

    fun requestRevisionOpen() = revisionLifecycle.requestOpen()

    fun requestRevisionClose() = revisionLifecycle.requestClose()

    suspend fun closeRevisionStream() = revisionLifecycle.closeNow()

    suspend fun awaitPendingRevisionSignals() = revisionLifecycle.awaitPendingSignals()

    suspend fun shutdown() {
        revisionLifecycle.shutdown()
        runtimeJob.cancelAndJoin()
    }

    private suspend fun periodicSyncLoop() {
        while (scope.isActive) {
            delay(remoteSyncIntervalMs)
            val state = host.snapshot()
            if (foreground && online && state.signedIn && state.centralized &&
                !state.resolutionPending && !state.accountSwitchPending
            ) requestSync(force = true)
        }
    }

    private suspend fun syncLoop() {
        for (signal in syncSignals) runSyncSignal()
    }

    private suspend fun runSyncSignal(maxRetries: Int = Int.MAX_VALUE): Boolean = syncPassMutex.withLock {
        initialized.await()
        var forced = forceSync.getAndSet(false)
        var retryDelay = initialRetryDelayMs
        var retries = 0
        var followedHint: RevisionHint? = null
        while (syncContextActive()) {
            if (!syncMayRun(forced)) {
                val state = host.snapshot()
                return@withLock !(state.signedIn && state.centralized && !state.terminalSyncError && !online)
            }
            val identity = SyncAttemptIdentity(host.accountGeneration(), newAttemptId())
            when (val result = runAttemptWithInFlightTracking(identity, retryDelay, followedHint)) {
                SyncIterationResult.Success -> {
                    retryDelay = initialRetryDelayMs
                    retries = 0
                    requeuedHint = null
                    val state = host.snapshot()
                    followedHint = takePendingHint()
                    forced = followedHint != null && followedHint.revision > state.localRevision
                    // A held legacy queue prepares no attempt, so only an outside trigger retries it.
                    if (!forced && (state.pendingQueuesEmpty || state.legacyAdoptionPending)) return@withLock true
                }
                SyncIterationResult.Stop -> {
                    requeueHint(followedHint)
                    return@withLock true
                }
                is SyncIterationResult.Retry -> {
                    retries += 1
                    if (retries >= maxRetries) {
                        requeueHint(followedHint)
                        return@withLock false
                    }
                    retryDelay = result.delayMs
                    forced = true
                }
            }
        }
        true
    }

    private suspend fun runAttemptWithInFlightTracking(
        identity: SyncAttemptIdentity,
        retryDelay: Long,
        followedHint: RevisionHint?,
    ): SyncIterationResult {
        synchronized(hintLock) { syncInFlight = true }
        var completed = false
        return try {
            runSyncIteration(identity, retryDelay).also { completed = true }
        } finally {
            synchronized(hintLock) { syncInFlight = false }
            // A cancelled caller leaves no pass to follow the hint, so the runtime takes it over.
            if (!completed) requeueHint(followedHint)
        }
    }

    /** The pending hint, unless it belongs to an account that is no longer signed in. */
    private fun takePendingHint(): RevisionHint? = synchronized(hintLock) {
        pendingHint.also { pendingHint = null }
    }?.takeIf(::isOfCurrentAccount)

    private fun isOfCurrentAccount(hint: RevisionHint) =
        hint.accountId == host.revisionStreamAdmission().accountId

    /**
     * A hint recorded during a pass that ends early would otherwise wait for the periodic poll.
     * One revision is requeued once per success, so a lasting failure cannot repeat without backoff.
     * [followedHint] is the hint that started the failed attempt.
     */
    private fun requeueHint(followedHint: RevisionHint?) {
        if (!scope.isActive) return
        val hint = listOfNotNull(takePendingHint(), followedHint?.takeIf(::isOfCurrentAccount))
            .maxByOrNull { it.revision } ?: return
        if (hint.revision <= host.snapshot().localRevision || requeuedHint?.covers(hint) == true) return
        requeuedHint = hint
        requestSync(force = true)
    }

    private fun syncContextActive(): Boolean {
        val state = host.snapshot()
        return scope.isActive && state.signedIn && state.centralized
    }

    private suspend fun syncMayRun(forced: Boolean): Boolean {
        val state = host.snapshot()
        val reason = when {
            state.resolutionPending || state.accountSwitchPending -> SyncPauseReason.WorkspaceTransition
            state.terminalSyncError || !online -> SyncPauseReason.Unavailable
            !forced && state.pendingQueuesEmpty -> SyncPauseReason.NoPending
            else -> return true
        }
        host.accept(CentralizedSyncRuntimeEvent.Paused(host.accountGeneration(), reason))
        return false
    }

    private suspend fun runSyncIteration(
        identity: SyncAttemptIdentity,
        retryDelay: Long,
    ): SyncIterationResult = try {
        syncOnce(identity)
        SyncIterationResult.Success
    } catch (_: AuthenticationRequired) {
        // expected-silent: session expiry surfaces as a sign-in notice via
        // AuthenticationExpired, not a crash.
        host.accept(CentralizedSyncRuntimeEvent.AuthenticationExpired(identity))
        SyncIterationResult.Stop
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        // expected-silent: sync failure surfaces as retry/terminal UI via handleSyncFailure, not a crash.
        handleSyncFailure(identity, error, retryDelay)
    }

    private suspend fun handleSyncFailure(
        identity: SyncAttemptIdentity,
        error: Exception,
        retryDelay: Long,
    ): SyncIterationResult = when {
        error is ApiException && error.isRetryable() -> retrySync(identity, retryDelay)
        error is ApiException -> {
            host.accept(CentralizedSyncRuntimeEvent.TerminalFailure(identity, error))
            SyncIterationResult.Stop
        }
        error is IOException -> retrySync(identity, retryDelay)
        error.isTerminalSyncFailure() -> {
            host.accept(CentralizedSyncRuntimeEvent.TerminalFailure(identity, error))
            SyncIterationResult.Stop
        }
        else -> {
            host.accept(CentralizedSyncRuntimeEvent.LocalFailure(identity, error))
            SyncIterationResult.Stop
        }
    }

    private suspend fun retrySync(
        identity: SyncAttemptIdentity,
        delayMs: Long,
    ): SyncIterationResult.Retry {
        host.accept(CentralizedSyncRuntimeEvent.Retrying(identity, delayMs))
        delay(delayMs)
        return SyncIterationResult.Retry((delayMs * 2).coerceAtMost(60_000L))
    }

    private suspend fun syncOnce(identity: SyncAttemptIdentity) {
        if (host.snapshot().eventLogPresent) {
            syncOnceV2(identity)
            return
        }
        val attempt = host.prepareSyncAttempt(identity) ?: return
        val response = try {
            executeSync(attempt.request)
        } catch (error: ApiException) {
            if (error.statusCode == 409 && error.message == "sync v2 required" &&
                executeSyncV2 != null && host.adoptEventLog(identity)
            ) {
                syncOnceV2(identity)
                return
            }
            throw error
        }
        host.accept(
            CentralizedSyncRuntimeEvent.SyncResponseReady(
                attempt = attempt,
                response = response,
                receivedPhysicalMs = currentTimeMillis(),
                receivedElapsedRealtimeMs = elapsedRealtimeMillis(),
            ),
        )
    }

    private suspend fun syncOnceV2(identity: SyncAttemptIdentity) {
        val exec = executeSyncV2 ?: throw SyncProtocolException("Sync v2 executor is unavailable")
        while (syncContextActive()) {
            val attempt = host.prepareEventLogSyncAttempt(identity) ?: return
            val response = exec(attempt.request)
            // The downloads below must not count as travel time of the server clock.
            val received = CentralizedSyncRuntimeEvent.EventLogSyncResponseReady(
                attempt = attempt,
                response = response,
                receivedPhysicalMs = currentTimeMillis(),
                receivedElapsedRealtimeMs = elapsedRealtimeMillis(),
            )
            host.accept(received.copy(historySegments = missingHistorySegments(attempt, response)))
            if (!response.hasMore) return
        }
    }

    private suspend fun missingHistorySegments(
        attempt: EventLogSyncAttempt,
        response: SyncV2Response,
    ): Map<String, JsonObject> = attempt.heldSegments.missingFor(response).associateWith { segmentId ->
        val fetch = fetchHistorySegment
            ?: throw SyncProtocolException("Sealed history download is unavailable")
        try {
            fetch(segmentId)
        } catch (error: ApiException) {
            // An account reset removed the month after this page. The next page no longer names it.
            if (error.statusCode == 404) throw IOException("Sealed history was removed", error)
            throw error
        }
    }

    private fun acceptRevisionEvent(event: RevisionStreamEvent) {
        when (event) {
            is RevisionStreamEvent.RevisionObserved -> handleRevisionObserved(event.accountId, event.revision)
            is RevisionStreamEvent.EventLogHeadObserved -> {
                val state = host.snapshot()
                if (event.logEpoch != state.eventLogEpoch || event.headSeq > state.eventLogLastSeq) {
                    requestSync(force = true)
                }
            }
            RevisionStreamEvent.Unauthorized -> requestSync(force = true)
            is RevisionStreamEvent.AuthenticationExpired -> scope.launch {
                host.accept(
                    CentralizedSyncRuntimeEvent.RevisionAuthenticationExpired(event.accountGeneration),
                )
            }
        }
    }

    private fun handleRevisionObserved(accountId: String?, revision: Long?) {
        if (revision != null && revision <= host.snapshot().localRevision) return
        val shouldRequestNow = synchronized(hintLock) {
            // A closed stream can still deliver an event after the account changed. The check shares
            // the lock with the write, so a late event cannot replace a hint of the new account.
            if (accountId != host.revisionStreamAdmission().accountId) {
                false
            } else if (!syncInFlight) {
                true
            } else {
                val hint = RevisionHint(accountId, revision ?: Long.MAX_VALUE)
                if (pendingHint?.covers(hint) != true) pendingHint = hint
                false
            }
        }
        if (shouldRequestNow) requestSync(force = true)
    }
}

/** A revision announced on the stream of one account. An announcement without a number is the newest. */
private data class RevisionHint(val accountId: String?, val revision: Long) {
    /** Revisions of different accounts do not compare. */
    fun covers(other: RevisionHint) = accountId == other.accountId && revision >= other.revision
}

private sealed interface SyncIterationResult {
    data object Success : SyncIterationResult

    data object Stop : SyncIterationResult

    data class Retry(val delayMs: Long) : SyncIterationResult
}

private fun ApiException.isRetryable(): Boolean =
    statusCode == 408 || statusCode == 425 || statusCode == 429 || statusCode >= 500

private fun Exception.isTerminalSyncFailure(): Boolean =
    this is SyncProtocolException || this is SerializationException ||
        this is CoreProjectionException || this is SharedCoreException ||
        this is ApiException
