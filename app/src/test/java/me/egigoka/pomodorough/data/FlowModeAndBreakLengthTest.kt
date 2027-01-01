package me.egigoka.pomodorough.data

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import java.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.domain.TimerPresentation
import me.egigoka.pomodorough.timer.ExpiredTimerCompleting
import me.egigoka.pomodorough.timer.TimerAlarmDeliveryPolicy
import me.egigoka.pomodorough.timer.TimerAlarmDeliveryResult
import me.egigoka.pomodorough.timer.TimerCompletionNotifying
import me.egigoka.pomodorough.timer.TimerSurfaceTiming
import me.egigoka.pomodorough.ui.PomodoroughTheme
import me.egigoka.pomodorough.ui.TimerDialTag
import me.egigoka.pomodorough.ui.TimerHero
import me.egigoka.pomodorough.ui.TimerHeroActions
import me.egigoka.pomodorough.ui.TimerHeroState
import me.egigoka.pomodorough.ui.displayedProgress
import me.egigoka.pomodorough.ui.displayedSeconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "en-w360dp-h900dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FlowModeAndBreakLengthTest {
    @get:Rule
    val rule = createComposeRule()

    private val core by lazy {
        SharedCore.load(
            requireNotNull(javaClass.classLoader?.getResourceAsStream("pomodorough_core.wasm")),
        )
    }

    @Test
    fun timerCommandSerializerWritesOpenEndedOnlyWhenTrue() {
        val json = Json { explicitNulls = false }
        val openStart = sampleStartCommand(openEnded = true)
        val encodedOpen = json.parseToJsonElement(json.encodeToString(openStart)).jsonObject
        assertEquals("true", encodedOpen["openEnded"].toString())
        assertEquals(true, json.decodeFromString<TimerCommand>(json.encodeToString(openStart)).openEnded)

        val normalStart = sampleStartCommand(openEnded = null)
        val encodedNormal = json.parseToJsonElement(json.encodeToString(normalStart)).jsonObject
        assertFalse("openEnded" in encodedNormal)

        val falseJson = json.encodeToString(openStart).replace("\"openEnded\":true", "\"openEnded\":false")
        assertThrows(IllegalArgumentException::class.java) {
            json.decodeFromString<TimerCommand>(falseJson)
        }
    }

    @Test
    fun elapsedAtAllowsOvertimeOnlyForOpenEndedFocusUpToFourHours() {
        val start = Instant.parse("2026-12-23T09:00:00Z")
        val openTimer = CanonicalTimer(
            id = "timer-open-1",
            phase = TimerPhase.Focus,
            status = TimerStatus.Running,
            plannedDurationMs = 1_500_000L,
            elapsedAtAnchorMs = 0L,
            anchorAt = start.toString(),
            openEnded = true,
        )
        assertEquals(1_940_000L, TimerPresentation.elapsedAt(openTimer, start.plusMillis(1_940_000L).toEpochMilli()))
        assertEquals(
            DurationLimits.OpenEndedMaxMs,
            TimerPresentation.elapsedAt(openTimer, start.plusMillis(20_000_000L).toEpochMilli()),
        )
        val regularTimer = openTimer.copy(openEnded = null)
        assertEquals(1_500_000L, TimerPresentation.elapsedAt(regularTimer, start.plusMillis(1_940_000L).toEpochMilli()))
    }

    @Test
    fun surfaceTimingStaysFlowingPastPlanUntilFourHourLimit() {
        val start = Instant.parse("2026-12-23T09:00:00Z")
        val openTimer = CanonicalTimer(
            id = "timer-open-2",
            phase = TimerPhase.Focus,
            status = TimerStatus.Running,
            plannedDurationMs = 1_500_000L,
            elapsedAtAnchorMs = 0L,
            anchorAt = start.toString(),
            openEnded = true,
        )
        val atOvertime = TimerSurfaceTiming.from(openTimer, start.plusMillis(1_940_000L).toEpochMilli())
        assertTrue(atOvertime is TimerSurfaceTiming.Flowing)
        assertEquals("+07:20", TimerSurfaceTiming.formatOvertimeClock((atOvertime as TimerSurfaceTiming.Flowing).overtimeMs))

        val atLimit = TimerSurfaceTiming.from(openTimer, start.plusMillis(DurationLimits.OpenEndedMaxMs).toEpochMilli())
        assertTrue(atLimit is TimerSurfaceTiming.PlannedEndPassed)
    }

    @Test
    fun breakLengthDispatcherScalesAfterFlowFocus() {
        val dispatcher = CoreBreakLengthDispatcher(core::dispatch)
        val durations = DurationsMs(focus = 1_500_000L, shortBreak = 300_000L, longBreak = 900_000L)
        val history = listOf(
            HistoryItem(
                id = "01a0219e-0800-7101-8000-000000000001",
                timerId = "01a0219e-0800-7101-8000-000000000001",
                commandId = "01a0219e-0800-7101-8000-000000000002",
                phase = TimerPhase.Focus,
                status = TimerStatus.Completed,
                plannedDurationMs = 1_500_000L,
                elapsedMs = 3_000_000L,
                startedAt = "2026-12-23T09:00:00Z",
                endedAt = "2026-12-23T09:50:00Z",
                completedAt = "2026-12-23T09:50:00Z",
                openEnded = true,
            ),
        )
        assertEquals(600_000L, dispatcher.durationMs(TimerPhase.ShortBreak, durations, history))
        assertEquals(300_000L, dispatcher.durationMs(TimerPhase.ShortBreak, durations, emptyList()))
    }

    @Test
    fun alarmPolicyDeliversOneSoftAlertAtZeroWithoutFinishing() = runTest {
        var softAlerts = 0
        val policy = TimerAlarmDeliveryPolicy(
            completion = ExpiredTimerCompleting { false },
            notification = TimerCompletionNotifying { true },
            flowPlannedEnd = TimerCompletionNotifying {
                softAlerts++
                true
            },
        )
        assertEquals(TimerAlarmDeliveryResult.FlowPlannedEndReached, policy.deliver())
        assertEquals(1, softAlerts)
    }

    @Test
    fun flowOvertimeSecondLapProgressNeverExceedsOne() {
        assertEquals(440L, displayedSeconds(elapsedMs = 1_940_000L, durationMs = 1_500_000L, flowing = true))
        val progress = displayedProgress(elapsedMs = 1_940_000L, durationMs = 1_500_000L, flowing = true)
        assertTrue(progress in 0.29f..0.30f)
        val thirdLap = displayedProgress(elapsedMs = 4_940_000L, durationMs = 1_500_000L, flowing = true)
        assertTrue(thirdLap in 0f..1f)
    }

    @Test
    fun heroPastZeroInFlowShowsFlowLabelPlusTimeAndFinishPrimaryButton() {
        var finished = false
        val timer = CanonicalTimer(
            id = "timer-flow-ui",
            phase = TimerPhase.Focus,
            status = TimerStatus.Paused,
            plannedDurationMs = 1_500_000L,
            elapsedAtAnchorMs = 1_940_000L,
            anchorAt = "2026-12-23T09:32:20Z",
            openEnded = true,
        )
        rule.setContent {
            PomodoroughTheme {
                Box(Modifier.verticalScroll(rememberScrollState())) {
                    TimerHero(
                        state = TimerHeroState(
                            timer = timer,
                            activeCompletionAlertTimerId = null,
                            settings = TimerSettings(),
                            longBreakProgress = 1,
                            ready = true,
                            tasks = emptyList(),
                            selectedTaskId = null,
                            mutationsEnabled = true,
                        ),
                        actions = TimerHeroActions(
                            onToggleTimer = {},
                            onFinishTimer = { finished = true },
                            onCancelTimer = {},
                            onStopSound = {},
                            onSelectTask = {},
                        ),
                    )
                }
            }
        }
        rule.onNodeWithTag(TimerDialTag)
            .assertIsDisplayed()
            .assertContentDescriptionContains("Flow", substring = true)
            .assertContentDescriptionContains("7 minutes 20 seconds past plan", substring = true)
        rule.onNodeWithText("Finish").performScrollTo().assertIsDisplayed().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Resume").performScrollTo().assertIsDisplayed()
        assertTrue(finished)
    }

    private fun sampleStartCommand(openEnded: Boolean?) = TimerCommand(
        id = "cmd-open-1",
        deviceSequence = 1,
        timerId = "timer-open-1",
        type = CommandType.Start,
        phase = TimerPhase.Focus,
        plannedDurationMs = 1_500_000L,
        occurredAt = "2026-12-23T09:00:00Z",
        hlcWallMs = 1_766_480_400_000L,
        hlcCounter = 0,
        observedElapsedMs = 0,
        openEnded = openEnded,
    )
}
