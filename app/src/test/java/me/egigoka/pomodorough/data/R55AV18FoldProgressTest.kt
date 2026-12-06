package me.egigoka.pomodorough.data

import android.app.Application
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.crash.CrashReportingRuntime
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV18 rework: signed-out folding keeps making progress.
 *
 * Core folds only up to a boundary it accepts. A session with a task rename leaves the oldest
 * rows without one, so a fixed oldest window folded nothing forever and every tap replayed a
 * growing queue. These tests pin the fix: retained rows stay bounded after such a session and
 * after an existing backlog, and a process that dies between a fold and its save, or a save
 * that fails, leaves a state that projects like the full replay and keeps folding.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV18FoldProgressTest {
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
    fun renamedSessionDoesNotStallFolding(): Unit = runBlocking {
        val live = workspace("renamed-session")
        val repository = live.startProcess()
        var step = repository.renamedSession(0, toggles = 40)
        repository.changes(step, step + 110)
        step += 110
        repository.drainProjectionCheckpointForTest()
        assertTrue("${live.dao.pendingCommandCount()} commands", live.dao.pendingCommandCount() > 100)

        val seen = live.retainedPerProjection { repository.change(step) }

        assertTrue("retained rows per projection: $seen", seen.isNotEmpty() && seen.max() <= RETAINED_BOUND)
        assertMatchesFullReplay(live, repository, "renamed-session-reference")
    }

    @Test
    fun existingBacklogFoldsBelowTheBound(): Unit = runBlocking {
        val live = workspace("backlog")
        val repository = live.startProcess()
        // Every fold fails while the backlog grows, so the queue reaches the next start the way
        // an upgraded install or a long Core refusal leaves it: long and without a checkpoint.
        live.checkpointFailure = IOException("fold blocked")
        var step = 0
        repeat(BACKLOG_SESSIONS) {
            step = repository.renamedSession(step, toggles = 12)
            repository.changes(step, step + 20)
            step += 20
        }
        repository.drainProjectionCheckpointForTest()
        live.checkpointFailure = null
        val backlog = live.retainedPerProjection { repository.projectedViewNow() }.max()
        assertTrue("backlog of $backlog rows", backlog >= BACKLOG_ROWS)

        repository.change(step)
        repository.drainProjectionCheckpointForTest()
        val seen = live.retainedPerProjection { repository.change(step + 1) }

        assertTrue("retained rows per projection: $seen", seen.isNotEmpty() && seen.max() <= RETAINED_BOUND)
        assertMatchesFullReplay(live, repository, "backlog-reference")
    }

    @Test
    fun processKilledBetweenFoldAndSaveRestartsWithTheFullReplayAndKeepsFolding(): Unit = runBlocking {
        val live = workspace("killed")
        val repository = live.startProcess()
        repository.changes(0, 60)
        repository.drainProjectionCheckpointForTest()
        val saved = checkNotNull(live.dao.projectionCheckpoint())
        // Core answers with a fold, then the process dies before the folder stores it.
        live.afterCheckpoint = { answer ->
            if (answer.foldedCommandCount() > 0) {
                live.afterCheckpoint = null
                live.copyFilesAsCrashed("killed-after-fold")
            }
        }
        repository.changes(60, 90)
        repository.drainProjectionCheckpointForTest()
        assertTrue("the crash point was reached", live.afterCheckpoint == null)
        assertNotEquals("the live process saved that fold", saved, live.dao.projectionCheckpoint())
        live.close()

        val restarted = workspace("killed-after-fold", seedState = false)
        assertEquals("the dead process left the last saved row", saved, restarted.dao.projectionCheckpoint())
        val (reopened, continued) = assertMatchesFullReplay(restarted, restarted.startProcess(), "killed-reference")

        continued.changes(90, 130)
        continued.drainProjectionCheckpointForTest()
        assertNotEquals("folding continued after the restart", saved, reopened.dao.projectionCheckpoint())
        val seen = reopened.retainedPerProjection { continued.change(130) }
        assertTrue("retained rows per projection: $seen", seen.isNotEmpty() && seen.max() <= RETAINED_BOUND)
        assertMatchesFullReplay(reopened, continued, "killed-continued-reference")
    }

    @Test
    fun failedSaveIsReportedKeepsTheStoredRowAndAFoldLaterSaves(): Unit = runBlocking {
        val live = workspace("save-fails")
        val repository = live.startProcess()
        repository.changes(0, 60)
        repository.drainProjectionCheckpointForTest()
        val saved = checkNotNull(live.dao.projectionCheckpoint())
        val db = live.database.openHelper.writableDatabase
        for (event in listOf("INSERT", "UPDATE")) {
            db.execSQL(
                "CREATE TRIGGER refuse_checkpoint_$event BEFORE $event ON projection_checkpoint " +
                    "BEGIN SELECT RAISE(ABORT, 'checkpoint save refused'); END",
            )
        }

        repository.changes(60, 90)
        repository.drainProjectionCheckpointForTest()

        assertTrue("$reported", reported.any { report -> report.causes().any { "checkpoint save refused" in "${it.message}" } })
        assertEquals(saved, live.dao.projectionCheckpoint())
        assertEquals(
            "a failed save keeps the projection",
            repository.state.value.projectedView(),
            repository.projectedViewNow(),
        )
        listOf("INSERT", "UPDATE").forEach { db.execSQL("DROP TRIGGER refuse_checkpoint_$it") }
        repository.changes(90, 100)
        repository.drainProjectionCheckpointForTest()
        assertNotEquals("a later fold saves", saved, live.dao.projectionCheckpoint())
        assertMatchesFullReplay(live, repository, "save-fails-reference")
    }

    // Restarts the workspace with and without its checkpoint row; both must show the live state.
    // Returns the restarted workspace that kept its row, and its process.
    private suspend fun assertMatchesFullReplay(
        live: CheckpointWorkspace,
        repository: TimerRepository,
        referenceName: String,
    ): Pair<CheckpointWorkspace, TimerRepository> {
        val expected = repository.state.value.projectedView()
        val reference = live.closeAndCopy(referenceName, dropCheckpoint = true).also(workspaces::add)
        val reopened = workspace(live.name, seedState = false)
        val process = reopened.startProcess()
        assertEquals("full replay", expected, reference.startProcess().state.value.projectedView())
        assertEquals("checkpoint replay", expected, process.state.value.projectedView())
        assertNotNull(reopened.dao.localState())
        return reopened to process
    }

    private companion object {
        // The fold threshold plus the rows of one unfinished session and one change.
        const val RETAINED_BOUND = 24
        const val BACKLOG_SESSIONS = 12
        const val BACKLOG_ROWS = 339
    }
}

