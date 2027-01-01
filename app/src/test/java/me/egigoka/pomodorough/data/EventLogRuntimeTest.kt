package me.egigoka.pomodorough.data

import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.api.ApiException
import me.egigoka.pomodorough.data.local.LocalStateEntity
import okhttp3.Request
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EventLogRuntimeTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val core: SharedCore by lazy {
        val wasmFile = listOf(
            File("src/main/assets/pomodorough_core.wasm"),
            File("app/src/main/assets/pomodorough_core.wasm"),
        ).first { it.exists() }
        SharedCore.load(wasmFile.inputStream())
    }

    private fun coreCall(operation: String, inputJson: String): String =
        core.dispatch(operation, inputJson).toString()

    private fun taskId(title: String): String =
        json.parseToJsonElement(coreCall("task.identity.v1", """{"title":"$title"}"""))
            .jsonObject["id"]!!.jsonPrimitive.content

    private fun freshLocal(revision: Long = 5L): LocalStateEntity = LocalStateEntity(
        deviceId = "android-dev-1",
        revision = revision,
        settingsJson = json.encodeToString(TimerSettings.serializer(), TimerSettings()),
        ownerUserId = "user-1",
    )

    @Test
    fun beginAdoptionFailsClosedWhenDirtyAndSucceedsWhenClean() {
        val local = freshLocal(revision = 7L)
        try {
            EventLogRuntime.beginAdoption(local, queuesEmpty = false, hasPendingBoardEdits = false)
            fail("Expected dirty queues to fail closed")
        } catch (_: SyncProtocolException) {
        }
        try {
            EventLogRuntime.beginAdoption(local, queuesEmpty = true, hasPendingBoardEdits = true)
            fail("Expected pending board edits to fail closed")
        } catch (_: SyncProtocolException) {
        }
        val adopted = EventLogRuntime.beginAdoption(local, queuesEmpty = true, hasPendingBoardEdits = false)
        val state = EventLogRuntime.parseState(adopted)
        assertNotNull(state)
        assertFalse(state!!.active)
        assertEquals(7L, state.cutoverRevision)
        assertEquals("user-1", state.ownerId)
    }

    @Test
    fun paginatedAdoptionProjectsAndValidatesEnvelope() {
        val alphaId = taskId("Alpha Android")
        val adopted = EventLogRuntime.beginAdoption(freshLocal(3L), queuesEmpty = true, hasPendingBoardEdits = false)
        var persisted = EventLogRuntime.parseState(adopted)!!

        val req1 = EventLogRuntime.buildSyncRequest(persisted, ::coreCall)
        assertEquals(3L, req1.cutoverRevision)

        // Malformed page (reset mismatch) fails closed.
        try {
            EventLogRuntime.validatePage(
                SyncV2Response(serverTimeMs = 1_750_000_000_000L, logEpoch = 2L, reset = false, headSeq = 0L),
                req1,
            )
            fail("Expected reset mismatch to throw")
        } catch (_: SyncProtocolException) {
        }

        val page1 = SyncV2Response(
            serverTimeMs = 1_750_000_000_000L,
            logEpoch = 1L,
            reset = false,
            baseSeq = 0L,
            headSeq = 2L,
            hasMore = true,
            events = listOf(
                SyncV2Event(
                    seq = 1L,
                    id = UUID.randomUUID().toString(),
                    deviceId = "peer-1",
                    originSeq = 1L,
                    atMs = 1_750_000_000_000L,
                    action = buildJsonObject {
                        put("type", "task.upsert")
                        put("taskId", alphaId)
                        put("title", "Alpha Android")
                    },
                ),
            ),
        )
        val (after1, out1) = EventLogRuntime.applySyncResponse(persisted, page1, req1, ::coreCall)
        assertTrue(out1.hasMore)
        assertFalse(out1.activated)
        assertFalse(after1.active)
        persisted = after1

        val req2 = EventLogRuntime.buildSyncRequest(persisted, ::coreCall)
        assertEquals(1L, req2.afterSeq)
        val page2 = SyncV2Response(
            serverTimeMs = 1_750_000_005_000L,
            logEpoch = 1L,
            reset = false,
            baseSeq = 1L,
            headSeq = 2L,
            hasMore = false,
            events = listOf(
                SyncV2Event(
                    seq = 2L,
                    id = UUID.randomUUID().toString(),
                    deviceId = "peer-1",
                    originSeq = 2L,
                    atMs = 1_750_000_005_000L,
                    action = buildJsonObject {
                        put("type", "task.complete")
                        put("taskId", alphaId)
                        put("done", true)
                    },
                ),
            ),
        )
        val (after2, out2) = EventLogRuntime.applySyncResponse(persisted, page2, req2, ::coreCall)
        assertFalse(out2.hasMore)
        assertTrue(out2.activated)
        assertTrue(after2.active)
        assertNull(after2.cutoverRevision)
        assertEquals(listOf("Alpha Android"), out2.projection.tasks.map { it.title })
        assertEquals(1, out2.projection.taskCompletions.size)
        assertTrue(out2.projection.taskCompletions[0].done)
    }

    @Test
    fun aSyncAfterTheEndLeavesTheOwnedSessionToFinish() {
        val afterSync = syncAfterAFocusRanOut(ownedTimerId = RanOutTimerId)

        assertEquals(TimerStatus.Running, afterSync.canonicalTimer?.status)
        assertTrue(afterSync.history.isEmpty())
    }

    @Test
    fun aSyncAfterTheEndCompletesASessionThisDeviceDoesNotOwn() {
        val afterSync = syncAfterAFocusRanOut(ownedTimerId = null)

        assertEquals(TimerStatus.Completed, afterSync.canonicalTimer?.status)
        assertEquals(1, afterSync.history.size)
    }

    private fun syncAfterAFocusRanOut(ownedTimerId: String?): EventLogReduceProjection {
        val adopted = EventLogRuntime.beginAdoption(freshLocal(0L), queuesEmpty = true, hasPendingBoardEdits = false)
        val persisted = EventLogRuntime.parseState(adopted)!!
        val start = SyncV2Event(
            seq = 1L,
            id = UUID.randomUUID().toString(),
            deviceId = "android-dev-1",
            originSeq = 1L,
            atMs = 1_750_000_000_000L,
            action = buildJsonObject {
                put("type", "timer.start")
                put("timerId", RanOutTimerId)
                put("phase", "focus")
                put("plannedDurationMs", 60_000L)
            },
        )
        val response = SyncV2Response(
            serverTimeMs = start.atMs + 61_000L, logEpoch = 1L, headSeq = 1L, events = listOf(start),
        )
        val request = EventLogRuntime.buildSyncRequest(persisted, ::coreCall)
        val (synced, outcome) = EventLogRuntime.applySyncResponse(persisted, response, request, ::coreCall)
        return EventLogRuntime.withOwnedSessionOpen(synced, outcome.projection, ownedTimerId, ::coreCall)
    }

    @Test
    fun activeV2RecordsAllActionsAndBlocksWhileCutoverIncomplete() {
        val base = freshLocal(0L)
        val adopted = EventLogRuntime.beginAdoption(base, queuesEmpty = true, hasPendingBoardEdits = false)
        var persisted = EventLogRuntime.parseState(adopted)!!

        // In-progress cutover rejects local action recording.
        try {
            EventLogRuntime.recordActions(
                persisted,
                listOf(null to buildJsonObject { put("type", "pref.autoStart"); put("enabled", true) }),
                1_750_000_000_000L,
                ::coreCall,
            )
            fail("Expected incomplete cutover to reject local actions")
        } catch (_: SyncProtocolException) {
        }

        val req = EventLogRuntime.buildSyncRequest(persisted, ::coreCall)
        persisted = EventLogRuntime.applySyncResponse(
            persisted,
            SyncV2Response(serverTimeMs = 1_750_000_000_000L, logEpoch = 1L, headSeq = 0L),
            req,
            ::coreCall,
        ).first

        val draftId = taskId("Draft Task")
        val renamedId = taskId("Shipped Task")
        val finishId = UUID.randomUUID().toString()
        val breakStartId = UUID.randomUUID().toString()
        val actions: List<Pair<String?, JsonObject>> = listOf(
            EventLogRuntime.taskOperationAction(
                TaskOperation("op-1", draftId, "upsert", "Draft Task", "2025-06-15T00:00:00Z", 1_750_000_000_000L, 0L),
                ::coreCall,
            ),
            EventLogRuntime.taskOperationAction(
                TaskOperation("op-2", draftId, "rename", "Shipped Task", "2025-06-15T00:00:01Z", 1_750_000_001_000L, 0L),
                ::coreCall,
            ),
            EventLogRuntime.durationAction(
                DurationOperation("op-3", TimerPhase.Focus, 1_800_000L, "2025-06-15T00:00:02Z", 1_750_000_002_000L, 0L),
            ),
            EventLogRuntime.autoStartAction(
                AutoStartOperation("op-4", "android-dev-1", true, "2025-06-15T00:00:03Z", 1_750_000_003_000L, 0L),
            ),
            EventLogRuntime.selectedTaskAction(
                SelectedTaskOperation("op-5", renamedId, "2025-06-15T00:00:04Z", 1_750_000_004_000L, 0L),
            ),
            EventLogRuntime.taskCompletionAction(renamedId, true),
        ) + EventLogRuntime.taskPlanActions(
            listOf(TaskPlanRecord(renamedId, "2026-12-29", 1000L, 2, UUID.randomUUID().toString(), 1_750_000_005_000L)),
        ) + EventLogRuntime.commandActions(
            listOf(
                TimerCommand(
                    id = UUID.randomUUID().toString(), deviceSequence = 1L, timerId = "tm-1",
                    type = CommandType.Start, phase = TimerPhase.Focus, plannedDurationMs = 1_800_000L,
                    occurredAt = "2025-06-15T00:00:05Z", hlcWallMs = 1_750_000_005_000L, hlcCounter = 0L,
                    observedElapsedMs = 0L, taskId = renamedId,
                ),
                TimerCommand(
                    id = finishId, deviceSequence = 2L, timerId = "tm-1",
                    type = CommandType.Finish, phase = TimerPhase.Focus, plannedDurationMs = 1_800_000L,
                    occurredAt = "2025-06-15T00:30:05Z", hlcWallMs = 1_750_001_805_000L, hlcCounter = 0L,
                    observedElapsedMs = 1_800_000L,
                ),
                TimerCommand(
                    id = breakStartId, deviceSequence = 3L, timerId = "tm-break",
                    type = CommandType.Start, phase = TimerPhase.ShortBreak, plannedDurationMs = 300_000L,
                    occurredAt = "2025-06-15T00:30:05Z", hlcWallMs = 1_750_001_805_001L, hlcCounter = 0L,
                    observedElapsedMs = 0L,
                ),
            ),
            dependencies = mapOf(breakStartId to finishId),
        )

        val (updated, projection) = EventLogRuntime.recordActions(persisted, actions, 1_750_001_806_000L, ::coreCall)
        assertEquals(listOf("Shipped Task"), projection.tasks.map { it.title })
        assertEquals(TimerPhase.ShortBreak, projection.canonicalTimer?.phase)
        assertEquals(TimerStatus.Running, projection.canonicalTimer?.status)
        assertEquals(1, projection.history.size)
        assertEquals(1, projection.taskPlans.size)
        assertTrue(projection.autoStartBreaks)

        val push = EventLogRuntime.buildSyncRequest(updated, ::coreCall).push
        val breakEv = push.last()
        assertEquals("timer.start", breakEv.action["type"]?.jsonPrimitive?.content)
        assertEquals("tm-1", breakEv.action["afterTimerId"]?.jsonPrimitive?.content)

        val (nextLocal, nextSettings) = EventLogRuntime.applyProjectionToLocal(
            base, updated, projection, TimerSettings(), json,
        )
        assertEquals(0L, nextLocal.revision)
        assertEquals(1_800_000L, nextSettings.durationMsFor(TimerPhase.Focus))
        assertTrue(nextSettings.autoStartBreaks)
        assertTrue(nextLocal.hlcWallMs >= updated.maxAtMs)

        // Non-UUIDv4 legacy backfilled plan editId normalizes to canonical UUIDv4 accepted by task.planDay.v1.
        val legacyPlan = TaskPlanRecord(
            taskId = renamedId,
            day = "2026-12-29",
            rank = 1000L,
            estimate = 2,
            editId = "legacy:plan:$renamedId:old-edit",
            updatedAtMs = 1_750_000_005_000L,
        )
        val normalized = EventLogRuntime.normalizePlanEditId(legacyPlan)
        val parsedUuid = UUID.fromString(normalized.editId)
        assertEquals(4, parsedUuid.version())
        assertEquals(2, parsedUuid.variant())
        assertEquals(normalized.editId, EventLogRuntime.normalizePlanEditId(legacyPlan).editId)
    }

    @Test
    fun runtimeAdoptsV2On409AndSwitchesStreamToV2HeadHints() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val v1Calls = AtomicInteger(0)
        val v2Calls = AtomicInteger(0)
        val v2StreamOpened = AtomicInteger(0)
        var capturedListener: EventSourceListener? = null
        var eventLogPresent = false
        var eventLogActive = false
        var eventLogEpoch = 1L
        var eventLogLastSeq = 0L

        val host = object : CentralizedSyncRuntimeHost {
            override fun snapshot() = CentralizedSyncRuntimeSnapshot(
                signedIn = true,
                centralized = true,
                resolutionPending = false,
                accountSwitchPending = false,
                terminalSyncError = false,
                pendingQueuesEmpty = !eventLogPresent || eventLogActive,
                localRevision = 4L,
                eventLogPresent = eventLogPresent,
                eventLogActive = eventLogActive,
                eventLogEpoch = eventLogEpoch,
                eventLogLastSeq = eventLogLastSeq,
            )

            override fun accountGeneration(): Long = 1L

            override fun revisionStreamAdmission() = RevisionStreamAdmission(1L, "account", eligible = true)

            override suspend fun prepareSyncAttempt(identity: SyncAttemptIdentity): SyncAttempt =
                SyncAttempt(
                    identity = identity,
                    request = SyncRequest(
                        deviceId = "android-dev-1",
                        lastRevision = 4L,
                        commands = emptyList(),
                        durationOperations = emptyList(),
                    ),
                    sentPhysicalMs = 1_750_000_000_000L,
                    sentElapsedRealtimeMs = 100L,
                    selectedPhaseAtSend = TimerPhase.Focus,
                    selectedPhaseGenerationAtSend = 0L,
                    nextDomain = "commands",
                )

            override suspend fun adoptEventLog(identity: SyncAttemptIdentity): Boolean {
                eventLogPresent = true
                return true
            }

            override suspend fun prepareEventLogSyncAttempt(identity: SyncAttemptIdentity): EventLogSyncAttempt =
                EventLogSyncAttempt(
                    identity = identity,
                    request = SyncV2Request(
                        deviceId = "android-dev-1",
                        afterSeq = eventLogLastSeq,
                        expectedLogEpoch = eventLogEpoch,
                        cutoverRevision = if (eventLogActive) null else 4L,
                    ),
                )

            override suspend fun accept(event: CentralizedSyncRuntimeEvent) {
                if (event is CentralizedSyncRuntimeEvent.EventLogSyncResponseReady) {
                    eventLogEpoch = event.response.logEpoch
                    eventLogLastSeq = event.response.headSeq
                    if (!event.response.hasMore) eventLogActive = true
                }
            }
        }

        val fakeSource = object : EventSource {
            override fun request(): Request = Request.Builder().url("https://example.test/api/v2/stream").build()
            override fun cancel() = Unit
        }
        val runtime = CentralizedSyncRuntime(
            initialized = CompletableDeferred(Unit),
            initialRetryDelayMs = 100L,
            remoteSyncIntervalMs = 60_000L,
            currentTimeMillis = { 1_750_000_000_000L },
            elapsedRealtimeMillis = { 100L },
            initialOnline = true,
            dispatcher = dispatcher,
            json = json,
            host = host,
            executeSync = {
                v1Calls.incrementAndGet()
                throw ApiException(409, "sync v2 required")
            },
            openRevisionStream = { fakeSource },
            executeSyncV2 = { req ->
                val n = v2Calls.incrementAndGet()
                SyncV2Response(
                    serverTimeMs = 1_750_000_000_000L,
                    logEpoch = 1L,
                    baseSeq = req.afterSeq,
                    headSeq = n.toLong() * 5L,
                    hasMore = false,
                )
            },
            openEventLogStream = { listener ->
                v2StreamOpened.incrementAndGet()
                capturedListener = listener
                fakeSource
            },
        )
        try {
            runtime.requestSync(force = true)
            runCurrent()
            assertEquals(1, v1Calls.get())
            assertEquals(1, v2Calls.get())
            assertTrue(eventLogActive)
            assertEquals(5L, eventLogLastSeq)

            // Open stream now uses /api/v2/stream.
            runtime.markForeground(true)
            runtime.requestRevisionOpen()
            runCurrent()
            runtime.awaitPendingRevisionSignals()
            runCurrent()
            assertEquals(1, v2StreamOpened.get())
            assertNotNull(capturedListener)

            // Stale head hint is ignored; newer head hint triggers v2 sync.
            capturedListener!!.onEvent(fakeSource, null, "head", """{"logEpoch":1,"headSeq":5}""")
            runCurrent()
            assertEquals(1, v2Calls.get())

            capturedListener.onEvent(fakeSource, null, "head", """{"logEpoch":1,"headSeq":6}""")
            runCurrent()
            assertEquals(2, v2Calls.get())
            assertEquals(10L, eventLogLastSeq)
        } finally {
            runtime.shutdown()
        }
    }

    private companion object {
        const val RanOutTimerId = "7b0c1f0e-3a55-4f0e-9d3c-5d1f6f1f2a10"
    }
}
