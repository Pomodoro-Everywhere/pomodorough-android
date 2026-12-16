package me.egigoka.pomodorough.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.IntRect
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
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
import kotlin.math.abs

/**
 * R56-A10: HalfOpenTimerScreen must subdue MainNavigationBar while a timer is
 * running on the Timer tab, matching MainScreenScaffold, and keep the live
 * Butter indicator when idle/paused/completed or on non-Timer tabs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w673dp-h841dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R56A10HalfOpenSubduedNavTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun navigationSubduedPolicyMatchesRunningTimerTabOnly() {
        assertTrue(isNavigationSubdued(running = true, activeTab = MainTab.Timer))
        assertFalse(isNavigationSubdued(running = false, activeTab = MainTab.Timer))
        MainTab.entries.filter { it != MainTab.Timer }.forEach { tab ->
            assertFalse("running on $tab", isNavigationSubdued(running = true, activeTab = tab))
            assertFalse("idle on $tab", isNavigationSubdued(running = false, activeTab = tab))
        }
    }

    @Test
    fun halfOpenSubduesNavigationBarWhileRunningOnTimerTab() {
        renderHalfOpen(appState(TimerStatus.Running), MainTab.Timer)
        assertNavigationBarSubdued(
            node = compose.onNodeWithTag("timer_fold_navigation").fetchSemanticsNode(),
            expectedSubdued = true,
            label = "half-open running on Timer",
        )
    }

    @Test
    fun halfOpenDoesNotSubdueNavigationBarWhenIdlePausedOrCompleted() {
        var state by mutableStateOf(appState(status = null))
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                HalfOpenFixture(state, MainTab.Timer)
            }
        }
        listOf(null to "idle", TimerStatus.Paused to "paused", TimerStatus.Completed to "completed")
            .forEach { (status, name) ->
                state = appState(status)
                compose.waitForIdle()
                assertNavigationBarSubdued(
                    node = compose.onNodeWithTag("timer_fold_navigation").fetchSemanticsNode(),
                    expectedSubdued = false,
                    label = "half-open $name on Timer",
                )
            }
    }

    @Test
    fun halfOpenDoesNotSubdueNavigationBarOnNonTimerTabsWhileRunning() {
        var activeTab by mutableStateOf(MainTab.Tasks)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                HalfOpenFixture(appState(TimerStatus.Running), activeTab)
            }
        }
        MainTab.entries.filter { it != MainTab.Timer }.forEach { tab ->
            activeTab = tab
            compose.waitForIdle()
            assertNavigationBarSubdued(
                node = compose.onNodeWithTag("timer_fold_navigation").fetchSemanticsNode(),
                expectedSubdued = false,
                label = "half-open running on $tab",
            )
        }
    }

    @Test
    fun halfOpenUpdatesSubduedNavigationBarAcrossTimerTransitions() {
        var state by mutableStateOf(appState(status = null))
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                HalfOpenFixture(state, MainTab.Timer)
            }
        }
        val transitions = listOf(
            Triple(null, false, "initial idle"),
            Triple(TimerStatus.Running, true, "started running"),
            Triple(TimerStatus.Paused, false, "paused"),
            Triple(TimerStatus.Running, true, "resumed running"),
            Triple(TimerStatus.Completed, false, "completed"),
        )
        transitions.forEach { (status, expectedSubdued, label) ->
            state = appState(status)
            compose.waitForIdle()
            assertNavigationBarSubdued(
                node = compose.onNodeWithTag("timer_fold_navigation").fetchSemanticsNode(),
                expectedSubdued = expectedSubdued,
                label = "half-open transition $label",
            )
        }
    }

    @Test
    @Config(qualifiers = PhonePortrait)
    fun mainScreenScaffoldSubduesRunningTimerTabAndRestoresOnOtherTabsOrIdle() {
        var state by mutableStateOf(appState(TimerStatus.Running))
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                StaticPomodoroughScreen(state)
            }
        }
        compose.waitForIdle()
        assertNavigationBarSubdued(selectedTabNode(), expectedSubdued = true, label = "scaffold running Timer")

        compose.onNode(tabNodeWithLabel("Tasks")).performClick()
        compose.waitForIdle()
        assertNavigationBarSubdued(selectedTabNode(), expectedSubdued = false, label = "scaffold running Tasks")

        compose.onNode(tabNodeWithLabel("Timer")).performClick()
        compose.waitForIdle()
        assertNavigationBarSubdued(selectedTabNode(), expectedSubdued = true, label = "scaffold back to Timer")

        state = appState(TimerStatus.Paused)
        compose.waitForIdle()
        assertNavigationBarSubdued(selectedTabNode(), expectedSubdued = false, label = "scaffold paused Timer")

        state = appState(status = null)
        compose.waitForIdle()
        assertNavigationBarSubdued(selectedTabNode(), expectedSubdued = false, label = "scaffold idle Timer")
    }

    @Test
    fun halfOpenSelectedTabMatchesMainNavigationBarSubduedColors() {
        var running by mutableStateOf(true)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                HalfOpenFixture(appState(if (running) TimerStatus.Running else null), MainTab.Timer)
            }
        }
        compose.waitForIdle()
        val runningPixels = countIndicatorPixels(selectedTabNode())
        assertEquals("running half-open should have no Butter indicator", 0, runningPixels.butterCount)
        assertTrue("running half-open should render subdued indicator", runningPixels.subduedCount > 0)

        running = false
        compose.waitForIdle()
        val idlePixels = countIndicatorPixels(selectedTabNode())
        assertTrue("idle half-open should render Butter indicator", idlePixels.butterCount > 0)
    }

    private fun renderHalfOpen(state: AppState, activeTab: MainTab) {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                HalfOpenFixture(state, activeTab)
            }
        }
        compose.waitForIdle()
    }

    @Composable
    private fun HalfOpenFixture(state: AppState, activeTab: MainTab) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val hinge = HingeBoundsPx(constraints.maxWidth / 2, 0, constraints.maxWidth / 2, constraints.maxHeight)
            val fold = FoldWindowState(FoldPosture.HalfOpen, FoldHingeOrientation.Vertical, hinge)
            HalfOpenTimerScreen(state, mutationsEnabled = true, actions = NoActions, foldState = fold, activeTab, {})
        }
    }

    private fun selectedTabNode(): SemanticsNode =
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and isSelected())
            .fetchSemanticsNode()

    private fun tabNodeWithLabel(label: String): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and
            (hasText(label) or hasAnyDescendant(hasText(label)))

    private fun assertNavigationBarSubdued(node: SemanticsNode, expectedSubdued: Boolean, label: String) {
        val counts = countIndicatorPixels(node)
        if (expectedSubdued) {
            assertEquals("$label should have no Butter pixels", 0, counts.butterCount)
            assertTrue("$label should paint subdued indicator pixels", counts.subduedCount > 0)
        } else {
            assertTrue("$label should paint Butter indicator pixels", counts.butterCount > 0)
        }
    }

    private fun countIndicatorPixels(node: SemanticsNode): IndicatorPixelCounts {
        val frame = renderedFrame(node.root as ViewRootForTest)
        val bounds = node.boundsInRoot
        val box = IntRect(
            bounds.left.toInt().coerceIn(0, frame.width),
            bounds.top.toInt().coerceIn(0, frame.height),
            bounds.right.toInt().coerceIn(0, frame.width),
            bounds.bottom.toInt().coerceIn(0, frame.height),
        )
        val pixels = boxPixels(frame, box)
        var butterCount = 0
        var subduedCount = 0
        for (argb in pixels) {
            val color = Color(argb)
            if (isCloseTo(color, Butter)) butterCount += 1
            if (isCloseTo(color, SubduedIndicator)) subduedCount += 1
        }
        return IndicatorPixelCounts(butterCount, subduedCount)
    }

    private fun isCloseTo(actual: Color, expected: Color): Boolean =
        abs(actual.red - expected.red) <= ChannelTolerance &&
            abs(actual.green - expected.green) <= ChannelTolerance &&
            abs(actual.blue - expected.blue) <= ChannelTolerance

    private fun renderedFrame(root: ViewRootForTest): Bitmap {
        val view = root.view
        return Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
            view.draw(Canvas(it))
        }
    }

    private fun appState(status: String?): AppState {
        val timer = status?.let {
            CanonicalTimer("r56-a10-timer", TimerPhase.Focus, it, 25 * 60_000L, 0L, FutureAnchor, null)
        }
        return AppState(
            ready = true,
            authStatus = AuthStatus.SignedOut,
            timer = timer,
            settings = TimerSettings(selectedPhase = TimerPhase.Focus),
            completionAlertTimerId = timer?.id.takeIf { status == TimerStatus.Completed },
            skipDestinationPhase = TimerPhase.Focus,
        )
    }

    private data class IndicatorPixelCounts(val butterCount: Int, val subduedCount: Int)

    private companion object {
        const val PhonePortrait = "en-w411dp-h891dp-420dpi"
        const val FutureAnchor = "2999-01-01T00:00:00Z"
        const val ChannelTolerance = 0.03f
        val SubduedIndicator = Violet.copy(alpha = 0.14f).compositeOver(PaleSky)
        val NoActions = TimerContentActions(
            AppHeaderActions({}, {}, {}),
            TimerHeroActions({}, {}, {}, {}, {}),
            {},
            {},
        )
    }
}
