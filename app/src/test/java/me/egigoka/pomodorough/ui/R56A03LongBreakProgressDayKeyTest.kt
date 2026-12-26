package me.egigoka.pomodorough.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w411dp-h914dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R56A03LongBreakProgressDayKeyTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var originalTimeZone: TimeZone

    @Before
    fun saveTimeZone() {
        originalTimeZone = TimeZone.getDefault()
    }

    @After
    fun restoreTimeZone() {
        TimeZone.setDefault(originalTimeZone)
    }

    @Test
    fun midnightRolloverWithUnchangedHistoryInvalidatesLongBreakProgress() {
        val history = completedFocusHistory("2026-06-01T10:00:00Z", "2026-06-01T11:00:00Z")
        var state by mutableStateOf(readyState(history))
        var now = Instant.parse("2026-06-01T23:59:30Z")
        var observed: TimerHeroState? = null

        compose.setContent {
            observed = rememberTimerHeroState(state, mutationsEnabled = true, now = { now }, zoneId = { ZoneOffset.UTC })
        }
        compose.waitForIdle()
        assertEquals(2, observed?.longBreakProgress)

        now = Instant.parse("2026-06-02T00:00:30Z")
        state = state.copy(notice = "timer paused")
        compose.waitForIdle()

        assertSame(history, state.history)
        assertEquals(0, observed?.longBreakProgress)
    }

    @Test
    fun defaultZoneIdChangeOnSameCalendarDateInvalidatesLongBreakProgress() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val history = completedFocusHistory("2026-06-01T01:00:00Z", "2026-06-01T02:00:00Z")
        val fixedNow = Instant.parse("2026-06-01T12:00:00Z")
        var state by mutableStateOf(readyState(history))
        var observed: TimerHeroState? = null

        compose.setContent {
            observed = rememberTimerHeroState(state, mutationsEnabled = true, now = { fixedNow })
        }
        compose.waitForIdle()
        assertEquals(2, observed?.longBreakProgress)

        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
        state = state.copy(notice = "zone shifted")
        compose.waitForIdle()
        assertEquals(0, observed?.longBreakProgress)

        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        state = state.copy(notice = "zone restored")
        compose.waitForIdle()
        assertEquals(2, observed?.longBreakProgress)
    }

    @Test
    fun dateChangedBroadcastRefreshesIdleLongBreakProgressWithoutStateChange() {
        val history = completedFocusHistory("2026-06-01T10:00:00Z", "2026-06-01T11:00:00Z")
        val state = readyState(history)
        var now = Instant.parse("2026-06-01T23:59:30Z")
        lateinit var context: Context

        compose.setContent {
            context = LocalContext.current
            PomodoroughTheme(darkTheme = false) {
                val hero = rememberTimerHeroState(state, true, now = { now }, zoneId = { ZoneOffset.UTC })
                LongBreakProgress(hero.longBreakProgress, Ink)
            }
        }
        compose.onNodeWithContentDescription("Pomodoro progress: 2 of 4 today").assertIsDisplayed()

        now = Instant.parse("2026-06-02T00:00:30Z")
        sendBroadcast(context, Intent.ACTION_DATE_CHANGED)

        compose.onNodeWithContentDescription("Pomodoro progress: 0 of 4 today").assertIsDisplayed()
    }

    @Test
    fun timeChangedBroadcastRefreshesIdleLongBreakProgressWithoutStateChange() {
        val history = completedFocusHistory("2026-06-01T10:00:00Z", "2026-06-01T11:00:00Z")
        val state = readyState(history)
        var now = Instant.parse("2026-06-01T23:59:30Z")
        lateinit var context: Context

        compose.setContent {
            context = LocalContext.current
            PomodoroughTheme(darkTheme = false) {
                val hero = rememberTimerHeroState(state, true, now = { now }, zoneId = { ZoneOffset.UTC })
                LongBreakProgress(hero.longBreakProgress, Ink)
            }
        }
        compose.onNodeWithContentDescription("Pomodoro progress: 2 of 4 today").assertIsDisplayed()

        now = Instant.parse("2026-06-02T00:00:30Z")
        sendBroadcast(context, Intent.ACTION_TIME_CHANGED)

        compose.onNodeWithContentDescription("Pomodoro progress: 0 of 4 today").assertIsDisplayed()
    }

    @Test
    fun lifecycleOnStartAfterMidnightRefreshesIdleLongBreakProgressWithoutBroadcast() {
        val history = completedFocusHistory("2026-06-01T10:00:00Z", "2026-06-01T11:00:00Z")
        val state = readyState(history)
        val lifecycleOwner = TestLifecycleOwner()
        var now = Instant.parse("2026-06-01T23:59:30Z")
        var observed: TimerHeroState? = null

        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                PomodoroughTheme(darkTheme = false) {
                    val hero = rememberTimerHeroState(state, true, now = { now }, zoneId = { ZoneOffset.UTC })
                    observed = hero
                    LongBreakProgress(hero.longBreakProgress, Ink)
                }
            }
        }
        compose.onNodeWithContentDescription("Pomodoro progress: 2 of 4 today").assertIsDisplayed()
        assertEquals(2, observed?.longBreakProgress)

        dispatchLifecycleEvent(lifecycleOwner, Lifecycle.Event.ON_STOP)
        now = Instant.parse("2026-06-02T00:00:30Z")
        compose.waitForIdle()
        assertEquals(2, observed?.longBreakProgress)

        dispatchLifecycleEvent(lifecycleOwner, Lifecycle.Event.ON_START)
        compose.onNodeWithContentDescription("Pomodoro progress: 0 of 4 today").assertIsDisplayed()
        assertEquals(0, observed?.longBreakProgress)
    }

    @Test
    fun lifecycleOnStartAfterZoneChangeRefreshesIdleLongBreakProgressWithoutBroadcast() {
        val history = completedFocusHistory("2026-06-01T01:00:00Z", "2026-06-01T02:00:00Z")
        val state = readyState(history)
        val lifecycleOwner = TestLifecycleOwner()
        val fixedNow = Instant.parse("2026-06-01T12:00:00Z")
        var zone: ZoneId = ZoneOffset.UTC
        var observed: TimerHeroState? = null

        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                PomodoroughTheme(darkTheme = false) {
                    val hero = rememberTimerHeroState(state, true, now = { fixedNow }, zoneId = { zone })
                    observed = hero
                    LongBreakProgress(hero.longBreakProgress, Ink)
                }
            }
        }
        compose.onNodeWithContentDescription("Pomodoro progress: 2 of 4 today").assertIsDisplayed()
        assertEquals(2, observed?.longBreakProgress)

        dispatchLifecycleEvent(lifecycleOwner, Lifecycle.Event.ON_STOP)
        zone = ZoneId.of("America/Los_Angeles")
        compose.waitForIdle()
        assertEquals(2, observed?.longBreakProgress)

        dispatchLifecycleEvent(lifecycleOwner, Lifecycle.Event.ON_START)
        compose.onNodeWithContentDescription("Pomodoro progress: 0 of 4 today").assertIsDisplayed()
        assertEquals(0, observed?.longBreakProgress)
    }

    @Test
    fun timezoneChangedBroadcastRefreshesIdlePortraitTimerScreenWithoutStateChange() {
        val (firstZone, secondZone, history) = sameDateZoneShiftFixture(Instant.now())
        TimeZone.setDefault(TimeZone.getTimeZone(firstZone))
        val state = readyState(history)
        lateinit var context: Context

        compose.setContent {
            context = LocalContext.current
            PomodoroughTheme(darkTheme = false) {
                TimerHero(rememberTimerHeroState(state, mutationsEnabled = true), noOpTimerContentActions().hero)
            }
        }
        compose.onNodeWithContentDescription("Pomodoro progress: 2 of 4 today").assertIsDisplayed()

        TimeZone.setDefault(TimeZone.getTimeZone(secondZone))
        sendBroadcast(context, Intent.ACTION_TIMEZONE_CHANGED)

        compose.onNodeWithContentDescription("Pomodoro progress: 0 of 4 today").assertIsDisplayed()
    }

    @Test
    fun unchangedHistoryDayAndZoneReuseMemoizedTimerHeroState() {
        val history = completedFocusHistory("2026-06-01T10:00:00Z")
        val state = readyState(history)
        val fixedNow = Instant.parse("2026-06-01T12:00:00Z")
        var recompositionTrigger by mutableIntStateOf(0)
        val observed = mutableListOf<TimerHeroState>()

        compose.setContent {
            recompositionTrigger
            observed += rememberTimerHeroState(state, true, now = { fixedNow }, zoneId = { ZoneOffset.UTC })
        }
        compose.waitForIdle()

        recompositionTrigger++
        compose.waitForIdle()

        assertEquals(2, observed.size)
        assertSame(observed[0], observed[1])
        assertEquals(1, observed[1].longBreakProgress)
    }

    private fun sendBroadcast(context: Context, action: String) {
        compose.runOnUiThread {
            context.sendBroadcast(Intent(action))
            shadowOf(context.mainLooper).idle()
        }
        compose.waitForIdle()
    }

    private fun dispatchLifecycleEvent(owner: TestLifecycleOwner, event: Lifecycle.Event) {
        compose.runOnUiThread { owner.handleLifecycleEvent(event) }
        compose.waitForIdle()
    }

    private class TestLifecycleOwner(
        initialState: Lifecycle.State = Lifecycle.State.STARTED,
    ) : LifecycleOwner {
        private val registry = LifecycleRegistry(this).apply {
            currentState = initialState
        }

        override val lifecycle: Lifecycle get() = registry

        fun handleLifecycleEvent(event: Lifecycle.Event) {
            registry.handleLifecycleEvent(event)
        }
    }

    // Picks two GMT offsets where `now` sits well inside the same local date in both zones,
    // while 01:00/01:30 in the first zone fall on the previous local date in the second zone.
    private fun sameDateZoneShiftFixture(now: Instant): Triple<ZoneId, ZoneId, List<HistoryItem>> {
        val utcHour = now.atZone(ZoneOffset.UTC).hour
        val firstOffset = (12 - utcHour).coerceAtLeast(-8)
        val firstZone = ZoneId.of(gmtId(firstOffset))
        val secondZone = ZoneId.of(gmtId(firstOffset - 3))
        val day = now.atZone(firstZone).toLocalDate()
        val first = day.atTime(1, 0).atZone(firstZone).toInstant().toString()
        val second = day.atTime(1, 30).atZone(firstZone).toInstant().toString()
        return Triple(firstZone, secondZone, completedFocusHistory(first, second))
    }

    private fun gmtId(offsetHours: Int): String =
        if (offsetHours >= 0) "GMT+%02d:00".format(offsetHours) else "GMT-%02d:00".format(-offsetHours)

    private fun readyState(history: List<HistoryItem>) = AppState(
        ready = true,
        authStatus = AuthStatus.SignedOut,
        history = history,
    )

    private fun completedFocusHistory(vararg timestamps: String): List<HistoryItem> =
        timestamps.mapIndexed { index, timestamp ->
            HistoryItem(
                id = "hist-$index",
                timerId = "timer-$index",
                phase = TimerPhase.Focus,
                status = TimerStatus.Completed,
                plannedDurationMs = 1_500_000L,
                completedAt = timestamp,
                endedAt = timestamp,
                elapsedMs = 1_500_000L,
            )
        }

    private fun noOpTimerContentActions() = TimerContentActions(
        header = AppHeaderActions({}, {}, {}),
        hero = TimerHeroActions({}, {}, {}, {}, {}),
        onDismissConflict = {},
        onDismissNotice = {},
    )
}
