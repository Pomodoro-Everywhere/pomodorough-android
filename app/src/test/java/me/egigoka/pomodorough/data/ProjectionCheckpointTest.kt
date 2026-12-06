package me.egigoka.pomodorough.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R55-AV18: [ProjectionCheckpoint.reduce] accepts only queues the checkpoint covers. */
class ProjectionCheckpointTest {
    private val source = CoreProjectionBase(
        history = listOf(history("h-old", "timer-old")),
        tasks = listOf(FocusTask("task-1", "Write")),
        selectedTaskId = "task-1",
    )
    private val folded = listOf(command("c-1", "timer-a", wall = 10), command("c-2", "timer-a", wall = 20))
    private val checkpointBase = source.copy(
        canonicalTimer = canonical("timer-b"),
        history = source.history + history("h-a", "timer-a"),
    )
    private val checkpoint = ProjectionCheckpoint(
        source = source,
        base = checkpointBase,
        folded = CoreProjectionPending(commands = folded),
        kept = CoreProjectionPending(),
    )

    @Test
    fun reduceDropsFoldedRowsAndKeepsCurrentDurations() {
        val later = command("c-3", "timer-b", wall = 30)
        val current = source.copy(durationsMs = DurationsMs(focus = 1_000))
        val duration = DeviceOperation("device-1", DurationOperation("d-1", "focus", 1_000, at(5), 5, 0))

        val parts = checkpoint.reduce(
            current,
            CoreProjectionPending(commands = folded + later, durationOperations = listOf(duration)),
        )

        assertNotNull(parts)
        assertEquals(listOf(later), parts!!.pending.commands)
        assertEquals(listOf(duration), parts.pending.durationOperations)
        assertEquals(checkpointBase.copy(durationsMs = current.durationsMs), parts.base)
    }

    @Test
    fun reduceRejectsChangedSource() {
        val changed = source.copy(history = source.history + history("h-new", "timer-x"))

        assertNull(checkpoint.reduce(changed, CoreProjectionPending(commands = folded)))
        assertNull(checkpoint.reduce(source.copy(tasks = emptyList()), CoreProjectionPending(commands = folded)))
        assertNull(checkpoint.reduce(source.copy(autoStartBreaks = true), CoreProjectionPending(commands = folded)))
        assertNull(
            checkpoint.reduce(source.copy(canonicalTimer = canonical("x")), CoreProjectionPending(commands = folded)),
        )
    }

    @Test
    fun reduceRejectsChangedOrMissingFoldedRow() {
        val changed = folded[0].copy(value = folded[0].value.copy(observedElapsedMs = 7))

        assertNull(checkpoint.reduce(source, CoreProjectionPending(commands = listOf(changed, folded[1]))))
        assertNull(checkpoint.reduce(source, CoreProjectionPending(commands = listOf(folded[1]))))
    }

    @Test
    fun reduceRejectsDuplicateRowIds() {
        val pending = CoreProjectionPending(commands = folded + command("c-3", "timer-b", 30) + command("c-3", "timer-b", 31))

        assertNull(checkpoint.reduce(source, pending))
    }

    @Test
    fun reduceRejectsRowsThatSortBeforeTheNewestFoldedRow() {
        val early = command("c-0", "timer-b", wall = 15)

        assertNull(checkpoint.reduce(source, CoreProjectionPending(commands = folded + early)))
    }

    @Test
    fun reduceRejectsTimedRowsThatHappenBeforeTheLatestFoldedTime() {
        val backInTime = command("c-3", "timer-b", wall = 30, occurredAt = at(19))
        val task = DeviceOperation("device-1", TaskOperation("t-1", "task-1", "rename", "New", at(19), 30, 0))

        assertNull(checkpoint.reduce(source, CoreProjectionPending(commands = folded + backInTime)))
        assertNull(checkpoint.reduce(source, CoreProjectionPending(commands = folded, taskOperations = listOf(task))))
    }

    @Test
    fun reduceAllowsUntimedRowsWithEarlierOccurredAt() {
        val autoStart = DeviceOperation("device-1", AutoStartOperation("a-1", "device-1", true, at(1), 30, 0))

        val parts = checkpoint.reduce(source, CoreProjectionPending(commands = folded, autoStartOperations = listOf(autoStart)))

        assertEquals(listOf(autoStart), parts?.pending?.autoStartOperations)
    }

