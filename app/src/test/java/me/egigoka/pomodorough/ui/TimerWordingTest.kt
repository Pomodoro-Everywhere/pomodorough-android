package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.CanonicalTimer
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

/**
 * AND-24: the timer screen uses one word per state. The landscape header
 * names the phase only, the dial omits redundant idle labels, and the Network headings use the same "room" as their buttons.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TimerWordingTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun landscapeHeaderNamesThePhaseWithoutAnActionWord() {
        compose.setContent { PomodoroughTheme(darkTheme = false) { LandscapeReadoutHeader(TimerPhase.ShortBreak, Color.Black) } }

        compose.onNodeWithText("SHORT BREAK", useUnmergedTree = true).assertExists()
        listOf("RESET", "RECOVER", "WORK").forEach { routeWord ->
            assertEquals(routeWord, 0, compose.onAllNodes(hasText(routeWord, substring = true), useUnmergedTree = true).fetchSemanticsNodes().size)
        }
    }

    @Test
    fun completedTimerOmitsIdleChip() = assertChipSymbol(timer(TimerStatus.Completed), null)

    @Test
    fun cancelledTimerOmitsIdleChip() = assertChipSymbol(timer(TimerStatus.Cancelled), null)

    @Test
    fun timerThatNeverRanOmitsIdleChip() = assertChipSymbol(null, null)

    @Test
    fun pausedTimerShowsPauseSymbol() = assertChipSymbol(timer(TimerStatus.Paused), "timer_pause")

    @Test
    fun runningTimerShowsPlaySymbol() = assertChipSymbol(timer(TimerStatus.Running), "timer_play")

    @Test
    fun networkHeadingsSayRoomLikeTheirButtons() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        assertEquals("Create a room", context.getString(R.string.create_a_room))
        assertEquals("Create room", context.getString(R.string.create_iroh_room))
        assertEquals("Join a room", context.getString(R.string.join_a_room))
        assertEquals("Join room", context.getString(R.string.join_room))
    }

    private fun assertChipSymbol(timer: CanonicalTimer?, expected: String?) {
        compose.setContent { PomodoroughTheme(darkTheme = false) { TimerHero(heroState(timer), noActions) } }

        if (expected != null) {
            compose.onNodeWithTag(expected, useUnmergedTree = true).assertExists()
        } else {
            compose.onNodeWithText("25 min", useUnmergedTree = true).assertDoesNotExist()
            val countdown = if (timer?.status == TimerStatus.Cancelled) "24:00" else "25:00"
            compose.onNodeWithText(countdown, useUnmergedTree = true).assertExists()
        }
        listOf("timer_pause", "timer_play").filter { it != expected }.forEach { tag ->
            compose.onNodeWithTag(tag, useUnmergedTree = true).assertDoesNotExist()
        }
        listOf("Ready", "Running", "Paused", "▶︎", "⏸︎", "Idle", "Next", "Completed", "Cancelled").forEach { word ->
            assertEquals(word, 0, compose.onAllNodes(hasText(word), useUnmergedTree = true).fetchSemanticsNodes().size)
        }
    }

    private fun timer(status: String) = CanonicalTimer(
        id = "timer-$status",
        phase = TimerPhase.Focus,
        status = status,
        plannedDurationMs = 1_500_000L,
        elapsedAtAnchorMs = if (status == TimerStatus.Completed) 1_500_000L else 60_000L,
        anchorAt = "2026-01-01T00:00:00Z",
    )

    private fun heroState(timer: CanonicalTimer?) = TimerHeroState(
        timer = timer,
        activeCompletionAlertTimerId = null,
        settings = TimerSettings(),
        longBreakProgress = 0,
        ready = true,
        tasks = emptyList(),
        selectedTaskId = null,
        mutationsEnabled = true,
    )

    private companion object {
        val noActions = TimerHeroActions({}, {}, {}, {}, {})
    }
}
