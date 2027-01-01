package me.egigoka.pomodorough.data

import java.io.IOException
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import me.egigoka.pomodorough.data.auth.AuthenticationRequired
import okhttp3.Request
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CentralizedSyncRuntimeTest {
    @Test
    fun responseUsesAttemptCapturedBeforeHttpSuspension() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val response = CompletableDeferred<SyncResponse>()
        val firstAttempt = syncAttempt(accountGeneration = 7)
        var preparedAttempt = firstAttempt
        val accepted = mutableListOf<CentralizedSyncRuntimeEvent>()
        val host = FakeCentralizedSyncRuntimeHost(
            prepare = { preparedAttempt },
            accept = { accepted += it },
        )
        val runtime = runtime(dispatcher, host) { request ->
            assertSame(firstAttempt.request, request)
            response.await()
        }

        runtime.requestSync(force = true)
        runCurrent()
        preparedAttempt = syncAttempt(accountGeneration = 8)
        response.complete(syncResponse(revision = 11))
        runCurrent()

        val event = accepted.filterIsInstance<CentralizedSyncRuntimeEvent.SyncResponseReady>().single()
        assertSame(firstAttempt, event.attempt)
        assertEquals(11, event.response.revision)
        assertEquals(300, event.receivedPhysicalMs)
        assertEquals(400, event.receivedElapsedRealtimeMs)
        runtime.shutdown()
    }

    @Test
    fun shutdownCancelsRetryBackoffWithoutAnotherRequest() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var calls = 0
        val accepted = mutableListOf<CentralizedSyncRuntimeEvent>()
        val host = FakeCentralizedSyncRuntimeHost(
            prepare = { syncAttempt(accountGeneration = 1) },
            accept = { accepted += it },
        )
        val runtime = runtime(dispatcher, host) {
            calls += 1
            throw IOException("offline")
        }

        runtime.requestSync(force = true)
        runCurrent()
        assertEquals(
            listOf(CentralizedSyncRuntimeEvent.Retrying(SyncAttemptIdentity(1, "attempt-id"), 1_000)),
            accepted,
        )

        runtime.shutdown()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(1, calls)
    }

    @Test
    fun retryBackoffDoublesAndCapsAtSixtySeconds() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var calls = 0
        val accepted = mutableListOf<CentralizedSyncRuntimeEvent>()
        val host = FakeCentralizedSyncRuntimeHost(
            prepare = { syncAttempt(accountGeneration = 1) },
            accept = { accepted += it },
        )
        val runtime = runtime(dispatcher, host) {
            calls += 1
            if (calls <= 8) throw IOException("offline-$calls")
            syncResponse(revision = 12)
        }
        val delays = listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L)

        runtime.requestSync(force = true)
        runCurrent()
        delays.forEach { delayMs ->
            advanceTimeBy(delayMs)
            runCurrent()
        }

        assertEquals(9, calls)
        assertEquals(
            delays,
            accepted.filterIsInstance<CentralizedSyncRuntimeEvent.Retrying>().map { it.delayMs },
        )
        runtime.shutdown()
    }

    @Test
    fun authenticationExpiryEmitsExpiredEventWithoutRetrying() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var calls = 0
        val accepted = mutableListOf<CentralizedSyncRuntimeEvent>()
        val host = FakeCentralizedSyncRuntimeHost(
            prepare = { syncAttempt(accountGeneration = 1) },
            accept = { accepted += it },
        )
        val runtime = runtime(dispatcher, host) {
            calls += 1
            throw AuthenticationRequired()
        }

        runtime.requestSync(force = true)
        runCurrent()

        assertEquals(1, calls)
        val identity = SyncAttemptIdentity(1, "attempt-id")
        val expected = CentralizedSyncRuntimeEvent.AuthenticationExpired(identity)
        assertEquals(listOf(expected), accepted)
        runtime.shutdown()
    }

    @Test
    fun unexpectedFailureEmitsLocalFailureWithoutRetrying() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var calls = 0
        val accepted = mutableListOf<CentralizedSyncRuntimeEvent>()
        val host = FakeCentralizedSyncRuntimeHost(
            prepare = { syncAttempt(accountGeneration = 1) },
            accept = { accepted += it },
        )
        val failure = RuntimeException("boom")
        val runtime = runtime(dispatcher, host) {
            calls += 1
            throw failure
        }

        runtime.requestSync(force = true)
        runCurrent()

        assertEquals(1, calls)
        val event = accepted.filterIsInstance<CentralizedSyncRuntimeEvent.LocalFailure>().single()
        assertEquals(SyncAttemptIdentity(1, "attempt-id"), event.identity)
        assertSame(failure, event.error)
        runtime.shutdown()
    }

    @Test
    fun shutdownWaitsForInFlightRequestCancellationCleanup() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cleanupFinished = CompletableDeferred<Unit>()
        val host = FakeCentralizedSyncRuntimeHost(
            prepare = { syncAttempt(accountGeneration = 1) },
            accept = {},
        )
        val runtime = runtime(dispatcher, host) {
            try {
                awaitCancellation()
            } finally {
                cleanupFinished.complete(Unit)
            }
        }

        runtime.requestSync(force = true)
        runCurrent()
        runtime.shutdown()

        assertEquals(true, cleanupFinished.isCompleted)
    }

    @Test
    fun inFlightRevisionEchoDoesNotTriggerRedundantFollowUpSync() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val firstResponse = CompletableDeferred<SyncResponse>()
        var syncCalls = 0
        lateinit var listener: EventSourceListener
        lateinit var stream: FakeEventSourceForRuntime
        val host = FakeCentralizedSyncRuntimeHost(
            prepare = { syncAttempt(accountGeneration = 1) },
            accept = { event ->
                if (event is CentralizedSyncRuntimeEvent.SyncResponseReady) {
                    // Simulate localRevision advancing to the server response revision.
                    (event.attempt)
                }
            },
        )
        val trackingHost = object : CentralizedSyncRuntimeHost by host {
            override suspend fun accept(event: CentralizedSyncRuntimeEvent) {
                if (event is CentralizedSyncRuntimeEvent.SyncResponseReady) {
                    host.snapshot = host.snapshot.copy(
                        pendingQueuesEmpty = true,
                        localRevision = event.response.revision,
                    )
                }
            }
        }
        val secondResponse = CompletableDeferred<SyncResponse>()
        val runtime = CentralizedSyncRuntime(
            initialized = CompletableDeferred(Unit),
            initialRetryDelayMs = 1_000,
            remoteSyncIntervalMs = 60_000,
            currentTimeMillis = { 300 },
            elapsedRealtimeMillis = { 400 },
            initialOnline = true,
            dispatcher = dispatcher,
            json = Json,
            host = trackingHost,
            executeSync = {
                syncCalls += 1
                when (syncCalls) {
                    1 -> firstResponse.await()
                    2 -> secondResponse.await()
                    else -> syncResponse(revision = 21)
                }
            },
            openRevisionStream = { eventListener ->
                listener = eventListener
                FakeEventSourceForRuntime().also { stream = it }
            },
            newAttemptId = { "attempt-id" },
        )

        runtime.markForeground(true)
        runtime.requestRevisionOpen()
        runtime.requestSync(force = true)
        runCurrent()
        assertEquals(1, syncCalls)

        // Echo of revision 17 arrives while our own sync is still in flight.
        listener.onEvent(stream, null, "revision", "{\"revision\":17}")
        runCurrent()
        firstResponse.complete(syncResponse(revision = 17))
        runCurrent()
        assertEquals(1, syncCalls)

        // A genuinely newer revision arriving while in flight triggers one follow-up sync.
        host.snapshot = host.snapshot.copy(pendingQueuesEmpty = false)
        runtime.requestSync(force = false)
        runCurrent()
        assertEquals(2, syncCalls)
        listener.onEvent(stream, null, "revision", "{\"revision\":21}")
        runCurrent()
        assertEquals(2, syncCalls)
        secondResponse.complete(syncResponse(revision = 20))
        runCurrent()
        assertEquals(3, syncCalls)
        runtime.shutdown()
    }

    @Test
    fun revisionObservedDuringLocalFailureStillSyncs() = runTest {
        assertEquals(2, syncCallsAfterFailureWithHint(RuntimeException("boom")) { it.requestSync(force = true) })
    }

    @Test
    fun revisionObservedDuringLastBackgroundRetryStillSyncs() = runTest {
        assertEquals(2, syncCallsAfterFailureWithHint(IOException("offline")) { it.runBackgroundSyncPass() })
    }

    @Test
    fun revisionRepeatedDuringLastingLocalFailureIsRequeuedOnce() = runTest {
        var syncCalls = 0
        lateinit var listener: EventSourceListener
        val stream = FakeEventSourceForRuntime()
        val host = FakeCentralizedSyncRuntimeHost(
            prepare = { syncAttempt(accountGeneration = 1) },
            accept = {},
        )
        val runtime = runtime(
            dispatcher = StandardTestDispatcher(testScheduler),
            host = host,
            openRevisionStream = { eventListener -> stream.also { listener = eventListener } },
        ) {
            syncCalls += 1
            if (syncCalls <= 10) listener.onEvent(stream, null, "revision", "{\"revision\":17}")
            delay(1)
            error("boom")
        }

        runtime.markForeground(true)
        runtime.requestRevisionOpen()
        runCurrent()
        runtime.requestSync(force = true)
        advanceTimeBy(5_000)
        runCurrent()
        runtime.shutdown()

        assertEquals(2, syncCalls)
    }

    @Test
    fun revisionObservedBeforeBackgroundCallerIsCancelledStillSyncs() = runTest {
        val calls = syncCallsWithAnnouncements(
            announce = { call -> 17L.takeIf { call == 1 } },
            respond = { call -> if (call == 1) awaitCancellation() else syncResponse(revision = 17) },
        ) { runtime, _ ->
            val caller = backgroundScope.launch { runtime.runBackgroundSyncPass() }
            runCurrent()
            caller.cancel()
        }

        assertEquals(2, calls)
    }

    @Test
    fun followedRevisionSurvivesFailureOfItsSync() = runTest {
        val calls = syncCallsWithAnnouncements(
            announce = { call -> 21L.takeIf { call == 1 } },
            respond = { call -> if (call == 2) error("boom") else syncResponse(revision = 20) },
        ) { runtime, _ -> runtime.requestSync(force = true) }

        assertEquals(3, calls)
    }

    @Test
    fun requeuedRevisionOfOneAccountDoesNotSuppressTheNextAccount() = runTest {
        val calls = syncCallsWithAnnouncements(
            announce = { call -> if (call <= 2) 100L else 17L },
            respond = { error("boom") },
        ) { runtime, host ->
            runtime.requestSync(force = true)
            runCurrent()
            host.accountId = "other account"
            runtime.requestRevisionClose()
            runtime.requestRevisionOpen()
            runCurrent()
            runtime.requestSync(force = true)
        }

        // Each account syncs once for the request and once for its own announced revision.
        assertEquals(4, calls)
    }

    @Test
    fun revisionBufferedForThePreviousAccountStartsNoSync() = runTest {
        val calls = syncCallsWithAnnouncements(
            announce = { 100L },
            respond = { syncResponse(revision = 10) },
            duringCall = { it.accountId = "other account" },
        ) { runtime, _ -> runtime.requestSync(force = true) }

        assertEquals(1, calls)
    }

    @Test
    fun lateEventOfThePreviousStreamStartsNoSync() = runTest {
        var syncCalls = 0
        lateinit var listener: EventSourceListener
        val stream = FakeEventSourceForRuntime()
        val host = FakeCentralizedSyncRuntimeHost(prepare = { syncAttempt(accountGeneration = 1) }, accept = {})
        val runtime = runtime(
            dispatcher = StandardTestDispatcher(testScheduler),
            host = host,
            openRevisionStream = { eventListener -> stream.also { listener = eventListener } },
        ) { syncResponse(revision = 10).also { syncCalls += 1 } }

        runtime.markForeground(true)
        runtime.requestRevisionOpen()
        runCurrent()
        host.accountId = "other account"
        listener.onEvent(stream, null, "revision", "{\"revision\":100}")
        runCurrent()
        runtime.shutdown()

        assertEquals(0, syncCalls)
    }

    @Test
    fun accountChangeDuringALateEventKeepsTheRevisionOfTheNewAccount() = runTest {
        var syncCalls = 0
        lateinit var deliverDuringSync: () -> Unit
        val streams = mutableListOf<EventSourceListener>()
        val stream = FakeEventSourceForRuntime()
        val host = FakeCentralizedSyncRuntimeHost(prepare = { syncAttempt(accountGeneration = 1) }, accept = {})
        val runtime = runtime(
            dispatcher = StandardTestDispatcher(testScheduler),
            host = host,
            openRevisionStream = { eventListener -> stream.also { streams += eventListener } },
        ) {
            if (++syncCalls == 1) deliverDuringSync()
            syncResponse(revision = 10)
        }
        runtime.markForeground(true)
        listOf("new account", "account").forEach { account ->
            host.accountId = account
            runtime.requestRevisionClose()
            runtime.requestRevisionOpen()
            runCurrent()
        }
        val (newAccountStream, previousAccountStream) = streams
        deliverDuringSync = {
            val newAccountEvent = thread(start = false) {
                newAccountStream.onEvent(stream, null, "revision", "{\"revision\":17}")
            }
            host.afterNextAdmission = {
                host.accountId = "new account"
                newAccountEvent.start()
                // The event finishes here only when nothing guards the check of the previous account.
                newAccountEvent.join(500)
            }
            previousAccountStream.onEvent(stream, null, "revision", "{\"revision\":100}")
            newAccountEvent.join()
        }

        runtime.requestSync(force = true)
        runCurrent()
        runtime.shutdown()

        assertEquals(2, syncCalls)
    }

    /** Counts syncs while the server announces [announce] during each call, before [respond] ends it. */
    private suspend fun TestScope.syncCallsWithAnnouncements(
        announce: (Int) -> Long?,
        respond: suspend (Int) -> SyncResponse,
        duringCall: (FakeCentralizedSyncRuntimeHost) -> Unit = {},
        start: suspend (CentralizedSyncRuntime, FakeCentralizedSyncRuntimeHost) -> Unit,
    ): Int {
        var syncCalls = 0
        lateinit var listener: EventSourceListener
        val stream = FakeEventSourceForRuntime()
        val host = FakeCentralizedSyncRuntimeHost(
            prepare = { syncAttempt(accountGeneration = 1) },
            accept = {},
        )
        val runtime = runtime(
            dispatcher = StandardTestDispatcher(testScheduler),
            host = host,
            openRevisionStream = { eventListener -> stream.also { listener = eventListener } },
        ) {
            val call = ++syncCalls
            announce(call)?.let { listener.onEvent(stream, null, "revision", "{\"revision\":$it}") }
            duringCall(host)
            respond(call)
        }

        runtime.markForeground(true)
        runtime.requestRevisionOpen()
        runCurrent()
        start(runtime, host)
        advanceTimeBy(5_000)
        runCurrent()
        runtime.shutdown()
        return syncCalls
    }

    /** Counts syncs when revision 17 is announced while the first attempt is in flight and then fails. */
    private suspend fun TestScope.syncCallsAfterFailureWithHint(
        failure: Exception,
        start: suspend (CentralizedSyncRuntime) -> Unit,
    ): Int {
        val firstResponse = CompletableDeferred<SyncResponse>()
        var syncCalls = 0
        lateinit var listener: EventSourceListener
        val stream = FakeEventSourceForRuntime()
        val host = FakeCentralizedSyncRuntimeHost(
            prepare = { syncAttempt(accountGeneration = 1) },
            accept = {},
        )
        val runtime = runtime(
            dispatcher = StandardTestDispatcher(testScheduler),
            host = host,
            openRevisionStream = { eventListener -> stream.also { listener = eventListener } },
        ) {
            syncCalls += 1
            if (syncCalls == 1) firstResponse.await() else syncResponse(revision = 17)
        }

        runtime.markForeground(true)
        runtime.requestRevisionOpen()
        runCurrent()
        backgroundScope.launch { start(runtime) }
        runCurrent()
        listener.onEvent(stream, null, "revision", "{\"revision\":17}")
        runCurrent()
        firstResponse.completeExceptionally(failure)
        advanceTimeBy(5_000)
        runCurrent()
        runtime.shutdown()
        return syncCalls
    }

    // A held legacy queue prepares no attempt but keeps its rows, so the loop must stop after
    // one empty preparation instead of spinning until something outside clears the queue.
    @Test
    fun heldLegacyQueueEndsTheLoopAfterOneEmptyPreparation() = runTest {
        assertEquals(1, preparesUntilIdle(legacyAdoptionPending = true, idleAfter = 5))
    }

    @Test
    fun modernQueueKeepsPreparingWhileRowsRemain() = runTest {
        assertEquals(3, preparesUntilIdle(legacyAdoptionPending = false, idleAfter = 3))
    }

    /** Counts preparations of one forced sync. Each prepares nothing; the queue empties at [idleAfter]. */
    private suspend fun TestScope.preparesUntilIdle(legacyAdoptionPending: Boolean, idleAfter: Int): Int {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var prepares = 0
        lateinit var host: FakeCentralizedSyncRuntimeHost
        host = FakeCentralizedSyncRuntimeHost(
            prepare = {
                prepares += 1
                if (prepares >= idleAfter) host.snapshot = host.snapshot.copy(pendingQueuesEmpty = true)
                null
            },
            accept = {},
        )
        host.snapshot = legacyHoldSnapshot(pendingQueuesEmpty = false, legacyAdoptionPending = legacyAdoptionPending)
        val runtime = runtime(dispatcher, host) { error("A held queue never reaches the network") }

        runtime.requestSync(force = true)
        runCurrent()
        runtime.shutdown()
        return prepares
    }

    private fun runtime(
        dispatcher: TestDispatcher,
        host: CentralizedSyncRuntimeHost,
        openRevisionStream: suspend (EventSourceListener) -> EventSource = { error("Unused") },
        executeSync: suspend (SyncRequest) -> SyncResponse,
    ) = CentralizedSyncRuntime(
        initialized = CompletableDeferred(Unit),
        initialRetryDelayMs = 1_000,
        remoteSyncIntervalMs = 3_600_000,
        currentTimeMillis = { 300 },
        elapsedRealtimeMillis = { 400 },
        initialOnline = true,
        dispatcher = dispatcher,
        json = Json,
        host = host,
        executeSync = executeSync,
        openRevisionStream = openRevisionStream,
        newAttemptId = { "attempt-id" },
    )
}

