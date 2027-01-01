package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.Json
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.CoreLandscapeDispatcher
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.LandscapeCoordMax
import me.egigoka.pomodorough.data.LandscapePeak
import me.egigoka.pomodorough.data.LandscapeRange
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.buildLandscapeSpans
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w390dp-h844dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MountainsLandscapeTest {
    @get:Rule val compose = createComposeRule()

    private val sharedCore by lazy {
        SharedCore.load(
            requireNotNull(javaClass.classLoader?.getResourceAsStream("pomodorough_core.wasm")) {
                "pomodorough_core.wasm must be available to JVM tests"
            },
        )
    }

    private val core by lazy {
        CoreLandscapeDispatcher { op, payload -> sharedCore.dispatch(op, payload) }
    }

    @Test
    fun dstSpansPreserve23HourSpringAnd25HourFallDays() {
        val ny = ZoneId.of("America/New_York")
        val spring = buildLandscapeSpans(LandscapeRange.Day, LocalDate.of(2026, 3, 8), ny)
        assertEquals(1, spring.size)
        assertEquals(23L, Duration.between(Instant.parse(spring[0].start), Instant.parse(spring[0].end)).toHours())

        val fall = buildLandscapeSpans(LandscapeRange.Day, LocalDate.of(2026, 11, 1), ny)
        assertEquals(1, fall.size)
        assertEquals(25L, Duration.between(Instant.parse(fall[0].start), Instant.parse(fall[0].end)).toHours())
    }

    @Test
    fun allFiveRangesStayWithinCoreSpanBoundsAndAreContiguous() {
        val zone = ZoneId.of("America/New_York")
        val anchor = LocalDate.of(2026, 4, 23)
        val expectedCounts = mapOf(
            LandscapeRange.Day to 1,
            LandscapeRange.Week to 7,
            LandscapeRange.Month to 30,
            LandscapeRange.Quarter to 13,
            LandscapeRange.Year to 12,
        )
        for ((range, count) in expectedCounts) {
            val spans = buildLandscapeSpans(range, anchor, zone)
            assertEquals("$range span count", count, spans.size)
            assertTrue(spans.size in 1..62)
            for (i in spans.indices) {
                val dur = Duration.between(Instant.parse(spans[i].start), Instant.parse(spans[i].end))
                assertTrue("$range[$i] >= 22h", dur >= Duration.ofHours(22))
                assertTrue("$range[$i] <= 31d2h", dur <= Duration.ofDays(31).plusHours(2))
                if (i > 0) assertEquals("$range contiguous", spans[i - 1].end, spans[i].start)
            }
        }
    }

    @Test
    fun coreLandscapeProducesDayWeekYearAndFlatRidges() {
        val utc = ZoneId.of("UTC")
        val day = LocalDate.of(2026, 4, 23)
        val history = listOf(
            focusSession("h1", "t1", "2026-04-23T09:00:00Z", "2026-04-23T09:40:00Z", 40 * 60_000L, startEstimated = true),
            focusSession("h2", "t2", "2026-04-23T11:00:00Z", "2026-04-23T11:25:00Z", 25 * 60_000L),
            HistoryItem(
                id = "b1", timerId = "tb1", phase = TimerPhase.ShortBreak, status = TimerStatus.Completed,
                plannedDurationMs = 5 * 60_000L, elapsedMs = 5 * 60_000L,
                startedAt = "2026-04-23T09:40:00Z", endedAt = "2026-04-23T09:45:00Z", completedAt = "2026-04-23T09:45:00Z",
            ),
        )
        val dayResult = core.landscape(buildLandscapeSpans(LandscapeRange.Day, day, utc), history)
        assertNotNull(dayResult)
        assertEquals(2, dayResult!!.peaks.size)
        assertTrue(dayResult.peaks.all { it is LandscapePeak.Session })
        assertTrue(dayResult.near.all { it.x in 0..LandscapeCoordMax && it.y in 0..LandscapeCoordMax })
        assertTrue(dayResult.far.all { it.x in 0..LandscapeCoordMax && it.y in 0..LandscapeCoordMax })

        val weekResult = core.landscape(buildLandscapeSpans(LandscapeRange.Week, day, utc), history)
        assertNotNull(weekResult)
        assertEquals(1, weekResult!!.peaks.size)
        val weekPeak = weekResult.peaks.single() as LandscapePeak.Span
        assertEquals(2, weekPeak.sessions)
        assertEquals(65 * 60_000L, weekPeak.elapsedMs)

        val yearResult = core.landscape(buildLandscapeSpans(LandscapeRange.Year, day, utc), history)
        assertNotNull(yearResult)
        assertEquals(1, yearResult!!.peaks.size)

        val flatResult = core.landscape(buildLandscapeSpans(LandscapeRange.Day, day.minusDays(5), utc), history)
        assertNotNull(flatResult)
        assertTrue(flatResult!!.peaks.isEmpty())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun mountainsScreenSupportsPeakSelectionArrowKeysDrillDownAndFlatLand() {
        val anchor = LocalDate.of(2026, 4, 23)
        val tasks = listOf(FocusTask("t1", "Taxes"), FocusTask("t2", "Design"))
        val history = listOf(
            focusSession("h1", "t1", "2026-04-23T09:00:00Z", "2026-04-23T09:25:00Z", 25 * 60_000L),
            focusSession("h2", "t2", "2026-04-23T14:00:00Z", "2026-04-23T14:50:00Z", 50 * 60_000L),
        )
        val state = AppState(ready = true, authStatus = AuthStatus.SignedOut, tasks = tasks, knownTasks = tasks, history = history)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                MountainsScreen(
                    state = state,
                    computeLandscape = core::landscape,
                    padding = PaddingValues(),
                    onBack = {},
                    onOpenSettings = {},
                    initialRange = LandscapeRange.Year,
                    initialDate = anchor,
                )
            }
        }
        compose.onNodeWithTag(MountainsRidgeTag).assertExists()
        compose.onNodeWithText("Streak", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Goal", substring = true).assertDoesNotExist()
        compose.onNodeWithTag(MountainsListRowTagPrefix + 0).assertExists().performClick()
        compose.onNodeWithTag(MountainsDetailCardTag).assertExists()

        // Drill down Year -> Month -> Day
        compose.onAllNodesWithText("Open April", substring = true).onFirst().performClick()
        compose.onNodeWithText("April 2026").assertExists()
        compose.onAllNodesWithText("Open Thu, Apr 23", substring = true).onFirst().performClick()
        compose.onNodeWithText("Taxes").assertExists()
        compose.onNodeWithText("Design").assertExists()

        // Keyboard arrow navigation selects peak on the ridge
        compose.onNodeWithTag(MountainsRidgeTag).requestFocus().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithTag(MountainsDetailCardTag).assertExists()
    }

    @Test
    fun flatDayShowsCalmFlatLandMessageWithoutEmptyDayMarks() {
        val state = AppState(ready = true, authStatus = AuthStatus.SignedOut)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                MountainsScreen(
                    state = state,
                    computeLandscape = core::landscape,
                    padding = PaddingValues(),
                    onBack = {},
                    onOpenSettings = {},
                    initialRange = LandscapeRange.Day,
                    initialDate = LocalDate.of(2026, 4, 23),
                )
            }
        }
        compose.onNodeWithText("Flat land. No finished focus sessions here.").assertExists()
        compose.onNodeWithText("Streak", substring = true).assertDoesNotExist()
    }

    private fun focusSession(
        id: String,
        taskId: String,
        start: String,
        end: String,
        elapsedMs: Long,
        startEstimated: Boolean? = null,
    ) = HistoryItem(
        id = id,
        timerId = "tm-$id",
        phase = TimerPhase.Focus,
        status = TimerStatus.Completed,
        plannedDurationMs = elapsedMs,
        elapsedMs = elapsedMs,
        taskId = taskId,
        startedAt = start,
        startEstimated = startEstimated,
        endedAt = end,
        completedAt = end,
    )
}
