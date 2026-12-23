package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import me.egigoka.pomodorough.BuildConfig
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.TimerPhase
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
 * R55-AV30: the app has no Arabic or Persian catalog, so ar-EG and fa-IR show English. The layout
 * direction follows that catalog, not the system: English reads left to right ("25 min", not
 * "min 25"). A right-to-left catalog language (the ar-XB pseudo-locale) stays right to left.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "ar-rEG-w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R55AV30CatalogLayoutDirectionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun arabicEgyptLaysTheEnglishCatalogOutLeftToRight() = assertThemeDirection(LayoutDirection.Ltr)

    @Test
    @Config(qualifiers = "fa-rIR-w411dp-h891dp")
    fun persianIranLaysTheEnglishCatalogOutLeftToRight() = assertThemeDirection(LayoutDirection.Ltr)

    @Test
    @Config(qualifiers = "ja-rJP-w411dp-h891dp")
    fun japaneseKeepsLeftToRight() = assertThemeDirection(LayoutDirection.Ltr)

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp")
    fun englishKeepsLeftToRight() = assertThemeDirection(LayoutDirection.Ltr)

    @Test
    @Config(qualifiers = "en-rXA-w411dp-h891dp")
    fun accentedPseudoLocaleKeepsLeftToRight() = assertThemeDirection(LayoutDirection.Ltr)

    @Test
    @Config(qualifiers = "ar-rXB-w411dp-h891dp")
    fun rightToLeftPseudoCatalogStaysRightToLeft() =
        // Release builds ship without pseudo-locales, so ar-XB falls back to the English LTR catalog.
        assertThemeDirection(if (BuildConfig.DEBUG) LayoutDirection.Rtl else LayoutDirection.Ltr)

    @Test
    fun arabicEgyptHistoryDurationReadsDigitsFirst() = assertHistoryDurationReadsLeftToRight()

    @Test
    @Config(qualifiers = "fa-rIR-w411dp-h891dp")
    fun persianIranHistoryDurationReadsDigitsFirst() = assertHistoryDurationReadsLeftToRight()

    @Test
    fun arabicEgyptTimerShowsSymbolAfterPhase() = assertTimerChipReadsLeftToRight()

    @Test
    @Config(qualifiers = "fa-rIR-w411dp-h891dp")
    fun persianIranTimerShowsSymbolAfterPhase() = assertTimerChipReadsLeftToRight()

    private fun assertThemeDirection(expected: LayoutDirection) {
        var direction: LayoutDirection? = null
        compose.setContent {
            PomodoroughTheme(darkTheme = false) { direction = LocalLayoutDirection.current }
        }
        compose.waitForIdle()
        assertEquals(locale(), expected, direction)
    }

    private fun assertHistoryDurationReadsLeftToRight() {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                HistoryRow(completedFocus(), taskTitle = null, showPending = false)
            }
        }
        assertReadsLeftToRight("25 min")
    }

    private fun assertTimerChipReadsLeftToRight() {
        val state = AppState(
            ready = true,
            authStatus = AuthStatus.SignedOut,
            timer = CanonicalTimer(
                id = "timer-1",
                phase = TimerPhase.Focus,
                status = TimerStatus.Paused,
                plannedDurationMs = 1_500_000L,
                elapsedAtAnchorMs = 0L,
                anchorAt = "2026-01-01T00:00:00Z",
            ),
        )
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                StaticPomodoroughScreen(state)
            }
        }
        assertReadsLeftToRight("25 min")
        val paused = compose.onNodeWithTag("timer_pause", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val phase = compose.onNodeWithText("Focus", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("${locale()} phase=$phase Paused=$paused", phase.right <= paused.left && paused.center.y in phase.top..phase.bottom)
    }

    // A Text with no explicit text direction takes the layout direction as its paragraph direction;
    // on a device a right-to-left paragraph draws "25 min" as "min 25". Robolectric's native text
    // still resolves that paragraph from its content, so the layout direction is checked as well.
    private fun assertReadsLeftToRight(text: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertEquals("${locale()} $text", LayoutDirection.Ltr, layout.layoutInput.layoutDirection)
        assertEquals("${locale()} $text", ResolvedTextDirection.Ltr, layout.getParagraphDirection(0))
        val first = layout.getHorizontalPosition(0, usePrimaryDirection = true)
        val last = layout.getHorizontalPosition(text.lastIndex, usePrimaryDirection = true)
        assertTrue("${locale()} $text first=$first last=$last", first < last)
    }

    private fun locale(): String = ApplicationProvider.getApplicationContext<Application>()
        .resources.configuration.locales[0].toLanguageTag()

    private fun completedFocus() = HistoryItem(
        id = "history-1",
        timerId = "timer-1",
        phase = TimerPhase.Focus,
        status = TimerStatus.Completed,
        plannedDurationMs = 25 * 60_000L,
        completedAt = "2026-01-01T22:26:00Z",
    )
}
