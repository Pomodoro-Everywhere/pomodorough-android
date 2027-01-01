package me.egigoka.pomodorough.data

import android.app.Application
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.core.SharedCoreInputTooLargeException
import me.egigoka.pomodorough.data.api.ApiException
import me.egigoka.pomodorough.data.api.PomodoroughApi
import me.egigoka.pomodorough.data.local.HistorySegmentEntity
import me.egigoka.pomodorough.ui.MainDispatcherRule
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

private const val FOCUS_MS = 1_500_000L
private const val DAY_MS = 86_400_000L
private const val START_MS = 1_736_499_600_000L
private const val SLOW_DOWNLOAD_MS = 60_000L
private val TIMERS = (1..5).map { "sealed-timer-$it" }

/** The whole history stays visible when the server seals old months into segments. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SealedHistoryTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val account = SealedAccount(SharedCore.fromAssets(ApplicationProvider.getApplicationContext<Application>().assets))
    @Volatile private var nowMs = account.nowMs
    private val server = ScriptedServer()
    private val workspace = workspaceWith(server)

    @After
    fun tearDown() = workspace.close()

    @Test
    fun aSealedPageShowsTheSameHistoryAsAnUnsealedOne() = runBlocking {
        val unsealedServer = ScriptedServer()
        val unsealedWorkspace = workspaceWith(unsealedServer)
        try {
            val unsealed = unsealedWorkspace.start()
            unsealed.sync(unsealedServer, account.page(snapshot = account.unsealed))
            val sealed = workspace.start()
            sealed.sync(server, account.page())

            assertEquals(2, account.segments.size)
            assertEquals(TIMERS, unsealed.timerIds())
            assertEquals(unsealed.state.value.history, sealed.state.value.history)
            assertEquals(account.segments.keys.sorted(), server.downloads.toList())
            assertEquals(account.segments.keys, storedMonths())
            assertEquals(TIMERS, workspace.startProcess().timerIds())
        } finally {
            unsealedWorkspace.close()
        }
    }

    @Test
    fun anEditReusesTheProjectedMonthsUntilATaskGetsANewName() = runBlocking {
        val repository = syncedRepository()
        workspace.coreOperations.clear()

        assertTrue(repository.addTask("Another task"))

        assertFalse("eventLog.projectSegments.v1" in workspace.coreOperations)
        assertEquals(TIMERS, repository.timerIds())

        repository.renameTask(account.taskId, "New name")

        assertTrue("eventLog.projectSegments.v1" in workspace.coreOperations)
        assertEquals(setOf(workspace.canonicalTask("New name").id), repository.taskIds())
    }

    @Test
    fun aRenameCompactedIntoTheSnapshotReachesTheSealedMonths() = runBlocking {
        val repository = syncedRepository()
        val newId = workspace.canonicalTask("New name").id
        val seq = account.headSeq + 1
        val rename = account.event(seq, account.nowMs) {
            put("type", "task.rename"); put("taskId", account.taskId); put("newTaskId", newId); put("title", "New name")
        }
        val renamed = account.compact(listOf(rename), seq, account.snapshot).getValue("snapshot").jsonObject
        assertEquals(account.snapshot["historySegments"], renamed["historySegments"])

        repository.sync(server, account.page(snapshot = renamed).copy(baseSeq = seq, headSeq = seq))

        assertEquals(setOf(newId), repository.taskIds())
        assertEquals(2, server.downloads.size)
    }

    @Test
    fun aLateActionOnASealedSessionUsesTheStoredMonths() = runBlocking {
        val repository = syncedRepository()
        val seq = account.headSeq + 1
        val late = account.lateCancel(TIMERS[0], START_MS + 2_000L)

        repository.sync(server, account.emptyPage().copy(headSeq = seq, events = listOf(late)))

        assertEquals(TIMERS, repository.timerIds())
        assertEquals(1_000L, repository.state.value.history.single { it.timerId == TIMERS[0] }.elapsedMs)
    }

    @Test
    fun aLateActionOpensOnlyTheMonthsFromItsSessionOn() = runBlocking {
        val late = account.lateCancel(TIMERS[2], START_MS + 31 * DAY_MS + 2_000L)
        val reduction = Reduction(account.snapshot, listOf(late))

        assertEquals(Reduction(account.unsealed, listOf(late)).history, reduction.history)
        assertEquals(1, reduction.history.count { it.jsonObject["elapsedMs"] == JsonPrimitive(1_000L) })
        assertEquals(listOf(emptyList(), listOf("2025-02")), reduction.months("eventLog.reduce.v1"))
        assertEquals(listOf(listOf("2025-01")), reduction.months("eventLog.projectSegments.v1"))
    }

    @Test
    fun aLateActionWaitsWhileItsMonthsDoNotFitInOneRequest() = runBlocking {
        val late = account.lateCancel(TIMERS[0], START_MS + 2_000L)
        val reduction = Reduction(account.snapshot, listOf(late), refusesSegments = true)

        assertEquals(Reduction(account.unsealed, emptyList()).history, reduction.history)
        val outcome = reduction.result.getValue("outcomes").jsonObject.getValue(late.id).jsonObject
        assertEquals(JsonPrimitive("requires archived history"), outcome["reason"])
    }

    @Test
    fun monthsThatDoNotFitInOneProjectionAreProjectedInParts() = runBlocking {
        val reduction = Reduction(account.snapshot, emptyList(), maxProjectedChars = 1)

        assertEquals(Reduction(account.unsealed, emptyList()).history, reduction.history)
        assertEquals(listOf(listOf("2025-01"), listOf("2025-02")), reduction.months("eventLog.projectSegments.v1"))
    }

    @Test
    fun sealedRowsFollowEveryRenameOfTheirTask() = runBlocking {
        val newId = workspace.canonicalTask("New name").id
        val newestId = workspace.canonicalTask("Newest name").id
        val rows = sealedTaskIds(
            account,
            account.nextEvent(1) {
                put("type", "task.rename"); put("taskId", account.taskId); put("newTaskId", newId); put("title", "New name")
            },
            account.nextEvent(2) {
                put("type", "task.rename"); put("taskId", newId); put("newTaskId", newestId); put("title", "Newest name")
            },
        )

        assertEquals(listOf(newId, newestId), rows)
    }

    @Test
    fun sealedRowsOfAnEditMadeAfterTheRenameFollowTheOldTask() = runBlocking {
        val newId = workspace.canonicalTask("New name").id
        val renamed = SealedAccount(account.core, renamedTaskId = newId)
        val rows = sealedTaskIds(
            renamed,
            renamed.nextEvent(1) { put("type", "task.upsert"); put("taskId", renamed.taskId); put("title", "Archived work") },
            renamed.nextEvent(2) { put("type", "task.delete"); put("taskId", renamed.taskId) },
        )

        assertEquals(listOf(renamed.taskId, newId), rows)
    }

    /**
     * The task of the oldest sealed row after each of [events], first while they are pending and
     * then once they are in the snapshot. Every step has the rows that an unsealed account has.
     */
    private fun sealedTaskIds(account: SealedAccount, vararg events: SyncV2Event): List<String> {
        val shared = Reduction(account.snapshot, emptyList(), account = account)
        val steps = (1..events.size).map { events.take(it) }
        val pending = steps.map { step ->
            shared.reduce(account.snapshot, step).historyRows().also {
                assertEquals("pending ${step.size}", Reduction(account.unsealed, step, account = account).history, it)
            }
        }
        val compacted = steps.map { step ->
            val (sealed, unsealed) = listOf(account.snapshot, account.unsealed)
                .map { account.compact(step, account.headSeq + step.size, it).getValue("snapshot").jsonObject }
            shared.reduce(sealed, emptyList()).historyRows().also {
                assertEquals("compacted ${step.size}", Reduction(unsealed, emptyList(), account = account).history, it)
            }
        }
        val (pendingIds, compactedIds) = listOf(pending, compacted)
            .map { rows -> rows.map { it.first().jsonObject.getValue("taskId").jsonPrimitive.content } }
        assertEquals(pendingIds, compactedIds)
        return pendingIds
    }

    @Test
    fun anInputThatCoreWouldRefuseIsNotSent() {
        val core = SharedCore.fromAssets(ApplicationProvider.getApplicationContext<Application>().assets)
        assertThrows(SharedCoreInputTooLargeException::class.java) {
            core.dispatch("eventLog.reduce.v1", " ".repeat(16 * 1024 * 1024 + 1))
        }
        core.dispatch("task.identity.v1", """{"title":"Still usable"}""")
    }

    @Test
    fun aPageWithoutEveryMonthChangesNothing() = runBlocking {
        val repository = workspace.start()
        val lost = account.segments.keys.max()
        server.segments = account.segments - lost

        repository.sync(server, account.page())

        assertEquals(null, repository.state.value.conflict)
        assertEquals(emptyList<String>(), repository.timerIds())
        repository.syncFromTheStart()
    }

    @Test
    fun aMonthRemovedByAnAccountResetIsNotATerminalFailure() = runBlocking {
        val repository = workspace.start()
        server.segmentFailure = { ApiException(404, "history segment not found") }
        repository.sync(server, account.page())
        assertEquals(null, repository.state.value.conflict)
        server.segmentFailure = null

        repository.sync(server, account.emptyPage().copy(logEpoch = 2, baseSeq = 0, headSeq = 0, reset = true))

        repository.performBackgroundSync()
        assertEquals(2L, server.requests.last().expectedLogEpoch)
    }

    @Test
    fun aTamperedMonthIsRefused() = runBlocking {
        val changed = account.segments.keys.min()
        refusesMonths(account.segments + (changed to account.tampered(changed)), changed)
    }

    @Test
    fun swappedMonthsAreRefused() = runBlocking {
        val (first, second) = account.segments.keys.sorted()
        val swapped = mapOf(first to account.segments.getValue(second), second to account.segments.getValue(first))
        refusesMonths(swapped, first)
    }

    @Test
    fun aLostMonthShowsRecentHistoryAndComesBackWithTheNextSync() = runBlocking {
        val repository = syncedRepository()
        val lost = account.segments.keys.min()
        workspace.historySegments.deleteHistorySegments(listOf(lost))
        server.downloads.clear()
        val gate = CompletableDeferred<Unit>().also { server.gate = it }

        assertTrue(repository.addTask("Another task"))
        assertEquals(TIMERS.takeLast(2), repository.timerIds())

        gate.complete(Unit)
        repository.performBackgroundSync()
        assertEquals(listOf(lost), server.downloads.toList())
        assertEquals(TIMERS, repository.timerIds())
    }

    @Test
    fun aMonthLostDuringTheRequestStopsThePage() = runBlocking {
        val repository = syncedRepository()
        val lost = account.segments.keys.min()
        server.pages += {
            runBlocking { workspace.historySegments.deleteHistorySegments(listOf(lost)) }
            account.pageWithNextEvent().copy(snapshot = null, baseSeq = account.headSeq)
        }

        repository.performBackgroundSync()
        assertTrue(server.pages.isEmpty())

        repository.sync(server, account.emptyPage())
        assertEquals(emptyList<Long>(), server.requests.map { it.afterSeq }.filter { it > account.headSeq })
        assertEquals(account.segments.keys, storedMonths())
    }

    @Test
    fun aResetLogDropsTheMonthsOfTheOldOne() = runBlocking {
        val repository = syncedRepository()
        workspace.historySegments.deleteHistorySegments(listOf(account.segments.keys.min()))
        server.downloads.clear()

        repository.sync(server, account.emptyPage().copy(logEpoch = 2, baseSeq = 0, headSeq = 0, reset = true))

        assertEquals(emptyList<String>(), server.downloads.toList())
        assertEquals(emptySet<String>(), storedMonths())
        assertEquals(emptyList<String>(), repository.timerIds())
    }

    @Test
    fun healingKeepsTheMonthsOfTheConfirmedSnapshot() = runBlocking {
        val repository = syncedRepository()
        server.downloads.clear()
        server.refusesMorePages = true

        repository.sync(server, account.divergentPage(account.snapshot))
        repository.performBackgroundSync()

        assertEquals(0L, server.requests.last().afterSeq)
        assertEquals(account.segments.keys, storedMonths())
        assertEquals(TIMERS, repository.timerIds())

        server.pages += { account.firstHealingPage() }
        repository.dismissConflict()
        repository.performBackgroundSync()
        assertTrue(server.pages.isEmpty())
        assertEquals(emptyList<String>(), server.downloads.toList())
    }

    @Test
    fun healingKeepsTheMonthsOfTheStagedSnapshot() = runBlocking {
        val repository = workspace.start()
        repository.sync(server, account.page(snapshot = account.unsealed))
        assertEquals(emptySet<String>(), storedMonths())
        server.refusesMorePages = true

        server.pages += { account.divergentPage(account.unsealed) }
        server.pages += { account.firstHealingPage() }
        repeat(2) { repository.performBackgroundSync() }

        assertTrue(server.pages.isEmpty())
        assertEquals(account.headSeq + 1, server.requests.last().afterSeq)
        assertEquals(account.segments.keys, storedMonths())
        assertEquals(TIMERS, repository.timerIds())

        workspace.historySegments.deleteHistorySegments(listOf(account.segments.keys.min()))
        server.pages += { account.secondHealingPage() }
        repository.dismissConflict()
        repository.performBackgroundSync()
        assertTrue(server.pages.isEmpty())
        assertEquals(account.segments.keys, storedMonths())
    }

    @Test
    fun aSlowMonthDownloadDoesNotMoveTheTrustedClock() = runBlocking {
        server.duringDownload = {
            nowMs += SLOW_DOWNLOAD_MS
            ShadowSystemClock.advanceBy(Duration.ofMillis(SLOW_DOWNLOAD_MS))
        }
        val before = SystemClock.elapsedRealtime()

        syncedRepository()

        assertEquals(2 * SLOW_DOWNLOAD_MS, SystemClock.elapsedRealtime() - before)
        assertEquals(0L, workspace.storedLocal().serverClockOffsetMs)
    }

    @Test
    fun signingOutRemovesTheMonths() = runBlocking {
        val repository = syncedRepository()

        repository.logout()

        assertEquals(emptySet<String>(), storedMonths())
    }

    @Test
    fun aMonthIsStoredCompressed() {
        val body = account.segments.values.first().toString()

        val stored = HistorySegmentEntity.of("month", body)

        assertTrue(stored.body.size < body.length / 2)
        assertEquals(body, stored.bodyJson())
    }

    @Test
    fun aMonthIsDownloadedByItsQuotedId() = runBlocking {
        val http = MockWebServer().apply { start() }
        try {
            http.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"month":"2025-01"}"""))
            val api = PomodoroughApi(http.url("/api/v1/").toString(), OkHttpClient(), Json)

            val body = api.historySegment("access", "2025-01:0123456789abcdef")

            assertEquals(JsonPrimitive("2025-01"), body["month"])
            val request = http.takeRequest()
            assertEquals("GET /api/v2/sync/segments/2025-01%3A0123456789abcdef", "${request.method} ${request.path}")
            assertEquals("Bearer access", request.getHeader("Authorization"))
        } finally {
            http.shutdown()
        }
    }

    /** One reduction of an account whose months are stored, with the months that Core got in each call. */
    private inner class Reduction(
        snapshot: JsonObject,
        events: List<SyncV2Event>,
        private val refusesSegments: Boolean = false,
        maxProjectedChars: Int = 4 * 1024 * 1024,
        private val account: SealedAccount = this@SealedHistoryTest.account,
    ) {
        private val calls = mutableListOf<Pair<String, List<String>>>()
        private val sealed = SealedHistory(workspace.historySegments, maxProjectedChars, ::call)
        val result: JsonObject
        val history: JsonArray get() = result.historyRows()

        init {
            runBlocking {
                for ((id, body) in account.segments) {
                    workspace.historySegments.insertHistorySegment(HistorySegmentEntity.of(id, body.toString()))
                }
            }
            result = reduce(snapshot, events)
        }

        fun reduce(snapshot: JsonObject, events: List<SyncV2Event>): JsonObject {
            val input = buildJsonObject {
                put("snapshot", snapshot)
                put("events", Json.encodeToJsonElement(events))
                put("nowMs", account.nowMs + 60_000L)
            }
            return Json.parseToJsonElement(sealed.completingCoreCall("eventLog.reduce.v1", input.toString())).jsonObject
        }

        fun months(operation: String) = calls.filter { it.first == operation }.map { it.second }

        private fun call(operation: String, input: String): String {
            val segments = Json.parseToJsonElement(input).jsonObject["segments"]?.jsonArray.orEmpty()
            calls += operation to segments.map { it.jsonObject.getValue("month").jsonPrimitive.content }
            if (refusesSegments && operation == "eventLog.reduce.v1" && segments.isNotEmpty()) {
                throw SharedCoreInputTooLargeException()
            }
            return account.core.dispatch(operation, input).toString()
        }
    }

    private fun JsonObject.historyRows() = getValue("history").jsonArray

    private suspend fun refusesMonths(bodies: Map<String, JsonObject>, refused: String) {
        val repository = workspace.start()
        server.segments = bodies
        server.pages += { account.page() }

        repository.performBackgroundSync()

        assertEquals(SyncStatus.Conflict, repository.state.value.syncStatus)
        assertEquals(emptyList<String>(), repository.timerIds())
        assertFalse(refused in storedMonths())
        repository.dismissConflict()
        repository.syncFromTheStart()
    }

    private suspend fun TimerRepository.syncFromTheStart() {
        server.segments = account.segments
        val requestsBefore = server.requests.size
        sync(server, account.page())
        assertEquals(0L, server.requests[requestsBefore].afterSeq)
        assertEquals(TIMERS, timerIds())
    }

    private suspend fun syncedRepository(): TimerRepository =
        workspace.start().also { it.sync(server, account.page()) }

    private fun storedMonths(): Set<String> = workspace.historySegments.historySegmentIds().toSet()

    private fun workspaceWith(server: ScriptedServer): PendingDeletionWorkspace {
        val user = User("user-1", "person@example.com", "Person", "")
        return PendingDeletionWorkspace(account = user, online = true, clockMs = { nowMs }).also {
            it.service.account = user
            it.service.eventLog = server
        }
    }

    private suspend fun PendingDeletionWorkspace.start(): TimerRepository {
        activateEventLog()
        return startProcess()
    }

    /** The passes of one repository run one at a time, so the page is processed when this returns. */
    private suspend fun TimerRepository.sync(server: ScriptedServer, page: SyncV2Response) {
        server.pages += { page }
        performBackgroundSync()
        assertTrue("the page was not requested", server.pages.isEmpty())
    }

    private fun TimerRepository.timerIds() = state.value.history.map { it.timerId }.sorted()

    private fun TimerRepository.taskIds() = state.value.history.map { it.taskId }.toSet()

    /** Sends the scripted pages once. After them it accepts every push, as an idle account does. */
    private inner class ScriptedServer : PendingDeletionWorkspace.EventLogServer {
        val pages = ConcurrentLinkedQueue<(SyncV2Request) -> SyncV2Response>()
        val requests = CopyOnWriteArrayList<SyncV2Request>()
        val downloads = CopyOnWriteArrayList<String>()
        @Volatile var segments: Map<String, JsonObject> = account.segments
        @Volatile var segmentFailure: (() -> Exception)? = null
        @Volatile var duringDownload: () -> Unit = {}
        @Volatile var refusesMorePages = false
        @Volatile var gate: CompletableDeferred<Unit>? = null

        override suspend fun sync(request: SyncV2Request): SyncV2Response {
            requests += request
            gate?.await()
            pages.poll()?.let { return it(request) }
            if (refusesMorePages) throw ApiException(400, "no more pages")
            val accepted = request.push.mapIndexed { index, event -> event.copy(seq = request.afterSeq + index + 1) }
            return SyncV2Response(
                serverTimeMs = nowMs,
                logEpoch = request.expectedLogEpoch,
                headSeq = request.afterSeq + accepted.size,
                baseSeq = request.afterSeq,
                acks = accepted.map { SyncV2Ack(it.id, "accepted", it.seq) },
                events = accepted,
            )
        }

        override suspend fun segment(segmentId: String): JsonObject {
            duringDownload()
            segmentFailure?.let { throw it() }
            downloads += segmentId
            return segments[segmentId] ?: throw IOException("offline")
        }
    }
}

/** Sessions in two sealed months and two recent sessions, before and after sealing. */
private class SealedAccount(val core: SharedCore, renamedTaskId: String? = null) {
    val taskId = call("task.identity.v1", buildJsonObject { put("title", "Archived work") })
        .getValue("id").jsonPrimitive.content
    private val events = events() + listOfNotNull(renamedTaskId?.let(::renameBeforeTheSessions))
    val headSeq = events.size.toLong()
    val nowMs = events.maxOf { it.atMs } + 1_000L
    private val sealed = compact(events, headSeq, sealBeforeMs = START_MS + 200 * DAY_MS)
    val snapshot = sealed.getValue("snapshot").jsonObject
    val unsealed = compact(events, headSeq).getValue("snapshot").jsonObject
    val segments: Map<String, JsonObject> = sealed.getValue("emittedSegments").jsonArray.associate {
        it.jsonObject.getValue("segmentId").jsonPrimitive.content to it.jsonObject.getValue("segment").jsonObject
    }

    fun event(seq: Long, atMs: Long, action: JsonObjectBuilder.() -> Unit) =
        SyncV2Event(seq, "sealed-event-$seq", "peer", seq, atMs, buildJsonObject(action))

    /** An event that follows everything in the account. */
    fun nextEvent(offset: Int, action: JsonObjectBuilder.() -> Unit) = event(headSeq + offset, nowMs + offset, action)
        .copy(originSeq = events.count { it.deviceId == "peer" } + offset.toLong())

    /** Another device renamed the task before this one recorded its sessions. */
    private fun renameBeforeTheSessions(newId: String) = event(12, START_MS + 500L) {
        put("type", "task.rename"); put("taskId", taskId); put("newTaskId", newId); put("title", "New name")
    }.copy(deviceId = "late-peer", originSeq = 1)

    fun lateCancel(timerId: String, atMs: Long) = event(headSeq + 1, atMs) {
        put("type", "timer.cancel"); put("timerId", timerId); put("observedElapsedMs", 1_000L)
    }.copy(deviceId = "late-peer", originSeq = 1)

    fun compact(
        events: List<SyncV2Event>,
        upToSeq: Long,
        snapshot: JsonObject? = null,
        sealBeforeMs: Long? = null,
    ): JsonObject = call("eventLog.compact.v1", buildJsonObject {
        snapshot?.let { put("snapshot", it) }
        put("events", Json.encodeToJsonElement(events))
        put("nowMs", events.maxOf { it.atMs } + 1_000L)
        put("compactedUpToSeq", upToSeq)
        sealBeforeMs?.let { put("sealHistoryBeforeMs", it) }
    })

    fun page(snapshot: JsonObject? = this.snapshot) =
        SyncV2Response(serverTimeMs = nowMs, logEpoch = 1, headSeq = headSeq, baseSeq = headSeq, snapshot = snapshot)

    fun emptyPage() = page(snapshot = null)

    fun divergentPage(snapshot: JsonObject): SyncV2Response {
        val reduced = call("eventLog.reduce.v1", buildJsonObject {
            put("snapshot", snapshot)
            put("events", JsonArray(emptyList()))
            put("nowMs", nowMs)
            put("includeFingerprint", true)
        })
        val scheme = reduced.getValue("fingerprint").jsonPrimitive.content.substringBefore(':')
        return emptyPage().copy(fingerprint = "$scheme:${"0".repeat(64)}")
    }

    /** The snapshot and one event after it. */
    fun pageWithNextEvent() = page().copy(headSeq = headSeq + 1, events = listOf(upsert(headSeq + 1)))

    fun firstHealingPage() = pageWithNextEvent().copy(hasMore = true, headSeq = headSeq + 2)

    fun secondHealingPage() =
        emptyPage().copy(headSeq = headSeq + 2, events = listOf(upsert(headSeq + 2)))

    private fun upsert(seq: Long) = event(seq, nowMs) {
        put("type", "task.upsert"); put("taskId", taskId); put("title", "Archived work")
    }

    fun tampered(segmentId: String): JsonObject =
        segments.getValue(segmentId).replacing(listOf("evidence", "sessions", TIMERS[0], "elapsedAtAnchorMs"))

    private fun JsonObject.replacing(path: List<String>): JsonObject {
        val inner: JsonElement =
            if (path.size == 1) JsonPrimitive(1) else getValue(path.first()).jsonObject.replacing(path.drop(1))
        return JsonObject(this + (path.first() to inner))
    }

    private fun events(): List<SyncV2Event> {
        val first = event(1, START_MS) {
            put("type", "task.upsert"); put("taskId", taskId); put("title", "Archived work")
        }
        return listOf(first) + TIMERS.zip(listOf(0, 1, 31, 300, 301)).flatMapIndexed { index, (timerId, day) ->
            val startMs = START_MS + day * DAY_MS + 1_000L
            val start = event(2L + 2 * index, startMs) {
                put("type", "timer.start"); put("timerId", timerId); put("phase", "focus")
                put("plannedDurationMs", FOCUS_MS); put("taskId", taskId)
            }
            val finish = event(3L + 2 * index, startMs + FOCUS_MS) {
                put("type", "timer.finish"); put("timerId", timerId)
            }
            listOf(start, finish)
        }
    }

    private fun call(operation: String, input: JsonObject): JsonObject =
        core.dispatch(operation, input.toString()).jsonObject
}
