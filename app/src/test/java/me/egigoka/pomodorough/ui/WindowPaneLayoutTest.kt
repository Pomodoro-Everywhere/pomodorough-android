package me.egigoka.pomodorough.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowPaneLayoutTest {
    @Test fun compactWidthKeepsOnePane() {
        assertEquals(WindowPaneLayout.SinglePane, windowPaneLayout(320.dp, 569.dp))
        assertEquals(WindowPaneLayout.SinglePane, windowPaneLayout(411.dp, 914.dp))
        assertEquals(WindowPaneLayout.SinglePane, windowPaneLayout(599.dp, 900.dp))
    }

    @Test fun mediumWidthKeepsOnePane() {
        assertEquals(WindowPaneLayout.SinglePane, windowPaneLayout(600.dp, 900.dp))
        assertEquals(WindowPaneLayout.SinglePane, windowPaneLayout(800.dp, 1280.dp))
        assertEquals(WindowPaneLayout.SinglePane, windowPaneLayout(839.dp, 900.dp))
    }

    @Test fun expandedWidthShowsTwoPanes() {
        assertEquals(WindowPaneLayout.TwoPane, windowPaneLayout(840.dp, 1280.dp))
        assertEquals(WindowPaneLayout.TwoPane, windowPaneLayout(1280.dp, 800.dp))
        assertEquals(WindowPaneLayout.TwoPane, windowPaneLayout(840.dp, 480.dp))
    }

    @Test fun compactHeightKeepsOnePaneAtExpandedWidth() {
        assertEquals(WindowPaneLayout.SinglePane, windowPaneLayout(891.dp, 411.dp))
        assertEquals(WindowPaneLayout.SinglePane, windowPaneLayout(1280.dp, 479.dp))
    }

    @Test fun foldSplitKeepsOnePane() =
        assertEquals(WindowPaneLayout.SinglePane, windowPaneLayout(1280.dp, 800.dp, foldSplit = true))

    @Test fun expandedBreakpointIsTheMaterialExpandedWidth() = assertEquals(840.dp, ExpandedWindowWidthBreakpoint)

    @Test fun phoneDialScalesProportionallyFromViewport() {
        val standard = todayPhoneDialDiameter(390.dp, 844.dp)
        val narrow = todayPhoneDialDiameter(320.dp, 844.dp)
        val short = todayPhoneDialDiameter(390.dp, 600.dp)
        assertTrue(narrow < standard)
        assertTrue(short < standard)
    }

    @Test fun dialDigitsGrowWithADialLargerThanThePhoneMaximum() {
        assertEquals(orbitTimeFontSize(318.dp, 1f), orbitTimeFontSize(300.dp, 1f))
        assertTrue(orbitTimeFontSize(440.dp, 1f) > orbitTimeFontSize(318.dp, 1f))
        assertEquals(orbitTimeFontSize(318.dp, 1f) * 2, orbitTimeFontSize(636.dp, 1f))
    }
}
