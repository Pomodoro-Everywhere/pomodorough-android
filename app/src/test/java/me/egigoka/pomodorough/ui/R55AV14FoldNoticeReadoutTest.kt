package me.egigoka.pomodorough.ui

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlin.math.abs
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.NoticeAction
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R55-AV14: on a half-open fold the message cards sat above the readout in
 * the same scrolling pane, and the readout kept its pane-derived size. With a
 * notice showing, the countdown then started below the pane's first screen
 * (436 px in book at font 2.0 with the conflict card, 246 px in tabletop), and
 * the user had to scroll to see the time.
 *
 * Renders the production half-open Timer screen through Robolectric native
 * graphics (real text metrics) with one notice, and with the conflict card
 * above a notice that offers Retry, a 20-character phase name and a long task
 * name. Book and the single pane a content-edge hinge leaves use the audit's
 * portrait window (1768 x 2208 px at 420 dpi); tabletop uses the landscape
 * window a real tabletop posture has (2208 x 1767 px), with the readout pane
 * 668 px high as on the verifier's emulator. In both layout directions and at
 * each font scale:
 * - the readout lies fully inside its pane's first screen, above the cue, and
 *   stays put when another card shows;
 * - every card shows in order without covering it, and scrolls fully into
 *   the pane;
 * - a card that is not fully on the first screen has the "Notice below" cue
 *   on the first screen, and the cue scrolls the cards into view; with every
 *   card on screen there is no cue;
 * - every card action keeps a 48 dp touch target and its screen-reader
 *   action.
 * A notice without Retry is not dismissed while its card is below the pane,
 * and its display time starts again when the card leaves the pane.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = PortraitWindow)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R55AV14FoldNoticeReadoutTest {
    @get:Rule val compose = createComposeRule()

    private var scene by mutableStateOf(Scene(Messages.One, FontScales.first()))
    private val failures = mutableListOf<String>()
    private var noticeDismissals = 0

    @Test fun bookLtr() = assertReadoutStaysOnTheFirstScreen(Hinge.Book, LayoutDirection.Ltr)

    @Test fun bookRtl() = assertReadoutStaysOnTheFirstScreen(Hinge.Book, LayoutDirection.Rtl)

    @Config(qualifiers = LandscapeWindow)
    @Test fun tabletopLtr() = assertReadoutStaysOnTheFirstScreen(Hinge.Tabletop, LayoutDirection.Ltr)

    @Config(qualifiers = LandscapeWindow)
    @Test fun tabletopRtl() = assertReadoutStaysOnTheFirstScreen(Hinge.Tabletop, LayoutDirection.Rtl)

    @Test fun singlePaneLtr() = assertReadoutStaysOnTheFirstScreen(Hinge.ContentEdge, LayoutDirection.Ltr)

    @Test fun singlePaneRtl() = assertReadoutStaysOnTheFirstScreen(Hinge.ContentEdge, LayoutDirection.Rtl)

    // At font 2.0 on a tabletop window the notice under the conflict card has
    // no pixel on the first screen. Its display time must wait for the card,
    // and start again when the card leaves the pane before the time is up.
    @Config(qualifiers = LandscapeWindow)
    @Test fun noticeBelowThePaneWaitsUntilItsCardIsFullyShown() {
        showWithDisplayTime(Hinge.Tabletop, Scene(Messages.Several, 2f))
        compose.mainClock.autoAdvance = false
        assertTrue("the notice starts below the tabletop pane", !noticeFullyShown(Hinge.Tabletop))
        advance(DisplayTimeMillis + 500)
        assertDismissals(0, "a notice below the pane timed out unseen")
        revealWithCue()
        advance(DisplayTimeMillis / 2)
        assertDismissals(0, "the display time ran before the card was fully shown")
        // The scroll animates and waits for idle, so the clock runs on its own
        // for it; that time counts against the notice if anything does.
        compose.mainClock.autoAdvance = true
        compose.onNode(ReadoutMatcher).performScrollTo()
        compose.mainClock.autoAdvance = false
        assertTrue("the readout scroll hides the notice again", !noticeFullyShown(Hinge.Tabletop))
        advance(DisplayTimeMillis + 500)
        assertDismissals(0, "the display time kept running after the card left the pane")
        revealWithCue()
        advance(DisplayTimeMillis)
        assertDismissals(1, "a fully shown notice did not time out")
    }

    // At font 2.0 on a tabletop window the cue cuts a lone notice card near
    // its top, so its text is cut off. The display time waits for the whole
    // card.
    @Config(qualifiers = "en-w841dp-h800dp-420dpi")
    @Test fun noticePartlyInThePaneWaitsForTheWholeCard() {
        showWithDisplayTime(Hinge.Tabletop, Scene(Messages.One, 2f))
        compose.mainClock.autoAdvance = false
        val notice = node(NoticeMatcher).box()
        val visibleBottom = visibleBottom(paneBox(Hinge.Tabletop), cueBox())
        assertTrue(
            "the notice $notice starts partly above $visibleBottom",
            notice.top < visibleBottom && !noticeFullyShown(Hinge.Tabletop),
        )
        advance(DisplayTimeMillis + 500)
        assertDismissals(0, "a partly shown notice timed out")
        revealWithCue()
        advance(DisplayTimeMillis)
        assertDismissals(1, "a fully shown notice did not time out")
    }

    // The pane's bottom padding follows the cards in its scroll. Scroll left
    // below within that padding hides no card, so it shows no cue; more than
    // that does.
    @Test fun onlyScrollPastTheBottomPaddingHidesACard() {
        val scroll = ScrollState(0)
        val below = FoldMessagesBelow(scroll).apply { messagesHeight = CueViewportPx }
        var overflowPx by mutableIntStateOf(0)
        compose.setContent {
            val density = LocalDensity.current
            Column(Modifier.size(with(density) { CueViewportPx.toDp() }).verticalScroll(scroll)) {
                Box(Modifier.fillMaxWidth().height(with(density) { (CueViewportPx + overflowPx).toDp() }))
            }
        }
        listOf(CuePaddingPx / 2 to false, CuePaddingPx * 2 to true).forEach { (overflow, hidden) ->
            compose.runOnIdle { overflowPx = overflow }
            compose.runOnIdle {
                assertEquals("$overflow px below with $CuePaddingPx px padding", hidden, below.hidden(CuePaddingPx.toFloat()))
            }
        }
    }

    // The notice card is one screen-reader node, so its own buttons are not in
    // the semantics tree; the card renders them through MessageCard.
    @Test fun noticeCardButtonsKeepTheTouchTarget() {
        var fontScale by mutableStateOf(FontScales.first())
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                AtFontScale(fontScale) {
                    MessageCard("Heads up", NoticeText, MaterialTheme.colorScheme.tertiaryContainer, {}, onRetry = {})
                }
            }
        }
        val minimum = with(compose.density) { TouchTargetDp.dp.toPx() } - RoundingPx
        FontScales.forEach { scale ->
            compose.runOnIdle { fontScale = scale }
            listOf(R.string.retry, R.string.dismiss).forEach { label ->
                val button = compose.onNode(hasClickAction() and hasAnyChild(hasText(text(label))), true)
                    .fetchSemanticsNode().box()
                check("font $scale", button.height >= minimum && button.width >= minimum) {
                    "${text(label)} is $button, under $minimum px"
                }
            }
        }
        assertTrue(failures.joinToString("\n", "notice card buttons:\n"), failures.isEmpty())
    }

    private fun assertReadoutStaysOnTheFirstScreen(hinge: Hinge, direction: LayoutDirection) {
        show(hinge, direction)
        FontScales.forEach { scale ->
            val readouts = Messages.entries.map { messages ->
                compose.runOnIdle { scene = Scene(messages, scale) }
                compose.waitForIdle()
                measure("$hinge $direction font $scale $messages", hinge, messages)
            }
            check("$hinge $direction font $scale", readouts.all { abs(it.top - readouts.first().top) <= RoundingPx }) {
                "the readout moves when another card shows: $readouts"
            }
        }
        assertTrue(failures.joinToString("\n", "fold notices and readout:\n"), failures.isEmpty())
    }

    private fun measure(label: String, hinge: Hinge, messages: Messages): Rect {
        val pane = paneBox(hinge)
        val cue = cueBox()
        val readout = node(ReadoutMatcher).box()
        val cards = cardMatchers(messages).map { node(it).box() }
        println("R55-AV14 $label pane=$pane readout=$readout cards=$cards cue=$cue")
        check(label, readout.top >= pane.top - RoundingPx && readout.bottom <= visibleBottom(pane, cue) + RoundingPx) {
            "readout $readout leaves the pane's first screen $pane (cue $cue)"
        }
        check(label, cards.size == messages.cards) { "${cards.size} cards show, not ${messages.cards}" }
        check(label, cards.zipWithNext().all { (above, below) -> above.bottom <= below.top + RoundingPx }) {
            "cards $cards are not stacked in order"
        }
        check(label, cards.none { it.overlaps(readout) }) { "cards $cards cover the readout $readout" }
        // The page between two cards is the page margin beside them, so the
        // spacing follows the pane rather than a fixed size.
        val margin = cards.first().left - pane.left
        check(label, cards.zipWithNext().all { (above, below) -> abs(below.top - above.bottom - margin) <= RoundingPx }) {
            "the page between cards $cards is not the page margin beside them"
        }
        checkCardActions(label, messages)
        checkHiddenCardsHaveTheCue(label, pane, cue, cards)
        checkCueRevealsTheCards(label, hinge, messages)
        checkCardsScrollIntoThePane(label, hinge, messages)
        return readout
    }

    // A card that is not fully on the first screen needs the cue there, at a
    // full touch target; with every card on screen the cue stays away.
    private fun checkHiddenCardsHaveTheCue(label: String, pane: Rect, cue: Rect?, cards: List<Rect>) {
        val hidden = cards.filterNot { it.isFullyIn(pane, cue) }
        if (hidden.isEmpty()) {
            check(label, cue == null) { "the cue $cue shows while every card $cards is on screen" }
            return
        }
        check(label, cue != null) { "cards $hidden are below the pane $pane without a cue" }
        if (cue == null) return
        val minimum = with(compose.density) { TouchTargetDp.dp.toPx() } - RoundingPx
        check(label, cue.top >= pane.top - RoundingPx && cue.bottom <= pane.bottom + RoundingPx) {
            "the cue $cue is not on the pane's first screen $pane"
        }
        check(label, cue.height >= minimum) { "the cue is ${cue.height} px high, under $minimum" }
        val cueNode = compose.onNodeWithTag(FoldMessagesBelowCueTag).fetchSemanticsNode()
        check(label, cueNode.config.getOrNull(SemanticsProperties.LiveRegion) != null) { "the cue is not announced" }
        check(label, cueNode.config.getOrNull(SemanticsActions.OnClick) != null) { "the cue has no click action" }
    }

    // After the first tap on the cue the last card is fully shown, or, when
    // the cards are taller than the visible part, the first card starts on
    // screen. Further taps reach the end, where the cue goes away and the
    // last card is fully shown.
    private fun checkCueRevealsTheCards(label: String, hinge: Hinge, messages: Messages) {
        if (cueBox() == null) return
        tapCue()
        val pane = paneBox(hinge)
        val cue = cueBox()
        val cards = cardMatchers(messages).map { node(it).box() }
        val visibleHeight = visibleBottom(pane, cue) - pane.top
        val revealed = if (cards.last().bottom - cards.first().top <= visibleHeight) {
            cards.last().isFullyIn(pane, cue)
        } else {
            cards.first().top >= pane.top - RoundingPx && cards.first().top < visibleBottom(pane, cue)
        }
        check(label, revealed) { "the cue leaves cards $cards outside the pane $pane (cue $cue)" }
        repeat(MaxCueTaps) { if (cueBox() != null) tapCue() }
        val last = node(cardMatchers(messages).last()).box()
        check(label, cueBox() == null && last.isFullyIn(paneBox(hinge), null)) {
            "$MaxCueTaps taps on the cue leave the last card $last outside the pane (cue ${cueBox()})"
        }
    }

    private fun tapCue() {
        compose.onNodeWithTag(FoldMessagesBelowCueTag).performClick()
        compose.waitForIdle()
    }

    // Top to bottom, as shown: the conflict card merges its text; the notice
    // card is one node whose description starts with "Heads up".
    private fun cardMatchers(messages: Messages): List<SemanticsMatcher> = listOfNotNull(
        hasText(text(R.string.changes_resolved_on_another_device)).takeIf { messages.conflict },
        NoticeMatcher,
    )

    // The notice card is one node for a screen reader, so its own buttons are
    // not in the tree: it keeps Dismiss as its click and Retry as a named
    // action. The conflict card's Dismiss is the same card button.
    private fun checkCardActions(label: String, messages: Messages) {
        val minimum = with(compose.density) { TouchTargetDp.dp.toPx() } - RoundingPx
        val notice = node(NoticeMatcher)
        val noticeBox = notice.box()
        check(label, noticeBox.height >= minimum) { "notice card is ${noticeBox.height} px high, under $minimum" }
        check(label, notice.config.getOrNull(SemanticsActions.OnClick) != null) { "notice card lost Dismiss" }
        val custom = notice.config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }
        check(label, custom == listOf(text(R.string.retry))) { "notice card announces $custom, not Retry" }
        if (!messages.conflict) return
        val dismiss = compose.onAllNodes(hasClickAction() and hasAnyChild(hasText(text(R.string.dismiss))), true)
            .fetchSemanticsNodes().map { it.box() }
        check(label, dismiss.isNotEmpty() && dismiss.all { it.height >= minimum && it.width >= minimum }) {
            "conflict card Dismiss targets $dismiss are under $minimum px"
        }
    }

    // Focus moves (keyboard, screen reader) scroll a card just into view from
    // the readout above it; the card must then sit above the cue, not under it.
    private fun checkCardsScrollIntoThePane(label: String, hinge: Hinge, messages: Messages) {
        cardMatchers(messages).forEach { matcher ->
            compose.onNode(ReadoutMatcher).performScrollTo()
            compose.onNode(matcher).performScrollTo()
            val pane = paneBox(hinge)
            val card = node(matcher).box()
            check(label, card.isFullyIn(pane, cueBox())) { "card $card does not scroll fully into the pane $pane" }
        }
    }

    private fun Rect.isFullyIn(pane: Rect, cue: Rect?): Boolean =
        top >= pane.top - RoundingPx && bottom <= visibleBottom(pane, cue) + RoundingPx

    // The cue sits below the pane's scroll, so the scroll ends at its top.
    private fun visibleBottom(pane: Rect, cue: Rect?): Float = cue?.top ?: pane.bottom

    private fun paneBox(hinge: Hinge): Rect = compose.onNodeWithTag(hinge.paneTag).fetchSemanticsNode().box()

    private fun cueBox(): Rect? =
        compose.onAllNodesWithTag(FoldMessagesBelowCueTag).fetchSemanticsNodes().firstOrNull()?.box()

    private fun noticeFullyShown(hinge: Hinge): Boolean = node(NoticeMatcher).box().isFullyIn(paneBox(hinge), cueBox())

    // The notice is the last card; taps on the cue go on until it shows.
    private fun revealWithCue() {
        repeat(MaxCueTaps) {
            if (noticeFullyShown(Hinge.Tabletop)) return@repeat
            compose.onNodeWithTag(FoldMessagesBelowCueTag).performClick()
            advance(CueScrollMillis)
        }
        assertTrue("the cue shows the notice", noticeFullyShown(Hinge.Tabletop))
    }

    private fun advance(milliseconds: Long) {
        compose.mainClock.advanceTimeBy(milliseconds)
        compose.mainClock.advanceTimeByFrame()
    }

    private fun assertDismissals(expected: Int, message: String) {
        compose.runOnIdle { assertEquals(message, expected, noticeDismissals) }
    }

    private fun check(label: String, passed: Boolean, message: () -> String) {
        if (!passed) failures += "$label: ${message()}"
    }

    private fun node(matcher: SemanticsMatcher): SemanticsNode = compose.onNode(matcher).fetchSemanticsNode()

    // Laid-out bounds, not clipped to the scrolling pane, so a part below the
    // first screen still reports where it sits.
    private fun SemanticsNode.box(): Rect = Rect(positionInRoot, size.toSize())

    private fun text(id: Int): String = RuntimeEnvironment.getApplication().getString(id)

    private fun show(hinge: Hinge, direction: LayoutDirection) {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                key(scene) {
                    val current = scene
                    CompositionLocalProvider(LocalLayoutDirection provides direction) {
                        AtFontScale(current.fontScale) {
                            WithLongShortBreakName { FoldTimerScreen(appState(current.messages), hinge) }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    // The Timer screen's own display time around the fold screen, with a
    // notice that offers no Retry, so it may time out.
    private fun showWithDisplayTime(hinge: Hinge, shown: Scene) {
        val state = appState(shown.messages).copy(noticeAction = null)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                AtFontScale(shown.fontScale) {
                    AutoDismissSeenNotice(state.notice, { noticeDismissals++ }, offersRetry = false) {
                        WithLongShortBreakName { FoldTimerScreen(state, hinge) }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Composable
    private fun FoldTimerScreen(state: AppState, hinge: Hinge) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val bounds = hinge.bounds(constraints.maxWidth, constraints.maxHeight)
            val fold = FoldWindowState(FoldPosture.HalfOpen, hinge.orientation, bounds)
            HalfOpenTimerScreen(state, true, NoActions, fold, MainTab.Timer, {})
        }
    }

    private fun appState(messages: Messages) = AppState(
        ready = true,
        authStatus = AuthStatus.SignedOut,
        tasks = listOf(LongTask),
        selectedTaskId = LongTask.id,
        settings = TimerSettings(selectedPhase = TimerPhase.ShortBreak),
        skipDestinationPhase = TimerPhase.Focus,
        conflict = "r55-av14-conflict".takeIf { messages.conflict },
        notice = NoticeText,
        noticeAction = NoticeAction.RetryAccountRestore,
    )

    private data class Scene(val messages: Messages, val fontScale: Float)

    // One notice, and the conflict card above a notice: the most cards the
    // Timer stacks at once.
    private enum class Messages(val conflict: Boolean, val cards: Int) { One(false, 1), Several(true, 2) }

    // The pane that scrolls the readout. A hinge on the content edge leaves
    // one usable pane that stacks the readout and the controls.
    private enum class Hinge(val orientation: FoldHingeOrientation, val paneTag: String) {
        Book(FoldHingeOrientation.Vertical, "timer_fold_readout"),
        Tabletop(FoldHingeOrientation.Horizontal, "timer_fold_readout"),
        ContentEdge(FoldHingeOrientation.Vertical, "timer_fold_available"),
        ;

        fun bounds(windowWidth: Int, windowHeight: Int): HingeBoundsPx = when (this) {
            Book -> HingeBoundsPx(windowWidth / 2, 0, windowWidth / 2, windowHeight)
            Tabletop -> (windowHeight * TabletopReadoutPaneShare).toInt()
                .let { top -> HingeBoundsPx(0, top, windowWidth, top) }
            ContentEdge -> HingeBoundsPx(0, 0, 0, windowHeight)
        }
    }

    private companion object {
        val FontScales = listOf(1f, 1.3f, 1.5f, 2f)
        const val TouchTargetDp = 48
        const val RoundingPx = 1.5f
        const val DisplayTimeMillis = 7_000L
        const val CueScrollMillis = 1_000L
        const val MaxCueTaps = 6
        const val CueViewportPx = 400
        const val CuePaddingPx = 40
        const val NoticeText = "Could not restore your account."
        val ReadoutMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        val NoticeMatcher get() = hasContentDescription(
            RuntimeEnvironment.getApplication().getString(R.string.heads_up),
            substring = true,
        )
        val LongTask = FocusTask("r55-av14-task", "Prepare the quarterly planning review for the whole team")
        val NoActions = TimerContentActions(
            AppHeaderActions({}, {}, {}),
            TimerHeroActions({}, {}, {}, {}, {}),
            {},
            {},
            {},
        )
    }
}

// The audit's foldable window in book posture, and the same window turned to
// the landscape a tabletop posture uses.
private const val PortraitWindow = "en-w673dp-h841dp-420dpi"
private const val LandscapeWindow = "en-w841dp-h673dp-420dpi"

// The verifier's emulator (2208 x 1767 px) shows the status bar, the
// navigation bar and the app header above the fold screen, so its tabletop
// readout pane is 668 px high, not half the window. The test window has none
// of them; the hinge sits where it leaves the same readout pane.
private const val TabletopReadoutPaneShare = 668f / 1767f

// Renames the short break the way a longer translation would, so the header
// above the countdown takes the room a 20-character phase name needs.
@Composable
private fun WithLongShortBreakName(content: @Composable () -> Unit) {
    val base = LocalContext.current
    val renamed = remember(base) { LongShortBreakContext(base) }
    CompositionLocalProvider(LocalContext provides renamed, content = content)
}

private class LongShortBreakContext(base: Context) : ContextWrapper(base) {
    @Suppress("DEPRECATION")
    private val renamed = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
        override fun getString(id: Int): String = if (id == R.string.short_break) "Short recovery break" else super.getString(id)
    }

    override fun getResources(): Resources = renamed
}