internal fun Throwable.causes(): Sequence<Throwable> = generateSequence(this) { it.cause }

/** Commands that a `projection.checkpoint.v1` answer folded. */
internal fun JsonElement.foldedCommandCount(): Int =
    ((this as? JsonObject)?.get("folded") as? JsonObject)?.get("commands")?.jsonArray?.size ?: 0

/** Retained rows of every Core projection that [action] runs. */
internal suspend fun CheckpointWorkspace.retainedPerProjection(action: suspend () -> Unit): List<Int> {
    projectedItemCounts.clear()
    action()
    return projectedItemCounts.toList()
}

/** Projects the current queue again, as the next read would, and returns what it shows. */
internal suspend fun TimerRepository.projectedViewNow(): ProjectedView {
    reloadWorkspace()
    return state.value.projectedView()
}

/**
 * A task, a focus session with that task renamed while it runs, many pauses and a clear.
 * Core accepts no boundary inside this session, because a folded rename must come before the
 * session start. A second task stays listed for [change] to select. Returns the next step.
 */
internal suspend fun TimerRepository.renamedSession(step: Int, toggles: Int): Int {
    if (state.value.timer != null) cancelAndClearTimer()
    addTask("Keep $step")
    addTask("Write $step")
    toggleTimer()
    val task = state.value.tasks.first { it.title == "Write $step" }
    renameTask(task.id, "Write more $step")
    repeat(toggles) { toggleTimer() }
    cancelAndClearTimer()
    return step + 3 + toggles
}

/** One local change: a timer command, a task or a selection, as the Desktop rework drives it. */
internal suspend fun TimerRepository.change(step: Int) {
    when {
        step % 10 == 4 -> addTask("Task $step")
        step % 10 == 8 -> state.value.tasks.lastOrNull()?.let { selectTask(it.id) }
        state.value.timer?.status == TimerStatus.Running && step % 3 == 0 -> cancelTimer()
        else -> toggleTimer()
    }
}

internal suspend fun TimerRepository.changes(start: Int, stop: Int) {
    for (step in start until stop) change(step)
}
