package me.egigoka.pomodorough.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R55-AV01: the half-open fold panes show the landscape timer parts, which
 * paint Butter and Cloud for an Ink backdrop. The panes once put them on the
 * theme background, so in light theme the readout measured 1.29:1 and the
 * "FOCUS TASK" label and the outlined buttons 1.00:1.
 *
 * Renders the production half-open Timer screen through Robolectric native
 * graphics on the foldable window the audit used (1768 x 2208 px at 420 dpi),
 * then measures what was painted: each label's resolved colour against the
 * rendered pixels behind it, and the strongest pixel of the phase header,
 * the countdown, the long-break dots and each button outline against its
 * backdrop. The phone landscape hero shows the same parts through the same
 * surface, so it is measured the same way. The placement tests check that the
 * surface holds the timer parts with an inset and leaves the notices on the page.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w673dp-h841dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R55AV01FoldPaneContrastTest {
    @get:Rule val compose = createComposeRule()

    private var timerCase by mutableStateOf(TimerCase.Idle)
    private var pageColor = Color.Unspecified
    private var headerSize = IntSize.Zero
    private var layoutDirection = LayoutDirection.Ltr
    private val failures = mutableListOf<String>()

    @Test
    fun lightBookFoldPanesRead() = assertEveryFoldCaseReads(darkTheme = false, Hinge.Book)

    @Test
    fun lightTabletopFoldPanesRead() = assertEveryFoldCaseReads(darkTheme = false, Hinge.Tabletop)

    @Test
    fun darkBookFoldPanesRead() = assertEveryFoldCaseReads(darkTheme = true, Hinge.Book)

    @Test
    fun darkTabletopFoldPanesRead() = assertEveryFoldCaseReads(darkTheme = true, Hinge.Tabletop)

    // Right to left, the panes keep their physical places and the readout
    // mirrors: the phase header starts at the right edge (R55-AV01 test review
    // L5 and LA).
    @Test
    fun lightRtlBookFoldPanesRead() = assertEveryFoldCaseReads(darkTheme = false, Hinge.Book, LayoutDirection.Rtl)

    @Test
    fun lightRtlTabletopFoldPanesRead() =
        assertEveryFoldCaseReads(darkTheme = false, Hinge.Tabletop, LayoutDirection.Rtl)

    @Test
    fun darkRtlBookFoldPanesRead() = assertEveryFoldCaseReads(darkTheme = true, Hinge.Book, LayoutDirection.Rtl)

    @Test
    fun lightRtlSinglePaneFoldReads() =
        assertEveryFoldCaseReads(darkTheme = false, Hinge.ContentEdge, LayoutDirection.Rtl)

    @Test
    fun lightRtlSplitFoldSurfaceHoldsTheTimerPartsOnly() = assertSurfacePlacement(Hinge.Book, LayoutDirection.Rtl)

    // A hinge on the content edge leaves one usable pane that stacks both parts.
    @Test
    fun lightSinglePaneFoldReads() = assertEveryFoldCaseReads(darkTheme = false, Hinge.ContentEdge)

    // The phone landscape hero places the same parts through the same surface;
    // without it the light theme shows them on Cloud, as the fold panes did.
    @Test
    @Config(qualifiers = PhoneLandscape)
    fun lightPhoneLandscapeHeroReads() {
        show(darkTheme = false) { case -> StaticPomodoroughScreen(appState(case)) }
        assertEveryTimerCaseReads { case ->
            assertEquals("$case half-open layout", 0, tagCount("timer_half_open"))
            if (case == TimerCase.Running) {
                compose.onNodeWithText(SelectorLabels.first()).assertDoesNotExist()
                compose.onNodeWithText("Finish").assertDoesNotExist()
                compose.onNodeWithText("Cancel").assertDoesNotExist()
                measure(case, immersive = true)
                compose.onNodeWithText(FocusedTask.title).performTouchInput { click() }
                compose.waitForIdle()
            }
        }
    }

    @Test
    fun lightSplitFoldSurfaceHoldsTheTimerPartsOnly() = assertSurfacePlacement(Hinge.Book)

    @Test
    fun lightSinglePaneSurfaceHoldsTheTimerPartsOnly() = assertSurfacePlacement(Hinge.ContentEdge)

    // The phone landscape hero insets the same parts from the same surface.
    @Test
    @Config(qualifiers = PhoneLandscape)
    fun lightPhoneLandscapeSurfaceHoldsTheTimerParts() {
        show(darkTheme = false) { case -> StaticPomodoroughScreen(appState(case)) }
        assertPartsInsetOnSurface(renderedFrame())
    }

    private fun assertEveryFoldCaseReads(
        darkTheme: Boolean,
        hinge: Hinge,
        direction: LayoutDirection = LayoutDirection.Ltr,
    ) {
        layoutDirection = direction
        show(darkTheme) { case -> FoldTimerScreen(case, hinge) }
        assertEveryTimerCaseReads { case ->
            assertEquals("$case split panes", hinge.splitPanes, tagCount("timer_fold_controls") == 1 &&
                tagCount("timer_fold_available") == 0)
            assertEquals("$case single pane", !hinge.splitPanes, tagCount("timer_fold_available") == 1)
        }
    }

    private fun assertEveryTimerCaseReads(assertLayout: (TimerCase) -> Unit) {
        TimerCase.entries.forEach { case ->
            compose.runOnIdle { timerCase = case }
            compose.waitForIdle()
            assertLayout(case)
            measure(case)
        }
        assertTrue(failures.joinToString("\n", "below the minimum contrast:\n"), failures.isEmpty())
    }

    // The notices keep their own colours for the page, so they stay outside the
    // Ink surface; the timer parts keep an inset from the surface edge. Either
    // way the pixels just outside a part's start and end edges show which
    // backdrop the part sits on.
    private fun assertSurfacePlacement(hinge: Hinge, direction: LayoutDirection = LayoutDirection.Ltr) {
        layoutDirection = direction
        show(darkTheme = false) { case -> FoldTimerScreen(case, hinge, notice = PlacementNotice) }
        val frame = renderedFrame()
        val notice = frameBox(frame, node(hasContentDescription(PlacementNotice, substring = true)))
        assertBesideEdges("notice", frame, notice, expected = pageColor, onSurface = false)
        assertPageAbove("notice", frame, notice)
        assertPartsInsetOnSurface(frame)
    }

    private fun assertPartsInsetOnSurface(frame: Bitmap) {
        val readout = frameBox(frame, node(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)))
        assertBesideEdges("readout", frame, readout, expected = PaleSky, onSurface = true)
        val selector = frameBox(frame, node(hasText(SelectorLabels.first()) and hasClickAction()))
        assertBesideEdges("task selector", frame, selector, expected = PaleSky, onSurface = true)
    }

    private fun assertBesideEdges(part: String, frame: Bitmap, box: IntRect, expected: Color, onSurface: Boolean) {
        val middle = box.top + box.height / 2
        val where = if (onSurface) "on the timer surface" else "on the page, outside the timer surface"
        listOf(box.left - EdgeGap, box.right - 1 + EdgeGap).forEach { x ->
            val beside = Color(frame.getPixel(x, middle))
            println("R55-AV01 $part beside x=$x is ${hex(beside)}, expected ${hex(expected)}")
            assertTrue("$part must sit $where: pixel beside it at x=$x is ${hex(beside)}, not ${hex(expected)}",
                contrastRatio(beside, expected) < SameColour)
        }
    }

    // The pixels beside the notice cannot tell a notice above the surface from
    // one laid edge to edge inside it. Just above the notice's middle the page
    // shows only when the notice sits on the page; inside the surface that
    // pixel is the surface's inset, which is wider than the gap. Unlike the
    // corner below the notice, this does not depend on the surface's rounding
    // (R55-AV01 test review LB).
    private fun assertPageAbove(part: String, frame: Bitmap, box: IntRect) {
        val x = box.left + box.width / 2
        val y = box.top - EdgeGap
        val above = Color(frame.getPixel(x, y))
        println("R55-AV01 $part above its middle at ($x, $y) is ${hex(above)}, expected ${hex(pageColor)}")
        assertTrue("$part must sit on the page, above the timer surface: pixel above it " +
            "at ($x, $y) is ${hex(above)}, not ${hex(pageColor)}", contrastRatio(above, pageColor) < SameColour)
    }

    private fun measure(case: TimerCase, immersive: Boolean = false) {
        val frame = renderedFrame()
        // A label is judged by its resolved colour and by what was painted in its
        // text box, so a draw-time fade that keeps the colour cannot pass.
        val taskLabels = if (immersive) listOf(FocusedTask.title) else SelectorLabels
        val actions = if (immersive) listOf("Pause", "More controls") else case.labels
        (actions + taskLabels).forEach { label ->
            val node = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
            val box = frameBox(frame, node)
            val backdrop = dominantColor(frame, box)
            record(case, "\"$label\" text", resolvedTextColor(label).compositeOver(backdrop), backdrop, AaText)
            record(case, "\"$label\" painted text", strongestPixel(frame, box, backdrop), backdrop, AaText)
        }
        recordReadoutLines(case, frame)
        val dots = hasContentDescription("Pomodoro progress", substring = true)
        recordStrongestPixel(case, "long-break dots", frame, frameBox(frame, node(dots)), AaGraphics)
        // A button the scrolling hero cuts off is clipped to its visible slice,
        // whose middle rows miss the curved outline, so each one is scrolled into
        // view first.
        val outlines = if (immersive) emptyList() else case.outlined + SelectorLabels.first()
        outlines.forEach { label ->
            val matcher = hasText(label) and hasClickAction()
            compose.onNode(matcher).performScrollTo()
            val scrolled = renderedFrame()
            val button = frameBox(scrolled, node(matcher))
            val backdrop = dominantColor(scrolled, button)
            val edge = outlineStrip(button)
            record(case, "\"$label\" outline", strongestPixel(scrolled, edge, backdrop), backdrop, AaGraphics)
        }
    }

    // The phase header and the countdown share one readout node. They are told
    // apart by columns, so the check still holds if the countdown ever drifts
    // into the header and bar rows again (as before R55-AV03): the header
    // starts at the start edge, which is the right edge in RTL, and the
    // countdown is centred. The header is sampled in the start fifth and the
    // countdown in the middle fifth, after assertColumnSplit proves that each
    // fifth holds only its own part. The fixtures keep the progress fill empty
    // (asserted here), so the bar track (1.55:1) is the only other mark and
    // cannot stand in for text.
    private fun recordReadoutLines(case: TimerCase, frame: Bitmap) {
        val readoutNode = node(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
        val progress = readoutNode.config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals("$case progress fill", 0f, progress.current, 0f)
        val readout = frameBox(frame, readoutNode)
        val backdrop = dominantColor(frame, readout)
        val fifth = readout.width / 5
        val startLeft = if (layoutDirection == LayoutDirection.Rtl) readout.right - fifth else readout.left
        val startFifth = IntRect(startLeft, readout.top, startLeft + fifth, readout.bottom)
        val middleFifth = IntRect(readout.left + 2 * fifth, readout.top, readout.left + 3 * fifth, readout.bottom)
        assertColumnSplit(case, startFifth, textStrengthPixels(frame, startFifth, backdrop), middleFifth)
        record(case, "phase header", strongestPixel(frame, startFifth, backdrop), backdrop, AaText)
        record(case, "countdown", strongestPixel(frame, middleFifth, backdrop), backdrop, AaText)
    }

    // Only a text-strength pixel can satisfy a readout record, so only such a
    // pixel can stand in for the other part. The header's width is measured at
    // the screen's own font scale, so it cannot reach the middle fifth unseen,
    // even when the header paints too faint to find (then its own record fails).
    // A countdown glyph in the start fifth shows as a text-strength pixel below
    // the header's line. Either case fails here instead of measuring the wrong part.
    private fun assertColumnSplit(
        case: TimerCase,
        startFifth: IntRect,
        startFifthText: List<IntOffset>,
        middleFifth: IntRect,
    ) {
        val header = headerColumns(startFifth, startFifthText)
        assertTrue("$SplitLost: $case phase header x=[${header.first}, ${header.last + 1}) reaches the middle " +
            "fifth x=[${middleFifth.left}, ${middleFifth.right})",
            header.last < middleFifth.left || header.first >= middleFifth.right)
        val headerTop = startFifthText.minOfOrNull { it.y } ?: return
        val headerBottom = headerTop + headerSize.height
        val stray = startFifthText.firstOrNull { it.y >= headerBottom }
        assertTrue("$SplitLost: $case text-strength pixel at $stray in the start fifth lies below the phase " +
            "header line y=[$headerTop, $headerBottom)", stray == null)
    }

    // The columns the header's text box covers from its start edge.
    private fun headerColumns(startFifth: IntRect, startFifthText: List<IntOffset>): IntRange {
        if (layoutDirection == LayoutDirection.Rtl) {
            val end = (startFifthText.maxOfOrNull { it.x } ?: (startFifth.right - 1)) + 1
            return end - headerSize.width until end
        }
        val start = startFifthText.minOfOrNull { it.x } ?: startFifth.left
        return start until start + headerSize.width
    }

    private fun textStrengthPixels(frame: Bitmap, box: IntRect, backdrop: Color): List<IntOffset> =
        contrastingPixelsInBox(frame, box, backdrop, AaText)

    private fun recordStrongestPixel(case: TimerCase, part: String, frame: Bitmap, box: IntRect, minimum: Double) {
        val backdrop = dominantColor(frame, box)
        record(case, part, strongestPixel(frame, box, backdrop), backdrop, minimum)
    }

    private fun record(case: TimerCase, part: String, foreground: Color, backdrop: Color, minimum: Double) {
        val ratio = contrastRatio(foreground, backdrop)
        val line = "$case $part ${hex(foreground)} on ${hex(backdrop)} is %.2f:1, needs $minimum:1".format(ratio)
        println("R55-AV01 $line")
        if (ratio < minimum) failures += line
    }

    private fun node(matcher: SemanticsMatcher): SemanticsNode = compose.onNode(matcher).fetchSemanticsNode()

    private fun tagCount(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size

    private fun resolvedTextColor(label: String): Color {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single().layoutInput.style.color
    }

    private fun renderedFrame(): Bitmap {
        val view = (compose.onNodeWithText(FocusedTask.title).fetchSemanticsNode().root as ViewRootForTest).view
        val frame = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(frame)) }
        return frame
    }

    // The part of a node that was painted. A node scrolled out of the frame has none.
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

    private fun show(darkTheme: Boolean, content: @Composable (TimerCase) -> Unit) {
        val screen: @Composable (TimerCase) -> Unit = { case ->
            MeasurePhaseHeader(case)
            content(case)
        }
        compose.setContent {
            PomodoroughTheme(darkTheme = darkTheme) {
                val page = MaterialTheme.colorScheme.background
                SideEffect { pageColor = page }
                CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                    key(timerCase) { screen(timerCase) }
                }
            }
        }
        compose.waitForIdle()
    }

    // The readout header's text box, measured with the header's style under the
    // same density and font scale as the screen beside it.
    @Composable
    private fun MeasurePhaseHeader(case: TimerCase) {
        val measurer = rememberTextMeasurer()
        val header = phaseLabel(case.selectedPhase).uppercase()
        val style = LocalTextStyle.current.merge(MaterialTheme.typography.labelMedium)
        SideEffect { headerSize = measurer.measure(header, style).size }
    }

    @Composable
    private fun FoldTimerScreen(case: TimerCase, hinge: Hinge, notice: String? = null) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val bounds = hinge.bounds(constraints.maxWidth, constraints.maxHeight)
            val fold = FoldWindowState(FoldPosture.HalfOpen, hinge.orientation, bounds)
            HalfOpenTimerScreen(appState(case, notice), true, NoActions, fold, MainTab.Timer, {})
        }
    }

    private fun appState(case: TimerCase, notice: String? = null): AppState {
        val timer = case.status?.let { status ->
            CanonicalTimer("r55-av01-timer", TimerPhase.Focus, status, 25 * 60_000L, 0L, FutureAnchor, FocusedTask.id)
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
            notice = notice,
        )
    }

    // Each timer state with the labels its controls pane shows; `outlined`
    // names the labels that sit in an outlined button.
    private enum class TimerCase(
        val status: String?,
        val selectedPhase: String,
        val labels: List<String>,
        val outlined: List<String>,
    ) {
        Idle(null, TimerPhase.ShortBreak, listOf("Start short break", "Skip to focus"), listOf("Skip to focus")),
        Running(TimerStatus.Running, TimerPhase.Focus, listOf("Pause", "Finish", "Cancel"), listOf("Cancel")),
        Paused(TimerStatus.Paused, TimerPhase.Focus, listOf("Resume", "Finish", "Cancel"), listOf("Cancel")),
        Finished(TimerStatus.Completed, TimerPhase.Focus, listOf("Start focus", "Stop sound"), listOf("Stop sound")),
    }

    // The fold line in window pixels, as the window layout info reports it.
    private enum class Hinge(val orientation: FoldHingeOrientation, val splitPanes: Boolean) {
        Book(FoldHingeOrientation.Vertical, splitPanes = true),
        Tabletop(FoldHingeOrientation.Horizontal, splitPanes = true),
        ContentEdge(FoldHingeOrientation.Vertical, splitPanes = false),
        ;

        fun bounds(windowWidth: Int, windowHeight: Int): HingeBoundsPx = when (this) {
            Book -> HingeBoundsPx(windowWidth / 2, 0, windowWidth / 2, windowHeight)
            Tabletop -> HingeBoundsPx(0, windowHeight / 2, windowWidth, windowHeight / 2)
            ContentEdge -> HingeBoundsPx(0, 0, 0, windowHeight)
        }
    }

    private companion object {
        // WCAG AA: 4.5:1 for text, 3:1 for graphics a control needs to be seen.
        const val AaText = 4.5
        const val AaGraphics = 3.0

        // Two pixels closer than 1.05:1 are the same backdrop.
        const val SameColour = 1.05

        const val SplitLost = "column split no longer separates header and countdown"

        // Pixels between a part's edge and the backdrop sample beside it.
        const val EdgeGap = 2

        // A flat phone (1080 x 2424 px at 420 dpi) turned to landscape.
        const val PhoneLandscape = "en-w923dp-h411dp-land-420dpi"
        const val PlacementNotice = "Could not restore your account."

        // A running timer anchored in the future has no elapsed time, so the frame does not depend on the clock.
        const val FutureAnchor = "2999-01-01T00:00:00Z"
        val FocusedTask = FocusTask("r55-av01-task", "Write report")
        val SelectorLabels = listOf("FOCUS TASK", FocusedTask.title)
        val NoActions = TimerContentActions(
            AppHeaderActions({}, {}, {}),
            TimerHeroActions({}, {}, {}, {}, {}),
            {},
            {},
        )
    }
}
