package me.egigoka.pomodorough.data

import android.app.Application
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import me.egigoka.pomodorough.core.SharedCoreException
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.crash.CrashReportingRuntime
import me.egigoka.pomodorough.data.local.LocalWorkspaceCoordinator
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV18 rework: how one drain sizes, repeats and stops its Core calls, and how a stored
 * row that does not decode or that Core rejects falls back to the full replay.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV18FoldControlTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val workspaces = mutableListOf<CheckpointWorkspace>()
    private val reported = CopyOnWriteArrayList<Throwable>()
    private val previousDelegate = CrashReporter.delegate
    private val previousEnabled = CrashReportingRuntime.reportingEnabled

    @Before
    fun captureReports() {
        CrashReporter.delegate = { reported += it }
        CrashReportingRuntime.reportingEnabled = true
    }

    @After
    fun tearDown() {
        workspaces.forEach { runCatching { it.close() } }
        CrashReporter.delegate = previousDelegate
        CrashReportingRuntime.reportingEnabled = previousEnabled
    }

    private fun workspace(name: String, seedState: Boolean = true) =
        CheckpointWorkspace(name, seedState = seedState).also(workspaces::add)

    @Test
    fun emptyFoldsGrowTheWindowToTheWholeQueueThenBackOff() = runBlocking {
        val (restarted, process) = unfoldedQueue("growth", toggles = 70, answer = ::noFold)
        val retained = restarted.projectedItemCounts.last()

        process.drainProjectionCheckpointForTest()

        assertEquals(windows(retained), restarted.foldCallSizes.toList())
        val due = retained + ProjectionCheckpointFolder.FoldThreshold
        var current = retained
        while (current < due) {
            restarted.foldCallSizes.clear()
            current = restarted.retainedPerProjection {
                process.toggleTimer()
                process.drainProjectionCheckpointForTest()
            }.last()
            val expected = if (current < due) emptyList() else windows(current)
            assertEquals("calls at $current retained rows", expected, restarted.foldCallSizes.toList())
        }
    }

    @Test
    fun oneDrainMakesAtMostFoldsPerDrainCoreCallsAndTheNextDrainContinues() = runBlocking {
        // Each answer folds only the oldest command, so every call succeeds and asks for more.
        // The first call waits until the test sees it, so the start's drain is the one running
        // and the test's drain queues behind it.
        val startDrainCalled = CountDownLatch(1)
        val release = CountDownLatch(1)
        val answer = { request: JsonObject, core: JsonElement ->
            startDrainCalled.countDown()
            check(release.await(30, TimeUnit.SECONDS)) { "the test never released the first fold" }
            foldOldestCommand(request, core)
        }
        val (restarted, process) = unfoldedQueue("bound", toggles = 150, answer = answer)
        assertTrue("the start drained", startDrainCalled.await(30, TimeUnit.SECONDS))
        release.countDown()

        process.drainProjectionCheckpointForTest()

        // The start's drain stops at the bound and the next drain continues; an unbounded
        // drain would fold until FoldThreshold rows remain and leave the next one nothing.
        assertEquals(2 * ProjectionCheckpointFolder.FoldsPerDrain, restarted.foldCallSizes.size)
        assertNotNull(restarted.dao.projectionCheckpoint())
    }

    @Test
    fun aFoldStartsTheNextCallFromTheFirstWindowAgain() = runBlocking {
        // Folds the oldest command only when the window has grown past the first size.
        val answer = { request: JsonObject, core: JsonElement ->
            if (retainedRows(request) > ProjectionCheckpointFolder.FoldChunk) foldOldestCommand(request, core)
            else noFold(request, core)
        }
        val (restarted, process) = unfoldedQueue("reset", toggles = 150, answer = answer)

        process.drainProjectionCheckpointForTest()

        // After the fold the call carries the rows Core kept and no more, because the window
        // is back at its first size; a grown window would add new rows to every call.
        val first = ProjectionCheckpointFolder.FoldChunk
        assertEquals(listOf(first, 2 * first, 2 * first - 1, 2 * first - 2), restarted.foldCallSizes.take(4))
    }

    @Test
    fun malformedStoredRowIsReportedOnceAndTheFullQueueReplays() = runBlocking {
        val cases = mapOf<String, (JsonObject) -> String>(
            "empty" to { "{}" },
            "unknown field" to { JsonObject(it + ("legacy" to JsonPrimitive(1))).toString() },
            "missing field" to { JsonObject(it - "history").toString() },
        )
        for ((case, malformed) in cases) {
            reported.clear()
            assertStaleRowFallsBack(case, malformed) { cause -> cause.message?.contains("decode") == true }
        }
    }

    @Test
    fun storedBaseThatCoreRejectsIsReportedOnceAndTheFullQueueReplays() = runBlocking {
        // A duplicated task is a base Core never produced; the projection from it fails.
        assertStaleRowFallsBack("rejected", ::duplicateFirstTask) { cause ->
            cause.message?.contains("rejected") == true &&
                (cause.cause is SharedCoreException || cause.cause is CoreProjectionException)
        }
    }

    @Test
    fun coreFailureOfAFoldFromTheStoredCheckpointDiscardsIt() = runBlocking {
        val live = workspace("fold-failure")
        val repository = live.startProcess()
        repository.changes(0, 60)
        repository.drainProjectionCheckpointForTest()
        assertNotNull(live.dao.projectionCheckpoint())

        live.checkpointFailure = IOException("fold refused")
        repository.changes(60, 100)
        repository.drainProjectionCheckpointForTest()

        assertTrue("$reported", reported.any { it.message == "fold refused" })
        assertNull("the refused fold dropped the stored row", live.dao.projectionCheckpoint())
        assertEquals(repository.state.value.projectedView(), repository.projectedViewNow())
        live.checkpointFailure = null
        repository.changes(100, 130)
        repository.drainProjectionCheckpointForTest()
        assertNotNull("a later fold stores a new row", live.dao.projectionCheckpoint())
        assertMatchesFullReplay(live, repository, "fold-failure-reference")
    }

    @Test
    fun twoInFlightProjectionsRejectingTheSameCheckpointReportOnce() {
        val live = workspace("two-rejections")
        val source = CoreProjectionBase(tasks = listOf(FocusTask("task-1", "Write")), selectedTaskId = "task-1")
        val checkpointBase = source.copy(tasks = listOf(FocusTask("task-1", "Renamed")))
        val folded = DeviceOperation(
            "device-1",
            TimerCommand("c-1", 10, "timer-a", "start", "focus", 1_500_000, "2026-11-21T10:00:10Z", 10, 0, 0),
        )
        val later = DeviceOperation(
            "device-1",
            TimerCommand("c-2", 20, "timer-b", "start", "focus", 1_500_000, "2026-11-21T10:00:20Z", 20, 0, 0),
        )
        val checkpoint = ProjectionCheckpoint(source, checkpointBase, CoreProjectionPending(listOf(folded)), CoreProjectionPending())
        val pending = CoreProjectionPending(commands = listOf(folded, later))
        val folder = ProjectionCheckpointFolder(live.dao, { error("unused") }, LocalWorkspaceCoordinator())
        folder.install(ProjectionCheckpointRecord.encode(checkpoint), pending)
        val first = checkNotNull(folder.activeProjection())
        val second = checkNotNull(folder.activeProjection())
        val apply = { base: CoreProjectionBase, _: CoreProjectionPending ->
            if (base == checkpointBase) throw SharedCoreException.Operation("projection.apply.v2", "invalid base")
            CoreProjectionResult(
                base.canonicalTimer, base.history, base.tasks, base.durationsMs, base.autoStartBreaks,
                base.selectedTaskId, emptyMap(), CoreWinningOperationIds(emptyMap(), emptyMap(), null, null),
            )
        }

        first.project(source, pending, apply = apply)
        second.project(source, pending, apply = apply)

        assertEquals("$reported", 1, reported.filterIsInstance<StaleProjectionCheckpoint>().size)
        assertNull(folder.activeProjection())
    }

    /**
     * Folds a queue, replaces the stored checkpoint base with [rewrite]'s output and restarts.
     * The restart must report exactly one stale row whose cause [isCause] accepts, show the
     * same state as before, keep every pending row and replace the row on the next fold.
     */
    private suspend fun assertStaleRowFallsBack(
        case: String,
        rewrite: (JsonObject) -> String,
        isCause: (Throwable) -> Boolean,
    ) {
        val live = workspace("stale-$case")
        val repository = live.startProcess()
        repository.changes(0, 60)
        repository.drainProjectionCheckpointForTest()
        val expected = repository.state.value.projectedView()
        val pendingCommands = live.dao.pendingCommandCount()
        val row = checkNotNull(live.dao.projectionCheckpoint())
        val broken = row.copy(checkpointBaseJson = rewrite(Json.parseToJsonElement(row.checkpointBaseJson).jsonObject))
        val stale = live.closeAndCopy("stale-$case-restart", dropCheckpoint = false).also(workspaces::add)
        stale.dao.upsertProjectionCheckpoint(broken)

        val process = stale.startProcess()
        process.projectedViewNow()

        assertEquals(case, expected, process.state.value.projectedView())
        val stales = reported.filterIsInstance<StaleProjectionCheckpoint>()
        assertEquals("$case: $reported", 1, stales.size)
        assertTrue("$case: ${stales.single()}", isCause(stales.single()))
        assertEquals(case, pendingCommands, stale.dao.pendingCommandCount())
        process.changes(60, 80)
        process.drainProjectionCheckpointForTest()
        assertNotEquals(case, broken, stale.dao.projectionCheckpoint())
        assertEquals("$case: $reported", 1, reported.filterIsInstance<StaleProjectionCheckpoint>().size)
        assertMatchesFullReplay(stale, process, "stale-$case-reference")
    }

    // A queue of [toggles] timer commands that never folded, opened by a fresh process whose
    // checkpoint calls [answer] sees first; the start's drain already uses it.
    private suspend fun unfoldedQueue(
        name: String,
        toggles: Int,
        answer: (JsonObject, JsonElement) -> JsonElement,
    ): Pair<CheckpointWorkspace, TimerRepository> {
        val live = workspace(name)
        val repository = live.startProcess()
        live.checkpointFailure = IOException("fold blocked")
        repeat(toggles) { repository.toggleTimer() }
        repository.drainProjectionCheckpointForTest()
        assertNull(live.dao.projectionCheckpoint())
        val restarted = live.closeAndCopy("$name-restart", dropCheckpoint = false).also(workspaces::add)
        restarted.checkpointAnswer = answer
        return restarted to restarted.startProcess()
    }

    private suspend fun assertMatchesFullReplay(
        live: CheckpointWorkspace,
        repository: TimerRepository,
        referenceName: String,
    ) {
        val expected = repository.state.value.projectedView()
        val reference = live.closeAndCopy(referenceName, dropCheckpoint = true).also(workspaces::add)
        val reopened = workspace(live.name, seedState = false)
        assertEquals("full replay", expected, reference.startProcess().state.value.projectedView())
        assertEquals("checkpoint replay", expected, reopened.startProcess().state.value.projectedView())
    }

    private companion object {
        // The window sizes one drain passes to Core when every call folds nothing.
        fun windows(retained: Int): List<Int> =
            generateSequence(ProjectionCheckpointFolder.FoldChunk) { it * 2 }.takeWhile { it < retained }.toList() +
                retained

        fun noFold(request: JsonObject, @Suppress("UNUSED_PARAMETER") answer: JsonElement): JsonElement =
            checkpointAnswer(request.getValue("base"), commands = emptyList())

        fun foldOldestCommand(request: JsonObject, @Suppress("UNUSED_PARAMETER") answer: JsonElement): JsonElement {
            val oldest = request.getValue("pending").jsonObject.getValue("commands").jsonArray.first().jsonObject
            // Keep the command's timer canonical so later commands on the same timer still pass P2.
            val timer = JsonObject(
                mapOf(
                    "id" to oldest.getValue("timerId"),
                    "phase" to oldest.getValue("phase"),
                    "status" to JsonPrimitive("paused"),
                    "plannedDurationMs" to oldest.getValue("plannedDurationMs"),
                    "elapsedAtAnchorMs" to JsonPrimitive(0),
                    "anchorAt" to oldest.getValue("occurredAt"),
                ),
            )
            val base = JsonObject(request.getValue("base").jsonObject + ("canonicalTimer" to timer))
            return checkpointAnswer(base, commands = listOf(oldest.getValue("id")))
        }

        fun retainedRows(request: JsonObject): Int {
            val pending = request.getValue("pending").jsonObject
            return CheckpointWorkspace.RetainedQueues.sumOf { pending.getValue(it).jsonArray.size }
        }

        // An answer that carries [base] and names only [commands] as folded.
        fun checkpointAnswer(base: JsonElement, commands: List<JsonElement>): JsonObject {
            val folded = JsonObject(
                mapOf(
                    "commands" to JsonArray(commands),
                    "taskOperations" to JsonArray(emptyList()),
                    "durationOperations" to JsonArray(emptyList()),
                    "autoStartOperations" to JsonArray(emptyList()),
                    "selectedTaskOperations" to JsonArray(emptyList()),
                ),
            )
            val baseObj = base.jsonObject
            if ("relevantHistory" in baseObj) {
                return JsonObject(
                    mapOf(
                        "checkpoint" to JsonObject(baseObj - "relevantHistory"),
                        "historyDelta" to baseObj.getValue("relevantHistory"),
                        "folded" to folded,
                    ),
                )
            }
            return JsonObject(mapOf("checkpoint" to base, "folded" to folded))
        }

        fun duplicateFirstTask(base: JsonObject): String {
            val tasks = base.getValue("tasks").jsonArray
            check(tasks.isNotEmpty()) { "the folded base has no task to duplicate" }
            return JsonObject(base + ("tasks" to JsonArray(tasks + tasks.first()))).toString()
        }
    }
}
