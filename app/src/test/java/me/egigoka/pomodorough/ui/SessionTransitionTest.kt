package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w411dp-h914dp-port")
class SessionTransitionTest {
    @get:Rule val compose = createComposeRule()

    private val task = FocusTask("a", "Draft")
    private val focus = CanonicalTimer(
        id = "focus", phase = TimerPhase.Focus, status = TimerStatus.Paused, taskId = task.id,
        plannedDurationMs = 1_500_000, elapsedAtAnchorMs = 47_000, anchorAt = "2026-08-09T10:00:00Z",
    )
    private val row = HistoryItem(
        id = "history", timerId = focus.id, phase = focus.phase, status = TimerStatus.Completed,
        plannedDurationMs = focus.plannedDurationMs, elapsedMs = 47_000, taskId = task.id,
        endedAt = "2026-08-09T10:00:00Z",
    )
    private var state by mutableStateOf(AppState(
        ready = true, authStatus = AuthStatus.SignedOut, timer = focus, tasks = listOf(task),
        knownTasks = listOf(task), selectedTaskId = task.id,
    ))

    @Test
    fun earlyFinishWaitsForCoreHistoryThenAnnouncesCreditedTimeAndReadyBreak() {
        compose.setContent { PomodoroughTheme { StaticPomodoroughScreen(state) } }
        compose.runOnIdle {
            state = state.copy(timer = null, settings = TimerSettings(selectedPhase = TimerPhase.ShortBreak))
        }
        compose.onNodeWithText("credited", substring = true).assertDoesNotExist()
        compose.runOnIdle { state = state.copy(history = listOf(row)) }
        compose.onNodeWithText("47 seconds credited to Draft · 1 session. Start Short break · 5 min").assertExists()
    }

    @Test
    fun automaticBreakIdentifiesTheRunningPhaseAndCountsOnlyCompletedFocus() {
        compose.setContent { PomodoroughTheme { StaticPomodoroughScreen(state) } }
        compose.runOnIdle {
            val rest = focus.copy(
                id = "rest", phase = TimerPhase.LongBreak, plannedDurationMs = 900_000,
                status = TimerStatus.Running, taskId = null, elapsedAtAnchorMs = 0,
            )
            state = state.copy(timer = rest, history = listOf(
                row, row.copy(id = "first", timerId = "first"),
                row.copy(id = "stopped", timerId = "stopped", status = TimerStatus.Cancelled),
            ))
        }
        compose.onNodeWithText("47 seconds credited to Draft · 2 sessions. Long break started · 15 min").assertExists()
    }

    @Test
    fun cancelledFocusDoesNotShowCompletion() {
        compose.setContent { PomodoroughTheme { StaticPomodoroughScreen(state) } }
        compose.runOnIdle {
            state = state.copy(timer = null, history = listOf(row.copy(status = TimerStatus.Cancelled)))
        }
        compose.onNodeWithText("credited", substring = true).assertDoesNotExist()
    }
}
