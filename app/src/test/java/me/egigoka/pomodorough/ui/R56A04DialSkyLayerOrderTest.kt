package me.egigoka.pomodorough.ui

import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R56-A04: verifies that AlpineDial backdrop, PhaseSky (clouds/stars/symbol),
 * and the orbit ring (progress arc + minute ticks) paint in back-to-front order
 * so ticks stay readable over clouds and sunset while large fonts still hide
 * the celestial symbol when labelTop < ringPx * 0.26f.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w420dp-h760dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R56A04DialSkyLayerOrderTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun ringDrawsAfterBackdropAndSkyWhenLabelsLeaveSkyClearance() {
        val drawOrder = mutableListOf<String>()
        compose.setContent {
            TimerDialLayout(
                ringSize = 300.dp,
                ringStroke = 18.dp,
                content = recordedDialContent(drawOrder, labelHeightDp = 30),
                modifier = Modifier.size(300.dp).testTag(LayoutTestTag),
            )
        }
        compose.waitForIdle()
        val frame = renderRootBitmap(LayoutTestTag) { drawOrder.clear() }
        val bounds = nodeBoundsInRoot(LayoutTestTag)
        assertEquals(listOf("backdrop", "sky", "ring"), drawOrder.distinct())
        assertEquals(Color.Blue, Color(frame.getPixel(bounds.left + bounds.width / 4, bounds.top + bounds.height / 10)))
        assertEquals(Color.Green, Color(frame.getPixel(bounds.left + bounds.width * 3 / 4, bounds.top + bounds.height / 10)))
    }

    @Test
    fun skyIsOmittedWhenLabelsFillUpperQuarterOfDial() {
        val drawOrder = mutableListOf<String>()
        // Three 70dp labels + 8dp gap = 218dp inside a 300dp ring (inner 264dp):
        // fits in the ring, but labelTop = (300 - 218) / 2 = 41dp < 300 * 0.26 (78dp).
        compose.setContent {
            TimerDialLayout(
                ringSize = 300.dp,
                ringStroke = 18.dp,
                content = recordedDialContent(drawOrder, labelHeightDp = 70),
                modifier = Modifier.size(300.dp).testTag(LayoutTestTag),
            )
        }
        compose.waitForIdle()
        val frame = renderRootBitmap(LayoutTestTag) { drawOrder.clear() }
        val bounds = nodeBoundsInRoot(LayoutTestTag)
        assertEquals(listOf("backdrop", "ring"), drawOrder.distinct())
        assertEquals(Color.Blue, Color(frame.getPixel(bounds.left + bounds.width / 4, bounds.top + bounds.height / 10)))
        assertEquals(Color.Red, Color(frame.getPixel(bounds.left + bounds.width * 3 / 4, bounds.top + bounds.height / 10)))
    }

    @Test
    fun upperMinuteTicksStayVisibleOverMorningClouds() {
        var progress by mutableFloatStateOf(0.0f)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                key(progress) {
                    TimerOrbitDial(focusDialState(progress), phasePalette(TimerPhase.Focus), orbitSize = 318.dp)
                }
            }
        }
        // Tick indices out of 25: 0 (12 o'clock), 2 (1 o'clock), 4 (2 o'clock / eastCloud),
        // 21 (10 o'clock / westCloud), 23 (11 o'clock).
        val upperTickIndices = listOf(0, 2, 4, 21, 23)
        for (target in listOf(0.0f, 0.5f, 0.85f, 0.95f, 1.0f)) {
            compose.runOnIdle { progress = target }
            compose.waitForIdle()
            val frame = renderRootBitmap(TimerDialTag)
            val dialBounds = dialBoundsInRoot()
            for (tickIndex in upperTickIndices) {
                val sample = tickPatch(frame, dialBounds, tickIndex, tickCount = 25)
                val backdrop = dominantColorInBox(frame, sample)
                val tickPixel = strongestPixelInBox(frame, sample, backdrop)
                val ratio = contrastRatio(tickPixel, backdrop)
                assertTrue(
                    "Focus progress=$target tick=$tickIndex contrast was %.2f:1 (needs >= 3.0:1)".format(ratio),
                    ratio >= MinTickContrast,
                )
            }
        }
    }

    @Test
    fun morningBackdropAndTopTickStayVisibleAtLargeFontScale() {
        var progress by mutableFloatStateOf(0.5f)
        var fontScale by mutableFloatStateOf(1.0f)
        compose.setContent {
            val baseDensity = LocalDensity.current
            val baseConfig = LocalConfiguration.current
            val scaledConfig = Configuration(baseConfig).apply { this.fontScale = fontScale }
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = fontScale),
                LocalConfiguration provides scaledConfig,
            ) {
                PomodoroughTheme(darkTheme = false) {
                    key(progress, fontScale) {
                        TimerOrbitDial(focusDialState(progress), phasePalette(TimerPhase.Focus), orbitSize = 318.dp)
                    }
                }
            }
        }
        compose.waitForIdle()
        val normalFrame = renderRootBitmap(TimerDialTag)
        val normalSunBox = dialPercentBox(normalFrame, dialBoundsInRoot(), centerX = 0.50f, centerY = 0.16f, halfSpan = 0.03f)
        val sunColor = dominantColorInBox(normalFrame, normalSunBox)
        assertTrue("Expected warm bright sun at normal scale, got $sunColor", sunColor.red > 0.9f && sunColor.green > 0.7f)

        compose.runOnIdle {
            progress = 0.95f
            fontScale = 1.6f
        }
        compose.waitForIdle()
        val largeFrame = renderRootBitmap(TimerDialTag)
        val topTickPatch = tickPatch(largeFrame, dialBoundsInRoot(), tickIndex = 0, tickCount = 25)
        // At large font scales the dark tick can dominate its own patch. Sample adjacent sky separately.
        val skyPatch = dialPercentBox(largeFrame, dialBoundsInRoot(), centerX = 0.46f, centerY = 0.07f, halfSpan = 0.01f)
        val topSky = dominantColorInBox(largeFrame, skyPatch)
        assertTrue("Expected bright morning sky at top (lum=${relativeLuminance(topSky)})", relativeLuminance(topSky) > 0.16)
        val tickPixel = strongestPixelInBox(largeFrame, topTickPatch, topSky)
        assertTrue(
            "Expected legible 12 o'clock tick over morning sky at large font scale",
            contrastRatio(tickPixel, topSky) >= MinTickContrast,
        )
    }

    @Test
    fun dialTickColorAdaptsAcrossMorningAndSunsetAndRespectsSkyClearanceAndProgressHelpers() {
        for (phase in listOf(TimerPhase.Focus, TimerPhase.ShortBreak)) {
            for (progress in listOf(0.0f, 0.5f, 0.85f, 0.95f, 1.0f)) {
                val sunsetAlpha = sunsetAlpha(phase, progress)
                for (yPercent in listOf(0.06f, 0.12f, 0.18f, 0.28f, 0.42f)) {
                    val bg = focusSkyColorAt(yPercent, sunsetAlpha)
                    val tick = dialTickColor(phase, xFraction = 0.5f, yFraction = yPercent, progress = progress)
                    val ratio = contrastRatio(tick.compositeOver(bg), bg)
                    assertTrue(
                        "progress=$progress y=$yPercent contrast %.2f:1 < $MinTickContrast:1".format(ratio),
                        ratio >= MinTickContrast,
                    )
                }
            }
        }
        assertTrue(skyFitsAboveLabels(ringDiameter = 300, labelTop = 78))
        assertFalse(skyFitsAboveLabels(ringDiameter = 300, labelTop = 77))
        assertEquals(0.95f, dialSkyProgress(TimerStatus.Paused, 0.95f, animatorsEnabled = true), 0.001f)
        assertEquals(0.5f, dialSkyProgress(TimerStatus.Paused, 0.95f, animatorsEnabled = false), 0.001f)
        assertEquals(0.5f, dialSkyProgress(TimerStatus.Completed, 0.95f, animatorsEnabled = true), 0.001f)
    }

    private fun recordedDialContent(drawOrder: MutableList<String>, labelHeightDp: Int): TimerDialContent =
        TimerDialContent(
            backdrop = {
                Box(Modifier.drawBehind {
                    drawOrder += "backdrop"
                    drawRect(Color.Red)
                })
            },
            sky = {
                Box(Modifier.drawBehind {
                    drawOrder += "sky"
                    drawRect(Color.Green)
                })
            },
            ring = {
                Box(Modifier.drawBehind {
                    drawOrder += "ring"
                    drawRect(Color.Blue, size = Size(size.width / 2f, size.height))
                })
            },
            countdown = { Box(Modifier.size(80.dp, labelHeightDp.dp)) },
            phase = { Box(Modifier.size(80.dp, labelHeightDp.dp)) },
            statusChip = { Box(Modifier.size(80.dp, labelHeightDp.dp)) },
            progressBar = { Box(Modifier.size(120.dp, 8.dp)) },
        )

    private fun focusDialState(progress: Float): TimerHeroState {
        val elapsedMs = (FocusDurationMs * progress).roundToInt().toLong()
        return TimerHeroState(
            timer = CanonicalTimer(
                id = "r56-a04-timer",
                phase = TimerPhase.Focus,
                status = TimerStatus.Paused,
                plannedDurationMs = FocusDurationMs,
                elapsedAtAnchorMs = elapsedMs,
                anchorAt = "2026-01-01T00:00:00Z",
                taskId = null,
            ),
            activeCompletionAlertTimerId = null,
            settings = TimerSettings(selectedPhase = TimerPhase.Focus, focusMinutes = 25),
            longBreakProgress = 0,
            ready = true,
            tasks = emptyList(),
            selectedTaskId = null,
            mutationsEnabled = true,
            skipDestinationPhase = TimerPhase.ShortBreak,
        )
    }

    private fun dialBoundsInRoot(): IntRect = nodeBoundsInRoot(TimerDialTag)

    private fun nodeBoundsInRoot(tag: String): IntRect {
        val bounds = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        return IntRect(bounds.left.roundToInt(), bounds.top.roundToInt(), bounds.right.roundToInt(), bounds.bottom.roundToInt())
    }

    private fun tickPatch(frame: Bitmap, dial: IntRect, tickIndex: Int, tickCount: Int): IntRect {
        val diameter = minOf(dial.width, dial.height).toFloat()
        val strokeWidth = diameter * 0.023f
        val radius = (diameter - strokeWidth) / 2f
        val outer = diameter / 2f - strokeWidth * 2f
        val inner = outer - if (tickIndex % 5 == 0) radius * 0.07f else radius * 0.035f
        val midRadius = (outer + inner) / 2f
        val angle = tickIndex * 2.0 * PI / tickCount - PI / 2.0
        val centerX = (dial.left + dial.width / 2f + cos(angle).toFloat() * midRadius).roundToInt()
        val centerY = (dial.top + dial.height / 2f + sin(angle).toFloat() * midRadius).roundToInt()
        val half = (diameter * 0.02f).roundToInt().coerceAtLeast(6)
        return IntRect(
            (centerX - half).coerceAtLeast(0),
            (centerY - half).coerceAtLeast(0),
            (centerX + half).coerceAtMost(frame.width),
            (centerY + half).coerceAtMost(frame.height),
        )
    }

    private fun dialPercentBox(frame: Bitmap, dial: IntRect, centerX: Float, centerY: Float, halfSpan: Float): IntRect {
        val cx = (dial.left + dial.width * centerX).roundToInt()
        val cy = (dial.top + dial.height * centerY).roundToInt()
        val half = (minOf(dial.width, dial.height) * halfSpan).roundToInt().coerceAtLeast(4)
        return IntRect(
            (cx - half).coerceAtLeast(0),
            (cy - half).coerceAtLeast(0),
            (cx + half).coerceAtMost(frame.width),
            (cy + half).coerceAtMost(frame.height),
        )
    }

    private fun renderRootBitmap(tag: String, beforeDraw: () -> Unit = {}): Bitmap {
        val view = (compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().root as ViewRootForTest).view
        val bitmap = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            beforeDraw()
            view.draw(Canvas(bitmap))
        }
        return bitmap
    }

    private companion object {
        const val FocusDurationMs = 25 * 60_000L
        const val MinTickContrast = 3.0
        const val LayoutTestTag = "r56_a04_layout"
    }
}
