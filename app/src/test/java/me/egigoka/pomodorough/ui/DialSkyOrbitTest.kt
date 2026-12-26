package me.egigoka.pomodorough.ui

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan2

class DialSkyOrbitTest {
    @Test
    fun lightsLeaveToTheRightAndRiseFromTheLeftAlongTheSameCircle() {
        val center = Offset(50f, 50f)
        run {
            for (progress in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
                val rest = skyLight(progress, 1f, setting = false)
                val radius = (rest.center - center).getDistance()
                val rising = (0..100).map { skyLight(progress, it / 100f, setting = false) }
                val setting = (100 downTo 0).map { skyLight(progress, it / 100f, setting = true) }
                assertEquals(rest, setting.first())
                assertEquals(1f, rest.opacity)
                assertEquals(0f, rising.first().opacity)
                assertEquals(0f, setting.last().opacity)
                assertEquals(-70.0, angle(rising.first()), 0.001)
                assertEquals(70.0, angle(setting.last()), 0.001)
                for (light in rising + setting) {
                    assertEquals(radius, (light.center - center).getDistance(), 0.001f)
                    assertTrue(light.opacity in 0f..1f)
                }
                assertTrue((rising + setting).zipWithNext().all { (a, b) -> a.center.x <= b.center.x })
                assertTrue(rising[50].opacity > 0f && rising[50].center.x < 30f)
                assertTrue(setting[50].opacity > 0f && setting[50].center.x > 70f)
            }
        }
    }

    // One orbit for every phase, from the spec: x = 50 + 16p, y = 16 + 3p².
    @Test
    fun restingLightFollowsTheSpecOrbit() {
        for ((progress, expected) in listOf(0f to Offset(34f, 19f), 0.5f to Offset(50f, 16f), 1f to Offset(66f, 19f))) {
            val light = skyLight(progress, 1f, setting = false)
            assertEquals(expected.x, light.center.x, 0.001f)
            assertEquals(expected.y, light.center.y, 0.001f)
        }
    }

    private fun angle(light: SkyLight): Double =
        Math.toDegrees(atan2((light.center.x - 50f).toDouble(), (50f - light.center.y).toDouble()))
}
