package me.egigoka.pomodorough.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private fun completionTaskId() = UUID.randomUUID().toString().replaceRange(14, 15, "8")

class TaskCompletionJournalTest {
    private val first = completionTaskId()
    private val second = completionTaskId()

    @Test
    fun editsAdvancePastRemoteTimeAndMigrationEvenIfTheClockMovesBack() {
        val stored = TaskCompletionJournal().edit(first, true, 100)
        val remote = TaskCompletionJournal().receive(
            TaskCompletionRequest(emptyList()), TaskCompletionResponse(stored.flags.values.toList()),
        )
        val reopened = remote.edit(first, false, 3)
        assertEquals(101L, reopened.flags.getValue(first).updatedAtMs)
        assertEquals(102L, reopened.edit(first, true, 101).flags.getValue(first).updatedAtMs)
        val migrated = TaskCompletionJournal().migrate(setOf(second))
        assertEquals(1L, migrated.edit(second, false, -20).flags.getValue(second).updatedAtMs)
    }

    @Test
    fun aStaleOrConflictingWinnerCannotRetireTheSubmittedEditOrReplaceAKnownWinner() {
        val submitted = TaskCompletion(first, true, "50000000-0000-4000-8000-000000000000", 60)
        val journal = TaskCompletionJournal(flags = mapOf(first to submitted), waiting = setOf(first))
        val request = journal.request(setOf(first))
        val acknowledged = journal.receive(request, TaskCompletionResponse(request.changes))
        val earlier = "40000000-0000-4000-8000-000000000000"
        val later = "60000000-0000-4000-8000-000000000000"
        listOf(
            submitted.copy(editId = later, updatedAtMs = 59),
            submitted.copy(editId = earlier),
            submitted.copy(done = false),
            submitted.copy(updatedAtMs = 61),
        ).forEach { invalid ->
            val response = TaskCompletionResponse(listOf(invalid))
            assertThrows(IllegalArgumentException::class.java) { journal.receive(request, response) }
            assertThrows(IllegalArgumentException::class.java) {
                acknowledged.receive(TaskCompletionRequest(emptyList()), response)
            }
        }
        val winner = submitted.copy(editId = later, done = false)
        val accepted = journal.receive(request, TaskCompletionResponse(listOf(winner)))
        assertTrue(accepted.waiting.isEmpty())
        assertEquals(winner, accepted.flags[first])
    }

    @Test
    fun zeroTimeIsReservedForImportingCompletedTasks() {
        val journal = TaskCompletionJournal()
        val edit = TaskCompletion(first, false, UUID.randomUUID().toString(), 0)
        assertThrows(IllegalArgumentException::class.java) {
            journal.receive(TaskCompletionRequest(emptyList()), TaskCompletionResponse(listOf(edit)))
        }
    }

    @Test
    fun aReopenWhileAnOlderEditIsInFlightSurvivesItsAcknowledgement() {
        val closed = TaskCompletionJournal().edit(first, true, 100)
        val request = closed.request(setOf(first))
        val reopened = closed.edit(first, false, 101)
        val received = reopened.receive(request, TaskCompletionResponse(request.changes))
        assertEquals(reopened, received)
        val secondRequest = received.request(setOf(first))
        val acknowledged = received.receive(secondRequest, TaskCompletionResponse(secondRequest.changes))
        assertTrue(acknowledged.waiting.isEmpty())
        assertTrue(acknowledged.completed.isEmpty())
        assertEquals(false, acknowledged.flags.getValue(first).done)
    }

    @Test
    fun serverResolutionWinsOverTheSubmittedEditButNotAnUnsentEdit() {
        val initial = TaskCompletionJournal().migrate(setOf(first, second))
        val request = initial.request(setOf(first))
        assertEquals(0L, request.changes.single().updatedAtMs)
        val remote = TaskCompletionJournal().edit(first, false, 7).edit(second, false, 8)
        val received = initial.receive(request, TaskCompletionResponse(remote.flags.values.toList()))
        assertEquals(setOf(second), received.waiting)
        assertEquals(setOf(second), received.completed)
        assertEquals(remote.flags.getValue(first), received.flags.getValue(first))
        assertEquals(received, received.migrate(setOf(first)))
    }

    @Test
    fun missingAcknowledgementAndDifferentIncarnationCannotRetireOrReplayAnEdit() {
        val local = TaskCompletionJournal().edit(first, true, 100)
        val account = local.bind("one")
        assertEquals(local.flags, account.flags)
        assertEquals(account, account.receive(account.request(setOf(first)), TaskCompletionResponse(emptyList())))
        assertEquals(TaskCompletionJournal(incarnation = "two"), account.bind("two"))
    }

    @Test
    fun requestsRespectServerLimitAndExcludeTasksOutsideTheSnapshot() {
        val ids = List(300) { completionTaskId() }.toSet()
        val initial = TaskCompletionJournal().migrate(ids + first)
        val sent = initial.request(ids)
        assertEquals(256, sent.changes.size)
        assertTrue(sent.changes.none { it.taskId == first })
        val updated = initial.receive(sent, TaskCompletionResponse(sent.changes))
        assertEquals(44, updated.request(ids).changes.size)
        assertTrue(first in updated.waiting)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TaskCompletionStoreTest {
    @Test
    fun replacingWorkspaceCannotResurrectLegacyFlags() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.getSharedPreferences("task-board", Context.MODE_PRIVATE)
        val task = FocusTask(completionTaskId(), "Write")
        preferences.edit().clear().putStringSet("completed", setOf(task.id)).commit()
        val store = TaskCompletionStore(preferences)
        store.open("account:new", listOf(task), reset = true)
        assertEquals(TaskCompletionJournal(), store.journal)
        val restarted = TaskCompletionStore(preferences)
        restarted.open("account:new", listOf(task))
        assertEquals(TaskCompletionJournal(), restarted.journal)
    }

    @Test
    fun localFlagsMigrateOnceSurviveRestartAndStayInsideTheAccount() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.getSharedPreferences("task-board", Context.MODE_PRIVATE)
        val task = FocusTask(completionTaskId(), "Write")
        val tasks = listOf(task)
        preferences.edit().clear().putStringSet("completed", setOf(task.id, "notInWorkspace")).commit()
        val local = TaskCompletionStore(preferences)
        local.open("device:here", tasks)
        val original = local.journal
        assertEquals(setOf(task.id), original.completed)
        assertEquals(0L, original.flags.getValue(task.id).updatedAtMs)
        val account = TaskCompletionStore(preferences)
        account.open("device:here", tasks)
        account.open("account:one", tasks, adoptLocal = true)
        assertEquals(original, account.journal)
        account.save(original.edit(task.id, false, 42))
        val restarted = TaskCompletionStore(preferences)
        restarted.open("account:one", tasks)
        assertEquals(account.journal, restarted.journal)
        assertTrue(restarted.journal.completed.isEmpty())
        assertEquals(setOf(task.id), restarted.journal.waiting)
        restarted.open("account:two", tasks)
        assertEquals(TaskCompletionJournal(), restarted.journal)
        restarted.open("device:here", tasks)
        assertEquals(TaskCompletionJournal(), restarted.journal)
    }
}
