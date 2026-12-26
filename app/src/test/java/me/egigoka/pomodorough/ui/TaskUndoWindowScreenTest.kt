package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.requestFocus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import me.egigoka.pomodorough.data.FocusTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w390dp-h844dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TaskUndoWindowScreenTest {
    @get:Rule val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())
    @get:Rule val compose = createComposeRule()
    private val restoration by lazy { StateRestorationTester(compose) }
    private lateinit var viewModel: PomodoroughViewModel

    @Test
    fun leavingTodayCommitsDeleteAndClosesSnackbar() {
        val repository = render(twoTasks)
        deleteTaskFromToday("Alpha")
        compose.onNodeWithText("Deleted “Alpha”").assertExists()
        assertEquals(emptyList<String>(), repository.deletions)

        compose.onNodeWithTag(SettingsButtonTag).performClick()
        compose.waitForIdle()

        assertEquals(listOf("task-alpha"), repository.deletions)
        compose.onNodeWithText("Deleted “Alpha”").assertDoesNotExist()
        compose.onNodeWithText("Undo").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-w1280dp-h800dp-land")
    fun wideTodayKeepsTheUndoWindow() {
        val repository = render(twoTasks)
        deleteTaskFromToday("Alpha")
        compose.onNodeWithText("Deleted “Alpha”").assertExists()
        compose.mainClock.advanceTimeBy(LongWait)
        compose.waitForIdle()

        assertEquals(emptyList<String>(), repository.deletions)
        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithText("Alpha").assertExists()
        assertEquals(emptyList<String>(), repository.deletions)
    }

    @Test
    @Config(qualifiers = "en-w1280dp-h800dp-land")
    fun leavingWideTodayCommitsDeleteAndClosesSnackbar() {
        val repository = render(twoTasks)
        deleteTaskFromToday("Alpha")
        compose.onNodeWithText("Deleted “Alpha”").assertExists()
        assertEquals(emptyList<String>(), repository.deletions)

        compose.onNodeWithTag(SettingsButtonTag).performClick()
        compose.waitForIdle()

        assertEquals(listOf("task-alpha"), repository.deletions)
        compose.onNodeWithText("Undo").assertDoesNotExist()
    }

    @Test
    fun undoSnackbarStaysOnTodayUntilUndo() {
        val repository = render(twoTasks)
        deleteTaskFromToday("Alpha")
        compose.onNodeWithText("Deleted “Alpha”").assertExists()

        compose.mainClock.advanceTimeBy(LongWait)
        compose.waitForIdle()

        assertEquals(emptyList<String>(), repository.deletions)
        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithText("Alpha").assertExists()
        assertEquals(emptyList<String>(), repository.deletions)
    }

    @Test
    fun lastTaskRowScrollsClearOfUndoSnackbar() {
        render(manyTasks)
        deleteTaskFromToday("Task 1")
        compose.onNodeWithText("Deleted “Task 1”").assertExists()

        compose.onNodeWithTag(TodayPhoneLayoutTag).performScrollToNode(hasText("Task $TaskCount"))
        compose.waitForIdle()

        val lastRowBottom = compose.onNodeWithText("Task $TaskCount")
            .fetchSemanticsNode().boundsInRoot.bottom
        val snackbarTop = compose.onNode(snackbar).fetchSemanticsNode().boundsInRoot.top
        assertTrue(
            "last row ends at $lastRowBottom px, under the snackbar that starts at $snackbarTop px",
            lastRowBottom <= snackbarTop,
        )
    }

    @Test
    fun rotationKeepsTheUndoWindowAndARealStopEndsIt() {
        val repository = render(twoTasks)
        deleteTaskFromToday("Alpha")
        compose.onNodeWithText("Deleted “Alpha”").assertExists()

        viewModel.endUndoWindowOnStop(changingConfigurations = true)
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()

        assertEquals("deletes committed by a rotation", emptyList<String>(), repository.deletions)
        compose.onNodeWithText("Deleted “Alpha”").assertExists()
        compose.onNodeWithText("Undo").assertExists()

        viewModel.endUndoWindowOnStop(changingConfigurations = false)
        assertEquals(listOf("task-alpha"), repository.deletions)
    }

    @Test
    fun keyboardDeleteMovesFocusToUndo() {
        render(twoTasks, inputMode = InputMode.Keyboard)
        compose.onNodeWithText("Alpha").performClick()
        val more = compose.onNodeWithContentDescription("More actions for Alpha")
        more.requestFocus()
        more.assertIsFocused()
        more.performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()

        compose.onNode(hasText("Undo") and hasClickAction()).assertIsFocused()
    }

    private fun deleteTaskFromToday(title: String) {
        compose.onNodeWithText(title).performClick()
        compose.onNodeWithContentDescription("More actions for $title").performClick()
        compose.onNodeWithText("Delete").performClick()
    }

    private fun render(
        tasks: List<FocusTask>,
        inputMode: InputMode = InputMode.Touch,
    ): DeletionRecordingRepository {
        val repository = DeletionRecordingRepository(tasks)
        viewModel = PomodoroughViewModel(repository)
        restoration.setContent {
            CompositionLocalProvider(LocalInputModeManager provides FixedInputMode(inputMode)) { Screen() }
        }
        return repository
    }

    @Composable
    private fun Screen() {
        val state by viewModel.state.collectAsState()
        PomodoroughTheme(darkTheme = false) {
            PomodoroughScreen(
                state = state, onSignIn = {}, onLogout = {}, onResetLocalAccount = {}, onRefresh = {},
                onToggleTimer = {}, onFinishTimer = {}, onCancelTimer = {}, onSelectPhase = {},
                onChangeDuration = { _, _ -> }, onSetAutoStart = {}, onSelectTask = {},
                onAddTask = { _, _ -> }, onDeleteTask = viewModel::requestTaskDeletion, onResolveHistory = {},
                onRecoverHistoryResolution = {}, onConfirmAccountSwitch = {}, onCancelAccountSwitch = {},
                onDismissConflict = {}, onDismissNotice = {}, onSetReplicationMode = {},
                onCreateIrohRoom = {}, onJoinIrohRoom = {}, onLeaveIrohRoom = {},
                onRefreshIrohInvite = {}, onSyncIrohNow = {}, onShareIrohInvite = {},
                onRetryStartup = {},
                taskEditing = TaskEditingActions(
                    pendingDeletion = viewModel.pendingTaskDeletion,
                    onUndoDeletion = viewModel::undoTaskDeletion,
                    onConfirmDeletion = viewModel::confirmTaskDeletion,
                ),
            )
        }
    }

    private class FixedInputMode(override val inputMode: InputMode) : InputModeManager {
        override fun requestInputMode(inputMode: InputMode): Boolean = inputMode == this.inputMode
    }

    private companion object {
        const val LongWait = 60_000L
        const val TaskCount = 12
        val twoTasks = listOf(FocusTask("task-alpha", "Alpha"), FocusTask("task-beta", "Beta"))
        val manyTasks = (1..TaskCount).map { FocusTask("task-$it", "Task $it") }
        val snackbar = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite) and
            hasAnyDescendant(hasText("Undo"))
    }
}
