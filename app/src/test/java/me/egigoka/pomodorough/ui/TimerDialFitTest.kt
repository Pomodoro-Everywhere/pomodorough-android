package me.egigoka.pomodorough.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** UX round 2, B2 (AND-25) & R56-A06: the ring keeps its labels only while their corners stay inside its ticks. */
class TimerDialFitTest {
    @Test
    fun ringHoldsLabelsThatFitInsideItsCircle() {
        assertTrue(ringHoldsLabels(ringDiameter = 268, strokeWidth = 18, labels = IntSize(150, 126)))
        assertTrue(ringHoldsLabels(ringDiameter = 268, strokeWidth = 18, labels = IntSize(164, 164)))
    }

    @Test
    fun ringGivesUpLabelsWhoseCornersCrossTheCircle() {
        assertFalse(ringHoldsLabels(ringDiameter = 268, strokeWidth = 18, labels = IntSize(232, 232)))
        assertFalse(ringHoldsLabels(ringDiameter = 268, strokeWidth = 18, labels = IntSize(165, 165)))
    }

    @Test
    fun ringGivesUpLabelsWiderThanItsInside() {
        assertFalse(ringHoldsLabels(ringDiameter = 132, strokeWidth = 18, labels = IntSize(240, 90)))
        assertFalse(ringHoldsLabels(ringDiameter = 268, strokeWidth = 18, labels = IntSize(233, 100)))
    }

    @Test
    fun ringGivesUpLabelsTallerThanItsInside() {
        assertFalse(ringHoldsLabels(ringDiameter = 132, strokeWidth = 18, labels = IntSize(90, 97)))
    }

    @Test
    fun stackedLabelFitChecksEachBoxCornersAndSkipsEmptyChipGap() {
        val wideCountdownOnly = DialLabelSizes(
            phase = IntSize(90, 34),
            countdown = IntSize(196, 80),
            statusChip = IntSize(0, 0),
        )
        assertTrue(ringHoldsLabels(ringDiameter = 280, ringInset = 23, labels = wideCountdownOnly, phaseGap = 4, chipGap = 8))

        val idleWithoutChip = DialLabelSizes(
            phase = IntSize(100, 40),
            countdown = IntSize(160, 80),
            statusChip = IntSize(0, 0),
        )
        // With 0x0 chip, chipGap=80 must not push the stack outside the circle.
        assertTrue(ringHoldsLabels(ringDiameter = 280, ringInset = 23, labels = idleWithoutChip, phaseGap = 4, chipGap = 80))

        val crossingPhaseCorners = DialLabelSizes(
            phase = IntSize(190, 50),
            countdown = IntSize(200, 90),
            statusChip = IntSize(160, 40),
        )
        assertFalse(ringHoldsLabels(ringDiameter = 280, ringInset = 23, labels = crossingPhaseCorners, phaseGap = 4, chipGap = 8))
    }

    @Test
    fun orbitRingClearInsetScalesWithDiameterAndClearsMajorTicks() {
        assertEquals(0f, orbitRingClearInset(0f), 0.001f)
        assertEquals(0f, orbitRingClearInset(-10f), 0.001f)
        val phoneInset = orbitRingClearInset(318f)
        val tabletInset = orbitRingClearInset(450f)
        assertTrue("phone inset $phoneInset should exceed legacy 18dp", phoneInset > 25f)
        assertEquals(phoneInset * (450f / 318f), tabletInset, 0.01f)
        assertEquals(RoundedCornerShape(12.dp), DialLabelShape)
        assertNotEquals(RoundedCornerShape(12), DialLabelShape)
    }

    @Test
    fun orbitTimeFontSizeScalesProportionallyForCompactRings() {
        val standard = orbitTimeFontSize(318.dp, 1f)
        val belowThreshold = orbitTimeFontSize(260.dp, 1f)
        val smallPortrait = orbitTimeFontSize(183.dp, 1f)
        val minimumRing = orbitTimeFontSize(132.dp, 1f)
        val zeroRing = orbitTimeFontSize(0.dp, 1f)
        assertTrue("compact ring $smallPortrait should be smaller than $belowThreshold", smallPortrait < belowThreshold)
        assertTrue("260dp ring $belowThreshold should be smaller than 318dp $standard", belowThreshold < standard)
        assertTrue("132dp ring $minimumRing should be smaller than 183dp $smallPortrait", minimumRing < smallPortrait)
        assertEquals(standard.value * (183f / 318f), smallPortrait.value, 0.05f)
        assertTrue(
            "zero/negative rings keep a readable floor",
            zeroRing >= 24.sp && zeroRing == orbitTimeFontSize((-28).dp, 1f),
        )
    }

    @Test
    fun dialTaskChordStaysInsideInnerTickCircleAndFontScalesWithDiameter() {
        val chord = dialTaskBandChordFraction()
        assertTrue("task chord fraction $chord must stay positive and inside lower half", chord in 0.30f..0.55f)
        val small = dialTaskFontSize(200.dp, 1f)
        val medium = dialTaskFontSize(250.dp, 1f)
        val large = dialTaskFontSize(318.dp, 1f)
        assertTrue("task font scales with diameter: $small < $medium < $large", small < medium && medium < large)
        assertTrue("task font compensates large fontScale", dialTaskFontSize(250.dp, 2f) < medium)
    }
}
