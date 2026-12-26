package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.CanonicalTimer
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
 * R56-A06: dial phase padding/gap, zero-chip centering in ring & stacked modes,
 * outcome vertical spacing, and inscribed-circle dial fit across phone widths.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w360dp-h740dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R56A06DialLayoutSpacingTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun timerDialPhaseAddsPaddingInsideBackdrop() {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                Column {
                    Box(Modifier.testTag("bare")) {
                        Text(phaseLabel(TimerPhase.Focus), style = MaterialTheme.typography.titleLarge)
                    }
                    Box(Modifier.testTag("styled")) {
                        TimerDialPhase(TimerPhase.Focus, orbitSize = 318.dp)
                    }
                }
            }
        }
        val bare = bounds("bare")
        val styled = bounds("styled")
        val minHorizontal = with(compose.density) { (318.dp * 0.035f * 2).toPx() }
        val minVertical = with(compose.density) { (318.dp * 0.01f * 2).toPx() }
        assertEquals("horizontal padding", minHorizontal, styled.width - bare.width, 2f)
        assertEquals("vertical padding", minVertical, styled.height - bare.height, 2f)
    }

    @Test
    fun ringDialSeparatesPhaseFromCountdownAndCentersWithoutChip() {
        renderCustomDial(ringSize = 300.dp, containerWidth = 300.dp, chipHeight = 0.dp)
        val dial = bounds("dial")
        val phase = bounds("phase")
        val countdown = bounds("countdown")
        val expectedGap = with(compose.density) { DialPhaseGap.toPx() }
        assertEquals("phase-to-countdown gap", expectedGap, countdown.top - phase.bottom, 1f)
        val topMargin = phase.top - dial.top
        val bottomMargin = dial.bottom - countdown.bottom
        assertEquals("idle label block vertically centered", topMargin, bottomMargin, 1f)
    }

    @Test
    fun ringDialSeparatesAndCentersWithVisibleChip() {
        renderCustomDial(ringSize = 300.dp, containerWidth = 300.dp, chipHeight = 28.dp)
        val dial = bounds("dial")
        val phase = bounds("phase")
        val countdown = bounds("countdown")
        val chip = bounds("chip")
        val expectedPhaseGap = with(compose.density) { DialPhaseGap.toPx() }
        val expectedChipGap = with(compose.density) { DialChipGap.toPx() }
        assertEquals("phase-to-countdown gap", expectedPhaseGap, countdown.top - phase.bottom, 1f)
        assertEquals("countdown-to-chip gap", expectedChipGap, chip.top - countdown.bottom, 1f)
        assertEquals("active label block vertically centered", phase.top - dial.top, dial.bottom - chip.bottom, 1f)
    }

    @Test
    fun stackedDialCentersPhaseWhenChipIsEmpty() {
        renderCustomDial(ringSize = 140.dp, containerWidth = 300.dp, chipHeight = 0.dp)
        val dial = bounds("dial")
        val phase = bounds("phase")
        assertTrue("stacked layout used", dial.height < dial.width)
        assertEquals("phase centered horizontally", dial.center.x, phase.center.x, 1f)
    }

    @Test
    fun stackedDialCentersPhaseAndChipPairWhenChipIsVisible() {
        renderCustomDial(ringSize = 140.dp, containerWidth = 300.dp, chipHeight = 28.dp)
        val dial = bounds("dial")
        val phase = bounds("phase")
        val chip = bounds("chip")
        val expectedChipGap = with(compose.density) { DialChipGap.toPx() }
        assertEquals("stacked phase-to-chip gap", expectedChipGap, chip.left - phase.right, 1f)
        val pairCenter = (phase.left + chip.right) / 2f
        assertEquals("stacked caption pair centered", dial.center.x, pairCenter, 1f)
    }

    @Test
    fun portraitTimerHeroAddsSpacingBeforeOutcomeOnlyWhenShown() {
        val completedTimer = timer(TimerStatus.Completed)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                StaticPomodoroughScreen(AppState(ready = true, authStatus = AuthStatus.SignedOut, timer = completedTimer))
            }
        }
        val selector = compose.onNode(hasText(string(R.string.focus_task))).fetchSemanticsNode().boundsInRoot
        val outcome = compose.onNode(hasText(string(R.string.session_complete))).fetchSemanticsNode().boundsInRoot
        val expectedGap = with(compose.density) { 8.dp.toPx() }
        assertEquals("outcome 8dp below task selector", expectedGap, outcome.top - selector.bottom, 1f)
    }

    @Test
    fun portraitTimerHeroOmitsOutcomeSpacerWhenIdle() {
        val heroState = idleHeroState()
        val noOp = TimerHeroActions({}, {}, {}, {}, {})
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                TimerHero(heroState, noOp, modifier = Modifier.testTag("hero"))
            }
        }
        compose.onNode(hasText(string(R.string.session_complete))).assertDoesNotExist()
        val hero = bounds("hero")
        val selector = compose.onNode(hasText(string(R.string.focus_task))).fetchSemanticsNode().boundsInRoot
        val heroPadding = with(compose.density) { PortraitHeroPadding.toPx() }
        assertEquals("no phantom outcome spacer below selector", heroPadding, hero.bottom - selector.bottom, 1f)
    }

    @Test
    @Config(qualifiers = "en-w1280dp-h800dp-land")
    fun expandedTimerPaneAddsSpacingBeforeOutcomeOnlyWhenShown() {
        val completedTimer = timer(TimerStatus.Completed)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                StaticPomodoroughScreen(AppState(ready = true, authStatus = AuthStatus.SignedOut, timer = completedTimer))
            }
        }
        val progress = compose.onNode(hasContentDescription(string(R.string.pomodoro_progress, 0)))
            .fetchSemanticsNode().boundsInRoot
        val outcome = compose.onNode(hasText(string(R.string.session_complete))).fetchSemanticsNode().boundsInRoot
        val expectedGap = with(compose.density) { 8.dp.toPx() }
        assertEquals("outcome 8dp below long-break progress", expectedGap, outcome.top - progress.bottom, 1f)
    }

    @Test
    @Config(qualifiers = "en-w1280dp-h800dp-land")
    fun expandedTimerPaneOmitsOutcomeSpacerWhenIdle() {
        val heroState = idleHeroState()
        val noOp = TimerHeroActions({}, {}, {}, {}, {})
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                TimerPaneHero(heroState, noOp, viewportHeight = 700.dp, modifier = Modifier.testTag("pane_hero"))
            }
        }
        compose.onNode(hasText(string(R.string.session_complete))).assertDoesNotExist()
        val paneHero = bounds("pane_hero")
        val progress = compose.onNode(hasContentDescription(string(R.string.pomodoro_progress, 0)))
            .fetchSemanticsNode().boundsInRoot
        val heroPadding = with(compose.density) { PortraitHeroPadding.toPx() }
        assertEquals("no phantom outcome spacer below progress", heroPadding, paneHero.bottom - progress.bottom, 1f)
    }

    @Test
    fun standard360dpPhoneStaysInRingModeAtDefaultFontScale() {
        val runningTimer = timer(TimerStatus.Running, phase = TimerPhase.ShortBreak)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                StaticPomodoroughScreen(AppState(ready = true, authStatus = AuthStatus.SignedOut, timer = runningTimer))
            }
        }
        val dial = bounds(TimerDialTag)
        assertEquals("360dp phone at 1.0x keeps round ring dial", dial.width, dial.height, 1f)
    }

    @Test
    @Config(qualifiers = "en-w360dp-h640dp-port")
    fun compactHeight360dpPhoneStaysInRingModeAtDefaultFontScale() {
        val pausedTimer = timer(TimerStatus.Paused, phase = TimerPhase.ShortBreak)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                StaticPomodoroughScreen(AppState(ready = true, authStatus = AuthStatus.SignedOut, timer = pausedTimer))
            }
        }
        val dial = bounds(TimerDialTag)
        assertEquals("360x640 phone at 1.0x keeps round ring dial", dial.width, dial.height, 1f)
    }

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-port", fontScale = 1.75f)
    // DESIGN §3 dropped the condensed face: "Short break" in the system sans face at 1.75x
    // is wider than the ring's inscribed circle allows, so the dial stacks instead of
    // letting the label cross the ticks. The pause symbol stays beside the phase.
    fun largeFontScaleOn360dpPhoneStacksAndKeepsPauseSymbol() {
        val pausedTimer = timer(TimerStatus.Paused, phase = TimerPhase.ShortBreak)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                StaticPomodoroughScreen(AppState(ready = true, authStatus = AuthStatus.SignedOut, timer = pausedTimer))
            }
        }
        val dial = bounds(TimerDialTag)
        assertTrue("1.75x font scale stacks the dial (w=${dial.width}, h=${dial.height})", dial.height < dial.width)
        compose.onNode(hasTestTag("timer_pause"), useUnmergedTree = true).assertExists()
    }

    @Test
    @Config(qualifiers = "en-w320dp-h740dp-port", fontScale = 2f)
    fun largeFontScaleOn320dpPhoneSwitchesToStackedDialBeforeCrossingTicks() {
        val pausedTimer = timer(TimerStatus.Paused, phase = TimerPhase.ShortBreak)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                StaticPomodoroughScreen(AppState(ready = true, authStatus = AuthStatus.SignedOut, timer = pausedTimer))
            }
        }
        val dial = bounds(TimerDialTag)
        assertTrue("2x font scale switches to stacked dial (w=${dial.width}, h=${dial.height})", dial.height < dial.width)
        compose.onNode(hasTestTag("timer_pause"), useUnmergedTree = true).assertExists()
    }

    private fun renderCustomDial(ringSize: Dp, containerWidth: Dp, chipHeight: Dp) {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                Box(Modifier.width(containerWidth)) {
                    TimerDialLayout(
                        ringSize = ringSize,
                        ringStroke = orbitRingClearInset(ringSize),
                        content = TimerDialContent(
                            backdrop = { Box(Modifier.size(ringSize)) },
                            sky = { Box(Modifier.size(ringSize)) },
                            ring = { Box(Modifier.size(ringSize)) },
                            countdown = { Box(Modifier.testTag("countdown").size(160.dp, 68.dp)) },
                            phase = { Box(Modifier.testTag("phase").size(96.dp, 32.dp)) },
                            statusChip = {
                                if (chipHeight > 0.dp) {
                                    Box(Modifier.testTag("chip").size(88.dp, chipHeight))
                                } else {
                                    Box(Modifier)
                                }
                            },
                            progressBar = { Box(Modifier.size(containerWidth, 9.dp)) },
                        ),
                        modifier = Modifier.testTag("dial"),
                    )
                }
            }
        }
    }

    private fun timer(status: String, phase: String = TimerPhase.Focus) = CanonicalTimer(
        id = "timer-r56-a06",
        phase = phase,
        status = status,
        plannedDurationMs = 25 * 60_000L,
        elapsedAtAnchorMs = 0L,
        anchorAt = "2026-11-13T00:00:00Z",
    )

    private fun idleHeroState() = TimerHeroState(
        timer = null,
        activeCompletionAlertTimerId = null,
        settings = TimerSettings(),
        longBreakProgress = 0,
        ready = true,
        tasks = emptyList(),
        selectedTaskId = null,
        mutationsEnabled = true,
    )

    private fun bounds(tag: String): Rect = compose.onNode(hasTestTag(tag)).fetchSemanticsNode().boundsInRoot

    private fun string(id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Application>().getString(id, *args)
}
