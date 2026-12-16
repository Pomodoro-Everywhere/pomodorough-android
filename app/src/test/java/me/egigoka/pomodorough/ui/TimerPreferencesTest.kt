package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.DurationsMs
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.TaskDailySummary
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w411dp-h914dp-port")
class TimerPreferencesTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun choicesPersistLocallyAndARejectedPresetIsIgnored() {
        val context = RuntimeEnvironment.getApplication()
        val preferences = TimerPreferences(context)
        assertFalse(preferences.rain)
        assertFalse(preferences.dusk)
        preferences.chooseDusk(true)
        preferences.chooseRain(true)
        preferences.togglePreset(DurationsMs())
        preferences.togglePreset(DurationsMs(0L))
        val restored = TimerPreferences(context)
        assertTrue(restored.rain)
        assertTrue(restored.dusk)
        assertEquals(setOf(DurationsMs()), restored.presets)
        assertNull(parsePreset("999,60000,60000"))
        assertNull(parsePreset("60000,broken,60000"))
        assertNull(parsePreset("60000,60000,60000,60000"))
        restored.togglePreset(DurationsMs())
        restored.rainUnavailable()
        assertTrue(TimerPreferences(context).presets.isEmpty())
        assertFalse(TimerPreferences(context).rain)
        assertTrue(restored.playbackFailed)
    }

    @Test
    fun disabledPresetCannotApplyButCanBeRemoved() {
        val prefs = TimerPreferences(RuntimeEnvironment.getApplication())
        prefs.togglePreset(DurationsMs())
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalTimerPreferences provides prefs, LocalApplyPreset provides { error("blocked") },
                ) {
                    androidx.compose.foundation.layout.Column { DurationPresets(DurationsMs(600_000L), false) }
                }
            }
        }
        compose.onNodeWithText("25 / 5 / 15").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Remove preset 25 / 5 / 15").performClick()
        compose.onNodeWithText("25 / 5 / 15").assertDoesNotExist()
    }

    @Test
    fun rainRequiresExplicitOptInAndRunningFocus() {
        val focus = CanonicalTimer("a", TimerPhase.Focus, TimerStatus.Running, 60_000, 0, "2026-01-02T00:00:00Z")
        assertFalse(shouldPlayRain(false, focus))
        assertTrue(shouldPlayRain(true, focus))
        assertFalse(shouldPlayRain(true, null))
        for (status in listOf(TimerStatus.Paused, TimerStatus.Cancelled, TimerStatus.Completed)) {
            assertFalse(shouldPlayRain(true, focus.copy(status = status)))
        }
        assertFalse(shouldPlayRain(true, focus.copy(phase = TimerPhase.ShortBreak)))
        assertFalse(shouldPlayRain(true, focus.copy(phase = TimerPhase.LongBreak)))
        val sound = rainSamples()
        assertEquals(0, sound.first().toInt())
        assertEquals(0, sound.last().toInt())
        assertTrue(sound.any { it != 0.toShort() })
    }

    @Test
    fun selectingNextCompletingAndMovingAreSeparateActions() {
        val events = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                TaskSummaryRow(
                    TaskDailySummary(FocusTask("a", "Edit"), 0, 0), true,
                    TaskRowActions(
                        onDelete = {}, onComplete = { events += "complete" },
                        onNext = { events += "queue" }, onSelectFocus = { events += "move" }, canReassign = true,
                    ),
                )
            }
        }
        compose.onNodeWithText("Switch current session").assertDoesNotExist()
        compose.onNodeWithText("Use next").performClick()
        compose.onNodeWithContentDescription("Complete Edit").performClick()
        compose.onNodeWithContentDescription("More actions for Edit").performClick()
        compose.onNodeWithText("Switch current session").performClick()
        assertEquals(listOf("queue", "complete", "move"), events)
    }
}
