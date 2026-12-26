package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlin.math.abs
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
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

/**
 * R55-AV09: on a half-open fold the controls pane stacked the task selector
 * directly on the action row, 0 px apart, so the two read as one block and
 * invited a mis-tap. Phone landscape keeps them 94 px apart.
 *
 * Renders the production half-open Timer screen on the audit's foldable
 * window (1768 x 2208 px at 420 dpi) and on the same window shrunk to 80 %,
 * then reads the controls' laid-out bounds. In every posture, theme, layout
 * direction, font scale and timer state, every action must start below the
 * selector with a visible gap, the gap must keep its share of the controls
 * pane's shorter side when the window shrinks (a fixed dp gap keeps its
 * pixels instead), and each control keeps a 48 dp touch target.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w673dp-h841dp-420dpi")
class R55AV09FoldControlsGapTest {
    @get:Rule val compose = createComposeRule()

    private var scene by mutableStateOf(Scene(TimerCase.Idle, FontScales.first(), FullWindow))
    private val failures = mutableListOf<String>()

    @Test fun lightBookLtr() = assertControlsKeepTheirGap(darkTheme = false, Hinge.Book, LayoutDirection.Ltr)

    @Test fun darkBookLtr() = assertControlsKeepTheirGap(darkTheme = true, Hinge.Book, LayoutDirection.Ltr)

    @Test fun lightBookRtl() = assertControlsKeepTheirGap(darkTheme = false, Hinge.Book, LayoutDirection.Rtl)

    @Test fun darkBookRtl() = assertControlsKeepTheirGap(darkTheme = true, Hinge.Book, LayoutDirection.Rtl)

    @Test fun lightTabletopLtr() = assertControlsKeepTheirGap(darkTheme = false, Hinge.Tabletop, LayoutDirection.Ltr)

    @Test fun darkTabletopLtr() = assertControlsKeepTheirGap(darkTheme = true, Hinge.Tabletop, LayoutDirection.Ltr)

    @Test fun lightTabletopRtl() = assertControlsKeepTheirGap(darkTheme = false, Hinge.Tabletop, LayoutDirection.Rtl)

    @Test fun darkTabletopRtl() = assertControlsKeepTheirGap(darkTheme = true, Hinge.Tabletop, LayoutDirection.Rtl)

    // The fix is fold-only: phone landscape keeps the selector below the
    // long-break dots, one hero spacing on each side of them.
    @Test
    @Config(qualifiers = PhoneLandscape)
    fun phoneLandscapeSpacingIsUnchanged() {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                LandscapeTimerScreen(appState(TimerCase.Idle), mutationsEnabled = true, actions = NoActions)
            }
        }
        compose.waitForIdle()
        val dots = node(hasContentDescription("Pomodoro progress", substring = true)).box()
        val selector = selectorBox()
        val actions = TimerCase.Idle.actions.map { actionBox(it) }
        val spacing = with(compose.density) { PhoneLandscapeHeroSpacingDp.dp.toPx() }
        println("R55-AV09 phone landscape actions=$actions dots=$dots selector=$selector")
        assertNear("dots below the actions", dots.top - actions.maxOf { it.bottom }, spacing)
        assertNear("selector below the dots", selector.top - dots.bottom, spacing)
    }

    private fun assertControlsKeepTheirGap(darkTheme: Boolean, hinge: Hinge, direction: LayoutDirection) {
        show(darkTheme, hinge, direction)
        FontScales.forEach { scale ->
            TimerCase.entries.forEach { case ->
                val label = "$hinge ${if (darkTheme) "dark" else "light"} $direction font $scale $case"
                val full = measure("$label full", Scene(case, scale, FullWindow))
                val shrunk = measure("$label shrunk", Scene(case, scale, ShrunkWindow))
                if (full != null && shrunk != null) checkGapFollowsThePane(label, full, shrunk)
            }
        }
        assertTrue(failures.joinToString("\n", "fold controls gap:\n"), failures.isEmpty())
    }

    // The gap's share of the pane's shorter side, or null when the scene failed.
    private fun measure(label: String, next: Scene): Double? {
        compose.runOnIdle { scene = next }
        compose.waitForIdle()
        val pane = compose.onNodeWithTag("timer_fold_controls").fetchSemanticsNode().box()
        val selector = selectorBox()
        val actions = next.case.actions.associateWith { actionBox(it) }
        val gap = actions.values.minOf { it.top } - selector.bottom
        val share = gap / minOf(pane.width, pane.height).toDouble()
        println("R55-AV09 $label pane=$pane selector=$selector gap=$gap share=%.4f actions=$actions".format(share))
        val before = failures.size
        checkTouchTargets(label, selector, actions)
        actions.forEach { (action, box) ->
            check(label, !box.overlaps(selector)) { "\"$action\" $box overlaps the task selector $selector" }
        }
        check(label, share >= MinimumGapShare) {
            "the actions start $gap px below the task selector, under $MinimumGapShare of the pane's " +
                "shorter side ${minOf(pane.width, pane.height)} px"
        }
        return share.takeIf { failures.size == before }
    }

    private fun checkTouchTargets(label: String, selector: Rect, actions: Map<String, Rect>) {
        val minimum = with(compose.density) { TouchTargetDp.dp.toPx() } - RoundingPx
        check(label, selector.height >= minimum) { "task selector is ${selector.height} px high, under $minimum" }
        actions.forEach { (action, box) ->
            check(label, box.height >= minimum && box.width >= minimum) {
                "\"$action\" is ${box.width} x ${box.height} px, under $minimum px"
            }
        }
    }

    // A gap set in dp keeps its pixels when the pane shrinks, so its share of
    // the pane grows by the shrink factor; a pane-derived gap keeps its share.
    private fun checkGapFollowsThePane(label: String, full: Double, shrunk: Double) {
        check(label, abs(shrunk / full - 1) <= ShareTolerance) {
            "gap share %.4f of the full pane became %.4f of the shrunk pane: the gap does not follow the pane"
                .format(full, shrunk)
        }
    }

    private fun assertNear(what: String, actual: Float, expected: Float) {
        assertTrue("$what: $actual px, expected $expected px", abs(actual - expected) <= RoundingPx)
    }

    private fun check(label: String, passed: Boolean, message: () -> String) {
        if (!passed) failures += "$label: ${message()}"
    }

    private fun selectorBox(): Rect = node(hasText(SelectorLabel) and hasClickAction()).box()

    private fun actionBox(label: String): Rect = node(hasText(label) and hasClickAction()).box()

    private fun node(matcher: SemanticsMatcher): SemanticsNode = compose.onNode(matcher).fetchSemanticsNode()

    // Laid-out bounds, not clipped to the scrolling pane, so a control below
    // the first screen still reports where it sits.
    private fun SemanticsNode.box(): Rect = Rect(positionInRoot, size.toSize())

    private fun show(darkTheme: Boolean, hinge: Hinge, direction: LayoutDirection) {
        compose.setContent {
            PomodoroughTheme(darkTheme = darkTheme) {
                key(scene) {
                    val current = scene
                    // The window shrinks from its top-left corner, so the hinge
                    // bounds stay in window pixels in either layout direction.
                    Box(Modifier.fillMaxSize(current.windowShare)) {
                        CompositionLocalProvider(LocalLayoutDirection provides direction) {
                            AtFontScale(current.fontScale) { FoldTimerScreen(current.case, hinge) }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Composable
    private fun FoldTimerScreen(case: TimerCase, hinge: Hinge) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val bounds = hinge.bounds(constraints.maxWidth, constraints.maxHeight)
            val fold = FoldWindowState(FoldPosture.HalfOpen, hinge.orientation, bounds)
            HalfOpenTimerScreen(appState(case), true, NoActions, fold)
        }
    }

    private fun appState(case: TimerCase): AppState {
        val timer = case.status?.let { status ->
            CanonicalTimer("r55-av09-timer", TimerPhase.Focus, status, 25 * 60_000L, 0L, FutureAnchor, FocusedTask.id)
        }
        return AppState(
            ready = true,
            authStatus = AuthStatus.SignedOut,
            timer = timer,
            tasks = listOf(FocusedTask),
            selectedTaskId = FocusedTask.id,
            settings = TimerSettings(selectedPhase = case.selectedPhase),
            completionAlertTimerId = timer?.id.takeIf { case.status == TimerStatus.Completed },
            skipDestinationPhase = TimerPhase.Focus,
        )
    }

    private data class Scene(val case: TimerCase, val fontScale: Float, val windowShare: Float)

    // Each timer state with the actions its controls pane shows.
    private enum class TimerCase(val status: String?, val selectedPhase: String, val actions: List<String>) {
        Idle(null, TimerPhase.ShortBreak, listOf("Start short break", "Skip to focus")),
        Running(TimerStatus.Running, TimerPhase.Focus, listOf("Pause", "Finish", "Cancel")),
        Finished(TimerStatus.Completed, TimerPhase.Focus, listOf("Start focus", "Stop sound")),
    }

    private enum class Hinge(val orientation: FoldHingeOrientation) {
        Book(FoldHingeOrientation.Vertical),
        Tabletop(FoldHingeOrientation.Horizontal),
        ;

        fun bounds(windowWidth: Int, windowHeight: Int): HingeBoundsPx = when (this) {
            Book -> HingeBoundsPx(windowWidth / 2, 0, windowWidth / 2, windowHeight)
            Tabletop -> HingeBoundsPx(0, windowHeight / 2, windowWidth, windowHeight / 2)
        }
    }

    private companion object {
        val FontScales = listOf(1f, 1.3f, 1.5f, 2f)
        const val FullWindow = 1f
        const val ShrunkWindow = 0.8f

        // The pane-derived gap is about 4.6 % of the controls pane's shorter
        // side (5 % of the surface's box, inside two 2 % insets). Under 3 % it
        // drops to about the 10 dp spacing between wrapped action rows in a
        // book pane and no longer sets the selector apart.
        const val MinimumGapShare = 0.03

        // Pixel rounding of the gap and the insets moves the share by under 4 %
        // between the two window sizes; a fixed dp gap moves it by 25 %.
        const val ShareTolerance = 0.08

        const val TouchTargetDp = 48
        const val RoundingPx = 1.5f

        // One LandscapeTimerSpacing unit on this phone (landscapeHeroSpacing).
        const val PhoneLandscapeHeroSpacingDp = 10

        // A flat phone (1080 x 2424 px at 420 dpi) turned to landscape.
        const val PhoneLandscape = "en-w923dp-h411dp-land-420dpi"
        const val SelectorLabel = "FOCUS TASK"
        const val FutureAnchor = "2999-01-01T00:00:00Z"
        val FocusedTask = FocusTask("r55-av09-task", "Write report")
        val NoActions = TimerContentActions(
            AppHeaderActions({}, {}, {}),
            TimerHeroActions({}, {}, {}, {}, {}),
            {},
            {},
        )
    }
}
