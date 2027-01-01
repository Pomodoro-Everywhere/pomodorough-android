package me.egigoka.pomodorough.data

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.data.auth.AuthenticationRequired
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RevisionStreamLifecycleTest {
    @Test
    fun backgroundCloseCompletesBeforeNextForegroundOpen() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val log = mutableListOf<String>()
        val streams = mutableListOf<FakeEventSource>()
        val lifecycle = lifecycle(dispatcher) { listener ->
            FakeEventSource("stream-${streams.size + 1}", listener, log).also(streams::add)
        }

        lifecycle.onForeground()
        runCurrent()
        lifecycle.onBackground()
        lifecycle.onForeground()
        runCurrent()

        assertEquals(listOf("open:stream-1", "cancel:stream-1", "open:stream-2"), log)
        assertTrue(streams.first().cancelled)
        assertFalse(streams.last().cancelled)
        lifecycle.shutdown()
    }

    @Test
    fun staleFailureCannotClearOrReconnectReplacementStream() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val log = mutableListOf<String>()
        val streams = mutableListOf<FakeEventSource>()
        val lifecycle = lifecycle(dispatcher) { listener ->
            FakeEventSource("stream-${streams.size + 1}", listener, log).also(streams::add)
        }

        lifecycle.onForeground()
        runCurrent()
        val stale = streams.single()
        lifecycle.onBackground()
        lifecycle.onForeground()
        runCurrent()
        stale.listener.onFailure(stale, null, null)
        testScheduler.advanceTimeBy(10_000)
        runCurrent()

        assertEquals(2, streams.size)
        assertFalse(streams.last().cancelled)
        lifecycle.shutdown()
    }

    @Test
    fun revisionPayloadsBecomeTypedEventsInArrivalOrder() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val events = mutableListOf<RevisionStreamEvent>()
        lateinit var stream: FakeEventSource
        val lifecycle = lifecycle(dispatcher, events::add) { listener ->
            FakeEventSource("stream", listener, mutableListOf()).also { stream = it }
        }

        lifecycle.onForeground()
        runCurrent()
        stream.listener.onEvent(stream, null, null, "17")
        stream.listener.onEvent(stream, null, null, "{\"revision\":19}")

        assertEquals(
            listOf(
                RevisionStreamEvent.RevisionObserved("account", 17),
                RevisionStreamEvent.RevisionObserved("account", 19),
            ),
            events,
        )
        lifecycle.shutdown()
    }

    @Test
    fun transientOpenFailureRetriesWithCapturedGeneration() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var calls = 0
        val lifecycle = lifecycle(dispatcher) { listener ->
            calls += 1
            if (calls == 1) throw IOException("stream unavailable")
            FakeEventSource("stream", listener, mutableListOf())
        }

        lifecycle.onForeground()
        runCurrent()
        assertEquals(1, calls)

        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(2, calls)
        lifecycle.shutdown()
    }

    @Test
    fun transientIOExceptionStaysSilentWhileRetrying() = runTest {
        val reported = mutableListOf<Throwable>()
        val previous = CrashReporter.delegate
        CrashReporter.delegate = reported::add
        val dispatcher = StandardTestDispatcher(testScheduler)
        var calls = 0
        val lifecycle = lifecycle(dispatcher) { listener ->
            calls += 1
            if (calls == 1) throw IOException("stream unavailable")
            FakeEventSource("stream", listener, mutableListOf())
        }
        try {
            lifecycle.onForeground()
            runCurrent()
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(2, calls)
            assertTrue(reported.isEmpty())
        } finally {
            CrashReporter.delegate = previous
            lifecycle.shutdown()
        }
    }

    @Test
    fun unexpectedOpenFailureIsReportedWhileRetrying() = runTest {
        val reported = mutableListOf<Throwable>()
        val previous = CrashReporter.delegate
        CrashReporter.delegate = reported::add
        val dispatcher = StandardTestDispatcher(testScheduler)
        var calls = 0
        val lifecycle = lifecycle(dispatcher) { listener ->
            calls += 1
            if (calls == 1) throw IllegalStateException("stream invariant broken")
            FakeEventSource("stream", listener, mutableListOf())
        }
        try {
            lifecycle.onForeground()
            runCurrent()
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(2, calls)
            assertEquals(1, reported.size)
            assertTrue(reported.single() is IllegalStateException)
        } finally {
            CrashReporter.delegate = previous
            lifecycle.shutdown()
        }
    }

    @Test
    fun authenticationFailureAdmittedBeforeDeletionCarriesStaleGeneration() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var accountGeneration = 7L
        var authenticationAdvances = 0
        val expiredGenerations = mutableListOf<Long>()
        val lifecycle = lifecycle(
            dispatcher = dispatcher,
            eligible = {
                val admitted = true
                accountGeneration += 1 // Account deletion is prepared after this admission decision.
                admitted
            },
            accountGeneration = { accountGeneration },
            expireAuthentication = { admittedGeneration ->
                expiredGenerations += admittedGeneration
                if (admittedGeneration == accountGeneration) authenticationAdvances += 1
            },
        ) { throw AuthenticationRequired() }

        lifecycle.onForeground()
        runCurrent()

        assertEquals(8L, accountGeneration)
        assertEquals(listOf(7L), expiredGenerations)
        assertEquals(0, authenticationAdvances)
        lifecycle.shutdown()
    }

    @Test
    fun rateLimitHonorsRetryAfterAndBackoffResetsOnEvent() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val streams = mutableListOf<FakeEventSource>()
        val lifecycle = lifecycle(dispatcher) { listener ->
            FakeEventSource("stream-${streams.size + 1}", listener, mutableListOf()).also(streams::add)
        }

        lifecycle.onForeground()
        runCurrent()
        assertEquals(1, streams.size)

        streams.last().failWithRateLimit()
        runCurrent()

        advanceTimeBy(29_999)
        runCurrent()
        assertEquals(1, streams.size)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, streams.size)

        // Receiving an event resets exponential backoff back to initial delay.
        streams.last().listener.onEvent(streams.last(), null, "revision", "5")
        streams.last().listener.onClosed(streams.last())
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(3, streams.size)
        lifecycle.shutdown()
    }

    @Test
    fun networkRestoreAndForegroundNeverReopenBeforeRetryAfter() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val openedAt = mutableListOf<Long>()
        val streams = mutableListOf<FakeEventSource>()
        val lifecycle = lifecycle(dispatcher) { listener ->
            openedAt += testScheduler.currentTime
            FakeEventSource("stream-${streams.size + 1}", listener, mutableListOf()).also(streams::add)
        }
        lifecycle.onForeground()
        runCurrent()
        streams.last().failWithRateLimit()
        runCurrent()

        advanceTimeBy(5_000)
        lifecycle.setOnline(false)
        lifecycle.setOnline(true)
        lifecycle.requestOpen()
        runCurrent()
        // A new foreground generation must neither skip the wait nor lose the reopen.
        lifecycle.onBackground()
        lifecycle.onForeground()
        advanceTimeBy(24_999)
        runCurrent()
        assertEquals(listOf(0L), openedAt)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(0L, 30_000L), openedAt)
        lifecycle.shutdown()
    }

    @Test
    fun rateLimitOfOneAccountDoesNotDelayAnother() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var accountId = "first"
        val streams = mutableListOf<FakeEventSource>()
        val lifecycle = lifecycle(dispatcher, accountId = { accountId }) { listener ->
            FakeEventSource("stream-${streams.size + 1}", listener, mutableListOf()).also(streams::add)
        }
        lifecycle.onForeground()
        runCurrent()
        streams.last().failWithRateLimit()
        runCurrent()

        accountId = "second"
        lifecycle.requestOpen()
        runCurrent()

        assertEquals(2, streams.size)
        lifecycle.shutdown()
    }

    @Test
    fun rateLimitSurvivesARouteChangeOfTheSameAccount() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var accountGeneration = 1L
        val streams = mutableListOf<FakeEventSource>()
        val lifecycle = lifecycle(dispatcher, accountGeneration = { accountGeneration }) { listener ->
            FakeEventSource("stream-${streams.size + 1}", listener, mutableListOf()).also(streams::add)
        }
        lifecycle.onForeground()
        runCurrent()
        streams.last().failWithRateLimit()
        runCurrent()

        // To "On device" and back to "Cloud": both steps advance the generation.
        accountGeneration = 3L
        lifecycle.requestOpen()
        advanceTimeBy(29_999)
        runCurrent()
        assertEquals(1, streams.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, streams.size)
        lifecycle.shutdown()
    }

    @Test
    fun rateLimitOfAStreamClosedMeanwhileStillDelaysTheAccount() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val streams = mutableListOf<FakeEventSource>()
        val lifecycle = lifecycle(dispatcher) { listener ->
            FakeEventSource("stream-${streams.size + 1}", listener, mutableListOf()).also(streams::add)
        }
        lifecycle.onForeground()
        runCurrent()

        // The close runs first, then the failure the server had already sent.
        lifecycle.onBackground()
        streams.last().failWithRateLimit()
        runCurrent()
        lifecycle.onForeground()
        advanceTimeBy(29_999)
        runCurrent()
        assertEquals(1, streams.size)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, streams.size)
        lifecycle.shutdown()
    }

    @Test
    fun rateLimitReportedAfterAnAccountSwitchStaysWithTheOldAccount() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var accountId = "first"
        val streams = mutableListOf<FakeEventSource>()
        val lifecycle = lifecycle(dispatcher, accountId = { accountId }) { listener ->
            FakeEventSource("stream-${streams.size + 1}", listener, mutableListOf()).also(streams::add)
        }
        lifecycle.onForeground()
        runCurrent()
        streams.last().failWithRateLimit()
        accountId = "second" // Switched before the failure coroutine runs.
        runCurrent()
        assertEquals("the new account opens its own stream at once", 2, streams.size)

        // The old account's failure is not counted in the new account's backoff.
        streams.last().let { it.listener.onClosed(it) }
        runCurrent()
        advanceTimeBy(4_999)
        runCurrent()
        assertEquals(2, streams.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(3, streams.size)
        lifecycle.shutdown()
    }

    @Test
    fun rateLimitsOfTwoAccountsRunIndependently() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var accountId = "first"
        val opened = mutableListOf<Pair<String, Long>>()
        val streams = mutableListOf<FakeEventSource>()
        val lifecycle = lifecycle(dispatcher, accountId = { accountId }) { listener ->
            opened += accountId to testScheduler.currentTime
            FakeEventSource("stream-${streams.size + 1}", listener, mutableListOf()).also(streams::add)
        }
        lifecycle.onForeground()
        runCurrent()
        streams.last().failWithRateLimit()
        runCurrent()
        advanceTimeBy(10_000)
        accountId = "second"
        lifecycle.requestOpen()
        runCurrent()
        streams.last().failWithRateLimit()
        runCurrent()

        accountId = "first"
        lifecycle.requestOpen()
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(listOf("first" to 0L, "second" to 10_000L, "first" to 30_000L), opened)
        lifecycle.shutdown()
    }

    @Test
    fun lateShorterRetryAfterDoesNotShortenTheActiveOne() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val openedAt = mutableListOf<Long>()
        val streams = mutableListOf<FakeEventSource>()
        val lifecycle = lifecycle(dispatcher) { listener ->
            openedAt += testScheduler.currentTime
            FakeEventSource("stream-${streams.size + 1}", listener, mutableListOf()).also(streams::add)
        }
        lifecycle.onForeground()
        runCurrent()
        lifecycle.onBackground()
        lifecycle.onForeground()
        runCurrent()
        streams.last().failWithRateLimit(retryAfterSeconds = 60)
        runCurrent()
        streams.first().failWithRateLimit(retryAfterSeconds = 30)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(listOf(0L, 0L, 60_000L), openedAt)
        lifecycle.shutdown()
    }

    @Test
    fun rateLimitOfOneAccountDoesNotRaiseTheBackoffOfAnother() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var accountId = "first"
        val streams = mutableListOf<FakeEventSource>()
        val lifecycle = lifecycle(dispatcher, accountId = { accountId }) { listener ->
            FakeEventSource("stream-${streams.size + 1}", listener, mutableListOf()).also(streams::add)
        }
        lifecycle.onForeground()
        runCurrent()
        streams.last().failWithRateLimit()
        runCurrent()
        accountId = "second"
        lifecycle.requestOpen()
        runCurrent()
        streams.last().let { it.listener.onClosed(it) }
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(3, streams.size)
        lifecycle.shutdown()
    }

    private fun lifecycle(
        dispatcher: TestDispatcher,
        emit: (RevisionStreamEvent) -> Unit = {},
        eligible: () -> Boolean = { true },
        accountGeneration: () -> Long = { 0L },
        accountId: () -> String = { "account" },
        expireAuthentication: suspend (Long) -> Unit = {},
        open: suspend (EventSourceListener) -> EventSource,
    ): RevisionStreamLifecycle {
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        return RevisionStreamLifecycle(
            scope = scope,
            initialized = CompletableDeferred(Unit),
            json = Json,
            reconnectDelayMs = 5_000,
            initialOnline = true,
            admission = {
                val generation = accountGeneration()
                RevisionStreamAdmission(generation, accountId(), eligible())
            },
            open = open,
            emit = emit,
            expireAuthentication = expireAuthentication,
        )
    }
}

private class FakeEventSource(
    private val name: String,
    val listener: EventSourceListener,
    log: MutableList<String>,
) : EventSource {
    var cancelled = false
        private set
    private val log = log.also { it += "open:$name" }

    override fun request(): Request = Request.Builder().url("https://example.test/$name").build()

    override fun cancel() {
        cancelled = true
        log += "cancel:$name"
    }

    fun failWithRateLimit(retryAfterSeconds: Int = 30) {
        val response = Response.Builder()
            .request(request())
            .protocol(Protocol.HTTP_1_1)
            .code(429)
            .message("Too Many Requests")
            .header("Retry-After", retryAfterSeconds.toString())
            .build()
        listener.onFailure(this, null, response)
    }
}
