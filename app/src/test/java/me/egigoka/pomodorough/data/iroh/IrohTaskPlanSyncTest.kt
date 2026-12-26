package me.egigoka.pomodorough.data.iroh

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.CoreTaskPlanDispatcher
import me.egigoka.pomodorough.data.DayPlanAction
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.TaskPlanRecord
import me.egigoka.pomodorough.data.TaskPlanStore
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.iroh.protocol.IrohDomain
import me.egigoka.pomodorough.data.iroh.protocol.IrohInventoryReference
import me.egigoka.pomodorough.data.iroh.protocol.IrohOperationRecord
import me.egigoka.pomodorough.data.local.IrohRoomEntity
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import me.egigoka.pomodorough.data.local.ReplicationSettingsEntity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class IrohTaskPlanSyncTest {
    private lateinit var context: Context
    private lateinit var db: PomodoroughDatabase
    private val core by lazy {
        SharedCore.load(requireNotNull(javaClass.classLoader?.getResourceAsStream("pomodorough_core.wasm")))
    }
    private val taskA = FocusTask("167a0fe5-9ab6-86f6-9c82-7b695782770d", "Taxes")
    private val taskB = FocusTask("195bf367-ce30-8562-a566-c7d576060e49", "Call mom")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, PomodoroughDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun taskPlanRecordRoundTripsWithNullableFieldsAndRejectsInvalidValues() {
        val planned = TaskPlanRecord(
            taskId = taskA.id,
            day = "2026-12-26",
            rank = 1_000L,
            estimate = 3,
            editId = "edit-plan-0001",
            updatedAtMs = 1_800_000_000_100L,
        )
        val record = IrohOperationRecord.taskPlan("device-test0001", planned)
        record.validate()
        val decoded = IrohOperationRecord.fromJson(record.toJson())
        assertEquals(IrohDomain.taskPlan, decoded.domain)
        assertEquals(planned, decoded.decodeTaskPlan())
        assertEquals(record.digest(), decoded.digest())

        val unplanned = planned.copy(day = null, estimate = null, editId = "edit-plan-0002")
        val unplannedRecord = IrohOperationRecord.taskPlan("device-test0001", unplanned)
        unplannedRecord.validate()
        val decodedUnplanned = IrohOperationRecord.fromJson(unplannedRecord.toJson()).decodeTaskPlan()
        assertNull(decodedUnplanned.day)
        assertNull(decodedUnplanned.estimate)

        val badDay = IrohOperationRecord.taskPlan("device-test0001", planned.copy(day = "2026-99-99"))
        assertThrows(IllegalArgumentException::class.java) { badDay.validate() }
        val badEstimate = IrohOperationRecord.taskPlan("device-test0001", planned.copy(estimate = 99))
        assertThrows(IllegalArgumentException::class.java) { badEstimate.validate() }
    }

    @Test
    fun roomCapturesLocalTaskPlanEditsMergesRemoteRecordsAndGatesOutgoingPeers() = runTest {
        val dao = db.timerDao()
        val local = LocalStateEntity(
            deviceId = "device-test0001",
            settingsJson = IrohJson.strict.encodeToString(TimerSettings()),
            tasksJson = IrohJson.strict.encodeToString(listOf(taskA, taskB)),
            knownTasksJson = IrohJson.strict.encodeToString(listOf(taskA, taskB)),
        )
        val snapshot = LocalWorkspaceSnapshot(local)
        val roomId = IrohProtocolV1.roomId(ByteArray(32) { 1 })
        val genesis = IrohGenesis(
            canonicalTimer = null,
            history = emptyList(),
            tasks = listOf(taskA, taskB),
            durationsMs = me.egigoka.pomodorough.data.DurationsMs(),
            autoStartBreaks = false,
            selectedTaskId = null,
            hlcWallMs = 1_800_000_000_000L,
            hlcCounter = 0L,
        )
        val room = IrohRoomEntity(
            roomId = roomId,
            roomName = "Test room",
            encryptedRoomSecret = ByteArray(32) { 1 },
            returnStateJson = WorkspaceCodec.encodeReturnState(snapshot),
            roomStateJson = WorkspaceCodec.encodeRoomState(snapshot),
            createdAtMs = 1_800_000_000_000L,
            activated = true,
        )
        dao.createIrohRoom(
            room = room,
            genesis = IrohOperationRecord.genesis(local.deviceId, genesis).toIrohEntity(roomId),
            settings = ReplicationSettingsEntity(mode = ReplicationMode.IROH.name, activeRoomId = roomId),
            snapshot = snapshot,
        )
        val store = IrohRoomStore(
            dao = dao,
            vault = blankVault(),
            sharedCoreDispatch = core::dispatch,
            currentTimeMillis = { 1_800_000_000_500L },
        )
        val prefs = context.getSharedPreferences("iroh-plan-test", Context.MODE_PRIVATE).also {
            it.edit().clear().commit()
        }
        val planStore = TaskPlanStore(dao, prefs, CoreTaskPlanDispatcher(core::dispatch))
        planStore.open("room:${room.roomId}", "2026-12-26", listOf(taskA, taskB), emptySet(), 1_800_000_000_100L)
        assertTrue(
            planStore.applyAction(
                "2026-12-26", listOf(taskA, taskB), emptySet(),
                DayPlanAction.Plan(taskA.id, "first"), 1_800_000_000_200L,
            ),
        )

        store.captureLocalOperations()
        assertTrue(dao.pendingTaskPlans("room:${room.roomId}").isEmpty())
        val fullInventory = store.inventory(room.roomId, after = null, limit = 100, includeTaskPlans = true).first
        assertTrue(fullInventory.any { it.domain == IrohDomain.taskPlan })
        val gatedInventory = store.inventory(room.roomId, after = null, limit = 100, includeTaskPlans = false).first
        assertTrue(gatedInventory.none { it.domain == IrohDomain.taskPlan })

        val remoteEdit = TaskPlanRecord(
            taskId = taskB.id,
            day = "2026-12-26",
            rank = 2_000L,
            estimate = 4,
            editId = "11111111-2222-4333-8444-555555555555",
            updatedAtMs = 1_800_000_000_600L,
        )
        store.insertRemoteRecords(room.roomId, listOf(IrohOperationRecord.taskPlan("device-peer0002", remoteEdit)))
        val mergedPlans = dao.taskPlans("room:${room.roomId}").map { it.toModel() }
        val syncedB = mergedPlans.single { it.taskId == taskB.id }
        assertEquals("2026-12-26", syncedB.day)
        assertEquals(4, syncedB.estimate)

        val handler = incomingHandler(store)
        val roomContext = IrohServiceContext(room.roomId, ByteArray(32) { 1 }, "device-test0001", null)
        val reqId = IrohProtocolV1.requestId(1_800_000_000_700L)
        val invReq = IrohRpcMessage.Inventory(
            IrohInventoryRequest(IrohProtocolV1.Version, room.roomId, reqId, "inventory", null, 100),
        )
        val legacyInv = handler.response(invReq, roomContext, includeTaskPlans = false) as IrohRpcMessage.InventoryResult
        assertTrue(legacyInv.value.entries.none { it.domain == IrohDomain.taskPlan })
        val modernInv = handler.response(invReq, roomContext, includeTaskPlans = true) as IrohRpcMessage.InventoryResult
        assertTrue(modernInv.value.entries.any { it.domain == IrohDomain.taskPlan })

        val opReq = IrohRpcMessage.Operations(
            IrohOperationsRequest(
                IrohProtocolV1.Version, room.roomId, reqId, "operations",
                listOf(IrohInventoryReference(IrohDomain.taskPlan, remoteEdit.editId)),
            ),
        )
        val legacyOp = handler.response(opReq, roomContext, includeTaskPlans = false) as IrohRpcMessage.Error
        assertEquals("not_found", legacyOp.value.code)
        val modernOp = handler.response(opReq, roomContext, includeTaskPlans = true) as IrohRpcMessage.OperationsResult
        assertEquals(remoteEdit.editId, modernOp.value.records.single().id)
    }

    @Test
    fun multipleRemoteEditsForSameTaskAndNegativeRanksMergeAcrossBatchesAndReplayOnRefresh() = runTest {
        val dao = db.timerDao()
        val local = LocalStateEntity(
            deviceId = "device-test0001",
            settingsJson = IrohJson.strict.encodeToString(TimerSettings()),
            tasksJson = IrohJson.strict.encodeToString(listOf(taskA)),
            knownTasksJson = IrohJson.strict.encodeToString(listOf(taskA)),
        )
        val snapshot = LocalWorkspaceSnapshot(local)
        val roomId = IrohProtocolV1.roomId(ByteArray(32) { 2 })
        val genesis = IrohGenesis(
            canonicalTimer = null,
            history = emptyList(),
            tasks = listOf(taskA),
            durationsMs = me.egigoka.pomodorough.data.DurationsMs(),
            autoStartBreaks = false,
            selectedTaskId = null,
            hlcWallMs = 1_800_000_000_000L,
            hlcCounter = 0L,
        )
        val room = IrohRoomEntity(
            roomId = roomId,
            roomName = "Multi-Edit Room",
            encryptedRoomSecret = ByteArray(32) { 2 },
            returnStateJson = WorkspaceCodec.encodeReturnState(snapshot),
            roomStateJson = WorkspaceCodec.encodeRoomState(snapshot),
            createdAtMs = 1_800_000_000_000L,
            activated = true,
        )
        dao.createIrohRoom(
            room = room,
            genesis = IrohOperationRecord.genesis(local.deviceId, genesis).toIrohEntity(roomId),
            settings = ReplicationSettingsEntity(mode = ReplicationMode.IROH.name, activeRoomId = roomId),
            snapshot = snapshot,
        )
        val store = IrohRoomStore(
            dao = dao,
            vault = blankVault(),
            sharedCoreDispatch = core::dispatch,
            currentTimeMillis = { 1_800_000_001_000L },
        )
        val olderEdit = TaskPlanRecord(
            taskId = taskA.id,
            day = "2026-12-26",
            rank = -1_024L,
            estimate = 2,
            editId = "22222222-2222-4333-8444-555555555551",
            updatedAtMs = 1_800_000_000_300L,
        )
        val newerEdit = TaskPlanRecord(
            taskId = taskA.id,
            day = "2026-12-26",
            rank = -512L,
            estimate = 5,
            editId = "22222222-2222-4333-8444-555555555552",
            updatedAtMs = 1_800_000_000_900L,
        )
        store.insertRemoteRecords(
            room.roomId,
            listOf(
                IrohOperationRecord.taskPlan("device-peer0002", olderEdit),
                IrohOperationRecord.taskPlan("device-peer0002", newerEdit),
            ),
        )
        val merged = dao.taskPlans("room:${room.roomId}").map { it.toModel() }.single { it.taskId == taskA.id }
        assertEquals(-512L, merged.rank)
        assertEquals(5, merged.estimate)

        // Simulate clearing task_plans before ordinary refresh and verify replay recovers from room log.
        dao.commitDayPlanSync("room:${room.roomId}", emptyList(), emptyList())
        assertTrue(dao.taskPlans("room:${room.roomId}").isEmpty())
        store.refreshProjection(room.roomId)
        val replayed = dao.taskPlans("room:${room.roomId}").map { it.toModel() }.single { it.taskId == taskA.id }
        assertEquals(-512L, replayed.rank)
        assertEquals(5, replayed.estimate)
    }

    @Test
    fun roomActivationMergesRepeatedTaskPlanEditsForSameTask() = runTest {
        val dao = db.timerDao()
        val local = LocalStateEntity(
            deviceId = "device-test0001",
            settingsJson = IrohJson.strict.encodeToString(TimerSettings()),
            tasksJson = IrohJson.strict.encodeToString(listOf(taskA)),
            knownTasksJson = IrohJson.strict.encodeToString(listOf(taskA)),
        )
        dao.insertState(local)
        val snapshot = LocalWorkspaceSnapshot(local)
        val roomId = IrohProtocolV1.roomId(ByteArray(32) { 3 })
        val genesis = IrohGenesis(
            canonicalTimer = null,
            history = emptyList(),
            tasks = listOf(taskA),
            durationsMs = me.egigoka.pomodorough.data.DurationsMs(),
            autoStartBreaks = false,
            selectedTaskId = null,
            hlcWallMs = 1_800_000_000_000L,
            hlcCounter = 0L,
        )
        val room = IrohRoomEntity(
            roomId = roomId,
            roomName = "Joined Activation Room",
            encryptedRoomSecret = ByteArray(32) { 3 },
            returnStateJson = WorkspaceCodec.encodeReturnState(snapshot),
            roomStateJson = WorkspaceCodec.encodeRoomState(snapshot),
            createdAtMs = 1_800_000_000_000L,
            activated = false,
        )
        dao.insertIrohRoom(room)
        dao.insertIrohOperations(
            listOf(
                IrohOperationRecord.genesis(local.deviceId, genesis).toIrohEntity(roomId),
                IrohOperationRecord.taskPlan(
                    "device-peer0002",
                    TaskPlanRecord(
                        taskId = taskA.id,
                        day = "2026-12-26",
                        rank = -2_048L,
                        estimate = 1,
                        editId = "33333333-2222-4333-8444-555555555551",
                        updatedAtMs = 1_800_000_000_200L,
                    ),
                ).toIrohEntity(roomId),
                IrohOperationRecord.taskPlan(
                    "device-peer0002",
                    TaskPlanRecord(
                        taskId = taskA.id,
                        day = "2026-12-26",
                        rank = -128L,
                        estimate = 4,
                        editId = "33333333-2222-4333-8444-555555555552",
                        updatedAtMs = 1_800_000_000_800L,
                    ),
                ).toIrohEntity(roomId),
            ),
        )
        val store = IrohRoomStore(
            dao = dao,
            vault = blankVault(),
            sharedCoreDispatch = core::dispatch,
            currentTimeMillis = { 1_800_000_001_000L },
        )
        store.activateJoinedRoom(roomId)
        val activated = dao.taskPlans("room:$roomId").map { it.toModel() }.single { it.taskId == taskA.id }
        assertEquals("2026-12-26", activated.day)
        assertEquals(-128L, activated.rank)
        assertEquals(4, activated.estimate)
    }

    @Test
    fun roomInvitePrivacyDisclosureHasNoStaleVersion1Reference() {
        val text = context.getString(R.string.room_invites_grant_full_read_and_write_access)
        assertFalse("Stale Version 1 reference must be removed: $text", text.contains("Version 1", ignoreCase = true))
        assertTrue(text.contains("revocation", ignoreCase = true))
    }

    private fun incomingHandler(store: IrohRoomStore): IrohIncomingRpcHandler {
        val transport = IrohEndpointTransport()
        val auth = IrohPeerAuthentication(
            transport = transport,
            authorization = IrohPeerAuthorization { it },
            endpointTicket = { "ticket" },
            rememberPeer = {},
        )
        val sessions = object : IrohEndpointSessionSource {
            override fun session(): IrohEndpointSession? = null
            override fun generation(): Long = 0L
        }
        return IrohIncomingRpcHandler(
            sessions = sessions,
            authentication = auth,
            transport = transport,
            dependencies = IrohIncomingRpcDependencies(
                inventory = store::inventory,
                operations = store::operations,
                inventoryFiltered = store::inventory,
            ),
            onEvent = {},
        )
    }

    private fun blankVault(): IrohSecretVault {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        return unsafeClass.getMethod("allocateInstance", Class::class.java)
            .invoke(field.get(null), IrohSecretVault::class.java) as IrohSecretVault
    }
}
