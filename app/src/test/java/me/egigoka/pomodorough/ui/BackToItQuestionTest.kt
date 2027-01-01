package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** DESIGN §5: an ended break asks "Back to it?" and starts nothing by itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w360dp-h900dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BackToItQuestionTest {
    @get:Rule val compose = createComposeRule()

    private val tasks = listOf(FocusTask("write", "Write report"), FocusTask("read", "Read notes"))
    private val calls = mutableListOf<String>()
    private val actions = TimerHeroActions(
        onToggleTimer = { calls += "toggle" },
        onFinishTimer = { calls += "finish" },
        onCancelTimer = { calls += "cancel" },
        onStopSound = { calls += "stopSound" },
        onSelectTask = { calls += "select:$it" },
        onSelectPhase = { calls += "phase:$it" },
        onContinueFocus = { calls += "continue:$it" },
        onStopForNow = { calls += "stop" },
    )

    @Test
    fun continueStartsFocusOnTheSameTask() {
        show(timer(TimerPhase.ShortBreak, TimerStatus.Completed), selectedTaskId = "write")
        compose.onNodeWithText("Back to it?").assertExists()
        compose.onNodeWithText("Start focus").assertDoesNotExist()
        compose.onNodeWithText("Continue Write report").performClick()
        assertEquals(listOf("continue:write"), calls)
    }

    @Test
    fun withoutATaskContinueHasNoName() {
        show(timer(TimerPhase.LongBreak, TimerStatus.Completed), selectedTaskId = null)
        compose.onNodeWithText("Continue").performClick()
        assertEquals(listOf("continue:null"), calls)
    }

    @Test
    fun switchTaskStartsFocusOnTheChosenTask() {
        show(timer(TimerPhase.ShortBreak, TimerStatus.Completed), selectedTaskId = "write")
        compose.onNodeWithText("Switch task").performClick()
        compose.onNodeWithText("Read notes").performClick()
        assertEquals(listOf("continue:read"), calls)
    }

    @Test
    fun stopForNowClearsWithoutWarning() {
        show(timer(TimerPhase.ShortBreak, TimerStatus.Completed), selectedTaskId = "write")
        compose.onNodeWithText("Stop for now").performClick()
        assertEquals(listOf("stop"), calls)
    }

    @Test
    fun anEndedFocusKeepsTheExistingCompletedState() {
        show(timer(TimerPhase.Focus, TimerStatus.Completed), selectedTaskId = "write", next = TimerPhase.ShortBreak)
        compose.onNodeWithTag(BackToItTag).assertDoesNotExist()
        compose.onNodeWithText("Start short break").assertExists()
    }

    @Test
    fun aRunningBreakShowsItsSuggestionAndNoTaskChoice() {
        // "a" sums to 97, which picks the second row.
        show(timer(TimerPhase.ShortBreak, TimerStatus.Running, id = "a"), selectedTaskId = "write")
        compose.onNodeWithTag(BreakSuggestionTag).assertExists()
        compose.onNodeWithText("Drink some water.").assertExists()
        compose.onNodeWithTag(BackToItTag).assertDoesNotExist()
        compose.onNodeWithText("Write report").assertDoesNotExist()
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun todayDialSectionShowsBreakSuggestionAndBackToItQuestion() {
        val running = timer(TimerPhase.ShortBreak, TimerStatus.Running, id = "a")
        val runningState = heroState(running, selectedTaskId = "write")
        val ended = timer(TimerPhase.ShortBreak, TimerStatus.Completed)
        val endedState = heroState(ended, selectedTaskId = "write")
        val current = androidx.compose.runtime.mutableStateOf(runningState)
        compose.setContent {
            val appState = me.egigoka.pomodorough.data.AppState(
                ready = true,
                timer = current.value.timer,
                tasks = tasks,
                selectedTaskId = current.value.selectedTaskId,
            )
            PomodoroughTheme(darkTheme = false, breakTimer = current.value.timer) {
                TodayDialSection(appState, current.value, actions, dialSize = 220.dp)
            }
        }
        compose.onNodeWithTag(BreakSuggestionTag).assertExists()
        compose.onNodeWithText("Drink some water.").assertExists()
        compose.runOnIdle { current.value = endedState }
        compose.onNodeWithTag(BackToItTag).assertExists()
        compose.onNodeWithText("Continue Write report").performClick()
        assertEquals(listOf("continue:write"), calls)
    }

    @Test
    fun todayDialSectionShowsStopSoundAlongsideBackToItWhenBreakAlertIsActive() {
        val ended = timer(TimerPhase.ShortBreak, TimerStatus.Completed)
        val withAlert = heroState(ended, selectedTaskId = "write").copy(activeCompletionAlertTimerId = ended.id)
        val current = androidx.compose.runtime.mutableStateOf(withAlert)
        compose.setContent {
            val appState = me.egigoka.pomodorough.data.AppState(
                ready = true,
                timer = ended,
                completionAlertTimerId = current.value.activeCompletionAlertTimerId,
                tasks = tasks,
                selectedTaskId = "write",
            )
            PomodoroughTheme(darkTheme = false, breakTimer = ended) {
                TodayDialSection(appState, current.value, actions, dialSize = 220.dp)
            }
        }
        compose.onNodeWithTag(BackToItTag).assertExists()
        compose.onNodeWithText("Stop sound").assertExists().performClick()
        assertEquals(listOf("stopSound"), calls)

        compose.runOnIdle { current.value = withAlert.copy(activeCompletionAlertTimerId = null) }
        compose.onNodeWithTag(BackToItTag).assertExists()
        compose.onNodeWithText("Stop sound").assertDoesNotExist()
    }

    private fun heroState(timer: CanonicalTimer, selectedTaskId: String?, next: String = TimerPhase.Focus) =
        TimerHeroState(
            timer = timer,
            activeCompletionAlertTimerId = null,
            settings = TimerSettings(selectedPhase = next),
            longBreakProgress = 0,
            ready = true,
            tasks = tasks,
            selectedTaskId = selectedTaskId,
            mutationsEnabled = true,
        )

    private fun show(timer: CanonicalTimer, selectedTaskId: String?, next: String = TimerPhase.Focus) {
        val state = heroState(timer, selectedTaskId, next)
        compose.setContent { PomodoroughTheme(darkTheme = false, breakTimer = timer) { TimerHero(state, actions) } }
    }

    private fun timer(phase: String, status: String, id: String = "t-$phase") = CanonicalTimer(
        id = id,
        phase = phase,
        status = status,
        plannedDurationMs = 300_000L,
        elapsedAtAnchorMs = 0L,
        anchorAt = "2026-01-01T00:00:00Z",
    )
}
