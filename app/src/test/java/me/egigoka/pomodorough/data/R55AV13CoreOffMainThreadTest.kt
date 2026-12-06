package me.egigoka.pomodorough.data

import android.app.Application
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.ui.MainDispatcherRule
import me.egigoka.pomodorough.ui.PomodoroughViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV13: a tap must not run the Shared Core reduction on the main thread. Under Robolectric
 * the test thread is the main looper's thread, so every action below is called from the main
 * thread, as the view model's Main.immediate scope calls it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV13CoreOffMainThreadTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val workspace = CoreThreadWorkspace()

    @After
    fun tearDown() = workspace.close()

    @Test
    fun durationTapRunsCoreOffTheMainThread() = runBlocking {
        val repository = workspace.startProcess()
        val before = workspace.dispatches.get()

        repository.changeDuration(TimerPhase.Focus, 1)

        assertTrue("the tap must reach Core", workspace.dispatches.get() > before)
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
        assertEquals(26, repository.focusMinutes())
    }

    @Test
    fun stepperTapsThroughTheViewModelLeaveTheMainThreadAndEndAtTheLastValue() = runBlocking {
        val repository = workspace.startProcess()
        val viewModel = PomodoroughViewModel(repository)

        repeat(5) { viewModel.changeDuration(TimerPhase.Focus, 1) }

        withTimeout(10_000) { repository.state.first { it.settings.focusMinutes() == 30 } }
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
        assertEquals(30 * 60_000L, workspace.queuedDurationMs(TimerPhase.Focus))
    }

    // Each tap is launched before the earlier ones finish, as rapid taps are. The visible value
    // follows the taps in order and never goes back to an earlier one.
    @Test
    fun rapidTapsCommitInTapOrderAndNoEarlierResultOverwritesALaterTap() = runBlocking {
        val repository = workspace.startProcess()
        val seen = CopyOnWriteArrayList<Int>()
        val collector = launch(Dispatchers.Unconfined) {
            repository.state.map { it.settings.focusMinutes() }.distinctUntilChanged().collect { seen += it }
        }

        listOf(1, 2, 3, -1).map { delta ->
            launch(start = CoroutineStart.UNDISPATCHED) { repository.changeDuration(TimerPhase.Focus, delta) }
        }.joinAll()
        collector.cancel()

        assertEquals(listOf(25, 26, 28, 31, 30), seen.toList())
        assertEquals(30 * 60_000L, workspace.queuedDurationMs(TimerPhase.Focus))
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
    }

    // The duration queue keeps one operation per phase. The phase tapped last carries the newest
    // clock stamp, so other devices apply the taps in the order the user made them.
    @Test
    fun theOfflineQueueHoldsTheLastTapOfEachPhaseInTapOrder() = runBlocking {
        val repository = workspace.startProcess()

        listOf(TimerPhase.Focus, TimerPhase.ShortBreak, TimerPhase.Focus).map { phase ->
            launch(start = CoroutineStart.UNDISPATCHED) { repository.changeDuration(phase, 1) }
        }.joinAll()

        val queued = workspace.queuedDurations().associateBy { it.phase }
        assertEquals(27 * 60_000L, queued.getValue(TimerPhase.Focus).durationMs)
        assertEquals(6 * 60_000L, queued.getValue(TimerPhase.ShortBreak).durationMs)
        val focusStamp = queued.getValue(TimerPhase.Focus).let { it.hlcWallMs to it.hlcCounter }
        val breakStamp = queued.getValue(TimerPhase.ShortBreak).let { it.hlcWallMs to it.hlcCounter }
        assertTrue("the last tap must carry the newest stamp", compareValuesBy(focusStamp, breakStamp,
            { it.first }, { it.second }) > 0)
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
    }

    @Test
    fun aCoreFailureOnATapStillSurfacesAsTheCoreNotice() = runBlocking {
        val repository = workspace.startProcess()
        workspace.refuseProjections = true

        repository.changeDuration(TimerPhase.Focus, 1)

        assertTrue("the refusal must have been thrown", workspace.refusals.get() > 0)
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
        assertEquals(workspace.context.getString(R.string.shared_core_invalid_output), repository.state.value.notice)
        assertEquals(25, repository.focusMinutes())
        assertEquals(null, workspace.queuedDurationMs(TimerPhase.Focus))
    }

    @Test
    fun noTimerOrTaskActionRunsCoreOnTheMainThread() = runBlocking {
        val repository = workspace.startProcess()
        val offenders = linkedMapOf<String, List<String>>()
        val dispatchesBefore = workspace.dispatches.get()
        for ((name, action) in timerAndTaskActions(repository)) {
            workspace.mainThreadOperations.clear()
            action()
            // R55-AV17: the title identity of add and rename is derived off the main thread too.
            val onMain = workspace.mainThreadOperations.toList()
            if (onMain.isNotEmpty()) offenders[name] = onMain
        }
        assertTrue("the actions must reach Core", workspace.dispatches.get() > dispatchesBefore)
        assertEquals(emptyMap<String, List<String>>(), offenders)
    }

    private fun timerAndTaskActions(repository: TimerRepository): List<Pair<String, suspend () -> Unit>> = listOf(
        "initialize" to { repository.initialize() },
        "selectPhase" to { repository.selectPhase(TimerPhase.ShortBreak) },
        "selectPhase focus" to { repository.selectPhase(TimerPhase.Focus) },
        "setAutoStart" to { repository.setAutoStart(true) },
        "addTask" to { repository.addTask("Write report") },
        "selectTask" to { repository.selectTask(repository.state.value.tasks.first().id) },
        "renameTask" to { repository.renameTask(repository.state.value.tasks.first().id, "Write summary") },
        "toggleTimer start" to { repository.toggleTimer() },
        "toggleTimer pause" to { repository.toggleTimer() },
        "toggleTimer resume" to { repository.toggleTimer() },
        "finishTimer" to { repository.finishTimer() },
        "finishExpiredTimer" to { repository.finishExpiredTimer() },
        "clearTimer" to { repository.clearTimer() },
        "toggleTimer start again" to { repository.toggleTimer() },
        "cancelAndClearTimer" to { repository.cancelAndClearTimer() },
        "requestTaskDeletion" to { repository.requestTaskDeletion(repository.state.value.tasks.first().id) },
        "undoTaskDeletion" to { repository.undoTaskDeletion() },
        "completePendingTaskDeletion" to {
            repository.requestTaskDeletion(repository.state.value.tasks.first().id)
            repository.completePendingTaskDeletion()
        },
        "addTask again" to { repository.addTask("Plan week") },
        "deleteTask" to { repository.deleteTask(repository.state.value.tasks.first().id) },
        "refresh" to { repository.refresh() },
        "dismissNotice" to { repository.dismissNotice() },
        "dismissConflict" to { repository.dismissConflict() },
        "onForeground" to { repository.onForeground() },
        "onBackground" to { repository.onBackground() },
    )

    private fun TimerRepository.focusMinutes() = state.value.settings.focusMinutes()

    private fun TimerSettings.focusMinutes() = (effectiveDurationsMs().focus / 60_000L).toInt()
}
