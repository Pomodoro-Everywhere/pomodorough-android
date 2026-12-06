package me.egigoka.pomodorough.data

import android.app.Application
import io.sentry.SentryEvent
import io.sentry.protocol.SentryException
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.SerializationException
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
import me.egigoka.pomodorough.crash.SentryScrubber
import me.egigoka.pomodorough.data.local.LocalWorkspaceCoordinator
import me.egigoka.pomodorough.data.local.ProjectionCheckpointEntity
import me.egigoka.pomodorough.data.local.TimerWorkspaceDao
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV18 r2: privacy guarantees for checkpoint crash reports through [SentryScrubber],
 * plus deterministic guards for uncovering folds, mid-save rejections and stale-row cleanup.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV18CheckpointSafetyTest {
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
    fun malformedStoredTaskDoesNotLeakUserTitleThroughSentryScrubber(): Unit = runBlocking {
        val live = workspace("privacy-decode")
        val repository = live.startProcess()
        assertTrue(repository.addTask(SECRET_TITLE))
        repository.changes(0, 60)
        repository.drainProjectionCheckpointForTest()
        val expected = repository.state.value.projectedView()
        val pendingCount = live.dao.pendingCommandCount()
        val row = checkNotNull(live.dao.projectionCheckpoint())
        val broken = row.copy(checkpointBaseJson = addUnknownFieldToSecretTask(row.checkpointBaseJson))
        val stale = live.closeAndCopy("privacy-decode-restart", dropCheckpoint = false).also(workspaces::add)
        stale.dao.upsertProjectionCheckpoint(broken)

        val restarted = stale.startProcess()
        restarted.projectedViewNow()

        assertEquals(expected, restarted.state.value.projectedView())
        assertEquals(pendingCount, stale.dao.pendingCommandCount())
        val staleReport = reported.filterIsInstance<StaleProjectionCheckpoint>().single()
        assertNull("decode report must not chain raw exception", staleReport.cause)
        assertNoSecretInScrubbedReport(staleReport)
    }

    @Test
    fun serializationCauseIsStrippedOnProjectionRejectionAndFoldFailure(): Unit = runBlocking {
        val live = workspace("privacy-core-json")
        val jsonError = runCatching {
            strictJson.decodeFromString(
                FocusTask.serializer(),
                """{"id":"task-1","title":"$SECRET_TITLE","extra":1}""",
            )
        }.exceptionOrNull() as SerializationException
        assertTrue("fixture reproduces raw JSON excerpt", jsonError.message.orEmpty().contains(SECRET_TITLE))

        val (folder, source, checkpointBase, pending) = installedFolder(live.dao) { _, _ ->
            JsonObject(
                mapOf(
                    "checkpoint" to JsonObject(
                        mapOf(
                            "tasks" to JsonArray(
                                listOf(
                                    JsonObject(
                                        mapOf(
                                            "id" to JsonPrimitive("task-1"),
                                            "title" to JsonPrimitive(SECRET_TITLE),
                                            "extraField" to JsonPrimitive(1),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            )
        }
        val projection = checkNotNull(folder.activeProjection())
        projection.project(source, pending) { base, _ ->
            if (base == checkpointBase) {
                throw CoreProjectionException.InvalidOutput("Could not decode Shared Core projection", jsonError)
            }
            emptyResult(base)
        }

        val foldCommands = (1..12).map { index -> command("fold-$index", 100L + index, "timer-fold-$index") }
        folder.drain { CheckpointFoldRequest(source, CoreProjectionPending(commands = foldCommands), NOW) }

        assertEquals("expected one rejection report and one fold report: $reported", 2, reported.size)
        reported.forEach(::assertNoSecretInScrubbedReport)
    }

    @Test
    fun uncoveringFoldResultIsNotPersistedAndGrowsWindow(): Unit = runBlocking {
        val live = workspace("uncovering")
        val repository = live.startProcess()
        live.checkpointFailure = IOException("fold blocked")
        repeat(40) { repository.toggleTimer() }
        repository.drainProjectionCheckpointForTest()
        assertNull(live.dao.projectionCheckpoint())
        val restarted = live.closeAndCopy("uncovering-restart", dropCheckpoint = false).also(workspaces::add)
        // Call 1 (32 rows) folds the oldest command with canonicalTimer=null, violating P2 for the
        // remaining 8 commands on the same timer; commit must reject it and grow the window.
        restarted.checkpointAnswer = { request, _ ->
            val commands = request.getValue("pending").jsonObject.getValue("commands").jsonArray
            val foldedIds = if (commands.size == ProjectionCheckpointFolder.FoldChunk) {
                listOf(commands.first().jsonObject.getValue("id"))
            } else {
                emptyList()
            }
            checkpointAnswer(request.getValue("base"), foldedIds)
        }
        val process = restarted.startProcess()

        process.drainProjectionCheckpointForTest()

        assertNull("uncovering candidate must not be stored", restarted.dao.projectionCheckpoint())
        assertEquals(listOf(ProjectionCheckpointFolder.FoldChunk, 40), restarted.foldCallSizes.toList())
    }

    @Test
    fun rejectionDuringSavePreventsActivatingStaleCandidate(): Unit = runBlocking {
        val live = workspace("race-during-save")
        var onUpsert: (() -> Unit)? = null
        val interceptingDao = interceptUpsert(live.dao) { onUpsert?.invoke() }
        val (folder, source, checkpointBase, initialPending) = installedFolder(interceptingDao) { _, input ->
            val request = Json.parseToJsonElement(input).jsonObject
            val oldest = request.getValue("pending").jsonObject.getValue("commands").jsonArray.first().jsonObject
            checkpointAnswer(request.getValue("base"), listOf(oldest.getValue("id")))
        }
        val priorProjection = checkNotNull(folder.activeProjection())
        val laterCommands = (1..10).map { index -> command("later-$index", 100L + index, "timer-later-$index") }
        val fullPending = CoreProjectionPending(commands = initialPending.commands + laterCommands)
        onUpsert = {
            onUpsert = null
            priorProjection.project(source, initialPending) { base, _ ->
                if (base == checkpointBase) throw SharedCoreException.Operation("projection.apply.v2", "invalid base")
                emptyResult(base)
            }
        }

        folder.drain { CheckpointFoldRequest(source, fullPending, NOW) }

        assertNull("candidate built from rejected checkpoint must not activate", folder.activeProjection())
        assertEquals(1, reported.filterIsInstance<StaleProjectionCheckpoint>().size)
    }

    @Test
    fun staleRowIsDiscardedEvenWhenRetainedRowsStayBelowThreshold(): Unit = runBlocking {
        val live = workspace("stale-below-threshold")
        val repository = live.startProcess()
        repeat(2) { repository.toggleTimer() }
        val restarted = live.closeAndCopy("stale-below-threshold-restart", dropCheckpoint = false).also(workspaces::add)
        restarted.dao.upsertProjectionCheckpoint(
            ProjectionCheckpointEntity(
                sourceBaseJson = "{}",
                checkpointBaseJson = "{}",
                itemIdsJson = """{"folded":{"commands":[],"taskOperations":[],"autoStartOperations":[],"selectedTaskOperations":[]},"kept":{"commands":[],"taskOperations":[],"autoStartOperations":[],"selectedTaskOperations":[]}}""",
                itemsSha256 = ProjectionCheckpointRecord.encode(
                    ProjectionCheckpoint(CoreProjectionBase(), CoreProjectionBase(), CoreProjectionPending(), CoreProjectionPending()),
                ).itemsSha256,
            ),
        )

        val process = restarted.startProcess()
        process.drainProjectionCheckpointForTest()

        assertNull("stale row must be discarded even below FoldThreshold", restarted.dao.projectionCheckpoint())
        assertEquals(1, reported.filterIsInstance<StaleProjectionCheckpoint>().size)
    }

    private fun installedFolder(
        dao: TimerWorkspaceDao,
        dispatch: (String, String) -> JsonElement,
    ): InstalledFixture {
        val source = CoreProjectionBase(tasks = listOf(FocusTask("task-1", SECRET_TITLE)), selectedTaskId = "task-1")
        val checkpointBase = source.copy(tasks = listOf(FocusTask("task-1", "Renamed")))
        val folded = command("c-1", 10, "timer-a")
        val later = command("c-2", 20, "timer-b")
        val checkpoint = ProjectionCheckpoint(source, checkpointBase, CoreProjectionPending(listOf(folded)), CoreProjectionPending())
        val pending = CoreProjectionPending(commands = listOf(folded, later))
        val folder = ProjectionCheckpointFolder(dao, { CoreProjectionDispatcher(dispatch) }, LocalWorkspaceCoordinator())
        folder.install(ProjectionCheckpointRecord.encode(checkpoint), pending)
        return InstalledFixture(folder, source, checkpointBase, pending)
    }

    private fun assertNoSecretInScrubbedReport(error: Throwable) {
        val chain = error.causes().toList()
        assertFalse("raw SerializationException must not remain in chain: $chain", chain.any { it is SerializationException })
        val event = SentryEvent().apply {
            exceptions = chain.map { cause ->
                SentryException().apply {
                    type = cause::class.java.simpleName
                    value = cause.message
                }
            }
        }
        SentryScrubber.scrubEvent(event)
        val rendered = event.exceptions.orEmpty().joinToString("\n") { "${it.type}: ${it.value.orEmpty()}" }
        assertFalse("task title leaked into scrubbed Sentry event:\n$rendered", rendered.contains(SECRET_TITLE))
        assertFalse("raw JSON input leaked into scrubbed Sentry event:\n$rendered", rendered.contains("JSON input"))
    }

    private data class InstalledFixture(
        val folder: ProjectionCheckpointFolder,
        val source: CoreProjectionBase,
        val checkpointBase: CoreProjectionBase,
        val pending: CoreProjectionPending,
    )

    private companion object {
        const val SECRET_TITLE = "Buy medical pills"
        val NOW: Instant = Instant.parse("2026-11-21T10:10:00Z")
        val strictJson = Json { ignoreUnknownKeys = false; explicitNulls = false }

        fun addUnknownFieldToSecretTask(baseJson: String): String {
            val base = Json.parseToJsonElement(baseJson).jsonObject
            val tasks = base.getValue("tasks").jsonArray
            var matched = false
            val mutated = tasks.map { element ->
                val obj = element.jsonObject
                if (obj["title"]?.toString()?.contains(SECRET_TITLE) == true) {
                    matched = true
                    JsonObject(obj + ("extraTaskField" to JsonPrimitive(1)))
                } else {
                    element
                }
            }
            check(matched) { "expected $SECRET_TITLE in folded base tasks" }
            return JsonObject(base + ("tasks" to JsonArray(mutated))).toString()
        }

        fun interceptUpsert(delegate: TimerWorkspaceDao, onUpsert: () -> Unit): TimerWorkspaceDao =
            Proxy.newProxyInstance(
                TimerWorkspaceDao::class.java.classLoader,
                arrayOf(TimerWorkspaceDao::class.java),
            ) { _, method, args ->
                if (method.name == "upsertProjectionCheckpoint") onUpsert()
                try {
                    method.invoke(delegate, *(args ?: emptyArray()))
                } catch (error: InvocationTargetException) {
                    throw error.targetException
                }
            } as TimerWorkspaceDao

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
                val historyDelta = baseObj.getValue("relevantHistory")
                return JsonObject(
                    mapOf(
                        "checkpoint" to JsonObject(baseObj - "relevantHistory"),
                        "historyDelta" to historyDelta,
                        "folded" to folded,
                    ),
                )
            }
            return JsonObject(mapOf("checkpoint" to base, "folded" to folded))
        }

        fun command(id: String, wall: Long, timerId: String) = DeviceOperation(
            "device-1",
            TimerCommand(
                id, wall, timerId, "start", "focus", 1_500_000,
                Instant.parse("2026-11-21T10:00:00Z").plusSeconds(wall).toString(), wall, 0, 0,
            ),
        )

        fun emptyResult(base: CoreProjectionBase) = CoreProjectionResult(
            base.canonicalTimer, base.history, base.tasks, base.durationsMs, base.autoStartBreaks,
            base.selectedTaskId, emptyMap(), CoreWinningOperationIds(emptyMap(), emptyMap(), null, null),
        )
    }
}
