package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import java.time.Instant
import java.time.ZoneOffset
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TimerPickerTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun endTimeFollowsRunningAnchorAndUsesCoreDestinationOnlyOnSameDay() {
        val now = Instant.parse("2026-12-01T23:50:00Z")
        val timer = CanonicalTimer("id", TimerPhase.Focus, TimerStatus.Running, 600000, 60000, now.toString())
        val state = timerHeroState(AppState(timer = timer, skipDestinationPhase = TimerPhase.LongBreak), true)
        val end = now.plusSeconds(540)
        assertEquals(end, runningDeadline(timer))
        assertNull(runningDeadline(timer.copy(status = TimerStatus.Paused)))
        assertEquals(end.plusSeconds(30), runningDeadline(timer.copy(anchorAt = now.plusSeconds(30).toString())))
        assertNull(skipDestinationPhase(state))
        assertEquals(TimerPhase.LongBreak, upcomingBreak(state, end, now, ZoneOffset.UTC))
        assertNull(upcomingBreak(state, end.plusSeconds(60), now, ZoneOffset.UTC))
        val onBreak = state.copy(timer = timer.copy(phase = TimerPhase.ShortBreak))
        assertNull(upcomingBreak(onBreak, end, now, ZoneOffset.UTC))
    }

    @Test
    fun miniTimerShowsActiveTaskAndFollowsStatusAndBreaks() {
        val timer = CanonicalTimer("id", TimerPhase.Focus, TimerStatus.Running, 600000, 0, Instant.now().toString(), "a")
        val state = mutableStateOf(AppState(
            ready = true, timer = timer, selectedTaskId = "b",
            tasks = listOf(FocusTask("b", "Next")), knownTasks = listOf(FocusTask("a", "Current")),
        ))
        var opened = false
        compose.setContent {
            MaterialTheme {
                MiniTimer(state.value, true, { state.value = state.value.copy(timer = timer.copy(status = TimerStatus.Paused)) }) {
                    opened = true
                }
            }
        }
        compose.onNodeWithText("Current").assertExists()
        compose.onNodeWithText("Next").assertDoesNotExist()
        compose.onNodeWithText("Pause").performClick()
        compose.onNodeWithText("Resume").assertExists()
        compose.onNodeWithTag("miniTimer.clock").performClick()
        assertEquals(true, opened)
        compose.runOnIdle { state.value = state.value.copy(timer = timer.copy(phase = TimerPhase.ShortBreak)) }
        compose.onNodeWithText("Current").assertDoesNotExist()
        compose.onNodeWithText("Short break").assertExists()
        compose.runOnIdle { state.value = state.value.copy(timer = null) }
        compose.onNodeWithTag("miniTimer.clock").assertDoesNotExist()
    }

    @Test
    fun createKeepsRejectedDraftAndClosesOnKeyboardRetry() {
        val attempts = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                TaskSelector(TaskSelectorState(emptyList(), null, true), {}) { title, result ->
                    attempts.add(title)
                    result(attempts.size == 2)
                }
            }
        }
        compose.onNodeWithText("No task").performClick()
        compose.onNodeWithText("New task").performClick()
        compose.onNodeWithText("Create").assertIsNotEnabled()
        compose.onNodeWithText("Task name").performTextInput("Write notes")
        compose.onNodeWithText("Create").performClick()
        compose.onNodeWithText("Write notes").performImeAction()
        compose.onNodeWithText("Create").assertDoesNotExist()
        assertEquals(listOf("Write notes", "Write notes"), attempts)
    }
}
