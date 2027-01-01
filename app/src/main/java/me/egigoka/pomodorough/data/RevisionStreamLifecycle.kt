package me.egigoka.pomodorough.data

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.data.auth.AuthenticationRequired
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener

internal sealed interface RevisionStreamEvent {
    data class RevisionObserved(val accountId: String?, val revision: Long?) : RevisionStreamEvent

    data class EventLogHeadObserved(val logEpoch: Long, val headSeq: Long) : RevisionStreamEvent

    data object Unauthorized : RevisionStreamEvent

    data class AuthenticationExpired(val accountGeneration: Long) : RevisionStreamEvent
}

private sealed interface RevisionStreamSignal {
    data object Open : RevisionStreamSignal
    data object Close : RevisionStreamSignal
    data class Barrier(val completed: kotlinx.coroutines.CompletableDeferred<Unit>) : RevisionStreamSignal
}

internal data class RevisionStreamAdmission(
    val accountGeneration: Long,
    /** Unlike [accountGeneration], stays the same when only the sync route changes. */
    val accountId: String?,
    val eligible: Boolean,
)

internal class RevisionStreamLifecycle(
    scope: CoroutineScope,
    private val initialized: Deferred<Unit>,
    private val json: Json,
    private val reconnectDelayMs: Long = 5_000,
    initialOnline: Boolean,
    private val admission: () -> RevisionStreamAdmission,
    private val open: suspend (EventSourceListener) -> EventSource,
    private val emit: (RevisionStreamEvent) -> Unit,
    private val expireAuthentication: suspend (Long) -> Unit = { generation ->
        emit(RevisionStreamEvent.AuthenticationExpired(generation))
    },
) {
    private val lifecycleJob = SupervisorJob(scope.coroutineContext[Job])
    private val lifecycleScope = CoroutineScope(scope.coroutineContext + lifecycleJob)
    private val streamMutex = Mutex()
    private val signals = Channel<RevisionStreamSignal>(Channel.UNLIMITED)
    private var eventSource: EventSource? = null
    @Volatile private var reconnectAttempt: Int = 0

    // The account whose failures reconnectAttempt counts.
    private var reconnectAccountId: String? = null

    // Every Retry-After still running. No trigger may reopen an account before all of its own pass.
    private val cooldowns = mutableSetOf<Cooldown>()

    @Volatile
    var foreground: Boolean = false
        private set

    @Volatile
    var online: Boolean = initialOnline
        private set

    @Volatile
    private var generation: Long = 0

    init {
        lifecycleScope.launch { consumeSignals() }
    }

    fun onForeground() {
        markForeground(true)
        requestOpen()
    }

    fun onBackground() {
        markForeground(false)
        requestClose()
    }

    fun markForeground(value: Boolean) {
        foreground = value
        generation += 1
        if (value) reconnectAttempt = 0
    }

    fun setOnline(value: Boolean) {
        online = value
    }

    fun requestOpen() {
        signals.trySend(RevisionStreamSignal.Open)
    }

    fun requestClose() {
        signals.trySend(RevisionStreamSignal.Close)
    }

    suspend fun awaitPendingSignals() {
        val completed = kotlinx.coroutines.CompletableDeferred<Unit>()
        signals.send(RevisionStreamSignal.Barrier(completed))
        completed.await()
    }

    suspend fun closeNow() {
        streamMutex.withLock {
            val source = eventSource
            eventSource = null
            source?.cancel()
        }
    }

    suspend fun shutdown() {
        lifecycleJob.cancelAndJoin()
        closeNow()
    }

    private suspend fun consumeSignals() {
        for (signal in signals) {
            try {
                when (signal) {
                    RevisionStreamSignal.Open -> openNow()
                    RevisionStreamSignal.Close -> closeNow()
                    is RevisionStreamSignal.Barrier -> signal.completed.complete(Unit)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                // expected-silent: transient stream failure retries with backoff, not a crash.
                if (signal == RevisionStreamSignal.Open) scheduleOpenRetry(generation)
            } catch (error: Exception) {
                CrashReporter.report(error)
                if (signal == RevisionStreamSignal.Open) scheduleOpenRetry(generation)
            }
        }
    }

    private suspend fun openNow() {
        initialized.await()
        streamMutex.withLock {
            if (!foreground || !online) return
            val admitted = admission()
            if (!admitted.eligible || eventSource != null) return
            if (admitted.accountId != reconnectAccountId) {
                // The failures of the previous account do not slow the new one.
                reconnectAccountId = admitted.accountId
                reconnectAttempt = 0
            }
            if (cooldowns.any { it.accountId == admitted.accountId }) return
            try {
                eventSource = open(listener(admitted.accountId))
            } catch (_: AuthenticationRequired) {
                // expected-silent: session expiry surfaces as sign-in notice via expire, not a crash.
                expireAuthentication(admitted.accountGeneration)
            }
        }
    }

    private fun listener(accountId: String?) = object : EventSourceListener() {
        override fun onOpen(source: EventSource, response: Response) {
            reconnectAttempt = 0
        }

        override fun onEvent(source: EventSource, id: String?, type: String?, data: String) {
            reconnectAttempt = 0
            if (type == "head" || (type == null && data.contains("\"logEpoch\""))) {
                parseEventLogHead(data)?.let(emit)
                return
            }
            emit(RevisionStreamEvent.RevisionObserved(accountId, parseRevision(data)))
        }

        override fun onClosed(source: EventSource) {
            handleEnd(source, accountId)
        }

        override fun onFailure(source: EventSource, t: Throwable?, response: Response?) {
            handleEnd(source, accountId, response?.code, parseRetryAfterMs(response))
        }
    }

    private fun parseEventLogHead(data: String): RevisionStreamEvent.EventLogHeadObserved? = runCatching {
        val obj = json.parseToJsonElement(data).jsonObject
        val epoch = obj["logEpoch"]?.jsonPrimitive?.takeIf { !it.isString }?.content?.toLongOrNull() ?: return null
        val seq = obj["headSeq"]?.jsonPrimitive?.takeIf { !it.isString }?.content?.toLongOrNull() ?: return null
        if (epoch < 1L || seq < 0L) return null
        RevisionStreamEvent.EventLogHeadObserved(epoch, seq)
    }.getOrNull()

    private fun parseRevision(data: String): Long? = data.toLongOrNull() ?: runCatching {
        json.parseToJsonElement(data).jsonObject["revision"]?.jsonPrimitive?.content?.toLong()
    }.getOrNull()

    private fun parseRetryAfterMs(response: Response?): Long? {
        val header = response?.header("Retry-After")?.trim() ?: return null
        val seconds = header.toLongOrNull() ?: return null
        return seconds.coerceIn(1L, 300L) * 1_000L
    }

    private fun handleEnd(
        source: EventSource,
        accountId: String?,
        responseCode: Int? = null,
        retryAfterMs: Long? = null,
    ) {
        lifecycleScope.launch {
            val reconnectGeneration = streamMutex.withLock {
                val isCurrentStream = eventSource === source
                if (isCurrentStream) eventSource = null
                val isCurrentAccount = admission().accountId == accountId
                if (retryAfterMs != null) {
                    // Also for a stream that was closed meanwhile: the server limits the account.
                    val backoffMs = if (isCurrentAccount) nextReconnectDelayMs() else 0L
                    startCooldown(accountId, maxOf(backoffMs, retryAfterMs))
                }
                if (!isCurrentStream) return@withLock null
                if (!isCurrentAccount) {
                    requestOpen()
                    return@withLock null
                }
                if (retryAfterMs != null) return@withLock null
                generation.takeIf { foreground && online && admission().eligible }
            }
            if (responseCode == 401) emit(RevisionStreamEvent.Unauthorized)
            reconnectGeneration?.let(::scheduleOpenRetry)
        }
    }

    /** Runs under [streamMutex], so no open slips in between the failure and its cooldown. */
    private fun startCooldown(accountId: String?, delayMs: Long) {
        val started = Cooldown(accountId)
        cooldowns += started
        lifecycleScope.launch {
            delay(delayMs)
            streamMutex.withLock { cooldowns -= started }
            requestOpen()
        }
    }

    private fun scheduleOpenRetry(expectedGeneration: Long) {
        val delayMs = nextReconnectDelayMs()
        lifecycleScope.launch {
            delay(delayMs)
            if (foreground && generation == expectedGeneration) requestOpen()
        }
    }

    private fun nextReconnectDelayMs(): Long {
        val shift = reconnectAttempt.coerceAtMost(4)
        reconnectAttempt += 1
        return (reconnectDelayMs * (1L shl shift)).coerceAtMost(MAX_RECONNECT_DELAY_MS)
    }

    private class Cooldown(val accountId: String?)

    private companion object {
        const val MAX_RECONNECT_DELAY_MS = 30_000L
    }
}
