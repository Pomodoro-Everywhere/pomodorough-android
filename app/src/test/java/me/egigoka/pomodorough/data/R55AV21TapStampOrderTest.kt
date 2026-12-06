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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV21: taps made before the earlier ones finish must commit, and take their sync stamps, in
 * tap order. Each burst is launched from the main looper's thread before the earlier taps finish,
 * as rapid taps through the view model are, and is compared with the same taps made one by one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV21TapStampOrderTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    private val workspaces = mutableListOf<CoreThreadWorkspace>()

    @After
    fun tearDown() = workspaces.forEach { it.close() }

    private fun workspace() = CoreThreadWorkspace().also(workspaces::add)

    // The P1a' probe of the R55-AV13 verifier: durations and selections share one stamp order.
    @Test
    fun durationAndTaskTapsTakeSyncStampsInTapOrder() = runBlocking {
        val run = BurstAndOneByOne(workspace(), workspace(), "A first", "B second").start()

        run.tap(durationAndTaskTaps())

        assertEquals(run.oneByOneStampOrder(), run.burstStampOrder())
        val order = run.burstStampOrder()
        assertTrue(order.lastIndexOf("select:A first") < order.indexOf("duration:short_break"))
        assertTrue(order.lastIndexOf("select:B second") < order.indexOf("duration:focus"))
    }

    private fun durationAndTaskTaps(): List<suspend (TimerRepository) -> Unit> = listOf(
        { it.changeDuration(TimerPhase.Focus, 1) },
        { it.selectTask(it.taskId("A first")) },
        { it.changeDuration(TimerPhase.ShortBreak, 2) },
        { it.selectTask(it.taskId("B second")) },
        { it.changeDuration(TimerPhase.Focus, 3) },
        { it.selectTask(null) },
    )

    // Every tap that ends the undo window is followed by a tap that never ends it. Both must keep
    // their order: the stamps, and the duration change refused while the timer runs.
    @Test
    fun everyKindOfTapKeepsItsPlaceBehindAnEarlierOne() = runBlocking {
        val run = BurstAndOneByOne(workspace(), workspace(), "A first", "B second", "D fourth").start()

        run.tap(everyKindOfTap())

        assertEquals(run.oneByOneStampOrder(), run.burstStampOrder())
        assertEquals(run.oneByOne.outcome(run.oneByOneRepository), run.burst.outcome(run.burstRepository))
    }

    private fun everyKindOfTap(): List<suspend (TimerRepository) -> Unit> = listOf(
        { it.changeDuration(TimerPhase.Focus, 1) },
        { it.selectTask(it.taskId("A first")) },
        { it.setAutoStart(true) },
        { it.addTask("C third") },
        { it.changeDuration(TimerPhase.ShortBreak, 1) },
        { it.renameTask(it.taskId("B second"), "B renamed") },
        { it.setAutoStart(false) },
        { it.requestTaskDeletion(it.taskId("A first")) },
        { it.selectPhase(TimerPhase.ShortBreak) },
        { it.toggleTimer() },
        { it.changeDuration(TimerPhase.ShortBreak, 1) },
        { it.toggleTimer() },
        { it.setAutoStart(true) },
        { it.finishTimer() },
        { it.setAutoStart(false) },
        { it.clearTimer() },
        { it.changeDuration(TimerPhase.Focus, 1) },
        { it.selectPhase(TimerPhase.Focus) },
        { it.toggleTimer() },
        { it.cancelAndClearTimer() },
        { it.changeDuration(TimerPhase.Focus, -1) },
        { it.deleteTask(it.taskId("D fourth")) },
        { it.setAutoStart(true) },
    )

    // The tap that ends an open undo window saves the delete and its own change in one turn. One
    // workspace only: deletion markers live in shared preferences, so a second workspace with its
    // own open window would replay or settle this one's marker.
    @Test
    fun aTapThatEndsTheUndoWindowSavesTheDeleteAndItsChangeInPlace() = runBlocking {
        val workspace = workspace()
        val repository = workspace.startProcess("A first", "B second")
        val titles = repository.state.value.tasks.associate { it.id to it.title }
        repository.requestTaskDeletion(repository.taskId("A first"))
        val taps: List<suspend (TimerRepository) -> Unit> = listOf(
            { it.changeDuration(TimerPhase.Focus, 1) },
            { it.selectTask(null) },
            { it.setAutoStart(true) },
        )

        taps.map { tap -> launch(start = CoroutineStart.UNDISPATCHED) { tap(repository) } }.joinAll()

        val inTapOrder = listOf("duration:focus", "task:delete:A first", "select:null", "autoStart:true")
        assertEquals(inTapOrder, workspace.stampOrder(titles).filter { it in inTapOrder })
    }

    private class BurstAndOneByOne(
        val burst: CoreThreadWorkspace,
        val oneByOne: CoreThreadWorkspace,
        private vararg val taskTitles: String,
    ) {
        lateinit var burstRepository: TimerRepository
        lateinit var oneByOneRepository: TimerRepository
        private val titles = HashMap<String, String>()

        suspend fun start(): BurstAndOneByOne = apply {
            burstRepository = burst.startProcess(*taskTitles)
            oneByOneRepository = oneByOne.startProcess(*taskTitles)
            remember()
        }

        // The burst finishes before the one-by-one taps start: both workspaces share the deletion
        // markers in preferences, so their undo windows must not be open at the same time.
        suspend fun tap(taps: List<suspend (TimerRepository) -> Unit>) = coroutineScope {
            taps.map { tap -> launch(start = CoroutineStart.UNDISPATCHED) { tap(burstRepository) } }.joinAll()
            taps.forEach { tap -> tap(oneByOneRepository) }
            remember()
        }

        suspend fun burstStampOrder() = burst.stampOrder(titles)

        suspend fun oneByOneStampOrder() = oneByOne.stampOrder(titles)

        private fun remember() {
            for (repository in listOf(burstRepository, oneByOneRepository)) {
                repository.state.value.tasks.forEach { titles[it.id] = it.title }
            }
        }
    }
}
