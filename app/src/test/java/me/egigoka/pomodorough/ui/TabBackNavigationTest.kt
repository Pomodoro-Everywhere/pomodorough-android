package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.TaskDailySummary
import me.egigoka.pomodorough.data.TodayPlannedTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w411dp-h914dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TabBackNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var renameCancels = 0

    @Test
    fun backFromMountainsAndSettingsReturnsToToday() {
        render()
        compose.onNodeWithTag(PrimaryBottomBarTag).assertExists()
        compose.onNodeWithTag(MountainsTabTag).performClick()
        compose.onNodeWithTag(MountainsScreenTag).assertExists()
        compose.onNodeWithTag(PrimaryBottomBarTag).assertExists()
        pressBack()
        compose.onNodeWithTag(TodayPhoneLayoutTag).assertExists()

        compose.onNodeWithTag(SettingsButtonTag).performClick()
        compose.onNodeWithTag(SettingsScreenTag).assertExists()
        compose.onNodeWithTag(PrimaryBottomBarTag).assertDoesNotExist()
        pressBack()
        compose.onNodeWithTag(TodayPhoneLayoutTag).assertExists()
        compose.onNodeWithTag(PrimaryBottomBarTag).assertExists()
    }

    @Test
    fun backOnTodayIsLeftToTheSystem() {
        render()
        compose.onNodeWithTag(TodayPhoneLayoutTag).assertExists()
        assertFalse(compose.activity.onBackPressedDispatcher.hasEnabledCallbacks())
    }

    @Test
    fun backWhileRenamingCancelsTheRenameOnToday() {
        render()
        compose.onNodeWithText("Alpha").performClick()
        compose.onNodeWithContentDescription("More actions for Alpha").performClick()
        compose.onNodeWithText("Rename").performClick()
        compose.onNode(renameField).assertExists()

        pressBack()
        assertEquals(1, renameCancels)
        compose.onNode(renameField).assertDoesNotExist()
        compose.onNodeWithTag(TodayPhoneLayoutTag).assertExists()
    }

    private val renameField = hasSetTextAction() and hasText("Alpha")

    private fun render() {
        val task = FocusTask("task-alpha", "Alpha")
        val state = AppState(
            ready = true,
            authStatus = AuthStatus.SignedOut,
            tasks = listOf(task),
            taskSummaries = listOf(TaskDailySummary(task, 0, 0L)),
            todayPlan = listOf(TodayPlannedTask(taskId = task.id)),
        )
        compose.setContent {
            var editing by remember { mutableStateOf<String?>(null) }
            PomodoroughTheme(darkTheme = false) {
                StaticPomodoroughScreen(
                    state,
                    TaskEditingActions(
                        editingTaskId = editing,
                        onBeginRename = { editing = it },
                        onCancelRename = { editing = null; renameCancels++ },
                    ),
                )
            }
        }
    }

    private fun pressBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }
}
