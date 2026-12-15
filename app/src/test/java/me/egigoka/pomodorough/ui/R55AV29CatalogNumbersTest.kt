package me.egigoka.pomodorough.ui

import android.app.Application
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import java.util.TimeZone
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.SyncStatus
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.locale.CatalogClock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R55-AV29: the app has no Arabic catalog, so an ar-EG system shows English text. Durations,
 * History times, the Timer chip and the dial readout must then use Latin digits and English
 * day-period markers, not Arabic-Indic digits inside English words. The 12- or 24-hour choice
 * still follows the system.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "ar-rEG-w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R55AV29CatalogNumbersTest {
    @get:Rule val compose = createComposeRule()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val previousZone = TimeZone.getDefault()

    @Before
    fun fixZone() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After
    fun restoreZone() {
        TimeZone.setDefault(previousZone)
    }

    @Test
    fun durationsAndCountsUseLatinDigits() {
        val texts = composedTexts {
            listOf(
                formatTaskDuration(25 * 60_000L),
                formatTaskDuration(90 * 60_000L),
                formatTaskDuration(120 * 60_000L),
                spokenRemainingTime(minutes = 1, seconds = 5),
                timerTimeText(minutes = 15, seconds = 0, paused = false, color = Color.Black).text,
            )
        }
        assertEquals(listOf("25 min", "1 hr 30 min", "2 hr", "1 minute 5 seconds", "15:00"), texts)
    }

    @Test
    fun queuedCountsUseLatinDigits() {
        val signedIn = AppState(ready = true, authStatus = AuthStatus.SignedIn, pendingCount = 3)
        val texts = composedTexts {
            listOf(
                syncLabel(signedIn.copy(syncStatus = SyncStatus.Offline)),
                syncLabel(signedIn.copy(syncStatus = SyncStatus.Queued)),
                syncLabel(signedIn.copy(syncStatus = SyncStatus.Retrying)),
            )
        }
        assertEquals(listOf("Offline · 3 queued", "3 changes waiting", "Retrying · 3 queued"), texts)
    }

    @Test
    fun historyTimeUsesTheEnglishTwelveHourClock() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")
        val text = composedText { formatHistoryDate(completedAtTwentyTwoTwentySix()) }
        assertEnglish(text)
        assertTrue(text, text.startsWith("Jan 1, 2026") && text.endsWith("10:26\u202FPM"))
    }

    // The History format before R55-AV29 (java.time) kept U+202F before the marker, so a narrow
    // row cannot break between the time and "PM". Android's getBestDateTimePattern drops it for en-US.
    @Test
    @Config(qualifiers = "en-rUS-w360dp-h640dp")
    fun historyTimeKeepsTheNarrowSpaceBeforeTheMarker() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")
        val text = composedText { formatHistoryDate(completedAtTwentyTwoTwentySix()) }
        assertEquals("Jan 1, 2026, 10:26\u202FPM", text)
    }

    // Only a skeleton carries the system 12- or 24-hour choice, so en-IN History reads
    // "1 Jan 2026" (skeleton yMMMd), not the MEDIUM style "01-Jan-2026" it had before.
    @Test
    @Config(qualifiers = "en-rIN-w360dp-h640dp")
    fun indianEnglishHistoryDateUsesTheSkeletonForm() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        val text = composedText { formatHistoryDate(completedAtTwentyTwoTwentySix()) }
        assertTrue(text, text.startsWith("1 Jan 2026") && text.endsWith("22:26"))
    }

    // The widget clock used the framework pattern before R55-AV29 and keeps it.
    @Test
    @Config(qualifiers = "en-rUS-w360dp-h640dp")
    fun widgetTimeKeepsTheFrameworkPattern() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")
        val epochMs = java.time.Instant.parse("2026-01-01T22:26:00Z").toEpochMilli()
        assertEquals("10:26 PM", CatalogClock.time(context, epochMs))
    }

    @Test
    fun historyTimeKeepsTheTwentyFourHourChoice() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        val text = composedText { formatHistoryDate(completedAtTwentyTwoTwentySix()) }
        assertEnglish(text)
        assertTrue(text, text.startsWith("Jan 1, 2026") && text.endsWith("22:26"))
    }

    @Test
    fun historyRowShowsLatinMinutes() {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                HistoryRow(completedAtTwentyTwoTwentySix(), taskTitle = null, showPending = false)
            }
        }
        compose.onNodeWithText("25 min", useUnmergedTree = true).assertExists()
    }

    @Test
    fun timerChipShowsLatinMinutes() {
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
                PomodoroughScreen(
                    state = state, onSignIn = {}, onLogout = {}, onResetLocalAccount = {}, onRefresh = {},
                    onToggleTimer = {}, onFinishTimer = {}, onCancelTimer = {}, onSelectPhase = {},
                    onChangeDuration = { _, _ -> }, onSetAutoStart = {}, onSelectTask = {},
                    onAddTask = { _, _ -> }, onDeleteTask = {}, onResolveHistory = {},
                    onRecoverHistoryResolution = {}, onConfirmAccountSwitch = {}, onCancelAccountSwitch = {},
                    onDismissConflict = {}, onDismissNotice = {}, onSetReplicationMode = {},
                    onCreateIrohRoom = {}, onJoinIrohRoom = {}, onLeaveIrohRoom = {},
                    onRefreshIrohInvite = {}, onSyncIrohNow = {}, onShareIrohInvite = {},
                    onRetryStartup = {},
                )
            }
        }
        compose.onNodeWithText("25 min", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("25:00", useUnmergedTree = true).assertExists()
    }

    private fun composedTexts(block: @Composable () -> List<String>): List<String> {
        var result = emptyList<String>()
        compose.setContent { result = block() }
        compose.waitForIdle()
        result.forEach(::assertEnglish)
        return result
    }

    private fun composedText(block: @Composable () -> String): String {
        var result = ""
        compose.setContent { result = block() }
        compose.waitForIdle()
        return result
    }

    private fun assertEnglish(text: String) {
        assertFalse(text, text.any { it in '٠'..'٩' || it in '۰'..'۹' })
        assertFalse(text, text.contains('م') || text.contains('ص') || text.contains('،'))
    }

    private fun completedAtTwentyTwoTwentySix() = HistoryItem(
        id = "history-1",
        timerId = "timer-1",
        phase = TimerPhase.Focus,
        status = TimerStatus.Completed,
        plannedDurationMs = 25 * 60_000L,
        completedAt = "2026-01-01T22:26:00Z",
    )
}
