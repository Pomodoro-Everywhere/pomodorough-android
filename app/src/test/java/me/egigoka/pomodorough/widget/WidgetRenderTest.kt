package me.egigoka.pomodorough.widget

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.Typeface
import android.os.LocaleList
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.runComposition
import androidx.test.core.app.ApplicationProvider
import java.util.Locale
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.timer.TimerSurfaceTiming
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R55-AV02: the widget is rendered to real RemoteViews, inflated, and laid out at host sizes and
 * font scales. Whatever the widget keeps must be drawn whole, and the toggle stays a touch target.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetRenderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val paused = snapshot(TimerSurfaceTiming.Paused(remainingMs = 754_000))
    private val running = snapshot(TimerSurfaceTiming.Running(endsAtMs = 1_767_225_600_000L))

    @After
    fun resetFontScale() = RuntimeEnvironment.setFontScale(1f)

    @Test
    fun pausedDefaultCellAtDefaultFontShowsTheWholeRemainingTime() {
        val root = render(DefaultCell, fontScale = 1f, paused)

        assertTrue(texts(root).contains("Paused · 12:34 left"))
        assertWholeAndReachable(root, DefaultCell)
    }

    @Test
    fun everySizeAndFontScaleKeepsALabeledReachableToggleAndWholeLines() {
        assertEveryCase(listOf(paused, running, snapshot(TimerSurfaceTiming.Idle)))
    }

    /** Under ar-EG (untranslated), R55-AV12 keeps the English catalog and the widget stays whole. */
    @Test
    @Config(qualifiers = "ar-rEG")
    fun arabicSystemLocaleKeepsTheToggleWholeWhileTheTimerRuns() {
        val status = WidgetCopy.from(context, running).status
        assertTrue("'$status' must follow English catalog digits under R55-AV12", status.none { it in '\u0660'..'\u0669' })

        assertEveryCase(listOf(running, paused))
    }

    @Test
    fun taskTitleInAFallbackScriptStaysWhole() {
        val titles = listOf("会议 review", "ทบทวนงาน", "समीक्षा", "مراجعة ١٢")
        assertEveryCase(titles.map { snapshot(TimerSurfaceTiming.Paused(remainingMs = 754_000), taskTitle = it) })
    }

    /** The phase is bold: a widget that fits it in regular weight but not in bold must drop it. */
    @Test
    fun phaseBetweenItsRegularAndBoldWidthIsDroppedNotEllipsized() {
        RuntimeEnvironment.setFontScale(2f)
        val phase = WidgetCopy.from(context, paused).phase
        val regular = textWidth(phase, WidgetType.PhaseSp, Typeface.DEFAULT)
        val bold = textWidth(phase, WidgetType.PhaseSp, Typeface.DEFAULT_BOLD)
        assertTrue("'$phase' is $regular dp regular and $bold dp bold", bold - regular > 2f)
        // The content width is the widget width less a 5% gutter on each side.
        val size = DpSize(((regular + bold) / 2 / 0.9f).dp, LargeSize.height)
        assertTrue("$size is below the provider minimum", size.width >= SmallestSize.width)

        val root = render(size, fontScale = 2f, paused)

        assertWholeAndReachable(root, size)
    }

    /**
     * R2-b: a font change while a Glance session is open must recompose that session, and the
     * new render must measure with the new font although the session keeps its starting context.
     */
    @Test
    fun openSessionRechoosesItsLinesAfterAFontChange() {
        val (before, after) = renderOneSessionAround {
            RuntimeEnvironment.setFontScale(2f)
            (context as Application).onConfigurationChanged(context.resources.configuration)
        }

        assertTrue("font 2.0 kept $before as ${texts(after)}", texts(after).size < before.size)
        assertWholeAndReachable(after, DefaultCell)
    }

    /** The running status shows a wall-clock time; switching en-US to en-GB updates the catalog clock format. */
    @Test
    fun openSessionRelocalizesAfterALocaleChange() {
        val (before, after) = renderOneSessionAround {
            val next = Configuration(context.resources.configuration)
            next.setLocales(LocaleList(Locale.forLanguageTag("en-GB")))
            @Suppress("DEPRECATION")
            context.resources.updateConfiguration(next, context.resources.displayMetrics)
            (context as Application).onConfigurationChanged(next)
        }

        val afterTexts = texts(after)
        assertTrue("expected relocalized wall clock after en-US -> en-GB, before=$before after=$afterTexts", before != afterTexts)
        assertWholeAndReachable(after, DefaultCell)
    }

    /**
     * Opens one session for [running] at the default cell with a context frozen at the current
     * configuration, applies [change] after the first render, and returns the first render's lines
     * and the second render laid out at the new configuration.
     */
    @OptIn(ExperimentalGlanceApi::class)
    private fun renderOneSessionAround(change: () -> Unit): Pair<List<String>, View> = runBlocking {
        val refresh = WidgetRefresh(context, update = {}, hasPlacedWidgets = { false })
        refresh.redrawOnMeasurementChange(this)
        val sessionStart = context.createConfigurationContext(Configuration(context.resources.configuration))
        val widget = SessionWidget(running, refresh.measurementInputs)
        val renders = Channel<RemoteViews>(Channel.UNLIMITED)
        val session = launch {
            widget.runComposition(sessionStart, sizes = listOf(DefaultCell)).collect { renders.send(it) }
        }
        try {
            val before = texts(layOut(context, withTimeout(RenderTimeoutMs) { renders.receive() }, DefaultCell))
            change()
            before to layOut(context, withTimeout(RenderTimeoutMs) { renders.receive() }, DefaultCell)
        } finally {
            session.cancel()
        }
    }

    /**
     * R55-AV25: while the app process is cached or stopped, a font change reaches only the
     * launcher, which lays the last render out again at the new font. The lines may give way,
     * but the toggle must stay whole and reachable. A label that no longer fits the narrowest
     * widgets ends in an ellipsis on one line rather than wrapping into a cut second line.
     */
    @OptIn(ExperimentalGlanceApi::class)
    @Test
    fun lastRenderLaidOutAgainAtALargerFontKeepsTheToggleWhole() = runBlocking {
        RuntimeEnvironment.setFontScale(1f)
        val sizes = listOf(SmallestSize, ShortNarrow, DefaultCell, LargeSize)
        val rendered = sizes.flatMap { size ->
            listOf(paused, running).map { snapshot ->
                async { size to SnapshotWidget(snapshot).compose(context, size = size) }
            }
        }.awaitAll()
        for ((size, lastRender) in rendered) {
            for (fontScale in listOf(1.3f, 1.8f, 2f)) {
                RuntimeEnvironment.setFontScale(fontScale)
                assertToggleWhole(layOut(context, lastRender, size), size)
            }
        }
    }

    /**
     * R55-AV25: a widget just tall enough for every line at font 1.0, laid out again at a larger
     * font. The lines give way from the top: the toggle row and the line above it stay whole.
     */
    @OptIn(ExperimentalGlanceApi::class)
    @Test
    fun fullLastRenderLaidOutAgainAtALargerFontGivesWayFromTheTop() = runBlocking {
        // One width puts the status above the toggle, the other beside it.
        RuntimeEnvironment.setFontScale(1f)
        val copy = WidgetCopy.from(context, paused)
        val cases = listOf(ShortNarrow.width, LargeSize.width).map { width ->
            val size = DpSize(width, heightShowingEveryLine(width.value, copy).dp)
            async { Triple(width, size, SnapshotWidget(paused).compose(context, size = size)) }
        }.awaitAll()
        for ((width, size, lastRender) in cases) {
            RuntimeEnvironment.setFontScale(1.0f)
            assertEquals(4, texts(layOut(context, lastRender, size)).size)
            RuntimeEnvironment.setFontScale(1.5f)
            val root = layOut(context, lastRender, size)

            assertToggleWhole(root, size)
            val placement = WidgetLayoutRule.choose(width.value, size.height.value, lines(copy)).status
            val nearest = if (placement == StatusPlacement.AboveToggle) copy.status else copy.task
            val line = views(root).filterIsInstance<TextView>().single { it.text.toString() == nearest }
            assertTextIsWhole(line, root, "${size.width}x${size.height} at font 1.5", mayEllipsize = true)
            val lineBottom = offsetIn(line, root).second + line.height
            assertTrue("'$nearest' runs under the toggle row", lineBottom <= offsetIn(toggle(root), root).second)
        }
    }

    /** The smallest height at which [WidgetLayoutRule] shows every line, rounded up to a whole dp. */
    private fun heightShowingEveryLine(width: Float, copy: WidgetCopy): Float {
        val lines = lines(copy)
        val roomy = WidgetLayoutRule.choose(width, Float.MAX_VALUE / 2, lines)
        val status = if (roomy.status == StatusPlacement.AboveToggle) lines.status.height else 0f
        return kotlin.math.ceil(roomy.toggleHeight + status + lines.phase.height + lines.task.height)
    }

    private fun lines(copy: WidgetCopy) = WidgetTextMeasure.lines(context, copy)

    private fun assertToggleWhole(root: View, size: DpSize) {
        val case = "${size.width}x${size.height} laid out again at font ${context.resources.configuration.fontScale}"
        val density = context.resources.displayMetrics.density
        val toggle = toggle(root)
        assertTrue("$case: toggle has no label", views(toggle).any { it.hasAccessibleLabel() })
        val touchTarget = minOf(48f, size.height.value)
        assertTrue("$case: toggle ${toggle.height / density} dp tall", toggle.height / density >= touchTarget - 0.5f)
        val (left, top) = offsetIn(toggle, root)
        assertTrue(
            "$case: toggle at ($left, $top) ${toggle.width}x${toggle.height} px leaves the widget",
            left >= 0 && top >= 0 && left + toggle.width <= root.width && top + toggle.height <= root.height,
        )
        for (label in views(toggle).filterIsInstance<TextView>()) {
            assertTextIsWhole(label, root, case, mayEllipsize = true)
        }
    }

    private fun String.hasArabicIndicDigit() = any { it in '\u0660'..'\u0669' }

    @OptIn(ExperimentalGlanceApi::class)
    private fun assertEveryCase(snapshots: List<WidgetSnapshot>) = runBlocking {
        val sizes = listOf(SmallestSize, ShortNarrow, DefaultCell, LargeSize)
        // Overlap Glance's 200 ms frame-clock waits across every fontScale, size, and snapshot
        // using immutable per-fontScale configuration contexts.
        val renderedByScale = FontScales.map { fontScale ->
            val scaledContext = context.createConfigurationContext(
                Configuration(context.resources.configuration).apply { this.fontScale = fontScale },
            )
            fontScale to sizes.flatMap { size ->
                snapshots.map { snapshot ->
                    async { Triple(size, snapshot, SnapshotWidget(snapshot).compose(scaledContext, size = size)) }
                }
            }
        }.map { (fontScale, deferreds) -> fontScale to deferreds.awaitAll() }
        for ((fontScale, rendered) in renderedByScale) {
            RuntimeEnvironment.setFontScale(fontScale)
            for ((size, snapshot, remoteViews) in rendered) {
                val root = layOut(context, remoteViews, size)
                val copy = WidgetCopy.from(context, snapshot)
                assertWholeAndReachable(root, size, copy.task)
                assertDropOrder(root, copy, size)
            }
        }
    }

    @Test
    fun largeWidgetShowsEveryLine() {
        val root = render(LargeSize, fontScale = 1f, paused)

        assertEquals(
            listOf("Short break", "Pneumonoultramicroscopic review", "Paused · 12:34 left", "Resume"),
            texts(root),
        )
    }

    private fun assertWholeAndReachable(root: View, size: DpSize, taskTitle: String = TaskTitle) {
        val case = "${size.width}x${size.height} at font ${context.resources.configuration.fontScale}"
        val density = context.resources.displayMetrics.density
        val toggle = toggle(root)
        assertTrue("$case: toggle has no label", views(toggle).any { it.hasAccessibleLabel() })
        val touchTarget = minOf(48f, size.height.value)
        assertTrue("$case: toggle ${toggle.height / density} dp tall", toggle.height / density >= touchTarget - 0.5f)
        for (text in views(root).filterIsInstance<TextView>().filter { it.text.isNotEmpty() }) {
            assertTextIsWhole(text, root, case, mayEllipsize = text.text.toString() == taskTitle)
        }
    }

    /** The task title goes first, then the phase, then the status; a line never outlives one above it. */
    private fun assertDropOrder(root: View, copy: WidgetCopy, size: DpSize) {
        val shown = texts(root)
        val case = "${size.width}x${size.height} at font ${context.resources.configuration.fontScale}: $shown"
        if (copy.task in shown) assertTrue("$case keeps the task without the phase", copy.phase in shown)
        if (copy.phase in shown) assertTrue("$case keeps the phase without the status", copy.status in shown)
    }

    /** Only the task title may end in an ellipsis; nothing may wrap or be cut. */
    private fun assertTextIsWhole(view: TextView, root: View, case: String, mayEllipsize: Boolean) {
        val label = "$case: '${view.text}'"
        val layout = view.layout
        assertEquals("$label wraps", 1, layout.lineCount)
        if (!mayEllipsize) assertEquals("$label is ellipsized", 0, layout.getEllipsisCount(0))
        val neededHeight = layout.height + view.compoundPaddingTop + view.compoundPaddingBottom
        assertTrue("$label is cut vertically (${view.height} of $neededHeight px)", view.height >= neededHeight)
        val (left, top) = offsetIn(view, root)
        assertTrue("$label leaves the widget", left >= 0 && top >= 0 && left + view.width <= root.width && top + view.height <= root.height)
    }

    @OptIn(ExperimentalGlanceApi::class)
    private fun render(size: DpSize, fontScale: Float, snapshot: WidgetSnapshot): View {
        RuntimeEnvironment.setFontScale(fontScale)
        return layOut(context, runBlocking { SnapshotWidget(snapshot).compose(context, size = size) }, size)
    }

    private fun snapshot(timing: TimerSurfaceTiming, taskTitle: String = TaskTitle) =
        WidgetSnapshot(TimerPhase.ShortBreak, taskTitle = taskTitle, timing = timing)

    private fun textWidth(text: String, sp: Float, typeface: Typeface): Float {
        val metrics = context.resources.displayMetrics
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, metrics)
            this.typeface = typeface
        }
        return paint.measureText(text) / metrics.density
    }

    private class SnapshotWidget(private val snapshot: WidgetSnapshot) : GlanceAppWidget() {
        override val sizeMode: SizeMode = SizeMode.Exact

        override suspend fun provideGlance(context: Context, id: GlanceId) {
            provideContent { WidgetContent(snapshot, TextMeasurementInputs.from(context)) }
        }
    }

    /** Renders the way [PomodoroughWidget] does: the session collects the measurement inputs. */
    private class SessionWidget(
        private val snapshot: WidgetSnapshot,
        private val measurement: StateFlow<TextMeasurementInputs>,
    ) : GlanceAppWidget() {
        override val sizeMode: SizeMode = SizeMode.Exact

        override suspend fun provideGlance(context: Context, id: GlanceId) {
            provideContent { MeasuredWidgetContent(snapshot, measurement) }
        }
    }

    private companion object {
        /** Glance paces recomposition with a frame clock; a render normally follows within 100 ms. */
        const val RenderTimeoutMs = 10_000L
        const val TaskTitle = "Pneumonoultramicroscopic review"
        val FontScales = listOf(0.85f, 1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f)

        /** Provider minimum (`minResizeWidth`, `minResizeHeight`). */
        val SmallestSize = DpSize(110.dp, 40.dp)

        /**
         * A toggle as wide as the content at font 1.8: the host button draws its label in medium
         * weight, so a label measured in regular wraps here (R55-AV02 L3).
         */
        val ShortNarrow = DpSize(140.dp, 60.dp)

        /** 2x1 cells on a Pixel launcher, as measured by the audit. */
        val DefaultCell = DpSize(172.dp, 104.dp)

        /** 4x2 cells on the same launcher. */
        val LargeSize = DpSize(352.dp, 216.dp)
    }
}
