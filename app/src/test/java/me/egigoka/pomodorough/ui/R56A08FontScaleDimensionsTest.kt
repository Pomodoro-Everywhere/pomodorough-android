package me.egigoka.pomodorough.ui

import android.app.Application
import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.Json
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.iroh.IrohIdentityRecoveryKind
import me.egigoka.pomodorough.data.iroh.IrohNetworkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// R56-A08: JoinRoomCard, IdentityRecoveryCard, PhaseDurationControls, StepButton,
// and HistoryPhaseStamp used fixed layout sizes that clipped or wrapped scaled
// text and 3-digit durations at 1.5x-2.0x font scale.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R56A08FontScaleDimensionsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun joinRoomButtonFitsAtScale15() =
        assertNetworkButtonFits(scale = 1.5f, widthDp = 240, labelRes = R.string.join_room)

    @Test
    fun joinRoomButtonGrowsBeyond54dpAtScale20() =
        assertNetworkButtonFits(scale = 2f, widthDp = 240, labelRes = R.string.join_room, expectTallerThan = 54f)

    @Test
    fun identityRecoveryButtonFitsAtScale15() = assertNetworkButtonFits(
        scale = 1.5f,
        widthDp = 240,
        labelRes = R.string.review_iroh_endpoint_repair,
        recovery = IrohIdentityRecoveryKind.ENDPOINT_CORRUPTED,
    )

    @Test
    fun identityRecoveryButtonGrowsBeyond54dpAtScale20() = assertNetworkButtonFits(
        scale = 2f,
        widthDp = 240,
        labelRes = R.string.review_iroh_endpoint_repair,
        recovery = IrohIdentityRecoveryKind.ENDPOINT_CORRUPTED,
        expectTallerThan = 54f,
    )

    @Test
    fun phaseControlsFitThreeDigitDurationAtScale15() =
        assertPhaseControlsFit(focusMinutes = 120, fontScale = 1.5f, expectDurationWiderThan56 = true)

    @Test
    fun phaseControlsGrowAtScale20WithThreeDigitDuration() =
        assertPhaseControlsFit(focusMinutes = 180, fontScale = 2f, expectDurationWiderThan56 = true)

    @Test
    fun phaseControlsKeepUniformAlignmentAtDefaultScale() {
        val settings = TimerSettings(focusMinutes = 25, shortBreakMinutes = 5, longBreakMinutes = 15)
        setScaledContent(widthDp = 360, fontScale = 1f) {
            PatternPhaseList(
                settings = settings,
                timer = null,
                mutationsEnabled = true,
                onSelectPhase = {},
                onChangeDuration = { _, _ -> },
            )
        }
        val focusBounds = compose.onNodeWithContentDescription("25 minutes", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val shortBounds = compose.onNodeWithContentDescription("5 minutes", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertEquals("default scale keeps 1-digit and 2-digit columns aligned", focusBounds.width, shortBounds.width, 0.5f)
        assertTrue("minimum width retained", focusBounds.width >= 48f)
    }

    @Test
    fun historyPhaseStampAndThreeDigitDurationFitAtScale15() =
        assertHistoryStampFits(phase = TimerPhase.ShortBreak, stamp = "SB", minutes = 120, fontScale = 1.5f)

    @Test
    fun historyPhaseStampAndThreeDigitDurationGrowAtScale20() =
        assertHistoryStampFits(phase = TimerPhase.LongBreak, stamp = "LB", minutes = 180, fontScale = 2f)

    @Test
    fun historyPhaseStampFitsAtDefaultScale() =
        assertHistoryStampFits(phase = TimerPhase.ShortBreak, stamp = "SB", minutes = 180, fontScale = 1f)

    private fun assertNetworkButtonFits(
        scale: Float,
        widthDp: Int,
        labelRes: Int,
        recovery: IrohIdentityRecoveryKind? = null,
        expectTallerThan: Float? = null,
    ) {
        var joined = 0
        val state = AppState(network = IrohNetworkState(identityRecovery = recovery))
        val actions = NetworkActions({}, {}, { joined++ }, {}, {}, {}, {}, {})
        setScaledContent(widthDp, scale) {
            NetworkSection(state, enabled = true, actions, RoomNameDraftState(), "pomodorough1-invite", {})
        }
        val text = string(labelRes)
        val control = compose.onNodeWithText(text).performScrollTo()
        control.assertIsDisplayed().assertIsEnabled().assertHasClickAction()
        assertGlyphsInsideControl(text, control)
        val height = control.fetchSemanticsNode().size.height.toFloat()
        assertTrue("$text touch height $height >= 48", height >= 48f)
        if (expectTallerThan != null) {
            assertTrue("$text should grow past $expectTallerThan at scale $scale, was $height", height > expectTallerThan)
        }
        if (recovery == null) {
            control.performClick()
            assertEquals(1, joined)
        }
    }

    private fun assertPhaseControlsFit(focusMinutes: Int, fontScale: Float, expectDurationWiderThan56: Boolean) {
        val deltas = mutableListOf<Int>()
        val settings = TimerSettings(focusMinutes = focusMinutes, shortBreakMinutes = 5, selectedPhase = TimerPhase.Focus)
        setScaledContent(widthDp = 320, fontScale = fontScale) {
            PatternPhaseList(
                settings = settings,
                timer = null,
                mutationsEnabled = true,
                onSelectPhase = {},
                onChangeDuration = { _, delta -> deltas += delta },
            )
        }
        val focusBounds = compose.onNodeWithContentDescription("$focusMinutes minutes", useUnmergedTree = true)
            .performScrollTo().fetchSemanticsNode().boundsInRoot
        val shortBounds = compose.onNodeWithContentDescription("5 minutes", useUnmergedTree = true)
            .performScrollTo().fetchSemanticsNode().boundsInRoot
        assertEquals("3-digit duration stays single-line like 1-digit", shortBounds.height, focusBounds.height, 1f)
        assertTrue("duration width ${focusBounds.width} >= 48", focusBounds.width >= 48f)
        if (expectDurationWiderThan56) {
            assertTrue("duration $focusMinutes should grow past 56px at $fontScale, was ${focusBounds.width}", focusBounds.width > 56f)
        }
        assertStepButton("−", "Decrease Focus duration", fontScale, expectEnabled = focusMinutes > 1)
        assertStepButton("+", "Increase Focus duration", fontScale, expectEnabled = focusMinutes < 180)
        compose.onNodeWithContentDescription("Decrease Focus duration").performScrollTo().performClick()
        assertEquals(listOf(-1), deltas)
    }

    private fun assertStepButton(
        symbol: String,
        description: String,
        fontScale: Float,
        expectEnabled: Boolean,
    ) {
        val control = compose.onNodeWithContentDescription(description).performScrollTo()
        control.assertIsDisplayed().assertHasClickAction()
        if (expectEnabled) control.assertIsEnabled()
        val size = control.fetchSemanticsNode().size
        assertTrue("$symbol touch width ${size.width} >= 48", size.width >= 48)
        assertTrue("$symbol touch height ${size.height} >= 48", size.height >= 48)
        if (fontScale >= 2f) {
            assertTrue("$symbol grows past 48px height at scale $fontScale, was ${size.height}", size.height > 48)
        }
        val unmergedButton = compose.onNodeWithContentDescription(description, useUnmergedTree = true).fetchSemanticsNode()
        val labelNode = findTextDescendant(unmergedButton)
        val layout = textLayoutOf(labelNode.config[SemanticsActions.GetTextLayoutResult].action)
        assertSingleLineNoClip(symbol, layout)
        assertInside(symbol, labelNode.boundsInRoot, unmergedButton.boundsInRoot)
    }

    private fun assertHistoryStampFits(phase: String, stamp: String, minutes: Int, fontScale: Float) {
        val durationMs = minutes * 60_000L
        val item = historyItem(phase, durationMs)
        setScaledContent(widthDp = 360, fontScale = fontScale) {
            HistoryRow(item, taskTitle = "Deep work sprint", showPending = false)
        }
        val stampLayout = textLayout(stamp)
        assertSingleLineNoClip(stamp, stampLayout)
        val durationLabel = "$minutes min"
        assertTextFits(durationLabel, textLayout(durationLabel))

        val stampBounds = boundsOf(stamp)
        val detailsBounds = boundsOf(phaseTitle(phase))
        val nonOverlapping = stampBounds.right <= detailsBounds.left + 0.5f || stampBounds.bottom <= detailsBounds.top + 0.5f
        assertTrue("stamp $stamp overlaps details ($stampBounds vs $detailsBounds)", nonOverlapping)
        if (fontScale >= 2f) {
            assertTrue(
                "stamp surface should grow past old 48px box at 2x (text=${stampLayout.size})",
                stampLayout.size.width + 20f > 48f && stampLayout.size.height + 16f > 48f,
            )
        }
    }

    private fun findTextDescendant(node: SemanticsNode): SemanticsNode {
        if (SemanticsActions.GetTextLayoutResult in node.config) return node
        return node.children.firstNotNullOf { child -> runCatching { findTextDescendant(child) }.getOrNull() }
    }

    private fun assertGlyphsInsideControl(text: String, control: SemanticsNodeInteraction) {
        assertTextFits(text, textLayout(text))
        assertInside(text, boundsOf(text), control.fetchSemanticsNode().boundsInRoot)
    }

    private fun assertInside(label: String, inner: Rect, outer: Rect) {
        assertTrue("$label top inside control ($inner in $outer)", inner.top >= outer.top - 0.5f)
        assertTrue("$label bottom inside control ($inner in $outer)", inner.bottom <= outer.bottom + 0.5f)
        assertTrue("$label left inside control ($inner in $outer)", inner.left >= outer.left - 0.5f)
        assertTrue("$label right inside control ($inner in $outer)", inner.right <= outer.right + 0.5f)
    }

    private fun assertSingleLineNoClip(label: String, layout: TextLayoutResult) {
        assertEquals("$label should stay on a single line", 1, layout.lineCount)
        assertTextFits(label, layout)
    }

    private fun assertTextFits(label: String, layout: TextLayoutResult) {
        assertFalse("$label truncated", layout.multiParagraph.didExceedMaxLines)
        assertTrue(
            "$label paragraph height ${layout.multiParagraph.height} exceeds box ${layout.size.height}",
            layout.multiParagraph.height <= layout.size.height + 0.5f,
        )
        for (line in 0 until layout.lineCount) {
            assertFalse("$label line $line ellipsized", layout.isLineEllipsized(line))
            assertTrue(
                "$label line $line left ${layout.getLineLeft(line)} clips past box left",
                layout.getLineLeft(line) >= -0.5f,
            )
            assertTrue(
                "$label line $line right ${layout.getLineRight(line)} exceeds box width ${layout.size.width}",
                layout.getLineRight(line) <= layout.size.width + 0.5f,
            )
            assertTrue(
                "$label line $line bottom ${layout.getLineBottom(line)} exceeds box height ${layout.size.height}",
                layout.getLineBottom(line) <= layout.size.height + 0.5f,
            )
        }
    }

    private fun setScaledContent(widthDp: Int, fontScale: Float, content: @Composable () -> Unit) {
        compose.setContent {
            val config = Configuration(LocalConfiguration.current).apply { this.fontScale = fontScale }
            CompositionLocalProvider(
                LocalConfiguration provides config,
                LocalDensity provides Density(1f, fontScale),
            ) {
                PomodoroughTheme(darkTheme = false) {
                    Column(Modifier.width(widthDp.dp).verticalScroll(rememberScrollState())) {
                        content()
                    }
                }
            }
        }
    }

    private fun textLayout(text: String): TextLayoutResult {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        return textLayoutOf(node.config[SemanticsActions.GetTextLayoutResult].action)
    }

    private fun textLayoutOf(action: ((MutableList<TextLayoutResult>) -> Boolean)?): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        action?.invoke(results)
        return results.single()
    }

    private fun boundsOf(text: String): Rect =
        compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun string(id: Int): String = ApplicationProvider.getApplicationContext<Application>().getString(id)

    private fun phaseTitle(phase: String): String = when (phase) {
        TimerPhase.ShortBreak -> string(R.string.short_break)
        TimerPhase.LongBreak -> string(R.string.long_break)
        else -> string(R.string.focus)
    }

    private fun historyItem(phase: String, durationMs: Long): HistoryItem =
        StrictJson.decodeFromString(
            "{\"id\":\"row-$phase\",\"timerId\":\"timer-$phase\",\"phase\":\"$phase\",\"status\":\"completed\"," +
                "\"plannedDurationMs\":$durationMs,\"elapsedMs\":$durationMs,\"taskId\":\"task-1\"}",
        )

    private companion object {
        val StrictJson = Json {
            ignoreUnknownKeys = false
            explicitNulls = false
        }
    }
}
