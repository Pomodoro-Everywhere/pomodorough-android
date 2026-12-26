package me.egigoka.pomodorough.data

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TaskPlansSyncTest {
    private lateinit var context: Context
    private lateinit var db: PomodoroughDatabase
    private val core by lazy {
        SharedCore.load(requireNotNull(javaClass.classLoader?.getResourceAsStream("pomodorough_core.wasm")))
    }
    private val dispatcher by lazy { CoreTaskPlanDispatcher(core::dispatch) }
    private val taskA = FocusTask("167a0fe5-9ab6-86f6-9c82-7b695782770d", "Taxes")
    private val taskB = FocusTask("195bf367-ce30-8562-a566-c7d576060e49", "Call mom")
    private val taskC = FocusTask("36de63e9-1bc3-8f38-9d4c-db18ca594f7a", "Call dad")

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
    fun planUnplanEstimateAndRetainedClearedPlanPersistInRoom() = runTest {
        val prefs = context.getSharedPreferences("test-board-1", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
        val store = TaskPlanStore(db.timerDao(), prefs, dispatcher)
        val tasks = listOf(taskA, taskB)
        store.open("device:d1", "2026-12-23", tasks, emptySet(), 1_800_000_000_000L)

        assertTrue(store.applyAction("2026-12-23", tasks, emptySet(), DayPlanAction.Plan(taskA.id, "first"), 1_800_000_000_100L))
        assertTrue(store.applyAction("2026-12-23", tasks, emptySet(), DayPlanAction.Estimate(taskA.id, 3), 1_800_000_000_200L))
        assertEquals(listOf(TodayPlannedTask(taskA.id, estimate = 3, carried = false)), store.todayList)
        assertEquals(listOf(LaterPlannedTask(taskB.id, estimate = null, day = null)), store.laterList)

        assertTrue(store.applyAction("2026-12-23", tasks, emptySet(), DayPlanAction.Unplan(taskA.id), 1_800_000_000_300L))
        assertTrue(store.todayList.isEmpty())
        val cleared = store.plans.single { it.taskId == taskA.id }
        assertNull(cleared.day)
        assertEquals(3, cleared.estimate)

        val reopened = TaskPlanStore(db.timerDao(), prefs, dispatcher)
        reopened.open("device:d1", "2026-12-23", tasks, emptySet(), 1_800_000_000_400L)
        assertNull(reopened.plans.single { it.taskId == taskA.id }.day)
        assertEquals(1, reopened.pending.size)
    }

    @Test
    fun renameQueuesTwoEditsMovingPlanToNewIdAndClearingOldId() = runTest {
        val prefs = context.getSharedPreferences("test-board-2", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
        val store = TaskPlanStore(db.timerDao(), prefs, dispatcher)
        store.open("account:u1", "2026-12-23", listOf(taskA, taskB), emptySet(), 1_800_000_000_000L)
        store.applyAction("2026-12-23", listOf(taskA, taskB), emptySet(), DayPlanAction.Plan(taskA.id, "first"), 1_800_000_000_100L)
        store.applyAction("2026-12-23", listOf(taskA, taskB), emptySet(), DayPlanAction.Estimate(taskA.id, 4), 1_800_000_000_200L)

        val afterRenameTasks = listOf(taskC, taskB)
        store.applyAction("2026-12-23", afterRenameTasks, emptySet(), DayPlanAction.Rename(taskA.id, taskC.id), 1_800_000_000_300L)

        assertEquals(setOf(taskA.id, taskC.id), store.pending.keys)
        assertNull(store.pending.getValue(taskA.id).day)
        assertNull(store.pending.getValue(taskA.id).estimate)
        assertEquals("2026-12-23", store.pending.getValue(taskC.id).day)
        assertEquals(4, store.pending.getValue(taskC.id).estimate)
        assertEquals(listOf(TodayPlannedTask(taskC.id, estimate = 4, carried = false)), store.todayList)
    }

    @Test
    fun oneTimeAdoptReadsLegacyBoardOnceThenStopsReadingLegacyKeys() = runTest {
        val prefs = context.getSharedPreferences("test-board-3", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putString("day:device:d1", "2026-12-23")
            .putStringSet("today:device:d1", setOf(taskA.id, taskB.id))
            .putString("order:device:d1", "${taskB.id},${taskA.id}")
            .putInt("estimate:device:d1:${taskA.id}", 5)
            .commit()

        val store = TaskPlanStore(db.timerDao(), prefs, dispatcher)
        store.open("device:d1", "2026-12-23", listOf(taskA, taskB), emptySet(), 1_800_000_000_000L)
        assertEquals(listOf(taskB.id, taskA.id), store.todayList.map { it.taskId })
        assertEquals(5, store.todayList.first { it.taskId == taskA.id }.estimate)

        store.applyAction("2026-12-23", listOf(taskA, taskB), emptySet(), DayPlanAction.Unplan(taskB.id), 1_800_000_000_500L)
        val reopened = TaskPlanStore(db.timerDao(), prefs, dispatcher)
        reopened.open("device:d1", "2026-12-23", listOf(taskA, taskB), emptySet(), 1_800_000_000_600L)
        assertEquals(listOf(taskA.id), reopened.todayList.map { it.taskId })
    }

    @Test
    fun syncFiltersToServerKnownTasksMergesPendingAndDropsDeadTasks() = runTest {
        val prefs = context.getSharedPreferences("test-board-4", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
        val store = TaskPlanStore(db.timerDao(), prefs, dispatcher)
        store.open("account:u1", "2026-12-23", listOf(taskA, taskB, taskC), emptySet(), 1_800_000_000_000L)
        store.applyAction("2026-12-23", listOf(taskA, taskB, taskC), emptySet(), DayPlanAction.Plan(taskA.id, "first"), 1_800_000_000_100L)
        store.applyAction("2026-12-23", listOf(taskA, taskB, taskC), emptySet(), DayPlanAction.Plan(taskB.id, "last"), 1_800_000_000_200L)

        // Only taskA is known to server right now.
        val request = store.uploadRequest(serverTaskIds = setOf(taskA.id))
        assertEquals(listOf(taskA.id), request.changes.map { it.taskId })

        val serverWinner = request.changes.single()
        store.receiveSync(
            sent = request,
            response = TaskPlanResponse(plans = listOf(serverWinner)),
            activeTaskIds = setOf(taskA.id, taskC.id),
            serverTaskIds = setOf(taskA.id),
            today = "2026-12-23",
            tasks = listOf(taskA, taskC),
            completedTaskIds = emptySet(),
            nowMs = 1_800_000_000_300L,
        )
        // taskA confirmed and retired; taskB dropped because neither active nor on server.
        assertTrue(store.pending.isEmpty())
        assertEquals(listOf(taskA.id), store.todayList.map { it.taskId })
    }

    @Test
    fun slowClockClientMergeSucceedsWhenPendingEditIsFarAheadOfLocalClock() = runTest {
        val prefs = context.getSharedPreferences("test-board-5", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
        val store = TaskPlanStore(db.timerDao(), prefs, dispatcher)
        val futureEditMs = 1_800_000_600_000L
        val slowClockNowMs = 1_800_000_000_000L // 10 min behind pending edit (> 5 min Core skew window)
        store.open("account:u1", "2026-12-23", listOf(taskA, taskB), emptySet(), slowClockNowMs)
        store.applyAction("2026-12-23", listOf(taskA, taskB), emptySet(), DayPlanAction.Plan(taskA.id, "first"), futureEditMs)

        store.receiveSync(
            sent = TaskPlanRequest(emptyList()),
            response = TaskPlanResponse(plans = emptyList()),
            activeTaskIds = setOf(taskA.id, taskB.id),
            serverTaskIds = setOf(taskB.id),
            today = "2026-12-23",
            tasks = listOf(taskA, taskB),
            completedTaskIds = emptySet(),
            nowMs = slowClockNowMs,
        )
        assertEquals(listOf(taskA.id), store.todayList.map { it.taskId })
        assertTrue(taskA.id in store.pending)
    }

    @Test
    fun openWithResetClearsPreviousScopeAndNeverReAdoptsLegacyPreferences() = runTest {
        val prefs = context.getSharedPreferences("test-board-6", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putString("day:account:u2", "2026-12-23")
            .putStringSet("today:account:u2", setOf(taskA.id))
            .putInt("estimate:account:u2:${taskA.id}", 4)
            .commit()

        val store = TaskPlanStore(db.timerDao(), prefs, dispatcher)
        store.open("device:d1", "2026-12-23", listOf(taskA, taskB), emptySet(), 1_800_000_000_000L)
        store.applyAction("2026-12-23", listOf(taskA, taskB), emptySet(), DayPlanAction.Plan(taskB.id, "first"), 1_800_000_000_100L)

        store.open("account:u2", "2026-12-23", listOf(taskA, taskB), emptySet(), 1_800_000_000_500L, reset = true)

        assertTrue(db.timerDao().taskPlans("device:d1").isEmpty())
        assertTrue(db.timerDao().pendingTaskPlans("device:d1").isEmpty())
        assertNull(db.timerDao().taskPlanMeta("device:d1"))
        assertEquals(true, db.timerDao().taskPlanMeta("account:u2")?.adopted)
        assertTrue(store.todayList.isEmpty())
        assertTrue(store.plans.isEmpty())
        assertTrue(store.pending.isEmpty())

        val reopened = TaskPlanStore(db.timerDao(), prefs, dispatcher)
        reopened.open("account:u2", "2026-12-23", listOf(taskA, taskB), emptySet(), 1_800_000_000_600L)
        assertTrue(reopened.todayList.isEmpty())
    }
}