    @Test
    fun reduceRejectsCommandsForFoldedTimersOtherThanTheCanonicalOne() {
        for (timer in listOf("timer-a", "timer-old")) {
            val stale = command("c-3", timer, wall = 30)
            assertNull(timer, checkpoint.reduce(source, CoreProjectionPending(commands = folded + stale)))
        }
        val fresh = command("c-3", "timer-new", wall = 30)
        assertNotNull(checkpoint.reduce(source, CoreProjectionPending(commands = folded + fresh)))
    }

    @Test
    fun keptRowsAreExemptFromOrderAndTimerRules() {
        val keptRow = command("c-k", "timer-a", wall = 5, occurredAt = at(1))
        val withKept = checkpoint.copy(kept = CoreProjectionPending(commands = listOf(keptRow)))

        val parts = withKept.reduce(source, CoreProjectionPending(commands = listOf(keptRow) + folded))

        assertEquals(listOf(keptRow), parts?.pending?.commands)
    }

    @Test
    fun keptRowThatChangedIsRejected() {
        val keptRow = command("c-k", "timer-a", wall = 5)
        val withKept = checkpoint.copy(kept = CoreProjectionPending(commands = listOf(keptRow)))
        val changed = keptRow.copy(value = keptRow.value.copy(type = "pause"))

        assertNull(withKept.reduce(source, CoreProjectionPending(commands = listOf(changed) + folded)))
    }

    @Test
    fun preferencesScopeIgnoresCommands() {
        val stale = command("c-3", "timer-a", wall = 30)
        val pending = CoreProjectionPending(commands = folded + stale)

        val parts = checkpoint.reduce(source, pending, ProjectionCheckpoint.Scope.Preferences)

        assertNotNull(parts)
        assertTrue(parts!!.pending.commands.isEmpty())
        assertNull(checkpoint.reduce(source, pending))
    }

    @Test
    fun selectionMustMatchOnlyWhenNoSelectionRowIsQueued() {
        val moved = source.copy(selectedTaskId = null)
        val selection = DeviceOperation("device-1", SelectedTaskOperation("s-1", "task-1", at(30), 30, 0))

        assertNull(checkpoint.reduce(moved, CoreProjectionPending(commands = folded)))
        assertNotNull(
            checkpoint.reduce(moved, CoreProjectionPending(commands = folded, selectedTaskOperations = listOf(selection))),
        )
    }

    @Test
    fun unparsableFoldedTimeRejectsEveryQueue() {
        val broken = checkpoint.copy(
            folded = CoreProjectionPending(commands = listOf(command("c-1", "timer-a", 10, occurredAt = "later"))),
        )

        assertNull(broken.reduce(source, broken.folded))
    }

    @Test
    fun oldestChunkTakesKeptRowsThenOldestRowsWithoutDurations() {
        val commands = (1..40).map { command("c-$it", "timer-$it", wall = (100 - it).toLong()) }
        val keptRow = commands.first()
        val duration = DeviceOperation("device-1", DurationOperation("d-1", "focus", 1_000, at(1), 0, 0))
        val pending = CoreProjectionPending(commands = commands, durationOperations = listOf(duration))

        val kept = CoreProjectionPending(commands = listOf(keptRow))
        val chunk = oldestChunk(pending, kept, ProjectionCheckpointFolder.FoldChunk)

        assertEquals(ProjectionCheckpointFolder.FoldChunk, chunk.size())
        assertTrue(chunk.durationOperations.isEmpty())
        assertTrue(keptRow in chunk.commands)
        val oldest = commands.drop(1).sortedBy { it.value.hlcWallMs }.take(ProjectionCheckpointFolder.FoldChunk - 1)
        assertEquals(commands.filter { it == keptRow || it in oldest }, chunk.commands)
    }

    private companion object {
        fun at(second: Long): String = java.time.Instant.parse("2026-11-21T10:00:00Z").plusSeconds(second).toString()

        fun command(id: String, timer: String, wall: Long, occurredAt: String = at(wall)) =
            DeviceOperation(
                "device-1",
                TimerCommand(id, wall, timer, "start", "focus", 1_500_000, occurredAt, wall, 0, 0),
            )

        fun history(id: String, timer: String) =
            HistoryItem(id = id, timerId = timer, phase = "focus", status = "completed", plannedDurationMs = 1_500_000)

        fun canonical(timer: String) = CanonicalTimer(timer, "focus", "idle", 1_500_000, 0, at(0))
    }
}
