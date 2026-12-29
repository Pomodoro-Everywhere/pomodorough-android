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
        override fun onEvent(source: EventSource, id: String?, type: String?, data: String) {
            if (type == "head" || (type == null && data.contains("\"logEpoch\""))) {
                parseEventLogHead(data)?.let(emit)
                return
            }
            emit(RevisionStreamEvent.RevisionObserved(parseRevision(data)))
        }

        override fun onClosed(source: EventSource) {
            handleEnd(source)
        }

        override fun onFailure(source: EventSource, t: Throwable?, response: Response?) {
            handleEnd(source, response?.code)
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

    private fun handleEnd(source: EventSource, responseCode: Int? = null) {
        lifecycleScope.launch {
            val reconnectGeneration = streamMutex.withLock {
                if (eventSource !== source) return@withLock null
                eventSource = null
                generation.takeIf { foreground && online && admission().eligible }
            }
            if (responseCode == 401) emit(RevisionStreamEvent.Unauthorized)
            reconnectGeneration?.let { scheduleOpenRetry(it) }
        }
    }

    private fun scheduleOpenRetry(expectedGeneration: Long) {
        lifecycleScope.launch {
            delay(reconnectDelayMs)
            if (foreground && generation == expectedGeneration) requestOpen()
        }
    }
}
