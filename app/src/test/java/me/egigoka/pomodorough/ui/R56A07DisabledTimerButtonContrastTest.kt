package me.egigoka.pomodorough.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R56-A07: disabled primary and Finish timer buttons previously inherited
 * Material's default onSurface (12%/38%) disabled colours, collapsing to
 * 1.00:1 on the landscape Ink surface and 1.10:1 on the portrait Violet focus
 * card in light theme (and 1.38:1 on Lavender in dark theme).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w900dp-h1300dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R56A07DisabledTimerButtonContrastTest {
    @get:Rule val compose = createComposeRule()

    private var scene by mutableStateOf(Scene(TimerPhase.Focus, HeroCase.Running, ready = false))
    private val failures = mutableListOf<String>()

    @Test
    fun disabledButtonColorTokensMeetContrastAndDifferFromEnabledInBothThemes() {
        val (light, dark) = captureBothThemes {
            CapturedColors(
                primary = primaryTimerButtonColors(),
                landscapePrimary = landscapePrimaryTimerButtonColors(),
                finish = finishTimerButtonColors(),
                secondaryContainer = MaterialTheme.colorScheme.secondaryContainer,
                onSecondaryContainer = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
        assertTokenContract("light", light)
        assertTokenContract("dark", dark)
    }

    @Test
    fun lightPortraitDisabledPrimaryAndFinishButtonsStayReadable() =
        assertDisabledFilledControls(darkTheme = false, landscape = false)

    @Test
    fun darkPortraitDisabledPrimaryAndFinishButtonsStayReadable() =
        assertDisabledFilledControls(darkTheme = true, landscape = false)

    @Test
    fun lightLandscapeDisabledPrimaryAndFinishButtonsStayReadable() =
        assertDisabledFilledControls(darkTheme = false, landscape = true)

    @Test
    fun darkLandscapeDisabledPrimaryAndFinishButtonsStayReadable() =
        assertDisabledFilledControls(darkTheme = true, landscape = true)

    @Test
    fun lightExpandedTimerPaneDisabledPrimaryAndFinishStayReadable() =
        assertPaneDisabledButtons(darkTheme = false)

    @Test
    fun darkExpandedTimerPaneDisabledPrimaryAndFinishStayReadable() =
        assertPaneDisabledButtons(darkTheme = true)

    private fun assertTokenContract(theme: String, captured: CapturedColors) {
        // DESIGN §3: primary timer actions use ticket yellow with platformDeep text in day and night.
        assertEquals(DialSpec.brandTicket, captured.primary.containerColor)
        assertEquals(DialSpec.brandPlatformDeep, captured.primary.contentColor)
        assertEquals(DialSpec.brandTicket, captured.landscapePrimary.containerColor)
        assertEquals(DialSpec.brandPlatformDeep, captured.landscapePrimary.contentColor)
        assertEquals(captured.secondaryContainer, captured.finish.containerColor)
        assertEquals(captured.onSecondaryContainer, captured.finish.contentColor)

        listOf(
            "$theme primary" to captured.primary,
            "$theme landscapePrimary" to captured.landscapePrimary,
            "$theme finish" to captured.finish,
        ).forEach { (name, colors) -> assertDisabledColors(name, colors) }
    }

    private fun assertDisabledColors(name: String, colors: ButtonColors) {
        assertEquals("$name disabledContainerColor must be opaque", 1f, colors.disabledContainerColor.alpha)
        assertNotEquals("$name disabledContainerColor must differ from enabled", colors.containerColor, colors.disabledContainerColor)
        assertNotEquals("$name disabledContentColor must differ from enabled", colors.contentColor, colors.disabledContentColor)
        val effectiveContent = colors.disabledContentColor.compositeOver(colors.disabledContainerColor)
        val disabledRatio = contrastRatio(effectiveContent, colors.disabledContainerColor)
        val enabledRatio = contrastRatio(colors.contentColor, colors.containerColor)
        assertTrue("$name disabled contrast is %.2f:1, needs $AaText:1".format(disabledRatio), disabledRatio >= AaText)
        assertTrue(
            "$name disabled contrast %.2f:1 should be softer than enabled %.2f:1".format(disabledRatio, enabledRatio),
            disabledRatio < enabledRatio,
        )
    }

    private fun assertDisabledFilledControls(darkTheme: Boolean, landscape: Boolean) {
        showHero(darkTheme, landscape)
        forEachScene { current ->
            val enabledFills = measureEnabledFills(current, landscape)
            compose.runOnIdle { scene = current.copy(ready = false) }
            compose.waitForIdle()
            measureDisabledControls(current, landscape, enabledFills)
        }
        assertTrue(failures.joinToString("\n", "R56-A07 contrast failures:\n"), failures.isEmpty())
    }

    private fun measureEnabledFills(current: Scene, landscape: Boolean): Map<String, Color> {
        compose.runOnIdle { scene = current.copy(ready = true) }
        compose.waitForIdle()
        return current.case.filledLabels(current.phase).associateWith { label ->
            if (landscape) compose.onNodeWithText(label, useUnmergedTree = true).performScrollTo()
            compose.waitForIdle()
            val frame = renderedFrame(label)
            dominantColorInBox(frame, frameBox(frame, labelNode(label)))
        }
    }

    private fun measureDisabledControls(current: Scene, landscape: Boolean, enabledFills: Map<String, Color>) {
        current.case.filledLabels(current.phase).forEach { label ->
            compose.onNode(hasText(label) and hasClickAction()).assertIsNotEnabled()
            if (landscape) compose.onNodeWithText(label, useUnmergedTree = true).performScrollTo()
            compose.waitForIdle()
            val frame = renderedFrame(label)
            val box = frameBox(frame, labelNode(label))
            val container = dominantColorInBox(frame, box)
            val resolvedText = resolvedTextColor(label).compositeOver(container)
            val glyph = strongestPixelInBox(frame, box, container)
            recordContrast("$current \"$label\" resolved", resolvedText, container, AaText)
            recordContrast("$current \"$label\" rendered", glyph, container, AaText)
            if (container == enabledFills[label]) {
                failures += "$current \"$label\" disabled fill ${hex(container)} matches enabled fill"
            }
        }
        val outlined = current.case.outlinedLabel(current.phase)
        if (landscape) compose.onNodeWithText(outlined, useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        val frame = renderedFrame(outlined)
        val box = frameBox(frame, labelNode(outlined))
        val backdrop = dominantColorInBox(frame, box)
        recordContrast("$current \"$outlined\" sibling outlined", strongestPixelInBox(frame, box, backdrop), backdrop, AaGraphics)
    }

    private fun assertPaneDisabledButtons(darkTheme: Boolean) {
        val state = heroState(Scene(TimerPhase.Focus, HeroCase.Running, ready = false))
        compose.setContent {
            PomodoroughTheme(darkTheme = darkTheme) {
                Box(Modifier.size(PortraitWidth, PaneHeight)) {
                    TodayDialSection(
                        me.egigoka.pomodorough.data.AppState(ready = false, timer = state.timer),
                        state,
                        NoActions,
                        dialSize = 220.dp,
                    )
                }
            }
        }
        compose.waitForIdle()
        listOf("Pause", "Finish").forEach { label ->
            compose.onNode(hasText(label) and hasClickAction()).assertIsNotEnabled()
            val frame = renderedFrame(label)
            val box = frameBox(frame, labelNode(label))
            val container = dominantColorInBox(frame, box)
            val resolvedText = resolvedTextColor(label).compositeOver(container)
            val ratio = contrastRatio(resolvedText, container)
            assertTrue(
                "pane darkTheme=$darkTheme \"$label\" ${hex(resolvedText)} on ${hex(container)} is %.2f:1".format(ratio),
                ratio >= AaText,
            )
        }
    }

    private fun showHero(darkTheme: Boolean, landscape: Boolean) {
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

    private fun forEachScene(measure: (Scene) -> Unit) {
        Phases.forEach { phase ->
            HeroCase.entries.forEach { case -> measure(Scene(phase, case, ready = false)) }
        }
    }

    private fun recordContrast(part: String, foreground: Color, background: Color, minimum: Double) {
        val ratio = contrastRatio(foreground, background)
        if (ratio < minimum) {
            failures += "$part ${hex(foreground)} on ${hex(background)} is %.2f:1, needs $minimum:1".format(ratio)
        }
    }

    private fun <T> captureBothThemes(read: @Composable () -> T): Pair<T, T> {
        val values = arrayOfNulls<Any?>(2)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) { values[0] = read() }
            PomodoroughTheme(darkTheme = true) { values[1] = read() }
        }
        compose.waitForIdle()
        @Suppress("UNCHECKED_CAST")
        return (values[0] as T) to (values[1] as T)
    }

    private fun resolvedTextColor(label: String): Color {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single().layoutInput.style.color
    }

    private fun labelNode(text: String): SemanticsNode =
        compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()

    private fun renderedFrame(anchorLabel: String): Bitmap {
        val view = (labelNode(anchorLabel).root as ViewRootForTest).view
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

    private fun hex(color: Color) = "#%08X".format(color.value.shr(32).toLong())

    private fun heroState(scene: Scene): TimerHeroState {
        val timer = scene.case.status?.let { status ->
            CanonicalTimer("r56-a07-timer", scene.phase, status, 25 * 60_000L, 0L, FutureAnchor, FocusedTask.id)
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

    private data class CapturedColors(
        val primary: ButtonColors,
        val landscapePrimary: ButtonColors,
        val finish: ButtonColors,
        val secondaryContainer: Color,
        val onSecondaryContainer: Color,
    )

    private data class Scene(val phase: String, val case: HeroCase, val ready: Boolean) {
        override fun toString() = "$phase $case${if (ready) "" else " disabled"}"
    }

    private enum class HeroCase(val status: String?) {
        Idle(null),
        Running(TimerStatus.Running),
        Paused(TimerStatus.Paused),
        Finished(TimerStatus.Completed),
        ;

        fun filledLabels(phase: String): List<String> = when (this) {
            Idle -> listOf("Start ${phaseLabelText(phase)}")
            // DESIGN §5: an ended break asks "Back to it?" and offers to continue the task.
            Finished -> listOf(if (phase == TimerPhase.Focus) "Start focus" else "Continue ${FocusedTask.title}")
            Running -> listOf("Pause", "Finish")
            Paused -> listOf("Resume", "Finish")
        }

        fun outlinedLabel(phase: String): String = when (this) {
            Idle -> "Skip to ${skipDestinationLabel(phase)}"
            Running, Paused -> "Cancel"
            Finished -> "Stop sound"
        }
    }

    private companion object {
        const val AaText = 4.5
        const val AaGraphics = 3.0
        const val FutureAnchor = "2999-01-01T00:00:00Z"
        val FocusedTask = FocusTask("r56-a07-task", "Write report")
        val Phases = listOf(TimerPhase.Focus, TimerPhase.ShortBreak, TimerPhase.LongBreak)
        val PortraitWidth = 400.dp
        val PaneHeight = 760.dp
        val LandscapeWidth = 880.dp
        val LandscapeHeight = 420.dp
        val NoActions = TimerHeroActions({}, {}, {}, {}, {})

        fun phaseLabelText(phase: String): String = when (phase) {
            TimerPhase.ShortBreak -> "short break"
            TimerPhase.LongBreak -> "long break"
            else -> "focus"
        }

        fun skipDestination(phase: String): String =
            if (phase == TimerPhase.Focus) TimerPhase.ShortBreak else TimerPhase.Focus

        fun skipDestinationLabel(phase: String): String =
            if (phase == TimerPhase.Focus) "short break" else "focus"
    }
}
