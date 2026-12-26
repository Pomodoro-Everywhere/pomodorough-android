package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w411dp-h914dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RunningCardLabelInsetTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun runningDialLeadsIntoPause() = assertDialAboveButton(TimerStatus.Running)

    @Test
    fun idleDialLeadsIntoStart() = assertDialAboveButton(null)

    private fun assertDialAboveButton(status: String?) {
        val timer = status?.let {
            CanonicalTimer(
                id = "timer-and05", phase = TimerPhase.Focus, status = it,
                plannedDurationMs = 25 * 60_000L, elapsedAtAnchorMs = 0L, anchorAt = "2026-11-13T00:00:00Z",
            )
        }
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                StaticPomodoroughScreen(AppState(ready = true, authStatus = AuthStatus.SignedOut, timer = timer))
            }
        }
        compose.onNodeWithText("CURRENT SERVICE").assertDoesNotExist()
        val dial = compose.onNodeWithTag(TimerDialTag).fetchSemanticsNode().boundsInRoot
        val buttonText = if (status == TimerStatus.Running) "Pause" else "Start focus"
        val button = compose.onNodeWithText(buttonText).fetchSemanticsNode().boundsInRoot
        assertTrue(dial.height > 0 && dial.bottom <= button.top)
        assertTrue(button.left >= 0f && button.right > button.left)
    }
}
