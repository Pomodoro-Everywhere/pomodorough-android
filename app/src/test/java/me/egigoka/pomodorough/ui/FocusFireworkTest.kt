package me.egigoka.pomodorough.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneOffset
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w420dp-h760dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FocusFireworkTest {
    @get:Rule val compose = createComposeRule()

    private val now = Instant.parse("2026-09-01T10:00:00Z")
    private fun active(id: String, phase: String = TimerPhase.Focus) = CanonicalTimer(
        id, phase, TimerStatus.Paused, 25 * 60_000L, 750_000L, now.toString(),
    )

    private fun credit(id: String) = HistoryItem(
        "row-$id", id, phase = TimerPhase.Focus, status = TimerStatus.Completed,
        plannedDurationMs = 25 * 60_000L, completedAt = now.toString(),
    )

    @Test
    fun observedFocusChargesOnceThroughDelayedHistoryReconciliationAndRollover() {
        var state by mutableStateOf(AppState(timer = active("4"), history = (1..3).map { credit(it.toString()) }))
        lateinit var hero: TimerHeroState
        compose.setContent {
            hero = rememberTimerHeroState(state, true, now = { now }, zoneId = { ZoneOffset.UTC })
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        assertNull(hero.firework)
        update { state = state.copy(timer = active("rest", TimerPhase.LongBreak)) }
        assertNull(hero.firework)
        update { state = state.copy(history = state.history + credit("4").copy(pending = true)) }
        assertEquals(4, hero.longBreakProgress)
        val fourth = requireNotNull(hero.firework)
        assertEquals(0f, fourth.value, 0.01f)
        compose.mainClock.advanceTimeBy(620)
        assertTrue(fourth.value in 0.35f..0.50f)
        update { state = state.copy(history = state.history.dropLast(1) + credit("4").copy(id = "confirmed")) }
        assertSame(fourth, hero.firework)
        compose.mainClock.advanceTimeBy(1200)
        assertEquals(1f, fourth.value)
        update { state = state.copy(timer = active("5")) }
        update { state = state.copy(history = state.history + credit("5")) }
        assertEquals(1, hero.longBreakProgress)
        val first = requireNotNull(hero.firework)
        assertEquals(0f, first.value, 0.01f)
        update { state = state.copy(timer = null) }
        assertSame(first, hero.firework)
        update { state = state.copy(history = state.history + credit("remote")) }
        assertNull(hero.firework)
        compose.mainClock.advanceTimeBy(1600)
        assertEquals(1f, first.value)
    }

    @Test
    fun loadingSyncCancellationBreaksAndDisabledMotionDoNotCelebrate() {
        var state by mutableStateOf(AppState(timer = active("initial"), history = listOf(credit("initial"))))
        var motion by mutableStateOf(true)
        var animation: State<Float>? = null
        compose.setContent { animation = rememberFocusFirework(state, state.history.map { it.timerId }, motion) }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        assertNull(animation)
        update { state = state.copy(timer = active("cancel"), history = state.history + credit("remote")) }
        update { state = state.copy(timer = active("cancel").copy(status = TimerStatus.Cancelled)) }
        update { state = state.copy(timer = active("break", TimerPhase.ShortBreak), history = listOf(credit("cancel"))) }
        assertNull(animation)
        update { state = state.copy(timer = active("silent"), history = state.history + credit("break")) }
        assertNull(animation)
        update {
            motion = false
            state = state.copy(timer = null, history = state.history + credit("silent"))
        }
        assertNull(animation)
        update { motion = true }
        assertNull(animation)
    }

    @Test
    fun chargeAndBurstStayOnThirdDotAndFourthAddsAWiderBloom() {
        val time = mutableFloatStateOf(0f)
        var count by mutableStateOf(3)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                FocusDots(count, Ink, time, Modifier.testTag("dots").fillMaxWidth().background(Lavender))
            }
        }
        compose.waitForIdle()
        val before = render("dots")
        val radius = before.height / 6f
        fun Bitmap.dot(index: Int) = getPixel((width / 2 + (index - 2.5f) * radius * 4.6f).toInt(), height / 2)
        assertEquals(before.dot(1), before.dot(2))
        assertTrue(before.dot(2) != before.dot(3) && before.dot(3) != before.dot(4))
        update { time.floatValue = 0.51f }
        val burst = render("dots")
        update { time.floatValue = 1f }
        val settled = render("dots")
        assertEquals(settled.dot(1), settled.dot(3))
        for (index in 1..4) assertEquals(settled.dot(index), burst.dot(index))
        val third = burst.width / 2 + radius * 2.3f
        fun Bitmap.sparkColumns() = (0 until width).filter { x ->
            (0 until height).any { y -> getPixel(x, y) != settled.getPixel(x, y) }
        }
        val sparks = burst.sparkColumns()
        assertTrue(sparks.min() < third - radius && sparks.max() > third + radius)
        assertTrue(sparks.all { kotlin.math.abs(it - third) <= radius * 3.8f })
        update {
            count = 4
            time.floatValue = 0.69f
        }
        val finale = render("dots")
        for (index in 1..4) assertEquals(settled.dot(1), finale.dot(index))
        val crown = finale.sparkColumns()
        val fourth = third + radius * 4.6f
        assertTrue(crown.min() < fourth - radius * 4f && crown.max() > fourth + radius * 4f)
        assertTrue(crown.max() - crown.min() > (sparks.max() - sparks.min()) * 1.8f)
    }

    @Test
    fun progressAlwaysContrastsWithTrackForBothBreaks() {
        val time = mutableFloatStateOf(0f)
        for (phase in listOf(TimerPhase.ShortBreak, TimerPhase.LongBreak)) {
            val night = SkyPosition(phase, TimerStatus.Paused, time)
            val sky = DialSkyTransition(null, night, time, settingSun = true)
            for (frame in 0..100) {
                time.floatValue = frame / 100f
                val contrast = (sky.accent().luminance() + 0.05f) / (sky.track().luminance() + 0.05f)
                assertTrue("phase=$phase frame=$frame contrast=$contrast", contrast >= 3f)
            }
        }
    }

    @Test
    fun progressTrackAndHaloBlendWithTheSkyInBothDirections() {
        var phase by mutableStateOf(TimerPhase.Focus)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                val hero = timerHeroState(AppState(timer = active("dial", phase)), true)
                Column(Modifier.testTag("root").background(PaleSky)) {
                    TimerOrbitDial(hero, phasePalette(phase), 318.dp)
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        val day = render("root")
        update { phase = TimerPhase.ShortBreak }
        compose.mainClock.advanceTimeBy(620)
        val dusk = render("root")
        compose.mainClock.advanceTimeBy(680)
        val night = render("root")
        update { phase = TimerPhase.Focus }
        compose.mainClock.advanceTimeBy(620)
        val dawn = render("root")
        compose.mainClock.advanceTimeBy(680)
        val morning = render("root")
        for ((x, y) in listOf(0.989f to 0.5f, 0.011f to 0.5f, 0.95f to 0.2f)) {
            fun Bitmap.sample() = getPixel((x * width).toInt(), (y * height).toInt())
            assertEquals(day.sample(), morning.sample())
            assertTrue(day.sample() != night.sample())
            assertTrue(dusk.sample() != day.sample() && dusk.sample() != night.sample())
            assertTrue(dawn.sample() != night.sample() && dawn.sample() != day.sample())
        }
    }

    private fun render(tag: String): Bitmap {
        val node = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        val view = (node.root as ViewRootForTest).view
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        val bounds = node.boundsInRoot
        return Bitmap.createBitmap(
            bitmap, bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt(),
        )
    }

    private fun update(change: () -> Unit) {
        compose.runOnUiThread {
            change()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
    }
}
