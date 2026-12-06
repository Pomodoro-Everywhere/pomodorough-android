package me.egigoka.pomodorough.data

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot
import me.egigoka.pomodorough.data.local.PendingBootstrapResolutionEntity
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import me.egigoka.pomodorough.data.local.ProjectionCheckpointEntity
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV18: a version 17 database from the live build, holding a long signed-out queue,
 * migrates to version 18 with every row intact, and the first start drains the queue into a
 * checkpoint without changing the projected state.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV18CheckpointMigrationTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val workspaces = mutableListOf<CheckpointWorkspace>()

    @After
    fun tearDown() = workspaces.forEach { runCatching { it.close() } }

    @Test
    fun version17QueueMigratesWithEveryRowAndNoCheckpoint() = runBlocking {
        createVersion17(DatabaseName, SEEDED_CYCLES)

        val database = PomodoroughDatabase.create(context)
        try {
            val dao = database.timerDao()
            assertEquals(SEEDED_CYCLES * 3, dao.pendingCommandCount())
            assertEquals("device-seeded", dao.localState()?.deviceId)
            assertNull(dao.projectionCheckpoint())
            dao.upsertProjectionCheckpoint(StoredRow)
            assertEquals(StoredRow, dao.projectionCheckpoint())
            dao.deleteProjectionCheckpoint()
            assertNull(dao.projectionCheckpoint())
        } finally {
            database.close()
        }
    }

    @Test
    fun firstStartAfterUpgradeDrainsTheLongQueue() = runBlocking {
        createVersion17(DatabaseName, SEEDED_CYCLES)
        PomodoroughDatabase.create(context).apply { timerDao().pendingCommandCount() }.close()
        val upgraded = CheckpointWorkspace(DatabaseName, seedState = false).also(workspaces::add)

        val repository = upgraded.startProcess()
        val history = repository.state.value.history.size
        // The first start folds on its own; no mutation and no test hook starts it.
        withTimeout(UPGRADE_FOLD_TIMEOUT_MS) {
            while (upgraded.dao.projectionCheckpoint() == null) delay(POLL_MS)
        }
        repository.drainProjectionCheckpointForTest()
        upgraded.projectedCommandCounts.clear()
        repository.toggleTimer()

        assertNotNull(upgraded.dao.projectionCheckpoint())
        assertEquals(SEEDED_CYCLES * 3 + 1, upgraded.dao.pendingCommandCount())
        assertTrue(history >= SEEDED_CYCLES)
        assertTrue("${upgraded.projectedCommandCounts}", upgraded.projectedCommandCounts.max() <= MAX_REPLAYED_COMMANDS)
        val expected = repository.state.value.projectedView()
        val reference = upgraded.closeAndCopy("upgrade-reference", dropCheckpoint = true).also(workspaces::add)
        assertEquals(expected, reference.startProcess().state.value.projectedView())
    }

    @Test
    fun everyAccountAndWorkspaceTransitionDeletesTheCheckpointInItsTransaction() = runBlocking {
        val database = CheckpointWorkspace.open(context, "transitions")
        try {
            val dao = database.timerDao()
            val state = LocalStateEntity(deviceId = "device-1", settingsJson = "{}")
            dao.insertState(state)
            val transitions = listOf<Pair<String, suspend () -> Unit>>(
                "clearAccount" to { dao.clearAccount(state) },
                "applyBootstrapResolution" to { dao.applyBootstrapResolution(state) },
                "persistBootstrapPreparation" to {
                    dao.persistBootstrapPreparation(state, emptyList(), emptyList(), emptyList(), emptyList(), Resolution)
                },
                "replaceWorkspace" to { dao.replaceWorkspace(LocalWorkspaceSnapshot(state)) },
            )
            for ((name, transition) in transitions) {
                dao.upsertProjectionCheckpoint(StoredRow)
                transition()
                assertNull(name, dao.projectionCheckpoint())
            }
        } finally {
            database.close()
        }
    }

    /**
     * Writes a database with the live version 17 schema, as `schemas/.../17.json` records it,
     * and a signed-out queue of [cycles] start, finish and clear commands shaped like the rows
     * the live build stores.
     */
    private fun createVersion17(name: String, cycles: Int) {
        val path = context.getDatabasePath(name).apply { parentFile?.mkdirs(); delete() }
        val schema = Json.parseToJsonElement(File(SchemaPath).readText()).jsonObject.getValue("database").jsonObject
        SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
            for (entity in schema.getValue("entities").jsonArray.map { it.jsonObject }) {
                val table = entity.getValue("tableName").jsonPrimitive.content
                db.execSQL(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                entity["indices"]?.jsonArray?.forEach {
                    db.execSQL(it.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                }
            }
            schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
            db.execSQL(
                "INSERT INTO local_state (id, deviceId, deviceSequence, hlcWallMs, hlcCounter, revision, historyJson, " +
                    "settingsJson, tasksJson, knownTasksJson, canonicalAutoStartBreaks) VALUES (0, 'device-seeded', " +
                    "${cycles * 3}, 0, 0, 0, '[]', '{\"selectedPhase\":\"focus\",\"durationsMs\":{}}', '[]', '[]', 0)",
            )
            seedCommands(db, cycles)
            db.version = 17
        }
    }

    private fun seedCommands(db: SQLiteDatabase, cycles: Int) {
        val start = Instant.now().minusSeconds(3_600)
        var sequence = 0L
        for (cycle in 0 until cycles) {
            val timer = UUID.randomUUID().toString()
            val phase = PhaseCycle[cycle % PhaseCycle.size]
            val planned = DurationsMs().forPhase(phase)
            for ((index, type) in listOf("start", "finish", "clear").withIndex()) {
                sequence += 1
                val at = start.plusMillis(sequence * 10)
                db.execSQL(
                    "INSERT INTO pending_commands (id, deviceSequence, timerId, type, phase, plannedDurationMs, " +
                        "occurredAt, hlcWallMs, hlcCounter, observedElapsedMs, physicalOccurredAt, neverSent) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, 1)",
                    arrayOf<Any>(
                        UUID.randomUUID().toString(), sequence, timer, type, phase, planned, at.toString(),
                        at.toEpochMilli(), if (index == 0) 0 else index * 5L, at.toString(),
                    ),
                )
            }
        }
    }

    private companion object {
        const val DatabaseName = "pomodorough.db"
        const val SchemaPath = "schemas/me.egigoka.pomodorough.data.local.PomodoroughDatabase/17.json"
        const val SEEDED_CYCLES = 113
        const val MAX_REPLAYED_COMMANDS = 64
        const val UPGRADE_FOLD_TIMEOUT_MS = 120_000L
        const val POLL_MS = 20L
        val StoredRow = ProjectionCheckpointEntity(
            sourceBaseJson = "{}",
            checkpointBaseJson = "{}",
            itemIdsJson = "{}",
            itemsSha256 = "0".repeat(64),
        )
        val Resolution = PendingBootstrapResolutionEntity(
            requestId = "request-1",
            deviceId = "device-1",
            expectedRevision = 0,
            strategy = "keepLocal",
            commandsJson = "[]",
            taskOperationsJson = "[]",
            durationOperationsJson = "[]",
            ownerUserId = "account-a",
            userJson = "{}",
        )
        val PhaseCycle = listOf(
            TimerPhase.Focus, TimerPhase.ShortBreak, TimerPhase.Focus, TimerPhase.ShortBreak,
            TimerPhase.Focus, TimerPhase.ShortBreak, TimerPhase.Focus, TimerPhase.LongBreak,
        )
    }
}
