package me.egigoka.pomodorough.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R55-AV07: on the landscape Ink surface (phone landscape and the fold panes) a
 * press tinted the outlined controls by about a tenth of a Violet or Cloud ripple
 * (1.02:1 and 1.30:1 against rest), and disabled Skip text was Ink on Ink.
 * R55-AV08: the portrait card outlines measured 1.90:1 (task selector) and 2.90:1
 * (Skip, Cancel, Stop sound) on the Lavender break card.
 *
 * Renders the production TimerHero in both themes through Robolectric native
 * graphics and measures what was painted, for every phase, timer state and
 * control state: each outline against the card behind it, each disabled label
 * against its backdrop, and each pressed control against itself at rest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w900dp-h1300dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R55AV07AV08TimerControlContrastTest {
    @get:Rule val compose = createComposeRule()

    private var scene by mutableStateOf(Scene(TimerPhase.Focus, HeroCase.Idle, ready = true))
    private val failures = mutableListOf<String>()

    @Test
    fun lightPortraitOutlinesReachThreeToOne() = assertPortraitOutlines(darkTheme = false)

    @Test
    fun darkPortraitOutlinesReachThreeToOne() = assertPortraitOutlines(darkTheme = true)

    @Test
    fun lightPortraitDisabledLabelsStayVisible() = assertDisabledLabels(darkTheme = false, landscape = false)

    @Test
    fun darkPortraitDisabledLabelsStayVisible() = assertDisabledLabels(darkTheme = true, landscape = false)

    @Test
    fun lightInkSurfacePressIsVisible() = assertPressedControls(darkTheme = false)

    @Test
    fun darkInkSurfacePressIsVisible() = assertPressedControls(darkTheme = true)

    @Test
    fun lightInkSurfaceDisabledLabelsStayVisible() = assertDisabledLabels(darkTheme = false, landscape = true)

    @Test
    fun darkInkSurfaceDisabledLabelsStayVisible() = assertDisabledLabels(darkTheme = true, landscape = true)

    private fun assertPortraitOutlines(darkTheme: Boolean) {
        show(darkTheme, landscape = false)
        forEachScene(ready = true) { current ->
            val frame = renderedFrame()
            current.case.outlined(current.phase).forEach { label ->
                val button = frameBox(frame, button(label))
                val backdrop = dominantColor(frame, button)
                val edge = strongestPixel(frame, outlineStrip(button), backdrop)
                record("$current \"$label\" outline", edge, backdrop, AaGraphics)
            }
        }
        assertNoFailures()
    }

    private fun assertDisabledLabels(darkTheme: Boolean, landscape: Boolean) {
        show(darkTheme, landscape)
        forEachScene(ready = false) { current ->
            current.case.labels(current.phase).forEach { label ->
                // The landscape column scrolls; the portrait hero leaves scrolling to its screen.
                if (landscape) compose.onNodeWithText(label, useUnmergedTree = true).performScrollTo()
                compose.waitForIdle()
                val frame = renderedFrame()
                val text = frameBox(frame, label(label))
                val backdrop = dominantColor(frame, text)
                record("$current \"$label\" text", strongestPixel(frame, text, backdrop), backdrop, AaGraphics)
            }
        }
        assertNoFailures()
    }

    private fun assertPressedControls(darkTheme: Boolean) {
        show(darkTheme, landscape = true)
        forEachScene(ready = true) { current ->
            current.case.outlined(current.phase).forEach { label -> measurePress(current, label) }
        }
        assertNoFailures()
    }

    // A held press, cancelled before it lifts so no click runs. The pressed fill
    // is the most frequent pixel of the pressed button; its labels must read on it.
    private fun measurePress(current: Scene, label: String) {
        compose.onNode(hasText(label) and hasClickAction()).performScrollTo()
        compose.waitForIdle()
        val resting = renderedFrame()
        val rest = dominantColor(resting, frameBox(resting, button(label)))
        compose.onNode(hasText(label) and hasClickAction()).performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(PressSettleMs)
        compose.waitForIdle()
        val pressedFrame = renderedFrame()
        val pressed = dominantColor(pressedFrame, frameBox(pressedFrame, button(label)))
        record("$current pressed \"$label\" fill", pressed, rest, AaGraphics)
        current.case.labelsIn(label).forEach { part ->
            val text = frameBox(pressedFrame, label(part))
            record("$current pressed \"$part\" text", strongestPixel(pressedFrame, text, pressed), pressed, AaText)
        }
        compose.onNode(hasText(label) and hasClickAction()).performTouchInput { cancel() }
        compose.waitForIdle()
    }

    private fun forEachScene(ready: Boolean, measure: (Scene) -> Unit) {
        Phases.forEach { phase ->
            HeroCase.entries.forEach { case ->
                compose.runOnIdle { scene = Scene(phase, case, ready) }
                compose.waitForIdle()
                measure(scene)
            }
        }
    }

    private fun record(part: String, foreground: Color, backdrop: Color, minimum: Double) {
        val ratio = contrastRatio(foreground, backdrop)
        val line = "$part ${hex(foreground)} on ${hex(backdrop)} is %.2f:1, needs $minimum:1".format(ratio)
        println("R55-AV07AV08 $line")
        if (ratio < minimum) failures += line
    }

    private fun assertNoFailures() =
        assertTrue(failures.joinToString("\n", "below the minimum contrast:\n"), failures.isEmpty())

    private fun button(label: String): SemanticsNode =
        compose.onNode(hasText(label) and hasClickAction()).fetchSemanticsNode()

    private fun label(text: String): SemanticsNode =
        compose.onNode(hasText(text) and !hasTestTag(TimerDialTaskTag), useUnmergedTree = true).fetchSemanticsNode()

    private fun renderedFrame(): Bitmap {
        val view = (compose.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        val frame = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(frame)) }
        return frame
    }

    private fun frameBox(frame: Bitmap, node: SemanticsNode): IntRect {
        val bounds = node.boundsInRoot
        val box = IntRect(
            bounds.left.toInt().coerceAtLeast(0), bounds.top.toInt().coerceAtLeast(0),
            bounds.right.toInt().coerceAtMost(frame.width), bounds.bottom.toInt().coerceAtMost(frame.height),
        )
        assertTrue("node at $bounds is outside the rendered frame", box.width > 0 && box.height > 0)
        return box
    }

    // Glyphs and outlines cover the smaller share of a box, so the most
    // frequent rendered pixel is the surface the part sits on.
    private fun dominantColor(frame: Bitmap, box: IntRect): Color = dominantColorInBox(frame, box)

    // The solid core of a glyph or an outline: the pixel furthest from the backdrop.
    private fun strongestPixel(frame: Bitmap, box: IntRect, backdrop: Color): Color =
        strongestPixelInBox(frame, box, backdrop)

    // The start of a button's middle rows, where its outline crosses and its label does not reach.
    private fun outlineStrip(button: IntRect): IntRect {
        val middle = button.top + button.height / 2
        return IntRect(button.left, middle - 1, button.left + button.height / 4, middle + 1)
    }

    private fun hex(color: Color) = "#%08X".format(color.value.shr(32).toLong())

    private fun show(darkTheme: Boolean, landscape: Boolean) {
        compose.setContent {
            PomodoroughTheme(darkTheme = darkTheme) {
                val size = if (landscape) Modifier.size(LandscapeWidth, LandscapeHeight) else Modifier.width(PortraitWidth)
                key(scene) {
                    Box(size) { TimerHero(heroState(scene), NoActions, landscape = landscape) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun heroState(scene: Scene): TimerHeroState {
        val timer = scene.case.status?.let { status ->
            CanonicalTimer("r55-av07-timer", scene.phase, status, 25 * 60_000L, 0L, FutureAnchor, FocusedTask.id)
        }
        return TimerHeroState(
            timer = timer,
            activeCompletionAlertTimerId = timer?.id.takeIf { scene.case == HeroCase.Finished },
            settings = TimerSettings(selectedPhase = scene.phase),
            longBreakProgress = 2,
            ready = scene.ready,
            tasks = listOf(FocusedTask),
            selectedTaskId = FocusedTask.id,
            mutationsEnabled = scene.ready,
            skipDestinationPhase = skipDestination(scene.phase),
        )
    }

    private data class Scene(val phase: String, val case: HeroCase, val ready: Boolean) {
        override fun toString() = "$phase $case${if (ready) "" else " disabled"}"
    }

    // Each timer state with the outlined controls it shows. The task selector
    // shows outside breaks; its title sits in the button next to its label.
    // DESIGN §5: a running break hides it, and an ended break offers "Switch task".
    private enum class HeroCase(val status: String?) {
        Idle(null),
        Running(TimerStatus.Running),
        Finished(TimerStatus.Completed),
        ;

        fun outlined(phase: String): List<String> = listOf(actionLabel(phase)) + taskControl(phase)

        fun labels(phase: String): List<String> =
            outlined(phase) + listOfNotNull(FocusedTask.title.takeIf { FocusTaskLabel in outlined(phase) })

        private fun taskControl(phase: String): List<String> = when {
            phase == TimerPhase.Focus || this == Idle -> listOf(FocusTaskLabel)
            this == Running -> emptyList()
            else -> listOf(SwitchTaskLabel)
        }

        fun labelsIn(button: String): List<String> =
            if (button == FocusTaskLabel) listOf(FocusTaskLabel, FocusedTask.title) else listOf(button)

        private fun actionLabel(phase: String): String = when (this) {
            Idle -> "Skip to ${skipDestinationLabel(phase)}"
            Running -> "Cancel"
            Finished -> "Stop sound"
        }
    }

    private companion object {
        // WCAG AA: 4.5:1 for text, 3:1 for graphics a control needs to be seen.
        const val AaText = 4.5
        const val AaGraphics = 3.0

        // Past the tap delay a scrolling parent puts on a press, and the ripple's growth.
        const val PressSettleMs = 1_000L

        // A running timer anchored in the future has no elapsed time, so the frame does not depend on the clock.
        const val FutureAnchor = "2999-01-01T00:00:00Z"
        const val FocusTaskLabel = "FOCUS TASK"
        const val SwitchTaskLabel = "Switch task"
        val FocusedTask = FocusTask("r55-av07-task", "Write report")
        val Phases = listOf(TimerPhase.Focus, TimerPhase.ShortBreak, TimerPhase.LongBreak)
        val PortraitWidth = 400.dp
        val LandscapeWidth = 880.dp
        val LandscapeHeight = 420.dp
        val NoActions = TimerHeroActions({}, {}, {}, {}, {})

        fun skipDestination(phase: String): String =
            if (phase == TimerPhase.Focus) TimerPhase.ShortBreak else TimerPhase.Focus

        fun skipDestinationLabel(phase: String): String =
            if (phase == TimerPhase.Focus) "short break" else "focus"
    }
}
