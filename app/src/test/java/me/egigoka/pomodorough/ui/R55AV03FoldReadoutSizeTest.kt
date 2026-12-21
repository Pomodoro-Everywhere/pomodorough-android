package me.egigoka.pomodorough.ui

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.IntRect
import kotlin.math.abs
import me.egigoka.pomodorough.R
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
 * R55-AV03: a fold pane scrolls, so it measured its content with unbounded
 * height. The readout's countdown then got no height of its own and shrank
 * to its caption-size minimum, centred over the phase header and the
 * progress bar.
 *
 * Renders the production half-open Timer screen through Robolectric native
 * graphics on the audit's foldable window (1768 x 2208 px at 420 dpi) and
 * reads the readout card's painted rows. Text-strength rows form bands: the
 * countdown is the tallest band, the phase header the band or bands above
 * it, and the progress bar the rows its track spans across the card. The
 * countdown must be drawn at a size that follows the pane, in rows of its
 * own between the header and the bar, at each font scale, with the English
 * phase names and with a 20-character one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w673dp-h841dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R55AV03FoldReadoutSizeTest {
    @get:Rule val compose = createComposeRule()

    private var scene by mutableStateOf(Scene(TimerCase.Idle, FontScales.first(), shortBreakName = null))
    private val failures = mutableListOf<String>()

    @Test
    fun lightBookReadoutFollowsThePane() = assertReadoutFollowsThePane(darkTheme = false, Hinge.Book)

    @Test
    fun darkBookReadoutFollowsThePane() = assertReadoutFollowsThePane(darkTheme = true, Hinge.Book)

    @Test
    fun lightTabletopReadoutFollowsThePane() = assertReadoutFollowsThePane(darkTheme = false, Hinge.Tabletop)

    @Test
    fun darkTabletopReadoutFollowsThePane() = assertReadoutFollowsThePane(darkTheme = true, Hinge.Tabletop)

    // R55-AV01 L5: the surface's inset follows the pane, so in a book pane at
    // the default font the actions keep the single row they had before the
    // surface came.
    @Test
    fun lightBookActionsShareOneRow() {
        show(darkTheme = false, Hinge.Book)
        TimerCase.entries.forEach { case ->
            compose.runOnIdle { scene = Scene(case, 1f, shortBreakName = null) }
            compose.waitForIdle()
            val buttons = case.actions.map { label -> node(hasText(label) and hasClickAction()).boundsInRoot }
            println("R55-AV03 Book $case actions ${case.actions.zip(buttons)}")
            val first = buttons.first()
            check("Book $case", buttons.all { abs(it.center.y - first.center.y) < first.height / 2 }) {
                "actions ${case.actions} wrap onto more than one row: ${buttons.map { it.top }}"
            }
        }
        assertTrue(failures.joinToString("\n", "fold actions:\n"), failures.isEmpty())
    }

    @Test
    fun wrappedPhaseKeepsRunningSymbolVisible() {
        scene = Scene(TimerCase.Running, 2f, LongPhaseName)
        show(darkTheme = false, Hinge.Book)
        val symbol = compose.onNodeWithTag("timer_play", useUnmergedTree = true).fetchSemanticsNode()
        val frame = renderedFrame()
        val pane = frameBox(frame, compose.onNodeWithTag("timer_fold_readout").fetchSemanticsNode())
        val box = frameBox(frame, symbol)
        assertTrue("play symbol clipped: $box in $pane", box.intersect(pane) == box && box.size == symbol.size)
        val backdrop = dominantColorInPixels(boxPixels(frame, box))
        // Sample inside both base corners and near the tip, beyond the antialiased edges.
        for ((x, y) in listOf(.26f to .22f, .26f to .78f, .78f to .5f)) {
            val ink = frame.getPixel(box.left + (box.width * x).toInt(), box.top + (box.height * y).toInt())
            assertTrue("missing play ink at ($x, $y)", contrastRatio(Color(ink), backdrop) >= ReadoutRows.TextContrast)
        }
    }

    private fun assertReadoutFollowsThePane(darkTheme: Boolean, hinge: Hinge) {
        show(darkTheme, hinge)
        scenes().forEach { next ->
            compose.runOnIdle { scene = next }
            compose.waitForIdle()
            measure("$hinge ${if (darkTheme) "dark" else "light"} $next")
        }
        assertTrue(failures.joinToString("\n", "fold readout rows:\n"), failures.isEmpty())
    }

    private fun scenes(): List<Scene> = FontScales.flatMap { scale ->
        TimerCase.entries.map { case -> Scene(case, scale, shortBreakName = null) } +
            Scene(TimerCase.Idle, scale, LongPhaseName)
    }

    private fun measure(label: String) {
        val frame = renderedFrame()
        val pane = frameBox(frame, compose.onNodeWithTag("timer_fold_readout").fetchSemanticsNode())
        val readout = frameBox(frame, node(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)))
        val rows = ReadoutRows.read(frame, readout)
        println("R55-AV03 $label pane=$pane readout=$readout bands=${rows.bands} barTop=${rows.barTop}")
        val countdown = rows.bands.maxByOrNull { it.last - it.first }
        if (countdown == null) {
            failures += "$label: no text rows in the readout $readout"
            return
        }
        val minimumHeight = (minOf(pane.width, pane.height) * CountdownShareOfPane).toInt()
        val height = countdown.last - countdown.first + 1
        check(label, height >= minimumHeight) {
            "countdown rows $countdown are $height px high, below $minimumHeight px " +
                "($CountdownShareOfPane of the pane's shorter side)"
        }
        val header = rows.bands.filter { it.last < countdown.first }
        check(label, header.isNotEmpty()) { "the phase header shares rows with the countdown $countdown" }
        val headerLine = header.minOfOrNull { it.last - it.first + 1 } ?: return
        check(label, height >= headerLine * CountdownOverCaption) {
            "countdown rows $countdown are $height px high, under $CountdownOverCaption times the " +
                "$headerLine px header line: drawn at its caption-size minimum"
        }
        check(label, rows.barTop != null && countdown.last < rows.barTop) {
            "countdown rows $countdown reach the progress bar starting at y=${rows.barTop}"
        }
    }

    private fun check(label: String, passed: Boolean, message: () -> String) {
        if (!passed) failures += "$label: ${message()}"
    }

    private fun node(matcher: SemanticsMatcher): SemanticsNode = compose.onNode(matcher).fetchSemanticsNode()

    private fun renderedFrame(): Bitmap {
        val view = (compose.onNodeWithText(FocusedTask.title).fetchSemanticsNode().root as ViewRootForTest).view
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

    private fun show(darkTheme: Boolean, hinge: Hinge) {
        compose.setContent {
            PomodoroughTheme(darkTheme = darkTheme) {
                key(scene) {
                    val current = scene
                    AtFontScale(current.fontScale) {
                        WithShortBreakName(current.shortBreakName) { FoldTimerScreen(current.case, hinge) }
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
            HalfOpenTimerScreen(appState(case), true, NoActions, fold, MainTab.Timer, {})
        }
    }

    private fun appState(case: TimerCase): AppState {
        val timer = case.status?.let { status ->
            val phase = if (scene.shortBreakName == null) TimerPhase.Focus else TimerPhase.ShortBreak
            CanonicalTimer("r55-av03-timer", phase, status, 25 * 60_000L, 0L, FutureAnchor, FocusedTask.id)
        }
        return AppState(
            ready = true,
            authStatus = AuthStatus.SignedOut,
            timer = timer,
            tasks = listOf(FocusedTask),
            selectedTaskId = FocusedTask.id,
            settings = TimerSettings(selectedPhase = case.selectedPhase),
            skipDestinationPhase = TimerPhase.Focus,
        )
    }

    private data class Scene(val case: TimerCase, val fontScale: Float, val shortBreakName: String?)

    private enum class TimerCase(val status: String?, val selectedPhase: String, val actions: List<String>) {
        Idle(null, TimerPhase.ShortBreak, listOf("Start short break", "Skip to focus")),
        Running(TimerStatus.Running, TimerPhase.Focus, listOf("Pause", "Finish", "Cancel")),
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

        // The longest phase name the header must keep on rows of its own.
        const val LongPhaseName = "Short recovery break"

        // The countdown's painted digits against the readout pane's shorter
        // side. The pane-derived countdown paints about 9 % of it in a book
        // pane and 15 % in a tabletop pane; the caption-size minimum paints
        // about 2.5 %.
        const val CountdownShareOfPane = 0.05

        // The countdown shrinks no further than the header's caption style, so at
        // its minimum its digits stand as high as the header's capitals. The
        // pane-derived countdown stands at least 1.9 times as high: 3.4 times at
        // font 1.0, less at 2.0 because nonlinear font scaling grows large text
        // less than small text.
        const val CountdownOverCaption = 1.5

        const val FutureAnchor = "2999-01-01T00:00:00Z"
        val FocusedTask = FocusTask("r55-av03-task", "Write report")
        val NoActions = TimerContentActions(
            AppHeaderActions({}, {}, {}),
            TimerHeroActions({}, {}, {}, {}, {}),
            {},
            {},
        )
    }
}

// The readout card's rows in a frame. Text rows hold a pixel with text
// contrast against the card; consecutive text rows form a band. Bar rows hold
// no text pixel, and the track's faint marks span most of the card's width.
private class ReadoutRows(val bands: List<IntRange>, val barTop: Int?) {
    companion object {
        fun read(frame: Bitmap, readout: IntRect): ReadoutRows {
            val pixels = boxPixels(frame, readout)
            val backdrop = dominantColorInPixels(pixels)
            val backdropArgb = backdrop.toArgb()
            // The card's corners are rounded, and in a narrow pane the surface's
            // rounded corner shows the page just inside the readout's corner. The
            // card's text padding is wider than this margin.
            val margin = readout.width / 20
            val innerStart = margin
            val innerEnd = readout.width - margin
            val innerWidth = innerEnd - innerStart
            val ratios = HashMap<Int, Double>()
            val textRows = mutableListOf<Int>()
            var barTop: Int? = null
            for (row in 0 until readout.height) {
                val y = readout.top + row
                val rowOffset = row * readout.width
                var hasText = false
                var markCount = 0
                for (col in innerStart until innerEnd) {
                    val argb = pixels[rowOffset + col]
                    if (argb == backdropArgb) continue
                    val ratio = ratios.getOrPut(argb) { contrastRatio(Color(argb), backdrop) }
                    if (ratio >= TextContrast) hasText = true
                    if (ratio >= MarkContrast) markCount += 1
                }
                if (hasText) {
                    textRows += y
                } else if (barTop == null && markCount.toDouble() / innerWidth >= BarShare) {
                    barTop = y
                }
            }
            return ReadoutRows(bands(textRows), barTop)
        }

        private fun bands(rows: List<Int>): List<IntRange> = rows.fold(mutableListOf<IntRange>()) { bands, y ->
            val last = bands.lastOrNull()
            if (last != null && last.last == y - 1) bands[bands.lastIndex] = last.first..y else bands += y..y
            bands
        }

        // WCAG AA for text; the header and the countdown both paint far above it.
        const val TextContrast = 4.5

        // The empty progress track paints about 1.5:1 on the card.
        const val MarkContrast = 1.2
        const val BarShare = 0.6
    }
}

// Renames the short break the way a longer translation would, so the header
// can be tried with a 20-character phase name.
@Composable
private fun WithShortBreakName(name: String?, content: @Composable () -> Unit) {
    if (name == null) {
        content()
        return
    }
    val base = LocalContext.current
    val renamed = remember(base, name) { ShortBreakNameContext(base, name) }
    CompositionLocalProvider(LocalContext provides renamed, content = content)
}

private class ShortBreakNameContext(base: Context, private val shortBreak: String) : ContextWrapper(base) {
    @Suppress("DEPRECATION")
    private val renamed = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
        override fun getString(id: Int): String = if (id == R.string.short_break) shortBreak else super.getString(id)
    }

    override fun getResources(): Resources = renamed
}
