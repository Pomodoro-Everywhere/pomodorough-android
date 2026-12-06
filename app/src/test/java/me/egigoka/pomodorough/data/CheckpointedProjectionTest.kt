package me.egigoka.pomodorough.data

import me.egigoka.pomodorough.core.SharedCoreException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** R55-AV18: a projection falls back to the full replay once when Core rejects the checkpoint. */
class CheckpointedProjectionTest {
    private val source = CoreProjectionBase(tasks = listOf(FocusTask("task-1", "Write")), selectedTaskId = "task-1")
    private val checkpointBase = source.copy(tasks = listOf(FocusTask("task-1", "Renamed")))
    private val folded = listOf(command("c-1", 10), command("c-2", 20))
    private val later = command("c-3", 30, timerId = "timer-b")
    private val checkpoint = ProjectionCheckpoint(
        source = source,
        base = checkpointBase,
        folded = CoreProjectionPending(commands = folded),
        kept = CoreProjectionPending(),
    )
    private val pending = CoreProjectionPending(commands = folded + later)
    private val rejections = mutableListOf<Pair<ProjectionCheckpoint, Exception>>()
    private val calls = mutableListOf<Pair<CoreProjectionBase, CoreProjectionPending>>()

    private fun projection() = CheckpointedProjection(checkpoint) { rejected, error -> rejections += rejected to error }

    @Test
    fun coveredQueueProjectsFromTheCheckpoint() {
        val result = projection().project(source, pending) { base, items -> record(base, items) }

        assertEquals(listOf(checkpointBase to CoreProjectionPending(commands = listOf(later))), calls)
        assertEquals(result(checkpointBase), result)
        assertTrue(rejections.isEmpty())
    }

    @Test
    fun coreRejectionReplaysTheFullRequestAndReportsOnce() {
        val rejection = SharedCoreException.Operation("projection.apply.v2", "invalid base")
        val projection = projection()
        val apply = { base: CoreProjectionBase, items: CoreProjectionPending ->
            if (base == checkpointBase) throw rejection
            record(base, items)
        }

        assertEquals(result(source), projection.project(source, pending, apply = apply))
        assertEquals(result(source), projection.project(source, pending, apply = apply))

        assertEquals(listOf(source to pending, source to pending), calls)
        assertEquals(1, rejections.size)
        assertSame(checkpoint, rejections.single().first)
        assertSame(rejection, rejections.single().second)
    }

    @Test
    fun invalidCoreOutputAlsoReplaysTheFullRequest() {
        val rejection = CoreProjectionException.InvalidOutput("Shared Core selected unavailable task")
        val apply = { base: CoreProjectionBase, items: CoreProjectionPending ->
            if (base == checkpointBase) throw rejection
            record(base, items)
        }

        assertEquals(result(source), projection().project(source, pending, apply = apply))
        assertSame(rejection, rejections.single().second)
    }

    @Test
    fun failedFullReplayPropagatesWithoutAReport() {
        val failure = SharedCoreException.Operation("projection.apply.v2", "unusable")
        val apply = { _: CoreProjectionBase, _: CoreProjectionPending -> throw failure }

        val thrown = assertThrows(SharedCoreException::class.java) { projection().project(source, pending, apply = apply) }

        assertSame(failure, thrown)
        assertTrue(rejections.isEmpty())
    }

    @Test
    fun otherFailuresPropagateWithoutAFullReplay() {
        val apply = { _: CoreProjectionBase, _: CoreProjectionPending -> error("not a Core rejection") }

        assertThrows(IllegalStateException::class.java) { projection().project(source, pending, apply = apply) }
        assertTrue(rejections.isEmpty())
    }

    @Test
    fun uncoveredQueueReplaysInFullWithoutAReport() {
        val changed = source.copy(tasks = emptyList(), selectedTaskId = null)

        projection().project(changed, pending) { base, items -> record(base, items) }

        assertEquals(listOf(changed to pending), calls)
        assertTrue(rejections.isEmpty())
    }

    private fun record(base: CoreProjectionBase, items: CoreProjectionPending): CoreProjectionResult {
        calls += base to items
        return result(base)
    }

    private companion object {
        fun result(base: CoreProjectionBase) = CoreProjectionResult(
            canonicalTimer = base.canonicalTimer,
            history = base.history,
            tasks = base.tasks,
            durationsMs = base.durationsMs,
            autoStartBreaks = base.autoStartBreaks,
            selectedTaskId = base.selectedTaskId,
            timerOutcomes = emptyMap(),
            winningOperationIds = CoreWinningOperationIds(emptyMap(), emptyMap(), null, null),
        )

        fun command(id: String, wall: Long, timerId: String = "timer-a") = DeviceOperation(
            "device-1",
            TimerCommand(
                id, wall, timerId, "start", "focus", 1_500_000,
                java.time.Instant.parse("2026-11-21T10:00:00Z").plusSeconds(wall).toString(), wall, 0, 0,
            ),
        )
    }
}
