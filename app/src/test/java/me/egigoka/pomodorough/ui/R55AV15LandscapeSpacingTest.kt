package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Dp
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
import org.robolectric.annotation.GraphicsMode

/**
 * R55-AV15: the landscape, fold and portrait Timer spaced parts by fixed dp
 * (hero surface inset 14, hero spacing 10, action FlowRow spacing 10, readout
 * card padding 20 by 8, task selector Spacer 12), so spacing kept its pixels
 * across window sizes.
 *
 * Renders the production phone landscape, half-open fold and phone portrait
 * Timer screens at reference sizes and shrunk windows, then checks laid-out
 * bounds: at reference sizes every spacing matches the fixed dp it replaced
 * within pixel rounding; on the shrunk window each scales with its measured
 * container. A fixed dp keeps its pixels and fails.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R55AV15LandscapeSpacingTest {
    @get:Rule val compose = createComposeRule()

    private var windowShare by mutableStateOf(FullWindow)
    private var foldHeight by mutableStateOf(TallFoldHeight)
    private var selectorTitle by mutableStateOf("")

    @Test
    @Config(qualifiers = PhoneLandscape)
    fun phoneLandscapeSpacingFollowsTheHeroSurface() =
        assertSpacing("phone", PhoneBase, PhoneSurfaceShrink, ::phoneSpacing) {
            LandscapeTimerScreen(appState(), mutationsEnabled = true, actions = NoActions)
        }

    @Test
    @Config(qualifiers = Fold)
    fun bookFoldSpacingFollowsTheFold() =
        assertSpacing("book fold", FoldBase, ShrunkWindow, ::foldSpacing) { FoldTimerScreen(FoldHingeOrientation.Vertical) }

    @Test
    @Config(qualifiers = Fold)
    fun tabletopFoldSpacingFollowsTheFold() =
        assertSpacing("tabletop fold", FoldBase, ShrunkWindow, ::foldSpacing) {
            FoldTimerScreen(FoldHingeOrientation.Horizontal)
        }

    @Test
    @Config(qualifiers = PhonePortrait)
    fun portraitActiveActionsSpacingFollowsContainerWidth() =
        assertSpacing("portrait", PortraitBase, PortraitActionsShrink, ::portraitActionSpacing) {
            StaticPomodoroughScreen(activeAppState())
        }

    // Keeps the book controls pane width fixed (336.5 dp, shorter side of pane in both
    // heights) while shrinking the fold's content height from 841 dp to 440 dp, so only
    // foldTimerSpacing's selectorLabelGap shrinks (~12 dp -> ~5.4 dp). Finds a task title
    // that fits beside the label at the smaller gap and stacks below at the full gap; a
    // fixed 12 dp gap cannot fit on one row in either height.
    @Test
    @Config(qualifiers = Fold)
    fun selectorLabelGapFollowsViewportScale() {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                key(foldHeight, selectorTitle) {
                    val task = FocusTask("r55-av15-gap", selectorTitle)
                    Box(Modifier.width(FoldWidth).height(foldHeight)) {
                        FoldTimerScreen(FoldHingeOrientation.Vertical, appState(task))
                    }
                }
            }
        }
        val thresholdTitle = findSelectorGapBoundaryTitle()
        compose.runOnIdle {
            foldHeight = TallFoldHeight
            selectorTitle = thresholdTitle
        }
        compose.waitForIdle()
        val tallBeside = isTitleBesideLabel(thresholdTitle)
        compose.runOnIdle {
            foldHeight = ShortFoldHeight
            selectorTitle = thresholdTitle
        }
        compose.waitForIdle()
        val shortBeside = isTitleBesideLabel(thresholdTitle)
        println("R55-AV15 selectorGap title=\"$thresholdTitle\" tallBeside=$tallBeside shortBeside=$shortBeside")
        assertTrue(
            "expected \"$thresholdTitle\" to stack below at tall fold ($TallFoldHeight) and fit beside at short fold ($ShortFoldHeight), got tallBeside=$tallBeside shortBeside=$shortBeside",
            !tallBeside && shortBeside,
        )
    }

    private fun findSelectorGapBoundaryTitle(): String {
        val candidates = (12..70).map { "l".repeat(it) }
        for (candidate in candidates) {
            compose.runOnIdle {
                foldHeight = TallFoldHeight
                selectorTitle = candidate
            }
            compose.waitForIdle()
            if (!isTitleBesideLabel(candidate)) return candidate
        }
        return candidates.last()
    }

    private fun isTitleBesideLabel(title: String): Boolean {
        val labelBox = node(hasText(SelectorLabel), merged = false).box()
        val titleBox = node(hasText(title), merged = false).box()
        return titleBox.top < labelBox.bottom - RoundingPx
    }

    // Renders the screen whole, then on the window shrunk to 80 %. Whole, each
    // spacing matches the fixed dp it replaced; shrunk, each keeps its share of the box.
    private fun assertSpacing(
        screen: String,
        base: Map<String, Float>,
        shrink: Float,
        measure: () -> Map<String, Float>,
        content: @Composable () -> Unit,
    ) {
        show(content)
        val full = measure()
        windowShare = ShrunkWindow
        val shrunk = measure()
        println("R55-AV15 $screen full=$full shrunk=$shrunk")
        val failures = full.mapNotNull { (what, px) ->
            val reference = base.getValue(what)
            "$screen $what: $px px, base $reference px".takeIf { abs(px - reference) > RoundingPx }
        } + full.mapNotNull { (what, px) ->
            val ratio = shrunk.getValue(what) / px
            "$screen $what: $px px became ${shrunk[what]} px on the shrunk window (ratio $ratio, expected $shrink)"
                .takeIf { abs(ratio - shrink) > ShrinkTolerance }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    // The phone hero as laid out: the surface inset (the readout's top
    // below the hero's 8 dp padding), the gaps around the long-break dots,
    // the gap between the two action buttons and the readout card padding.
    private fun phoneSpacing(): Map<String, Float> {
        compose.waitForIdle()
        val readout = node(hasContentDescription(ReadoutDescription, substring = true)).box()
        val dots = node(hasContentDescription(DotsDescription, substring = true)).box()
        val selector = node(hasText(SelectorLabel) and hasClickAction()).box()
        val actions = IdleActions.map { node(hasText(it) and hasClickAction()).box() }
        return mapOf(
            "surface inset" to readout.top - HeroTopPaddingPx,
            "actions to dots" to dots.top - actions.maxOf { it.bottom },
            "dots to selector" to selector.top - dots.bottom,
            "between actions" to gapBetween(actions[0], actions[1]),
        ) + readoutPadding()
    }

    private fun foldSpacing(): Map<String, Float> {
        compose.waitForIdle()
        val actions = IdleActions.map { node(hasText(it) and hasClickAction()).box() }
        return mapOf("between actions" to gapBetween(actions[0], actions[1])) + readoutPadding()
    }

    private fun portraitActionSpacing(): Map<String, Float> {
        compose.waitForIdle()
        val actions = ActiveActions.map { node(hasText(it) and hasClickAction()).box() }
        return mapOf("portrait between actions" to gapBetween(actions[0], actions[1]))
    }

    // The card clears its children's semantics, so its padding is read from
    // its layout: the semantics bounds are the card, the inner coordinates its content.
    private fun readoutPadding(): Map<String, Float> {
        val card = node(hasContentDescription(ReadoutDescription, substring = true))
        val outer = card.box()
        val content = card.layoutInfo.coordinates
        val inner = Rect(content.positionInRoot(), content.size.toSize())
        return mapOf(
            "readout start padding" to inner.left - outer.left,
            "readout top padding" to inner.top - outer.top,
        )
    }

    // FlowRow spacing: across when the two actions share a row, down when the second wrapped.
    private fun gapBetween(first: Rect, second: Rect): Float =
        if (second.top >= first.bottom - RoundingPx) second.top - first.bottom else abs(second.left - first.right)

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                key(windowShare) {
                    // The window shrinks from its top-left corner.
                    Box(Modifier.fillMaxSize(windowShare)) { content() }
                }
            }
        }
        compose.waitForIdle()
    }

    @Composable
    private fun FoldTimerScreen(orientation: FoldHingeOrientation, state: AppState = appState()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val bounds = when (orientation) {
                FoldHingeOrientation.Vertical -> HingeBoundsPx(width / 2, 0, width / 2, height)
                else -> HingeBoundsPx(0, height / 2, width, height / 2)
            }
            HalfOpenTimerScreen(state, true, NoActions, FoldWindowState(FoldPosture.HalfOpen, orientation, bounds))
        }
    }

    private fun appState(task: FocusTask? = null) = AppState(
        ready = true,
        authStatus = AuthStatus.SignedOut,
        timer = null,
        tasks = listOfNotNull(task),
        selectedTaskId = task?.id,
        settings = TimerSettings(selectedPhase = TimerPhase.Focus),
        skipDestinationPhase = TimerPhase.ShortBreak,
    )

    private fun activeAppState() = AppState(
        ready = true,
        authStatus = AuthStatus.SignedOut,
        timer = CanonicalTimer("r55-av15-active", TimerPhase.Focus, TimerStatus.Paused, 25 * 60_000L, 0L, FutureAnchor, null),
        tasks = emptyList(),
        selectedTaskId = null,
        settings = TimerSettings(selectedPhase = TimerPhase.Focus),
        skipDestinationPhase = TimerPhase.ShortBreak,
    )

    private fun node(matcher: SemanticsMatcher, merged: Boolean = true): SemanticsNode =
        compose.onNode(matcher, useUnmergedTree = !merged).fetchSemanticsNode()

    private fun SemanticsNode.box(): Rect = Rect(positionInRoot, size.toSize())

    private companion object {
        const val FullWindow = 1f
        const val ShrunkWindow = 0.8f

        // The phone hero surface is the window height less the hero's 8 dp
        // top and bottom padding: 395 dp, or 312.8 dp on the shrunk window.
        const val PhoneSurfaceShrink = 312.8f / 395f

        // Portrait active FlowRow width: 411 dp minus 52 dp outer/card padding = 359 dp,
        // or 276.8 dp on the 80 % shrunk window.
        const val PortraitActionsShrink = 276.8f / 359f

        // Pixel rounding moves a ratio of 20 to 40 px values by up to about 0.06.
        const val ShrinkTolerance = 0.07f
        const val RoundingPx = 1.5f

        // 8 dp at 420 dpi.
        const val HeroTopPaddingPx = 21f

        val FoldWidth: Dp = 673.dp
        val TallFoldHeight: Dp = 841.dp
        val ShortFoldHeight: Dp = 440.dp

        // Measured on the base tree (52ce181 + R55-AV07AV08.patch), where the
        // spacing was fixed dp. See FIX-REPORT.md.
        val PhoneBase = mapOf(
            "surface inset" to 37f,
            "actions to dots" to 26f,
            "dots to selector" to 26f,
            "between actions" to 26f,
            "readout start padding" to 53f,
            "readout top padding" to 21f,
        )
        val FoldBase = mapOf(
            "between actions" to 26f,
            "readout start padding" to 53f,
            "readout top padding" to 21f,
        )
        val PortraitBase = mapOf(
            "portrait between actions" to 28f,
        )

        // A flat phone (1080 x 2424 px at 420 dpi) in portrait and landscape, and the
        // audit's foldable (1768 x 2208 px at 420 dpi).
        const val PhonePortrait = "en-w411dp-h923dp-420dpi"
        const val PhoneLandscape = "en-w923dp-h411dp-land-420dpi"
        const val Fold = "en-w673dp-h841dp-420dpi"
        const val FutureAnchor = "2999-01-01T00:00:00Z"
        const val SelectorLabel = "FOCUS TASK"
        const val DotsDescription = "Pomodoro progress"
        const val ReadoutDescription = "remaining"
        val IdleActions = listOf("Start focus", "Skip to short break")
        val ActiveActions = listOf("Finish", "Cancel")
        val NoActions = TimerContentActions(
            AppHeaderActions({}, {}, {}),
            TimerHeroActions({}, {}, {}, {}, {}),
            {},
            {},
        )
    }
}
