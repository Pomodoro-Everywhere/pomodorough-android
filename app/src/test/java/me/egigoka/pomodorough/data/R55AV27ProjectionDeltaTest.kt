package me.egigoka.pomodorough.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.egigoka.pomodorough.core.SharedCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV27: proves exact parity between delta projection/checkpoint calls
 * (`projection.applyDelta.v1`, `projection.checkpointDelta.v1`) and full
 * calls (`projection.apply.v2`, `projection.checkpoint.v1`), verifies rename
 * fallback and legacy `history.id != timerId` collisions, and checks bounded
 * per-tap Core latency with 150 history items.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV27ProjectionDeltaTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val core by lazy { SharedCore.fromAssets(context.assets) }

    @Test
    fun applyDeltaMatchesApplyFullAcross150HistoryItemsAndStaysFast() {
        val operations = mutableListOf<String>()
        val dispatcher = CoreProjectionDispatcher { op, input ->
            operations += op
            core.dispatch(op, input)
        }
        val base = CoreProjectionBase(history = sampleHistory(150))
        val pending = CoreProjectionPending(
            commands = listOf(
                cmd("c1", 1, "t-live", CommandType.Start, 1_785_000_000_000L, "2026-07-25T10:00:00Z"),
                cmd("c2", 2, "t-live", CommandType.Finish, 1_785_000_600_000L, "2026-07-25T10:10:00Z"),
                cmd("c3", 3, "t-live", CommandType.Clear, 1_785_000_601_000L, "2026-07-25T10:10:01Z"),
                cmd("c4", 4, "t-next", CommandType.Start, 1_785_000_602_000L, "2026-07-25T10:10:02Z"),
            ),
        )
        val now = Instant.parse("2026-07-25T10:11:00Z")

        val full = dispatcher.applyFull(base, pending, now)
        val startNs = System.nanoTime()
        val delta = dispatcher.apply(base, pending, now)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertEquals(full, delta)
        assertEquals(151, delta.history.size)
        assertEquals("t-next", delta.canonicalTimer?.id)
        assertEquals(CoreProjectionDispatcher.ProjectionDeltaOperation, operations.last())
        println("R55-AV27 applyDelta 150-history elapsedMs=$elapsedMs")
        assertTrue("expected delta apply < 300ms, got ${elapsedMs}ms", elapsedMs < 300L)
    }

    @Test
    fun checkpointDeltaMatchesCheckpointFullAcross150HistoryItems() {
        val operations = mutableListOf<String>()
        val dispatcher = CoreProjectionDispatcher { op, input ->
            operations += op
            core.dispatch(op, input)
        }
        val base = CoreProjectionBase(history = sampleHistory(150))
        val pending = CoreProjectionPending(
            commands = listOf(
                cmd("c1", 1, "t-1", CommandType.Start, 1_785_000_000_000L, "2026-07-25T10:00:00Z"),
                cmd("c2", 2, "t-1", CommandType.Finish, 1_785_000_600_000L, "2026-07-25T10:10:00Z"),
                cmd("c3", 3, "t-1", CommandType.Clear, 1_785_000_601_000L, "2026-07-25T10:10:01Z"),
                cmd("c4", 4, "t-2", CommandType.Start, 1_785_000_602_000L, "2026-07-25T10:10:02Z"),
            ),
        )
        val now = Instant.parse("2026-07-25T10:11:00Z")

        val full = dispatcher.checkpointFull(base, pending, now)
        val delta = dispatcher.checkpoint(base, pending, now)

        assertEquals(full, delta)
        assertEquals(151, delta.checkpoint.history.size)
        assertEquals(4, delta.folded.commands.size)
        assertEquals(CoreProjectionDispatcher.CheckpointDeltaOperation, operations.last())
    }

    @Test
    fun applyDeltaRejectsLegacyHistoryIdMismatchCollisionIdentically() {
        val dispatcher = CoreProjectionDispatcher { op, input -> core.dispatch(op, input) }
        val legacy = HistoryItem(
            id = "legacy-collision-id",
            timerId = "legacy-original-timer",
            commandId = "cmd-legacy",
            phase = TimerPhase.Focus,
            status = TimerStatus.Completed,
            plannedDurationMs = 1_500_000L,
            completedAt = "2026-07-20T09:00:00Z",
            endedAt = "2026-07-20T09:00:00Z",
            elapsedMs = 1_500_000L,
        )
        val base = CoreProjectionBase(history = sampleHistory(40) + legacy)
        val pending = CoreProjectionPending(
            commands = listOf(
                cmd("c1", 1, "legacy-collision-id", CommandType.Start, 1_785_000_000_000L, "2026-07-25T10:00:00Z"),
            ),
        )
        val now = Instant.parse("2026-07-25T10:01:00Z")

        val full = dispatcher.applyFull(base, pending, now)
        val delta = dispatcher.apply(base, pending, now)

        assertEquals(full, delta)
        assertEquals("rejected", delta.timerOutcomes.getValue("c1").outcome)
    }

    @Test
    fun pendingTaskRenameFallsBackToFullApplyAndCheckpoint() {
        val operations = mutableListOf<String>()
        val dispatcher = CoreProjectionDispatcher { op, input ->
            operations += op
            core.dispatch(op, input)
        }
        val taskA = taskIdentity("Alpha")
        val taskB = taskIdentity("Beta")
        val base = CoreProjectionBase(
            history = sampleHistory(20).map { it.copy(taskId = taskA.id) },
            tasks = listOf(taskA),
        )
        val pending = CoreProjectionPending(
            taskOperations = listOf(
                DeviceOperation(
                    "dev-1",
                    TaskOperation(
                        id = "op-ren-1",
                        taskId = taskA.id,
                        type = TaskOperationType.Rename,
                        title = taskB.title,
                        occurredAt = "2026-07-25T10:00:00Z",
                        hlcWallMs = 1_785_000_000_000L,
                        hlcCounter = 0,
                    ),
                ),
            ),
        )
        val now = Instant.parse("2026-07-25T10:01:00Z")

        val applied = dispatcher.apply(base, pending, now)
        val expectedApply = dispatcher.applyFull(base, pending, now)
        assertEquals(expectedApply, applied)
        assertEquals(CoreProjectionDispatcher.ProjectionOperation, operations[0])

        val checkpointed = dispatcher.checkpoint(base, pending, now)
        val expectedCheckpoint = dispatcher.checkpointFull(base, pending, now)
        assertEquals(expectedCheckpoint, checkpointed)
        assertEquals(CoreProjectionDispatcher.CheckpointOperation, operations[2])
    }

    @Test
    fun legacyNullElapsedHistoryRowRoutesThroughRelevantHistoryIdentically() {
        val dispatcher = CoreProjectionDispatcher { op, input -> core.dispatch(op, input) }
        val legacyRow = HistoryItem(
            id = "hist-legacy",
            timerId = "hist-legacy",
            commandId = "cmd-legacy",
            phase = TimerPhase.Focus,
            status = TimerStatus.Completed,
            plannedDurationMs = 1_500_000L,
            completedAt = "2026-07-10T09:00:00Z",
            endedAt = "2026-07-10T09:00:00Z",
            elapsedMs = null,
        )
        val base = CoreProjectionBase(history = sampleHistory(25) + legacyRow)
        val pending = CoreProjectionPending(
            commands = listOf(
                cmd("c1", 1, "t-new", CommandType.Start, 1_785_000_000_000L, "2026-07-25T10:00:00Z"),
            ),
        )
        val now = Instant.parse("2026-07-25T10:01:00Z")

        assertEquals(dispatcher.applyFull(base, pending, now), dispatcher.apply(base, pending, now))
    }

    private fun taskIdentity(title: String): FocusTask {
        val obj = core.dispatch("task.identity.v1", """{"title":"$title"}""").jsonObject
        return FocusTask(obj.getValue("id").jsonPrimitive.content, obj.getValue("title").jsonPrimitive.content)
    }

    private fun sampleHistory(count: Int): List<HistoryItem> = (0 until count).map { i ->
        val minute = i % 60
        val hour = (i / 60) % 24
        val day = 1 + (i / 1440)
        val ended = "2026-07-%02dT%02d:%02d:00Z".format(day, hour, minute)
        HistoryItem(
            id = "hist-%04d".format(i),
            timerId = "hist-%04d".format(i),
            commandId = "cmd-fin-%04d".format(i),
            phase = TimerPhase.Focus,
            status = TimerStatus.Completed,
            plannedDurationMs = 1_500_000L,
            completedAt = ended,
            endedAt = ended,
            elapsedMs = 1_500_000L,
        )
    }

    private fun cmd(
        id: String,
        seq: Long,
        timerId: String,
        type: String,
        wallMs: Long,
        at: String,
    ) = DeviceOperation(
        "dev-1",
        TimerCommand(
            id = id,
            deviceSequence = seq,
            timerId = timerId,
            type = type,
            phase = TimerPhase.Focus,
            plannedDurationMs = 1_500_000L,
            occurredAt = at,
            hlcWallMs = wallMs,
            hlcCounter = 0,
            observedElapsedMs = 0,
        ),
    )
}
