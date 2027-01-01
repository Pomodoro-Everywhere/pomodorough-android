package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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

/** DESIGN §5: a break turns the whole screen to the dial spec's night, and back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BreakNightThemeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun aBreakPaintsTheBreakSkyAndFocusBringsTheDayBack() {
        var timer by mutableStateOf(timer(TimerPhase.Focus, TimerStatus.Running))
        var background = Color.Unspecified
        var panel = Color.Unspecified
        var dark = false
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PomodoroughTheme(darkTheme = false, breakTimer = timer) {
                background = MaterialTheme.colorScheme.background
                panel = panelSurface()
                dark = LocalPomodoroughDarkTheme.current
            }
        }
        compose.mainClock.advanceTimeBy(SkyDurationMillis + 100L)
        val day = background
        assertEquals(PaleSky, panel)

        timer = timer(TimerPhase.LongBreak, TimerStatus.Running)
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(SkyDurationMillis + 100L)
        assertEquals(DialSpec.longBreak.page, background)
        assertEquals(DialSpec.longBreak.surface, panel)
        assertTrue(dark)

        timer = timer(TimerPhase.LongBreak, TimerStatus.Completed)
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(SkyDurationMillis + 100L)
        assertEquals("an ended break keeps the night until focus starts", DialSpec.longBreak.page, background)

        timer = timer(TimerPhase.Focus, TimerStatus.Running)
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(SkyDurationMillis / 2L)
        assertTrue("the day returns over the dial's transition", background != day && background != DialSpec.longBreak.page)
        compose.mainClock.advanceTimeBy(SkyDurationMillis + 100L)
        assertEquals(day, background)
        assertEquals(PaleSky, panel)
        assertEquals(false, dark)
    }

    @Test
    fun turningToNightKeepsTheScreenBelow() {
        var timer by mutableStateOf<CanonicalTimer?>(null)
        compose.setContent {
            PomodoroughTheme(darkTheme = false, breakTimer = timer) {
                var taps by rememberSaveable { mutableIntStateOf(0) }
                TextButton(onClick = { taps++ }) { Text("taps $taps") }
            }
        }
        compose.onNodeWithText("taps 0").performClick()
        timer = timer(TimerPhase.ShortBreak, TimerStatus.Running)
        compose.waitForIdle()
        compose.onNodeWithText("taps 1").assertExists()
    }

    @Test
    fun nightTextKeepsAaContrastOnEverySurfaceEvenHushed() {
        listOf(DialSpec.shortBreak, DialSpec.longBreak).forEach { sky ->
            val night = BreakNight(sky.page, sky.surface, sky.text, progress = 1f)
            val scheme = nightScheme(night)
            listOf(
                scheme.background, scheme.surface, scheme.surfaceVariant, scheme.surfaceContainerLowest,
                scheme.surfaceContainerLow, scheme.surfaceContainer, scheme.surfaceContainerHigh,
                scheme.surfaceContainerHighest,
            ).forEach { surface ->
                listOf(scheme.onSurface, scheme.onSurfaceVariant).forEach { text ->
                    assertAa(text.copy(alpha = BreakHushAlpha).compositeOver(surface), surface)
                }
            }
            // The spec pairs its secondary text with the page and the surface only.
            listOf(sky.page, sky.surface).forEach { surface ->
                assertAa(sky.secondaryText.copy(alpha = BreakHushAlpha).compositeOver(surface), surface)
            }
            assertTrue(contrastRatio(DialSpec.brandSignal, sky.surface) >= 3.0)
        }
    }

    private fun assertAa(text: Color, surface: Color) {
        val ratio = contrastRatio(text, surface)
        assertTrue("$text on $surface is $ratio:1", ratio >= 4.5)
    }

    private fun timer(phase: String, status: String) = CanonicalTimer(
        id = "t-$phase",
        phase = phase,
        status = status,
        plannedDurationMs = 300_000L,
        elapsedAtAnchorMs = 0L,
        anchorAt = "2026-01-01T00:00:00Z",
    )
}
