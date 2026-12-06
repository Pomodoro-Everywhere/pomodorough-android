package me.egigoka.pomodorough.data

import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** R55-AV18: a stored checkpoint loads only over the exact rows it was folded from. */
class ProjectionCheckpointRecordTest {
    private val folded = CoreProjectionPending(
        commands = listOf(command("c-1", 10), command("c-2", 20)),
        taskOperations = listOf(task("t-1", 15)),
        selectedTaskOperations = listOf(selection("s-1", 16)),
    )
    private val kept = CoreProjectionPending(
        autoStartOperations = listOf(DeviceOperation("device-1", AutoStartOperation("a-1", "device-1", true, at(17), 17, 0))),
    )
    private val checkpoint = ProjectionCheckpoint(
        source = CoreProjectionBase(selectedTaskId = "task-1"),
        base = CoreProjectionBase(tasks = listOf(FocusTask("task-1", "Renamed")), selectedTaskId = "task-1"),
        folded = folded,
        kept = kept,
    )
    private val later = command("c-3", 30)
    private val pending = CoreProjectionPending(
        commands = folded.commands + later,
        taskOperations = folded.taskOperations,
        autoStartOperations = kept.autoStartOperations,
        selectedTaskOperations = folded.selectedTaskOperations,
    )

    @Test
    fun storedCheckpointDecodesOverTheSameRows() {
        val row = ProjectionCheckpointRecord.encode(checkpoint)

        assertEquals(checkpoint, ProjectionCheckpointRecord.decode(row, pending))
    }

    @Test
    fun storedCheckpointRejectsAChangedFoldedRow() {
        val row = ProjectionCheckpointRecord.encode(checkpoint)
        val changed = pending.copy(
            commands = listOf(folded.commands[0].copy(deviceId = "device-2"), folded.commands[1], later),
        )

        assertNull(ProjectionCheckpointRecord.decode(row, changed))
    }

    @Test
    fun storedCheckpointRejectsAChangedKeptRow() {
        val row = ProjectionCheckpointRecord.encode(checkpoint)
        val autoStart = kept.autoStartOperations.single()
        val changed = pending.copy(autoStartOperations = listOf(autoStart.copy(value = autoStart.value.copy(enabled = false))))

        assertNull(ProjectionCheckpointRecord.decode(row, changed))
    }

    @Test
    fun storedCheckpointRejectsAMissingRow() {
        val row = ProjectionCheckpointRecord.encode(checkpoint)

        assertNull(ProjectionCheckpointRecord.decode(row, pending.copy(taskOperations = emptyList())))
    }

    @Test
    fun storedCheckpointRejectsAForgedDigest() {
        val row = ProjectionCheckpointRecord.encode(checkpoint).copy(itemsSha256 = "0".repeat(64))

        assertNull(ProjectionCheckpointRecord.decode(row, pending))
    }

    @Test
    fun storedCheckpointRejectsRowsMovedBetweenFoldedAndKept() {
        val moved = checkpoint.copy(
            folded = folded.copy(autoStartOperations = kept.autoStartOperations),
            kept = CoreProjectionPending(),
        )
        val row = ProjectionCheckpointRecord.encode(checkpoint)
            .copy(itemIdsJson = ProjectionCheckpointRecord.encode(moved).itemIdsJson)

        assertNull(ProjectionCheckpointRecord.decode(row, pending))
    }

    @Test
    fun malformedRowThrowsSoTheCallerCanReportIt() {
        val row = ProjectionCheckpointRecord.encode(checkpoint).copy(itemIdsJson = "{")

        assertThrows(Exception::class.java) { ProjectionCheckpointRecord.decode(row, pending) }
    }

    @Test
    fun storedBaseWithMissingOrUnknownFieldsThrows() {
        val row = ProjectionCheckpointRecord.encode(checkpoint.copy(base = checkpoint.base.copy(canonicalTimer = timer)))
        val stored = Json.parseToJsonElement(row.checkpointBaseJson).jsonObject
        val timerFields = stored.getValue("canonicalTimer").jsonObject
        val malformed = mapOf(
            "empty" to "{}",
            "missing field" to JsonObject(stored - "history").toString(),
            "unknown field" to JsonObject(stored + ("legacy" to JsonPrimitive(1))).toString(),
            "timer missing fields" to
                JsonObject(stored + ("canonicalTimer" to JsonObject(timerFields - "phase"))).toString(),
        )

        for ((case, base) in malformed) {
            val error = runCatching { ProjectionCheckpointRecord.decode(row.copy(checkpointBaseJson = base), pending) }
            assertTrue(case, error.isFailure)
            val source = runCatching { ProjectionCheckpointRecord.decode(row.copy(sourceBaseJson = base), pending) }
            assertTrue("source $case", source.isFailure)
        }
    }

    private companion object {
        val timer = CanonicalTimer("timer-a", "focus", "running", 1_500_000, 0, "2026-11-21T10:00:00Z")

        fun at(second: Long): String = Instant.parse("2026-11-21T10:00:00Z").plusSeconds(second).toString()

        fun command(id: String, wall: Long) = DeviceOperation(
            "device-1",
            TimerCommand(id, wall, "timer-a", "start", "focus", 1_500_000, at(wall), wall, 0, 0),
        )

        fun task(id: String, wall: Long) =
            DeviceOperation("device-1", TaskOperation(id, "task-1", "rename", "Renamed", at(wall), wall, 0))

        fun selection(id: String, wall: Long) =
            DeviceOperation("device-1", SelectedTaskOperation(id, "task-1", at(wall), wall, 0))
    }
}
