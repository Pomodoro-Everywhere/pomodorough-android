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
    data class RevisionObserved(val revision: Long?) : RevisionStreamEvent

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
    private var reconnectAttempt: Int = 0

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
            try {
                eventSource = open(listener())
            } catch (_: AuthenticationRequired) {
                // expected-silent: session expiry surfaces as sign-in notice via expire, not a crash.
                expireAuthentication(admitted.accountGeneration)
            }
        }
    }

    private fun listener() = object : EventSourceListener() {
        override fun onOpen(source: EventSource, response: Response) {
            reconnectAttempt = 0
        }

        override fun onEvent(source: EventSource, id: String?, type: String?, data: String) {
            reconnectAttempt = 0
            emit(RevisionStreamEvent.RevisionObserved(parseRevision(data)))
        }

        override fun onClosed(source: EventSource) {
            handleEnd(source)
        }

        override fun onFailure(source: EventSource, t: Throwable?, response: Response?) {
            handleEnd(source, response?.code, parseRetryAfterMs(response))
        }
    }

    private fun parseRevision(data: String): Long? = data.toLongOrNull() ?: runCatching {
        json.parseToJsonElement(data).jsonObject["revision"]?.jsonPrimitive?.content?.toLong()
    }.getOrNull()

    private fun parseRetryAfterMs(response: Response?): Long? {
        val header = response?.header("Retry-After")?.trim() ?: return null
        val seconds = header.toLongOrNull() ?: return null
        return seconds.coerceIn(1L, 300L) * 1_000L
    }

    private fun handleEnd(source: EventSource, responseCode: Int? = null, retryAfterMs: Long? = null) {
        lifecycleScope.launch {
            val reconnectGeneration = streamMutex.withLock {
                if (eventSource !== source) return@withLock null
                eventSource = null
                generation.takeIf { foreground && online && admission().eligible }
            }
            if (responseCode == 401) emit(RevisionStreamEvent.Unauthorized)
            reconnectGeneration?.let { scheduleOpenRetry(it, retryAfterMs) }
        }
    }

    private fun scheduleOpenRetry(expectedGeneration: Long, retryAfterMs: Long? = null) {
        val delayMs = nextReconnectDelayMs(retryAfterMs)
        lifecycleScope.launch {
            delay(delayMs)
            if (foreground && generation == expectedGeneration) requestOpen()
        }
    }

    private fun nextReconnectDelayMs(retryAfterMs: Long?): Long {
        val shift = reconnectAttempt.coerceAtMost(4)
        reconnectAttempt += 1
        val backedOff = (reconnectDelayMs * (1L shl shift)).coerceAtMost(MAX_RECONNECT_DELAY_MS)
        return maxOf(backedOff, retryAfterMs ?: 0L)
    }

    private companion object {
        const val MAX_RECONNECT_DELAY_MS = 30_000L
    }
}
