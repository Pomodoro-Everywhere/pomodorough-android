package me.egigoka.pomodorough.data

import android.app.Application
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.egigoka.pomodorough.ui.MainDispatcherRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV13: workspace actions now finish on another thread, so a tap made before the previous
 * one finishes must still act on the state that tap left behind. Each tap is launched from the
 * main looper's thread before the earlier ones finish, as rapid taps through the view model are.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV13TapOrderTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val workspaces = mutableListOf<CoreThreadWorkspace>()

    @After
    fun tearDown() = workspaces.forEach { it.close() }

    private fun workspace() = CoreThreadWorkspace().also(workspaces::add)

    @Test
    fun twoQuickToggleTapsStartAndThenPause() = runBlocking {
        val workspace = workspace()
        val repository = workspace.startProcess("Write report")

        List(2) { launch(start = CoroutineStart.UNDISPATCHED) { repository.toggleTimer() } }.joinAll()

        assertEquals(listOf(CommandType.Start, CommandType.Pause), workspace.queuedCommandTypes())
        assertEquals(TimerStatus.Paused, repository.state.value.timer?.status)
    }

    @Test
    fun threeQuickToggleTapsStartPauseAndResume() = runBlocking {
        val workspace = workspace()
        val repository = workspace.startProcess("Write report")

        List(3) { launch(start = CoroutineStart.UNDISPATCHED) { repository.toggleTimer() } }.joinAll()

        assertEquals(
            listOf(CommandType.Start, CommandType.Pause, CommandType.Resume),
            workspace.queuedCommandTypes(),
        )
        assertEquals(TimerStatus.Running, repository.state.value.timer?.status)
    }

    // Selecting a task retargets a running focus timer, and Skip finishes it; the burst must end
    // where the same taps made one after another end.
    @Test
    fun aMixedTimerAndTaskBurstEndsWhereTheSameTapsOneAfterAnotherEnd() = runBlocking {
        val burst = workspace()
        val oneByOne = workspace()
        val taps = mixedTimerAndTaskTaps()
        val burstRepository = burst.startProcess("A first", "B second")
        val oneByOneRepository = oneByOne.startProcess("A first", "B second")

        taps.map { tap -> launch(start = CoroutineStart.UNDISPATCHED) { tap(burstRepository) } }.joinAll()
        taps.forEach { tap -> tap(oneByOneRepository) }

        assertEquals(oneByOne.outcome(oneByOneRepository), burst.outcome(burstRepository))
        assertEquals(emptyList<String>(), burst.mainThreadOperations.toList())
    }

    private fun mixedTimerAndTaskTaps(): List<suspend (TimerRepository) -> Unit> = listOf(
        { it.selectTask(it.taskId("A first")) },
        { it.toggleTimer() },
        { it.selectTask(it.taskId("B second")) },
        { it.toggleTimer() },
        { it.finishTimer() },
    )

    // Duration and phase taps share one workspace lock: while a duration tap is inside its Core
    // reduction, a phase tap must not reach Core at all.
    @Test
    fun aPhaseTapDoesNotReachCoreWhileADurationTapIsInsideItsReduction() = runBlocking {
        val workspace = workspace()
        val repository = workspace.startProcess()
        workspace.blockNext("projection.apply.v2")
        val durationTap = launch(start = CoroutineStart.UNDISPATCHED) { repository.changeDuration(TimerPhase.Focus, 1) }
        assertTrue("the duration tap must reach Core", withContext(Dispatchers.IO) { workspace.awaitBlocked() })
        val before = workspace.dispatches.get()
        val phaseTap = launch(start = CoroutineStart.UNDISPATCHED) { repository.selectPhase(TimerPhase.ShortBreak) }
        withContext(Dispatchers.IO) { Thread.sleep(PhaseTapWindowMs) }
        val dispatchedWhileBlocked = workspace.dispatches.get() - before
        workspace.releaseBlocked()
        withTimeout(10_000) { joinAll(durationTap, phaseTap) }

        assertEquals("the phase tap must wait for the lock", 0, dispatchedWhileBlocked)
        assertEquals(TimerPhase.ShortBreak, repository.state.value.settings.selectedPhase)
        assertEquals(26 * 60_000L, workspace.queuedDurationMs(TimerPhase.Focus))
    }

    private companion object {
        // Long enough for an unlocked phase tap to reach Core from IO; an exclusion failure shows
        // as a dispatch inside this window.
        const val PhaseTapWindowMs = 500L
    }
}
