package me.egigoka.pomodorough.ui

import android.app.Application
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** DESIGN §6: the role is local, defaults to everything, and the clock offer follows the starter. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DeviceRoleTest {
    @Test
    fun storedRolesReadBackAndUnknownValuesMeanEverything() {
        assertEquals(DeviceRole.Full, DeviceRole.fromWire(null))
        assertEquals(DeviceRole.Full, DeviceRole.fromWire("watch"))
        DeviceRole.entries.forEach { assertEquals(it, DeviceRole.fromWire(it.wire)) }
        assertEquals(listOf("full", "dial", "remote"), DeviceRole.entries.map { it.wire })
    }

    @Test
    fun theChosenRolePersistsOnThisDeviceOnly() {
        val context = RuntimeEnvironment.getApplication()
        val preferences = TimerPreferences(context)
        assertEquals(DeviceRole.Full, preferences.deviceRole)
        preferences.chooseDeviceRole(DeviceRole.Remote)
        assertEquals(DeviceRole.Remote, TimerPreferences(context).deviceRole)
    }

    @Test
    fun aRequestedClockOnlyOverridesEverything() {
        assertEquals(DeviceRole.Dial, shownDeviceRole(DeviceRole.Full, clockRequested = true))
        assertEquals(DeviceRole.Full, shownDeviceRole(DeviceRole.Full, clockRequested = false))
        assertEquals(DeviceRole.Remote, shownDeviceRole(DeviceRole.Remote, clockRequested = true))
    }

    @Test
    fun theClockIsOfferedOnlyForAnotherDevicesActiveTimer() {
        assertTrue(offersShowAsClock(state(TimerStatus.Running, starter = "other")))
        assertTrue(offersShowAsClock(state(TimerStatus.Paused, starter = "other")))
        assertFalse(offersShowAsClock(state(TimerStatus.Running, starter = "me")))
        assertFalse(offersShowAsClock(state(TimerStatus.Running, starter = null)))
        assertFalse(offersShowAsClock(state(TimerStatus.Running, starter = "other", deviceId = "")))
        assertFalse(offersShowAsClock(state(TimerStatus.Completed, starter = "other")))
        assertFalse(offersShowAsClock(AppState(deviceId = "me")))
    }

    @Test
    fun nextFinishesAnActiveTimerOrSkipsAnIdleOne() {
        val calls = mutableListOf<String>()
        val actions = TimerHeroActions(
            onToggleTimer = {}, onFinishTimer = { calls += "finish" }, onCancelTimer = {},
            onStopSound = {}, onSelectTask = {}, onSelectPhase = { calls += "phase:$it" },
        )
        remoteNext(hero(timer(TimerStatus.Running, null)), actions)!!.invoke()
        remoteNext(hero(null, skip = TimerPhase.ShortBreak), actions)!!.invoke()
        assertNull(remoteNext(hero(null, skip = null), actions))
        assertNull(remoteNext(hero(null, skip = TimerPhase.Focus), actions))
        assertEquals(listOf("finish", "phase:${TimerPhase.ShortBreak}"), calls)
    }

    private fun hero(timer: CanonicalTimer?, skip: String? = null) = TimerHeroState(
        timer = timer, activeCompletionAlertTimerId = null, settings = TimerSettings(selectedPhase = TimerPhase.Focus),
        longBreakProgress = 0, ready = true, tasks = emptyList(), selectedTaskId = null,
        mutationsEnabled = true, skipDestinationPhase = skip,
    )

    private fun state(status: String, starter: String?, deviceId: String = "me") =
        AppState(timer = timer(status, starter), deviceId = deviceId)

    private fun timer(status: String, starter: String?) = CanonicalTimer(
        id = "t", phase = TimerPhase.Focus, status = status, plannedDurationMs = 1_500_000L,
        elapsedAtAnchorMs = 0L, anchorAt = "2026-01-01T00:00:00Z", startedByDeviceId = starter,
    )
}
