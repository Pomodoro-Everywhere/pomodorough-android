package me.egigoka.pomodorough.ui

import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** DESIGN §5: every device picks the same suggestion from the timer ID. */
class BreakSuggestionTest {
    @Test
    fun suggestionIsTheUtf8ByteSumModuloThreeInTableOrder() {
        // "" sums to 0, "a" to 97 (1), "b" to 98 (2), "ab" to 195 (0).
        assertEquals(BreakSuggestion.Stand, breakSuggestion(""))
        assertEquals(BreakSuggestion.Drink, breakSuggestion("a"))
        assertEquals(BreakSuggestion.LookFar, breakSuggestion("b"))
        assertEquals(BreakSuggestion.Stand, breakSuggestion("ab"))
    }

    @Test
    fun bytesAboveAsciiCountUnsigned() {
        // "é" is C3 A9: 195 + 169 = 364, 364 mod 3 = 1. Signed bytes would sum to -148.
        assertEquals(BreakSuggestion.Drink, breakSuggestion("é"))
        // "日" is E6 97 A5: 230 + 151 + 165 = 546, 546 mod 3 = 0.
        assertEquals(BreakSuggestion.Stand, breakSuggestion("日"))
    }

    @Test
    fun aUuidTimerIdPicksByItsAsciiBytes() {
        val id = "0b7c5a52-6f1e-4d8a-9c3b-2f9e1d7a6b40"
        val expected = id.sumOf { it.code } % 3
        assertEquals(BreakSuggestion.entries[expected], breakSuggestion(id))
    }

    @Test
    fun theTableKeepsTheDesignOrder() {
        assertEquals(listOf("Stand", "Drink", "LookFar"), BreakSuggestion.entries.map { it.name })
    }

    @Test
    fun onlyBreaksShowTheSuggestionAndOnlyEndedBreaksAsk() {
        TimerPhase.all.forEach { phase ->
            listOf(TimerStatus.Running, TimerStatus.Paused, TimerStatus.Completed, TimerStatus.Cancelled).forEach { status ->
                val timer = timer(phase, status)
                val isBreak = phase != TimerPhase.Focus
                val live = status == TimerStatus.Running || status == TimerStatus.Paused
                assertEquals("$phase $status suggestion", isBreak && live, activeBreak(timer))
                assertEquals("$phase $status question", isBreak && status == TimerStatus.Completed, breakJustEnded(timer))
                assertEquals(
                    "$phase $status night",
                    isBreak && (live || status == TimerStatus.Completed),
                    breakOwnsScreen(timer),
                )
            }
        }
        assertFalse(activeBreak(null))
        assertFalse(breakJustEnded(null))
        assertFalse(breakOwnsScreen(null))
    }

    @Test
    fun onlyTheTaskAndHistoryListsAreHushed() {
        assertTrue(hushedDuringBreak(MainTab.Tasks))
        assertTrue(hushedDuringBreak(MainTab.Arrivals))
        assertFalse(hushedDuringBreak(MainTab.Timer))
        assertFalse(hushedDuringBreak(MainTab.Pattern))
        assertFalse(hushedDuringBreak(MainTab.Network))
    }

    private fun timer(phase: String, status: String) = CanonicalTimer(
        id = "t",
        phase = phase,
        status = status,
        plannedDurationMs = 300_000L,
        elapsedAtAnchorMs = 0L,
        anchorAt = "2026-01-01T00:00:00Z",
    )
}
