package me.egigoka.pomodorough.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FittedSingleLineTextTest {
    @Test
    fun binarySearchMatchesLinearStepDownAcrossAllThresholds() {
        val starts = listOf(6f, 6.1f, 10f, 12f, 12.3f, 20f)
        val smallest = 6f
        val step = 0.25f

        for (start in starts) {
            for (thresholdTenths in 50..210) {
                val limit = thresholdTenths / 10f
                val expected = linearFit(start, smallest, step) { it <= limit }
                var probes = 0
                val actual = fitFontSize(start, smallest, step) { size ->
                    probes += 1
                    size <= limit
                }
                assertEquals("start=$start limit=$limit", expected, actual, 0f)
                assertTrue("binary search probed $probes times for start=$start limit=$limit", probes <= 7)
            }
        }
    }

    private fun linearFit(
        startSp: Float,
        smallestSp: Float,
        stepSp: Float,
        fits: (Float) -> Boolean,
    ): Float {
        var size = startSp
        while (size > smallestSp && !fits(size)) {
            size = maxOf(smallestSp, size - stepSp)
        }
        return size
    }
}
