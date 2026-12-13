package me.egigoka.pomodorough.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import kotlin.math.roundToInt

@RunWith(Parameterized::class)
class R49A03FoldBoundaryTest(
    private val orientation: FoldHingeOrientation,
    private val density: Float,
    private val direction: LayoutDirection,
) {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var hinge by mutableStateOf<HingeBoundsPx?>(null)
    private var state by mutableStateOf(AppState(ready = true, authStatus = AuthStatus.SignedOut))
    private var enabled by mutableStateOf(true)
    private val clicks = mutableListOf<String>()

    @Test
    fun boundaryAndFullSpanTransitionsKeepEveryAvailableTimerState() {
        show()
        val content = bounds("timer_fold_content")
        val intervals = intervals(content)
        listOf("idle", TimerStatus.Running, TimerStatus.Paused, TimerStatus.Completed).forEach { status ->
            val nextState = timerState(status)
            intervals.forEach { (name, interval) ->
                val original = original(content, interval)
                rule.runOnIdle {
                    state = nextState
                    enabled = true
                    hinge = original
                    clicks.clear()
                }
                val root = rule.onNodeWithTag("timer_fold_content", useUnmergedTree = true).fetchSemanticsNode()
                if (name == "full span") {
                    assertOccluded(root)
                } else {
                    assertAvailable(root, content, original, status, name)
                }
            }
        }
        rule.runOnIdle { enabled = false }
        rule.onNodeWithText("Start focus").assertIsNotEnabled()
        rule.onNodeWithText("Stop sound").assertIsNotEnabled()
    }

    private fun show() {
        rule.runOnUiThread { WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density)) {
                PomodoroughTheme {
                    CompositionLocalProvider(LocalLayoutDirection provides direction) {
                        Box(Modifier.fillMaxSize().absolutePadding(left = 19.dp, top = 23.dp, right = 43.dp, bottom = 67.dp)) {
                            HalfOpenTimerScreen(state, enabled, actions(),
                                FoldWindowState(FoldPosture.HalfOpen, orientation, hinge), MainTab.Timer, {})
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun intervals(content: Rect): List<Pair<String, Pair<Int, Int>>> {
        val start = (if (orientation == FoldHingeOrientation.Vertical) content.left else content.top).roundToInt()
        val end = (if (orientation == FoldHingeOrientation.Vertical) content.right else content.bottom).roundToInt()
        val interior = start + ((end - start) * 0.43f).roundToInt()
        return listOf(
            "interior" to (interior to interior + 11),
            "before" to (start - 15 to start - 5), "start edge" to (start to start),
            "partial start" to (start - 10 to start + 20),
            "end edge" to (end to end), "after" to (end + 10 to end + 30),
            "partial end" to (end - 20 to end + 10),
            "full span" to (start - 10 to end + 10),
            "interior hairline" to (interior to interior),
            "return interior" to (interior to interior + 11),
        )
    }

    private fun original(content: Rect, interval: Pair<Int, Int>): HingeBoundsPx =
        if (orientation == FoldHingeOrientation.Vertical) {
            HingeBoundsPx(interval.first, content.top.toInt(), interval.second, content.bottom.toInt())
        } else HingeBoundsPx(content.left.toInt(), interval.first, content.right.toInt(), interval.second)

    private fun assertAvailable(
        root: SemanticsNode,
        content: Rect,
        original: HingeBoundsPx,
        status: String,
        name: String,
    ) {
        val expected = expectedRegions(content, original)
        val allNodes = flatten(root)
        val readoutPane = singleTagged(allNodes, "timer_fold_readout")
        val controlsPane = singleTagged(allNodes, "timer_fold_controls")
        assertVisible(readoutPane, "$name readout pane")
        if (expected.size == 1) {
            assertEquals("$name usable region", expected.single(), raw(singleTagged(allNodes, "timer_fold_available")))
        } else {
            assertEquals(expected.first(), raw(readoutPane))
            assertEquals(expected.last(), raw(controlsPane))
        }
        assertRawInside(raw(readoutPane), expected.first(), original)
        assertRawInside(raw(controlsPane), expected.last(), original)
        val progress = flatten(readoutPane).single { SemanticsProperties.ProgressBarRangeInfo in it.config }
        assertVisible(progress, "$name progress bar")
        assertRawInside(raw(progress), expected.first(), original)
        assertButtons(
            controlsPane = controlsPane,
            region = expected.last(),
            original = original,
            status = status,
            exerciseTouch = shouldTouchInterval(name, status),
            exerciseSemanticsClick = name in TouchIntervals,
        )
    }

    // Oracle uses measured content and the original physical hinge, never production geometry output.
    private fun expectedRegions(content: Rect, original: HingeBoundsPx): List<Rect> =
        if (orientation == FoldHingeOrientation.Vertical) {
            listOf(
                Rect(content.left, content.top, original.left.toFloat().coerceIn(content.left, content.right), content.bottom),
                Rect(original.right.toFloat().coerceIn(content.left, content.right), content.top, content.right, content.bottom),
            )
        } else {
            listOf(
                Rect(content.left, content.top, content.right, original.top.toFloat().coerceIn(content.top, content.bottom)),
                Rect(content.left, original.bottom.toFloat().coerceIn(content.top, content.bottom), content.right, content.bottom),
            )
        }.filter { it.width > 0 && it.height > 0 }

    private fun assertButtons(
        controlsPane: SemanticsNode,
        region: Rect,
        original: HingeBoundsPx,
        status: String,
        exerciseTouch: Boolean,
        exerciseSemanticsClick: Boolean,
    ) {
        val controlDescendants = flatten(controlsPane)
        labels(status).forEach { label ->
            val labelNode = controlDescendants.firstOrNull { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true
            }
            assertTrue("missing button '$label'", labelNode != null)
            val node = checkNotNull(labelNode)
            assertVisible(node, "button '$label'")
            assertRawInside(raw(node), region, original)
            if (exerciseTouch) {
                rule.onNodeWithText(label).performTouchInput { click() }
            } else if (exerciseSemanticsClick) {
                rule.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick)
            }
        }
        val clickable = controlDescendants.filter { SemanticsActions.OnClick in it.config }
        assertTrue(clickable.isNotEmpty())
        clickable.forEach {
            assertVisible(it, "clickable control")
            assertRawInside(raw(it), region, original)
            assertEquals(direction, it.layoutInfo.layoutDirection)
        }
        if (exerciseTouch || exerciseSemanticsClick) assertCallbacks(status)
    }

    private fun assertRawInside(actual: Rect, region: Rect, original: HingeBoundsPx) {
        assertTrue("raw $actual must have positive dimensions", actual.width > 0 && actual.height > 0)
        assertTrue("raw $actual inside $region", actual.left >= region.left && actual.top >= region.top &&
            actual.right <= region.right && actual.bottom <= region.bottom)
        assertFalse("raw $actual crosses original $original", actual.left < original.right && actual.right > original.left &&
            actual.top < original.bottom && actual.bottom > original.top)
    }

    private fun assertOccluded(root: SemanticsNode) {
        val allNodes = flatten(root)
        assertEquals(1, tagged(allNodes, "timer_fold_occluded").size)
        assertEquals(0, tagged(allNodes, "timer_fold_readout").size)
        assertEquals(0, tagged(allNodes, "timer_fold_controls").size)
        assertTrue(clicks.isEmpty())
    }

    private fun flatten(root: SemanticsNode): List<SemanticsNode> = buildList {
        fun visit(node: SemanticsNode) {
            add(node)
            node.children.forEach(::visit)
        }
        visit(root)
    }

    private fun tagged(nodes: List<SemanticsNode>, tag: String): List<SemanticsNode> =
        nodes.filter { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    private fun singleTagged(nodes: List<SemanticsNode>, tag: String): SemanticsNode {
        val matches = tagged(nodes, tag)
        assertEquals("expected exactly one '$tag'", 1, matches.size)
        return matches.single()
    }

    private fun assertVisible(node: SemanticsNode, label: String) {
        val clipped = node.boundsInWindow
        assertTrue("$label must be visible ($clipped)", clipped.width > 0f && clipped.height > 0f)
    }

    private fun assertCallbacks(status: String) {
        val expected = when (status) {
            TimerStatus.Running, TimerStatus.Paused -> listOf("toggle", "finish", "cancel")
            TimerStatus.Completed -> listOf("toggle", "stop")
            else -> listOf("toggle")
        }
        rule.runOnIdle { assertEquals(expected, clicks) }
    }

    private fun shouldTouchInterval(name: String, status: String): Boolean = when (name) {
        "interior" -> status == TimerStatus.Running || status == TimerStatus.Completed
        "partial start" -> status == TimerStatus.Paused || status == "idle"
        "return interior" -> status == TimerStatus.Running
        else -> false
    }

    private fun labels(status: String): List<String> = when (status) {
        TimerStatus.Running -> listOf("Pause", "Finish", "Cancel")
        TimerStatus.Paused -> listOf("Resume", "Finish", "Cancel")
        TimerStatus.Completed -> listOf("Start focus", "Stop sound")
        else -> listOf("Start focus")
    }

    private fun timerState(status: String): AppState {
        val timer = if (status == "idle") null else CanonicalTimer(
            "boundary-timer", TimerPhase.Focus, status, 1500000L, 1000L, "2026-10-13T12:00:00Z",
        )
        return AppState(ready = true, authStatus = AuthStatus.SignedOut, timer = timer,
            completionAlertTimerId = if (status == TimerStatus.Completed) "boundary-timer" else null)
    }

    private fun actions() = TimerContentActions(AppHeaderActions({}, {}, {}),
        TimerHeroActions({ clicks += "toggle" }, { clicks += "finish" }, { clicks += "cancel" }, { clicks += "stop" }, {}), {}, {})

    private fun bounds(tag: String): Rect = raw(rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode())

    private fun raw(node: SemanticsNode): Rect {
        val coordinates = node.layoutInfo.coordinates
        val origin = coordinates.positionInWindow()
        return Rect(origin.x, origin.y, origin.x + coordinates.size.width, origin.y + coordinates.size.height)
    }

    companion object {
        // Real touch hit-testing covers split-pane, leading-edge single-pane, and post-full-span recovery
        // for every parameterized (orientation, density, direction) and timer status; all 10 intervals
        // verify full geometry, visibility, clickability, and layout-direction invariants.
        private val TouchIntervals = setOf("interior", "partial start", "return interior")

        @JvmStatic
        @Parameterized.Parameters(name = "{0}, density={1}, {2}")
        fun cases(): List<Array<Any>> = listOf(FoldHingeOrientation.Vertical, FoldHingeOrientation.Horizontal)
            .flatMap { orientation -> listOf(1f, 1.5f, 2.625f).flatMap { density ->
                LayoutDirection.entries.map { direction -> arrayOf(orientation, density, direction) }
            } }
    }
}
