package me.egigoka.pomodorough.data

import android.app.Application
import kotlinx.coroutines.runBlocking
import me.egigoka.pomodorough.data.local.PendingTaskPlanEntity
import me.egigoka.pomodorough.data.local.TaskPlanMetaEntity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PhaseBBlockerRegressionTest {
    private val harness = StartupWithoutWorkspaceHarness()

    @Before
    fun setUp() = harness.open()

    @After
    fun tearDown() = harness.close()

    @Test
    fun typedStartCreatingNewTaskWhileTimerRunsQueuesItInTodayAndSelectsNext() = runBlocking {
        val repo = harness.startHealthy()
        assertTrue(repo.addTask("Taxes"))
        val taxesId = requireNotNull(repo.state.value.selectedTaskId)
        repo.toggleTimer()
        assertEquals(TimerStatus.Running, repo.state.value.timer?.status)
        assertEquals(taxesId, repo.state.value.timer?.taskId)

        val queued = repo.submitStartText("milk")
        assertNotNull(queued)
        val milk = repo.state.value.tasks.firstOrNull { it.title == "milk" }
        assertNotNull("new task created while timer runs must not be dropped", milk)
        assertEquals(listOf(milk!!.id), repo.state.value.todayPlan.map { it.taskId })
        assertEquals(milk.id, repo.state.value.selectedTaskId)
        assertEquals(taxesId, repo.state.value.timer?.taskId)

        repo.submitStartText("+ groceries")
        val groceries = repo.state.value.tasks.firstOrNull { it.title == "groceries" }
        assertNotNull("new + task created while timer runs must not be dropped", groceries)
        assertEquals(listOf(milk.id, groceries!!.id), repo.state.value.todayPlan.map { it.taskId })
        assertEquals(milk.id, repo.state.value.selectedTaskId)
    }

    @Test
    fun typedStartPlusTaskWhenIdlePlansInTodayWithoutOverwritingSelectedTask() = runBlocking {
        val repo = harness.startHealthy()
        assertTrue(repo.addTask("Taxes"))
        val taxesId = requireNotNull(repo.state.value.selectedTaskId)

        val planned = repo.submitStartText("+ milk")
        assertNotNull(planned)
        val milk = repo.state.value.tasks.firstOrNull { it.title == "milk" }
        assertNotNull(milk)
        assertEquals(listOf(milk!!.id), repo.state.value.todayPlan.map { it.taskId })
        assertEquals(taxesId, repo.state.value.selectedTaskId)
    }

    @Test
    fun typedStartFocusCreatesTaskInTodayInsteadOfLater() = runBlocking {
        val repo = harness.startHealthy()
        val parsed = repo.submitStartText("25 write report")
        assertNotNull(parsed)
        assertEquals(StartParseAction.StartFocus, parsed?.action)
        val report = repo.state.value.tasks.firstOrNull { it.title == "write report" }
        assertNotNull(report)
        assertEquals(TimerStatus.Running, repo.state.value.timer?.status)
        assertEquals(report!!.id, repo.state.value.timer?.taskId)
        assertEquals(listOf(report.id), repo.state.value.todayPlan.map { it.taskId })
        assertTrue(repo.state.value.laterPlan.none { it.taskId == report.id })
    }

    @Test
    fun offlineRestartWithPersistedPlanIncarnationCountsPendingEditsAndOldestTimestamp() = runBlocking {
        val seed = harness.startHealthy()
        assertTrue(seed.addTask("Taxes"))
        val taxesId = seed.state.value.tasks.single().id
        val scope = seed.state.value.taskWorkspace
        val olderPlanEditMs = 1_700_000_000_000L
        harness.timerDao().upsertTaskPlanMeta(
            TaskPlanMetaEntity(scope = scope, adopted = true, incarnation = "inc-offline-1"),
        )
        harness.timerDao().upsertPendingTaskPlans(
            listOf(
                PendingTaskPlanEntity(
                    scope = scope,
                    taskId = taxesId,
                    day = "2026-12-25",
                    rank = 1000L,
                    estimate = 2,
                    editId = "edit-offline-1",
                    updatedAtMs = olderPlanEditMs,
                ),
            ),
        )
        val nonPlanOps = harness.queuedWallTimes().size

        val restarted = harness.startHealthy()
        assertEquals(nonPlanOps + 1, restarted.state.value.pendingCount)
        assertEquals(olderPlanEditMs, restarted.state.value.oldestPendingAtMs)
    }

    @Test
    fun locallyDeletedOfflineTaskDoesNotInflatePendingPlanCountOrOldestTimestamp() = runBlocking {
        val repo = harness.startHealthy()
        assertTrue(repo.addTask("Temp offline task"))
        val tempId = repo.state.value.tasks.single().id
        val scope = repo.state.value.taskWorkspace
        val olderPlanEditMs = 1_700_000_000_000L
        harness.timerDao().upsertTaskPlanMeta(
            TaskPlanMetaEntity(scope = scope, adopted = true, incarnation = "inc-offline-2"),
        )
        harness.timerDao().upsertPendingTaskPlans(
            listOf(
                PendingTaskPlanEntity(
                    scope = scope,
                    taskId = tempId,
                    day = "2026-12-25",
                    rank = 1000L,
                    estimate = null,
                    editId = "edit-temp-1",
                    updatedAtMs = olderPlanEditMs,
                ),
            ),
        )
        val restarted = harness.startHealthy()
        assertEquals(olderPlanEditMs, restarted.state.value.oldestPendingAtMs)

        restarted.deleteTask(tempId)
        val queuedWallTimes = harness.queuedWallTimes()
        assertEquals(queuedWallTimes.size, restarted.state.value.pendingCount)
        assertEquals(queuedWallTimes.min(), restarted.state.value.oldestPendingAtMs)
    }
}