private class FakeCentralizedSyncRuntimeHost(
    private val prepare: suspend (SyncAttemptIdentity) -> SyncAttempt?,
    private val accept: suspend (CentralizedSyncRuntimeEvent) -> Unit,
) : CentralizedSyncRuntimeHost {
    var snapshot = CentralizedSyncRuntimeSnapshot(
        signedIn = true,
        centralized = true,
        resolutionPending = false,
        accountSwitchPending = false,
        terminalSyncError = false,
        pendingQueuesEmpty = false,
        localRevision = 0,
    )

    override fun snapshot(): CentralizedSyncRuntimeSnapshot = snapshot

    @Volatile
    var accountId = "account"

    /** Runs once, after an admission is read and before its caller gets it. */
    @Volatile
    var afterNextAdmission: (() -> Unit)? = null

    override fun accountGeneration(): Long = 1

    override fun revisionStreamAdmission() = RevisionStreamAdmission(
        accountGeneration = accountGeneration(),
        accountId = accountId,
        eligible = snapshot.signedIn && snapshot.centralized &&
            !snapshot.resolutionPending && !snapshot.accountSwitchPending,
    ).also {
        val hook = afterNextAdmission
        afterNextAdmission = null
        hook?.invoke()
    }

    override suspend fun prepareSyncAttempt(identity: SyncAttemptIdentity): SyncAttempt? = prepare(identity)

    override suspend fun accept(event: CentralizedSyncRuntimeEvent) {
        if (event is CentralizedSyncRuntimeEvent.SyncResponseReady) {
            snapshot = snapshot.copy(pendingQueuesEmpty = true)
        }
        accept.invoke(event)
    }
}

internal fun syncAttempt(accountGeneration: Long) = SyncAttempt(
    identity = SyncAttemptIdentity(accountGeneration, "attempt-id"),
    request = SyncRequest(
        deviceId = "device",
        lastRevision = 3,
        commands = emptyList(),
        durationOperations = emptyList(),
    ),
    sentPhysicalMs = 100,
    sentElapsedRealtimeMs = 200,
    selectedPhaseAtSend = TimerPhase.Focus,
    selectedPhaseGenerationAtSend = 4,
)

internal fun syncResponse(revision: Long) = SyncResponse(
    acknowledgements = emptyList(),
    revision = revision,
    canonicalTimer = null,
    history = emptyList(),
    serverTime = "1970-01-01T00:00:00Z",
    serverHlcWallMs = 0,
    serverHlcCounter = 0,
    durationAcknowledgements = emptyList(),
    durationsMs = DurationsMs(),
    taskAcknowledgements = emptyList(),
    tasks = emptyList(),
)

private class FakeEventSourceForRuntime : EventSource {
    override fun request(): Request = Request.Builder().url("https://example.test/stream").build()
    override fun cancel() = Unit
}
