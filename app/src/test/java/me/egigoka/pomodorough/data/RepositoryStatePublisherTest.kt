package me.egigoka.pomodorough.data

import me.egigoka.pomodorough.data.iroh.IrohNetworkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class RepositoryStatePublisherTest {
    @Test
    fun publicationMapsProjectionQueuesAndStableTaskOrder() {
        val publisher = RepositoryStatePublisher()
        val timer = timer("owned")

        publisher.publish(publication(
            projection = TimerProjection(timer, emptyList()),
            knownTasks = listOf(
                FocusTask("2", "Beta"),
                FocusTask("1", "Alpha"),
            ),
            pendingCounts = listOf(1, 2, 0),
        ))

        assertEquals(timer, publisher.state.value.timer)
        assertEquals(listOf("Alpha", "Beta"), publisher.state.value.knownTasks.map(FocusTask::title))
        assertEquals(3, publisher.state.value.pendingCount)
        assertEquals(SyncStatus.Queued, publisher.state.value.syncStatus)
    }

    // The task list order is a Shared Core decision. The publisher shows the list as it arrives.
    @Test
    fun publicationKeepsTheSharedCoreTaskListOrder() {
        val publisher = RepositoryStatePublisher()
        val coreOrder = listOf("apple", "Banana", "Bulk task 2", "Bulk task 10")
            .mapIndexed { index, title -> FocusTask("task-${3 - index}", title) }

        listOf(coreOrder, coreOrder.reversed()).forEach { tasks ->
            publisher.publish(publication(tasks = tasks))

            assertEquals(tasks, publisher.state.value.tasks)
            assertEquals(tasks, publisher.state.value.taskSummaries.map(TaskDailySummary::task))
        }
    }

    @Test
    fun conflictPrecedesOfflineAndAlarmEventPreservesOtherState() {
        val publisher = RepositoryStatePublisher()
        publisher.publish(publication(
            ready = true,
            online = false,
            historyResolution = HistoryResolutionState(1, 2),
            notice = "keep",
        ))

        assertEquals(SyncStatus.Conflict, publisher.state.value.syncStatus)

        publisher.accept(AlarmCoordinatorEvent.CompletionAlertChanged("timer-1"))
        assertEquals("timer-1", publisher.state.value.completionAlertTimerId)
        assertEquals("keep", publisher.state.value.notice)

        publisher.accept(AlarmCoordinatorEvent.CompletionAlertChanged(null))
        assertNull(publisher.state.value.completionAlertTimerId)
    }

    @Test
    fun unchangedTasksAndHistoryReuseCachedSummariesAndKnownTasks() {
        val publisher = RepositoryStatePublisher()
        val tasks = listOf(FocusTask("task-1", "Beta"), FocusTask("task-2", "Alpha"))
        val known = linkedMapOf("task-1" to tasks[0], "task-2" to tasks[1])
        val history = listOf(
            HistoryItem(
                id = "hist-1",
                timerId = "timer-1",
                phase = TimerPhase.Focus,
                status = TimerStatus.Completed,
                plannedDurationMs = 1_500_000L,
                completedAt = java.time.Instant.now().toString(),
                endedAt = java.time.Instant.now().toString(),
                elapsedMs = 1_500_000L,
                taskId = "task-1",
            ),
        )
        val projection = TimerProjection(timer("owned"), history)

        publisher.publish(publication(projection = projection, tasks = tasks, knownTasks = known.values, notice = "one"))
        val firstKnown = publisher.state.value.knownTasks
        val firstSummaries = publisher.state.value.taskSummaries

        publisher.publish(publication(projection = projection, tasks = tasks, knownTasks = known.values, notice = "two"))
        assertSame(firstKnown, publisher.state.value.knownTasks)
        assertSame(firstSummaries, publisher.state.value.taskSummaries)

        val updatedTasks = tasks + FocusTask("task-3", "Gamma")
        publisher.publish(publication(projection = projection, tasks = updatedTasks, knownTasks = updatedTasks))
        assertNotSame(firstKnown, publisher.state.value.knownTasks)
        assertNotSame(firstSummaries, publisher.state.value.taskSummaries)
        assertEquals(3, publisher.state.value.taskSummaries.size)
    }

    private fun publication(
        ready: Boolean = true,
        projection: TimerProjection = TimerProjection(null, emptyList()),
        tasks: List<FocusTask> = emptyList(),
        knownTasks: Collection<FocusTask> = emptyList(),
        pendingCounts: List<Int> = emptyList(),
        online: Boolean = true,
        historyResolution: HistoryResolutionState? = null,
        notice: String? = null,
    ) = RepositoryPublication(
        ready = ready,
        authStatus = AuthStatus.SignedOut,
        localAccountResetRequired = false,
        user = null,
        projection = projection,
        completionAlertTimerId = null,
        tasks = tasks,
        knownTasks = knownTasks,
        selectedTaskId = null,
        settings = TimerSettings(),
        pendingCounts = pendingCounts,
        online = online,
        syncing = false,
        retrying = false,
        historyResolution = historyResolution,
        accountSwitch = null,
        conflict = null,
        notice = notice,
        deviceId = "device",
        network = IrohNetworkState(),
    )

    private fun timer(id: String) = CanonicalTimer(
        id = id,
        phase = TimerPhase.Focus,
        status = TimerStatus.Running,
        plannedDurationMs = 1_500_000,
        elapsedAtAnchorMs = 0,
        anchorAt = "2026-01-01T00:00:00Z",
    )
}
