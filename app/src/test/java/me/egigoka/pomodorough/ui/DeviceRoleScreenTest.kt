package me.egigoka.pomodorough.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntRect
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** DESIGN §6: the clock and remote replace the app on this device, and no role change sends a command. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w411dp-h914dp-port")
class DeviceRoleScreenTest {
    @get:Rule val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val actions = TimerHeroActions(
        onToggleTimer = { calls += "toggle" },
        onFinishTimer = { calls += "finish" },
        onCancelTimer = { calls += "cancel" },
        onStopSound = { calls += "stopSound" },
        onSelectTask = { calls += "select:$it" },
        onSelectPhase = { calls += "phase:$it" },
    )
    private val preferences = TimerPreferences(RuntimeEnvironment.getApplication())

    @Test
    fun anotherDevicesTimerOffersTheClockInTheTopBar() {
        show(state(starter = "other"))
        compose.onNodeWithText("Show as clock").performClick()
        compose.onNodeWithTag(ClockScreenTag).assertExists()
        compose.onNodeWithText("Write report").assertExists()
        assertEquals(DeviceRole.Full, preferences.deviceRole)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun thisDevicesTimerOffersNoClock() {
        show(state(starter = "me"))
        compose.onNodeWithText("Show as clock").assertDoesNotExist()
        compose.onNodeWithTag(ClockScreenTag).assertDoesNotExist()
    }

    @Test
    fun aTapShowsClockControlsForFiveSeconds() {
        preferences.chooseDeviceRole(DeviceRole.Dial)
        compose.mainClock.autoAdvance = false
        show(state(starter = "me"))
        compose.onNodeWithTag(ClockControlsTag).assertDoesNotExist()
        // The semantics click runs on the test thread; the manual clock then measures the reveal.
        compose.onNodeWithTag(ClockScreenTag).performSemanticsAction(SemanticsActions.OnClick)
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithTag(ClockControlsTag).assertExists()
        compose.onNodeWithText("Pause").performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(ClockControlsVisibleMillis - 1_000)
        compose.onNodeWithTag(ClockControlsTag).assertExists()
        compose.mainClock.advanceTimeBy(1_500)
        compose.onNodeWithTag(ClockControlsTag).assertDoesNotExist()
        assertEquals(listOf("toggle"), calls)
    }

    @Test
    fun everythingLeavesTheClockWithoutACommand() {
        preferences.chooseDeviceRole(DeviceRole.Dial)
        show(state(starter = "me"))
        compose.onNodeWithTag(ClockScreenTag).performClick()
        compose.onNodeWithText("Everything").performClick()
        compose.onNodeWithTag(ClockScreenTag).assertDoesNotExist()
        compose.onNodeWithText("Full app").assertExists()
        assertEquals(DeviceRole.Full, preferences.deviceRole)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun theClockKeepsTheScreenOnOnlyWhileTheTimerRuns() {
        preferences.chooseDeviceRole(DeviceRole.Dial)
        val app = mutableStateOf(state(starter = "me"))
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            DeviceRoleScreen(app.value, actions, mutationsEnabled = true, preferences) { FullApp(app.value) }
        }
        compose.waitForIdle()
        assertTrue(view.keepScreenOn)
        Snapshot.withMutableSnapshot { app.value = state(starter = "me", status = TimerStatus.Paused) }
        compose.waitForIdle()
        assertFalse(view.keepScreenOn)
    }

    @Test
    fun theRemoteDrivesTheTimerAndHasAWayBack() {
        preferences.chooseDeviceRole(DeviceRole.Remote)
        show(state(starter = "me"))
        compose.onNodeWithTag(RemoteScreenTag).assertExists()
        compose.onNodeWithText("Pause").performClick()
        compose.onNodeWithText("Next").performClick()
        compose.onNodeWithText("Stop").performClick()
        compose.onNodeWithText("Everything").performClick()
        compose.onNodeWithText("Full app").assertExists()
        assertEquals(listOf("toggle", "finish", "cancel"), calls)
        assertEquals(DeviceRole.Full, preferences.deviceRole)
    }

    @Test
    fun settingsChooseTheRoleAsOneRadioGroup() {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                androidx.compose.runtime.CompositionLocalProvider(LocalTimerPreferences provides preferences) {
                    androidx.compose.foundation.layout.Column { LocalTimerSettings() }
                }
            }
        }
        compose.onNodeWithText("This device is").assertExists()
        compose.onNodeWithText("Everything").assertIsSelected()
        compose.onNodeWithText("A remote").performClick().assertIsSelected()
        compose.onNodeWithText("Everything").assertIsNotSelected()
        assertEquals(DeviceRole.Remote, TimerPreferences(RuntimeEnvironment.getApplication()).deviceRole)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun remotePrimaryButtonUsesTicketYellowInLightTheme() =
        assertRolePrimaryColors(DeviceRole.Remote, darkTheme = false, reveal = false)

    @Test
    fun remotePrimaryButtonUsesTicketYellowInDarkTheme() =
        assertRolePrimaryColors(DeviceRole.Remote, darkTheme = true, reveal = false)

    @Test
    fun clockPrimaryButtonUsesTicketYellowInLightTheme() =
        assertRolePrimaryColors(DeviceRole.Dial, darkTheme = false, reveal = true)

    @Test
    fun clockPrimaryButtonUsesTicketYellowInDarkTheme() =
        assertRolePrimaryColors(DeviceRole.Dial, darkTheme = true, reveal = true)

    private fun assertRolePrimaryColors(role: DeviceRole, darkTheme: Boolean, reveal: Boolean) {
        preferences.chooseDeviceRole(role)
        val appState = state(starter = "me")
        compose.setContent {
            PomodoroughTheme(darkTheme = darkTheme) {
                DeviceRoleScreen(appState, actions, mutationsEnabled = true, preferences) { FullApp(appState) }
            }
        }
        if (reveal) compose.onNodeWithTag(ClockScreenTag).performClick()
        compose.waitForIdle()
        val button = compose.onNode(hasText("Pause") and hasClickAction()).fetchSemanticsNode()
        val view = (button.root as ViewRootForTest).view
        val frame = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(frame)) }
        val bounds = button.boundsInRoot
        val box = IntRect(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt())
        assertEquals(DialSpec.brandTicket, dominantColorInBox(frame, box))
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Pause", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(DialSpec.brandPlatformDeep, layouts.single().layoutInput.style.color)
    }

    private fun show(state: AppState) {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                DeviceRoleScreen(state, actions, mutationsEnabled = true, preferences) { FullApp(state) }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun FullApp(state: AppState) {
        androidx.compose.foundation.layout.Column {
            TodayTopBar(LocalDayKey.current(), onOpenSettings = {})
            androidx.compose.material3.Text("Full app")
        }
    }

    private fun state(starter: String, status: String = TimerStatus.Running) = AppState(
        authStatus = AuthStatus.SignedOut,
        ready = true,
        deviceId = "me",
        tasks = listOf(FocusTask("write", "Write report")),
        selectedTaskId = "write",
        timer = CanonicalTimer(
            id = "t", phase = TimerPhase.Focus, status = status, plannedDurationMs = 1_500_000L,
            elapsedAtAnchorMs = 0L, anchorAt = "2026-01-01T00:00:00Z", taskId = "write",
            startedByDeviceId = starter,
        ),
    )
}
