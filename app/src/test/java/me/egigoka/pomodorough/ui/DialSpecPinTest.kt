package me.egigoka.pomodorough.ui

import me.egigoka.pomodorough.data.TimerPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class DialSpecPinTest {
    // Regenerate DialSpec.kt from core dial/dial-v1.json and update this pin together.
    @Test
    fun generatedSpecMatchesThePinnedDialDefinition() {
        assertEquals("d8531d1a94c98151551bc08762143c4c942cc338a0a711f4a4066c3bc39b1b36", DialSpec.SHA256)
    }

    @Test
    fun eachPhaseDrawsWithItsSpecTheme() {
        assertSame(DialSpec.focus, dialTheme(TimerPhase.Focus))
        assertSame(DialSpec.shortBreak, dialTheme(TimerPhase.ShortBreak))
        assertSame(DialSpec.longBreak, dialTheme(TimerPhase.LongBreak))
        assertEquals(DialSpec.focus.label, dialLabelColor(TimerPhase.Focus))
        assertEquals(DialSpec.longBreak.label, dialLabelColor(TimerPhase.LongBreak))
    }

    @Test
    fun ticksOverLandUseTheLandInk() {
        val theme = DialSpec.focus
        assertEquals(theme.tick.copy(alpha = DialSpec.ticksOpacity), dialTickColor(TimerPhase.Focus, 0.5f, 0.1f))
        assertEquals(theme.tickOnLand.copy(alpha = DialSpec.ticksOpacity), dialTickColor(TimerPhase.Focus, 0.2f, 0.66f))
        assertEquals(theme.tick.copy(alpha = DialSpec.ticksOpacity), dialTickColor(TimerPhase.Focus, 0.2f, 0.63f))
        assertEquals(theme.tickOnLand.copy(alpha = DialSpec.ticksOpacity), dialTickColor(TimerPhase.Focus, 0.8f, 0.63f))
    }

    @Test
    fun transitionTimingComesFromTheSpec() {
        assertEquals(1200, SkyDurationMillis)
        assertEquals(DialSpec.transitionEasing[1], 0f)
        assertEquals(0.5f, SkyEasing.transform(0.5f), 0.001f)
    }
}
