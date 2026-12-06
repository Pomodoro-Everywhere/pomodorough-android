package me.egigoka.pomodorough.data.iroh

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.crash.CrashReportingRuntime
import me.egigoka.pomodorough.data.CommandType
import me.egigoka.pomodorough.data.CoreProjectionDispatcher
import me.egigoka.pomodorough.data.DurationsMs
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.StaleProjectionCheckpoint
import me.egigoka.pomodorough.data.TaskOperation
import me.egigoka.pomodorough.data.TaskOperationType
import me.egigoka.pomodorough.data.TimerCommand
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.local.IrohOperationEntity
import me.egigoka.pomodorough.data.local.IrohRoomEntity
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot
import me.egigoka.pomodorough.data.local.PendingCommandEntity
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import me.egigoka.pomodorough.data.local.ReplicationSettingsEntity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV26: verifies room checkpoint migration 18->19, exact parity with full
 * room replay, late remote row invalidation and rebuild, fail-closed corrupt
 * folded row detection, F1 privacy hygiene on corrupt checkpoint rows, and
 * rooms exceeding 10,000 operations.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV26RoomCheckpointTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val core by lazy { SharedCore.fromAssets(context.assets) }
    private val databases = mutableListOf<PomodoroughDatabase>()

    @After
    fun tearDown() {
        databases.forEach { runCatching { it.close() } }
        databases.clear()
    }

    @Test
    fun version18DatabaseMigratesTo19WithRoomCheckpointTableAndCascadeDelete() = runBlocking {
        val dbName = "pomodorough.db"
        createVersion18Database(dbName)
        val database = PomodoroughDatabase.create(context).also(databases::add)
        val dao = database.timerDao()

        assertEquals(1, dao.irohRoomCount())
        assertEquals(1, dao.irohOperationCount("room-v18"))
        assertNull(dao.irohRoomCheckpoint("room-v18"))

        val entity = IrohRoomCheckpointCodec.encode(
            IrohRoomCheckpoint(
                roomId = "room-v18",
                base = me.egigoka.pomodorough.data.CoreProjectionBase(),
                frontier = IrohRoomFrontier(1000L, 0L, "dev-1", "op-1"),
                latestFoldedOccurredAt = Instant.parse("2026-07-01T00:00:00Z"),
                foldedTimerIds = emptySet(),
                keptKeys = emptyList(),
                knownTasks = emptyList(),
                foldedCount = 1,
                foldedChainDigest = IrohRoomCheckpointCodec.InitialChainDigestHex,
                sourceSelectedTaskId = null,
                foldedSelectedTask = false,
            ),
        )
        dao.upsertIrohRoomCheckpoint(entity)
        assertEquals(entity, dao.irohRoomCheckpoint("room-v18"))

        dao.deleteIrohRoom("room-v18")
        assertNull("FK cascade must remove room checkpoint", dao.irohRoomCheckpoint("room-v18"))
    }

    @Test
    fun roomCheckpointMatchesFullReplayAndBoundsPerCaptureCommands() = runBlocking {
        val database = openInMemory()
        val dao = database.timerDao()
        seedLocalState(dao)
        val projectedCommands = CopyOnWriteArrayList<Int>()
        var clockMs = BASE_WALL_MS
        val store = IrohRoomStore(
            dao = dao,
            vault = blankVault(),
            sharedCoreDispatch = { op, input ->
                if (CoreProjectionDispatcher.isProjectionOperation(op)) {
                    val pending = Json.parseToJsonElement(input).jsonObject.getValue("pending").jsonObject
                    projectedCommands += pending["commands"]?.jsonArray?.size ?: 0
                }
                core.dispatch(op, input)
            },
            currentTimeMillis = { clockMs },
        )

        val room = createSeededRoom(dao, "room-parity", "Parity Room")
        val task = taskIdentity("Deep Work")
        val remoteRecords = buildList {
            add(
                IrohOperationRecord.task(
                    "device-peer-a",
                    TaskOperation(
                        id = "task-op-1",
                        taskId = task.id,
                        type = TaskOperationType.Upsert,
                        title = task.title,
                        occurredAt = Instant.ofEpochMilli(BASE_WALL_MS + 1_000L).toString(),
                        hlcWallMs = BASE_WALL_MS + 1_000L,
                        hlcCounter = 0,
                    ),
                ),
            )
            addAll(cycleRecords("device-peer-a", startCycle = 0, count = 60, startSeq = 1L, baseWallMs = BASE_WALL_MS + 10_000L))
        }
        clockMs = BASE_WALL_MS + 130_000_000L
        store.insertRemoteRecords(room.roomId, remoteRecords)

        val storedCheckpoint = dao.irohRoomCheckpoint(room.roomId)
        assertNotNull("tail above threshold must fold into room checkpoint", storedCheckpoint)
        assertTrue("foldedCount must cover cycles", checkNotNull(storedCheckpoint).foldedCount >= 120)

        projectedCommands.clear()
        val localCmd = TimerCommand(
            id = "local-start-after-cp",
            deviceSequence = 1L,
            timerId = "timer-local-after-cp",
            type = CommandType.Start,
            phase = TimerPhase.Focus,
            plannedDurationMs = 1_500_000L,
            occurredAt = Instant.ofEpochMilli(clockMs).toString(),
            hlcWallMs = clockMs,
            hlcCounter = 0,
            observedElapsedMs = 0L,
            taskId = task.id,
        )
        dao.insertCommands(listOf(PendingCommandEntity.from(localCmd)))
        val checkpointed = store.captureLocalOperations()

        assertTrue("capture must replay only bounded tail, got $projectedCommands", projectedCommands.max() <= 64)
        val allEntities = dao.irohOperations(room.roomId)
        val reference = IrohRoomProjectionPersistence(
            rooms = dao,
            records = dao,
            sharedCoreDispatch = { op, input -> core.dispatch(op, input) },
            currentTimeMillis = { clockMs },
            checkpoints = null,
        ).project(room.roomId, allEntities, checkpointed.snapshot)

        assertEquals(reference.operationCount, checkpointed.operationCount)
        assertEquals(reference.snapshot.local.canonicalTimerJson, checkpointed.snapshot.local.canonicalTimerJson)
        assertEquals(reference.snapshot.local.historyJson, checkpointed.snapshot.local.historyJson)
        assertEquals(reference.snapshot.local.tasksJson, checkpointed.snapshot.local.tasksJson)
        assertEquals(reference.snapshot.local.knownTasksJson, checkpointed.snapshot.local.knownTasksJson)
        assertEquals(reference.snapshot.local.selectedTaskId, checkpointed.snapshot.local.selectedTaskId)
        assertEquals(reference.snapshot.local.hlcWallMs, checkpointed.snapshot.local.hlcWallMs)
        assertEquals(reference.snapshot.local.deviceSequence, checkpointed.snapshot.local.deviceSequence)
    }

    @Test
    fun lateRemoteRowInvalidatesCheckpointAndRebuildsWithExactParity() = runBlocking {
        val database = openInMemory()
        val dao = database.timerDao()
        seedLocalState(dao)
        var clockMs = BASE_WALL_MS + 30_000_000L
        val store = IrohRoomStore(
            dao = dao,
            vault = blankVault(),
            sharedCoreDispatch = { op, input -> core.dispatch(op, input) },
            currentTimeMillis = { clockMs },
        )
        val room = createSeededRoom(dao, "room-late", "Late Row Room")
        val initial = cycleRecords("device-peer-a", startCycle = 0, count = 30, startSeq = 1L, baseWallMs = BASE_WALL_MS + 100_000L)
        store.insertRemoteRecords(room.roomId, initial)
        val beforeCp = checkNotNull(dao.irohRoomCheckpoint(room.roomId))

        // Insert a late task upsert whose HLC sorts BEFORE the checkpoint frontier!
        val lateTask = taskIdentity("Late Offline Task")
        val lateRecord = IrohOperationRecord.task(
            "device-peer-b",
            TaskOperation(
                id = "late-task-op",
                taskId = lateTask.id,
                type = TaskOperationType.Upsert,
                title = lateTask.title,
                occurredAt = Instant.ofEpochMilli(BASE_WALL_MS + 5_000L).toString(),
                hlcWallMs = BASE_WALL_MS + 5_000L,
                hlcCounter = 0,
            ),
        )
        assertTrue(lateRecord.hlcWallMs < beforeCp.frontierWallMs)
        store.insertRemoteRecords(room.roomId, listOf(lateRecord))

        val projected = store.refreshProjection(room.roomId)
        val afterCp = checkNotNull(dao.irohRoomCheckpoint(room.roomId))
        assertTrue("rebuilt checkpoint must include late row", afterCp.foldedCount >= beforeCp.foldedCount)
        assertTrue(
            "late task must appear in projected tasks",
            IrohJson.strict.decodeFromString<List<FocusTask>>(projected.snapshot.local.tasksJson)
                .any { it.id == lateTask.id },
        )
        val reference = IrohRoomProjectionPersistence(
            rooms = dao,
            records = dao,
            sharedCoreDispatch = { op, input -> core.dispatch(op, input) },
            currentTimeMillis = { clockMs },
            checkpoints = null,
        ).project(room.roomId, dao.irohOperations(room.roomId), projected.snapshot)
        assertEquals(reference.snapshot.local.tasksJson, projected.snapshot.local.tasksJson)
        assertEquals(reference.snapshot.local.knownTasksJson, projected.snapshot.local.knownTasksJson)
        assertEquals(reference.snapshot.local.historyJson, projected.snapshot.local.historyJson)
    }

    @Test
    fun corruptFoldedRowFailsClosedOnProcessRestartAndCorruptCheckpointRowIsScrubbed() = runBlocking {
        val database = openInMemory()
        val dao = database.timerDao()
        seedLocalState(dao)
        val clockMs = BASE_WALL_MS + 20_000_000L
        val firstStore = IrohRoomStore(
            dao = dao,
            vault = blankVault(),
            sharedCoreDispatch = { op, input -> core.dispatch(op, input) },
            currentTimeMillis = { clockMs },
        )
        val room = createSeededRoom(dao, "room-corrupt", "Corrupt Check Room")
        firstStore.insertRemoteRecords(
            room.roomId,
            cycleRecords("device-peer-a", startCycle = 0, count = 25, startSeq = 1L, baseWallMs = BASE_WALL_MS + 10_000L),
        )
        val checkpoint = checkNotNull(dao.irohRoomCheckpoint(room.roomId))

        // 1) Corrupt checkpoint baseJson with a secret title -> must scrub raw JSON and rebuild cleanly!
        val reported = CopyOnWriteArrayList<Throwable>()
        val prevDelegate = CrashReporter.delegate
        val prevEnabled = CrashReportingRuntime.reportingEnabled
        try {
            CrashReporter.delegate = reported::add
            CrashReportingRuntime.reportingEnabled = true
            dao.upsertIrohRoomCheckpoint(checkpoint.copy(baseJson = """{"secret":"Medical Appointment","broken":true}"""))
            val secondStore = IrohRoomStore(
                dao = dao,
                vault = blankVault(),
                sharedCoreDispatch = { op, input -> core.dispatch(op, input) },
                currentTimeMillis = { clockMs },
            )
            secondStore.refreshProjection(room.roomId)
            val stale = reported.filterIsInstance<StaleProjectionCheckpoint>().single()
            assertFalse(stale.message.orEmpty().contains("Medical Appointment"))
            assertFalse(generateSequence<Throwable>(stale) { it.cause }.any { it is SerializationException })
            assertNotNull("rebuild must restore valid checkpoint", dao.irohRoomCheckpoint(room.roomId))
        } finally {
            CrashReporter.delegate = prevDelegate
            CrashReportingRuntime.reportingEnabled = prevEnabled
        }

        // 2) Tamper a folded row in iroh_operations directly in SQLite -> fresh process MUST fail closed!
        val foldedRow = dao.irohOperations(room.roomId).first { it.domain == IrohDomain.timer.name }
        database.openHelper.writableDatabase.execSQL(
            "UPDATE iroh_operations SET digest = ? WHERE roomId = ? AND domain = ? AND operationId = ?",
            arrayOf<Any>("0".repeat(64), foldedRow.roomId, foldedRow.domain, foldedRow.operationId),
        )
        val thirdStore = IrohRoomStore(
            dao = dao,
            vault = blankVault(),
            sharedCoreDispatch = { op, input -> core.dispatch(op, input) },
            currentTimeMillis = { clockMs },
        )
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { thirdStore.refreshProjection(room.roomId) }
        }
        assertNull("corrupt folded row must discard stored checkpoint", dao.irohRoomCheckpoint(room.roomId))
    }

    @Test
    fun roomExceeding10000OperationsProjectsAndCapturesCleanly() = runBlocking {
        val database = openInMemory()
        val dao = database.timerDao()
        seedLocalState(dao)
        val cycles = 3_400 // 3,400 * 3 = 10,200 timer operations (> 10,000!)
        val clockMs = BASE_WALL_MS + (cycles.toLong() + 10L) * 2_000_000L
        val store = IrohRoomStore(
            dao = dao,
            vault = blankVault(),
            sharedCoreDispatch = { op, input -> core.dispatch(op, input) },
            currentTimeMillis = { clockMs },
        )
        val room = createSeededRoom(dao, "room-large", "Large 10k+ Room")
        val allOps = cycleRecords("peer-large", startCycle = 0, count = cycles, startSeq = 1L, baseWallMs = BASE_WALL_MS + 10_000L)
            .map { it.toIrohEntity(room.roomId) }
        // Insert directly in chunks (as paged replication would accumulate over time).
        allOps.chunked(500).forEach { dao.insertIrohOperations(it) }
        assertEquals(cycles * 3 + 1, dao.irohOperationCount(room.roomId))

        val rebuildStartNs = System.nanoTime()
        val rebuilt = store.refreshProjection(room.roomId)
        val rebuildMs = (System.nanoTime() - rebuildStartNs) / 1_000_000L

        assertEquals(cycles * 3 + 1, rebuilt.operationCount)
        val history = IrohJson.strict.decodeFromString<List<HistoryItem>>(rebuilt.snapshot.local.historyJson)
        assertEquals(cycles, history.size)
        val cp = checkNotNull(dao.irohRoomCheckpoint(room.roomId))
        assertTrue("checkpoint must fold > 9,000 rows, folded=${cp.foldedCount}", cp.foldedCount >= 9_500)

        // Now capture a new local start command on top of the 10,201-operation room!
        val nextStart = TimerCommand(
            id = "cmd-after-10k",
            deviceSequence = 1L,
            timerId = "timer-after-10k",
            type = CommandType.Start,
            phase = TimerPhase.Focus,
            plannedDurationMs = 1_500_000L,
            occurredAt = Instant.ofEpochMilli(clockMs).toString(),
            hlcWallMs = clockMs,
            hlcCounter = 0,
            observedElapsedMs = 0L,
        )
        dao.insertCommands(listOf(PendingCommandEntity.from(nextStart)))
        val tapStartNs = System.nanoTime()
        val captured = store.captureLocalOperations()
        val tapMs = (System.nanoTime() - tapStartNs) / 1_000_000L

        println("R55-AV26 10201-op room rebuildMs=$rebuildMs nextCaptureMs=$tapMs folded=${cp.foldedCount}")
        assertEquals(cycles * 3 + 2, captured.operationCount)
        val timer = IrohJson.strict.decodeFromString<me.egigoka.pomodorough.data.CanonicalTimer>(
            checkNotNull(captured.snapshot.local.canonicalTimerJson),
        )
        assertEquals("timer-after-10k", timer.id)
        assertEquals(TimerStatus.Running, timer.status)
    }

    private fun openInMemory(): PomodoroughDatabase =
        Room.inMemoryDatabaseBuilder(context, PomodoroughDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also(databases::add)

    private suspend fun seedLocalState(dao: me.egigoka.pomodorough.data.local.TimerDao) {
        dao.insertState(
            LocalStateEntity(
                deviceId = "device-local",
                settingsJson = IrohJson.strict.encodeToString(TimerSettings()),
            ),
        )
    }

    private fun taskIdentity(title: String): FocusTask {
        val obj = core.dispatch("task.identity.v1", """{"title":"$title"}""").jsonObject
        return FocusTask(obj.getValue("id").jsonPrimitive.content, obj.getValue("title").jsonPrimitive.content)
    }

    private fun cycleRecords(
        deviceId: String,
        startCycle: Int,
        count: Int,
        startSeq: Long,
        baseWallMs: Long,
    ): List<IrohOperationRecord> {
        val out = ArrayList<IrohOperationRecord>(count * 3)
        var seq = startSeq
        for (i in 0 until count) {
            val cycle = startCycle + i
            val timerId = "timer-%05d".format(cycle)
            val t0 = baseWallMs + i.toLong() * 2_000_000L
            val t1 = t0 + 1_500_000L
            val t2 = t1 + 1_000L
            out += IrohOperationRecord.timer(
                deviceId,
                TimerCommand(
                    id = "cmd-s-%05d".format(cycle),
                    deviceSequence = seq++,
                    timerId = timerId,
                    type = CommandType.Start,
                    phase = TimerPhase.Focus,
                    plannedDurationMs = 1_500_000L,
                    occurredAt = Instant.ofEpochMilli(t0).toString(),
                    hlcWallMs = t0,
                    hlcCounter = 0,
                    observedElapsedMs = 0L,
                ),
            )
            out += IrohOperationRecord.timer(
                deviceId,
                TimerCommand(
                    id = "cmd-f-%05d".format(cycle),
                    deviceSequence = seq++,
                    timerId = timerId,
                    type = CommandType.Finish,
                    phase = TimerPhase.Focus,
                    plannedDurationMs = 1_500_000L,
                    occurredAt = Instant.ofEpochMilli(t1).toString(),
                    hlcWallMs = t1,
                    hlcCounter = 0,
                    observedElapsedMs = 1_500_000L,
                ),
            )
            out += IrohOperationRecord.timer(
                deviceId,
                TimerCommand(
                    id = "cmd-c-%05d".format(cycle),
                    deviceSequence = seq++,
                    timerId = timerId,
                    type = CommandType.Clear,
                    phase = TimerPhase.Focus,
                    plannedDurationMs = 1_500_000L,
                    occurredAt = Instant.ofEpochMilli(t2).toString(),
                    hlcWallMs = t2,
                    hlcCounter = 0,
                    observedElapsedMs = 1_500_000L,
                ),
            )
        }
        return out
    }

    private fun createVersion18Database(name: String) {
        val path = context.getDatabasePath(name).apply { parentFile?.mkdirs(); delete() }
        val schema = Json.parseToJsonElement(File(SCHEMA_18_PATH).readText()).jsonObject.getValue("database").jsonObject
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
                "INSERT INTO iroh_rooms (roomId, roomName, encryptedRoomSecret, returnStateJson, roomStateJson, createdAtMs, activated) " +
                    "VALUES ('room-v18', 'V18 Room', X'00', '{}', '{}', 1000, 1)",
            )
            val genesis = IrohOperationRecord.genesis(
                "dev-1",
                IrohGenesis(
                    canonicalTimer = null,
                    history = emptyList(),
                    tasks = emptyList(),
                    durationsMs = DurationsMs(),
                    autoStartBreaks = false,
                    selectedTaskId = null,
                    hlcWallMs = 1000L,
                    hlcCounter = 0L,
                ),
            ).toIrohEntity("room-v18")
            db.execSQL(
                "INSERT INTO iroh_operations (roomId, domain, operationId, originDeviceId, operationJson, digest, hlcWallMs, hlcCounter, deviceSequence) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL)",
                arrayOf<Any>(
                    genesis.roomId, genesis.domain, genesis.operationId, genesis.originDeviceId,
                    genesis.operationJson, genesis.digest, genesis.hlcWallMs, genesis.hlcCounter,
                ),
            )
            db.version = 18
        }
    }

    private suspend fun createSeededRoom(
        dao: me.egigoka.pomodorough.data.local.TimerDao,
        roomId: String,
        name: String,
    ): IrohRoomEntity {
        val snapshot = dao.localWorkspaceSnapshot()
        val genesis = IrohGenesis(
            canonicalTimer = null,
            history = emptyList(),
            tasks = emptyList(),
            durationsMs = DurationsMs(),
            autoStartBreaks = false,
            selectedTaskId = null,
            hlcWallMs = BASE_WALL_MS,
            hlcCounter = 0L,
        )
        val room = IrohRoomEntity(
            roomId = roomId,
            roomName = name,
            encryptedRoomSecret = ByteArray(32) { 1 },
            returnStateJson = WorkspaceCodec.encodeReturnState(snapshot),
            roomStateJson = WorkspaceCodec.encodeRoomState(snapshot),
            createdAtMs = BASE_WALL_MS,
            activated = true,
        )
        dao.createIrohRoom(
            room = room,
            genesis = IrohOperationRecord.genesis(snapshot.local.deviceId, genesis).toIrohEntity(roomId),
            settings = ReplicationSettingsEntity(mode = ReplicationMode.IROH.name, activeRoomId = roomId),
            snapshot = snapshot,
        )
        return room
    }

    private fun blankVault(): IrohSecretVault {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        return unsafeClass.getMethod("allocateInstance", Class::class.java)
            .invoke(field.get(null), IrohSecretVault::class.java) as IrohSecretVault
    }

    private companion object {
        const val SCHEMA_18_PATH = "schemas/me.egigoka.pomodorough.data.local.PomodoroughDatabase/18.json"
        const val BASE_WALL_MS = 1_785_000_000_000L
    }
}
