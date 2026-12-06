package me.egigoka.pomodorough.data

import android.app.Application
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV21: a tap that ends an open undo window saves the delete before its own change, in the
 * same turn, ahead of the taps made after it. Each kind of tap that ends the window is burst with
 * a duration change and an autoStart change, and must stamp and show what the same taps show
 * one by one. Adopted from the R55-AV21 verifier's settle-order probe.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV21UndoWindowSettleTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val workspaces = mutableListOf<CoreThreadWorkspace>()

    @After
    fun tearDown() = workspaces.forEach { it.close() }

    @Test fun startingTheTimer() = assertDeleteComesFirst(TimerAtTap.Idle) { r, _ -> r.toggleTimer() }

    @Test fun pausingTheTimer() = assertDeleteComesFirst(TimerAtTap.Running) { r, _ -> r.toggleTimer() }

    @Test fun finishingTheTimer() = assertDeleteComesFirst(TimerAtTap.Running) { r, _ -> r.finishTimer() }

    @Test fun clearingTheTimer() = assertDeleteComesFirst(TimerAtTap.Running) { r, _ -> r.clearTimer() }

    @Test fun cancellingAndClearingTheTimer() =
        assertDeleteComesFirst(TimerAtTap.Running) { r, _ -> r.cancelAndClearTimer() }

    @Test fun selectingAPhase() = assertDeleteComesFirst(TimerAtTap.Idle) { r, _ -> r.selectPhase(TimerPhase.ShortBreak) }

    @Test fun selectingATask() = assertDeleteComesFirst(TimerAtTap.Idle) { r, ids -> r.selectTask(ids.getValue("B second")) }

    @Test fun selectingNoTask() = assertDeleteComesFirst(TimerAtTap.Idle) { r, _ -> r.selectTask(null) }

    @Test fun addingATask() = assertDeleteComesFirst(TimerAtTap.Idle) { r, _ -> r.addTask("E new") }

    @Test fun renamingATask() =
        assertDeleteComesFirst(TimerAtTap.Idle) { r, ids -> r.renameTask(ids.getValue("B second"), "B renamed") }

    @Test fun deletingAnotherTask() = assertDeleteComesFirst(TimerAtTap.Idle) { r, ids -> r.deleteTask(ids.getValue("D other")) }

    @Test fun completingTheWindow() = assertDeleteComesFirst(TimerAtTap.Idle) { r, _ -> r.completePendingTaskDeletion() }

    // Both deletes name D, looked up before either tap runs. The second finds D already gone
    // inside the lock and saves nothing, so the taps after it keep their places.
    @Test
    fun deletingATaskAnEarlierTapRemovedSavesNothing() = runBlocking {
        val taps = listOf(
            Tap { r, ids -> r.deleteTask(ids.getValue("D other")) },
            Tap { r, _ -> r.changeDuration(TimerPhase.ShortBreak, 1) },
            Tap { r, ids -> r.deleteTask(ids.getValue("D other")) },
            Tap { r, _ -> r.setAutoStart(true) },
        )

        val burst = tapAfterWindowOpens(TimerAtTap.Idle, taps, ::burst)

        assertEquals(tapAfterWindowOpens(TimerAtTap.Idle, taps, ::oneByOne), burst)
        assertEquals(
            listOf("task:delete:C doomed", "task:delete:D other", "duration:short_break", "autoStart:true"),
            burst.stamps,
        )
    }

    private fun assertDeleteComesFirst(timer: TimerAtTap, endsTheWindow: Tap) = runBlocking {
        val taps = listOf(
            endsTheWindow,
            Tap { r, _ -> r.changeDuration(TimerPhase.ShortBreak, 1) },
            Tap { r, _ -> r.setAutoStart(true) },
        )

        val burst = tapAfterWindowOpens(timer, taps, ::burst)

        assertEquals(tapAfterWindowOpens(timer, taps, ::oneByOne), burst)
        assertEquals("task:delete:C doomed", burst.stamps.first())
    }

    // Each run finishes its undo window before the next starts: deletion markers live in shared
    // preferences, so two windows open at the same time would end each other.
    private suspend fun tapAfterWindowOpens(
        timer: TimerAtTap,
        taps: List<Tap>,
        play: suspend (List<suspend () -> Unit>) -> Unit,
    ): Run {
        val workspace = CoreThreadWorkspace().also(workspaces::add)
        val repository = workspace.startProcess("A first", "B second", "C doomed", "D other")
        repository.selectTask(repository.taskId("A first"))
        if (timer == TimerAtTap.Running) repository.toggleTimer()
        val ids = repository.state.value.tasks.associate { it.title to it.id }
        val titles = ids.entries.associate { (title, id) -> id to title }
        repository.requestTaskDeletion(ids.getValue("C doomed"))
        val setup = workspace.stampOrder(titles).size

        play(taps.map { tap -> suspend { tap.on(repository, ids) } })
        repository.completePendingTaskDeletion()

        val state = repository.state.value
        return Run(
            stamps = workspace.stampOrder(titles).drop(setup),
            outcome = workspace.outcome(repository),
            tasks = state.tasks.map { it.title },
            autoStart = state.settings.autoStartBreaks,
        )
    }

    private suspend fun burst(taps: List<suspend () -> Unit>) = coroutineScope {
        taps.map { tap -> launch(start = CoroutineStart.UNDISPATCHED) { tap() } }.joinAll()
    }

    private suspend fun oneByOne(taps: List<suspend () -> Unit>) = taps.forEach { it() }

    private enum class TimerAtTap { Idle, Running }

    private fun interface Tap {
        suspend fun on(repository: TimerRepository, ids: Map<String, String>)
    }

    private data class Run(val stamps: List<String>, val outcome: List<Any?>, val tasks: List<String>, val autoStart: Boolean)
}
