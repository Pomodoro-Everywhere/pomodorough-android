package me.egigoka.pomodorough.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import me.egigoka.pomodorough.data.AppState

/**
 * DESIGN §6: shows this device's role. "Everything" renders [full]; "A clock"
 * and "A remote" replace it, each with a way back. Choosing or leaving a role
 * only changes this device's view: it never sends a timer command.
 */
@Composable
internal fun DeviceRoleScreen(
    state: AppState,
    heroActions: TimerHeroActions,
    mutationsEnabled: Boolean,
    preferences: TimerPreferences,
    full: @Composable () -> Unit,
) {
    var clockRequested by rememberSaveable { mutableStateOf(false) }
    val offersClock = offersShowAsClock(state)
    // The offer follows the remote timer: once it stops, a clock asked for
    // from the offer returns to the whole app.
    LaunchedEffect(offersClock) { if (!offersClock) clockRequested = false }
    val leave = {
        clockRequested = false
        preferences.chooseDeviceRole(DeviceRole.Full)
    }
    when (shownDeviceRole(preferences.deviceRole, clockRequested && offersClock)) {
        DeviceRole.Dial -> ClockScreen(rememberTimerHeroState(state, mutationsEnabled), heroActions, leave)
        DeviceRole.Remote -> RemoteScreen(rememberTimerHeroState(state, mutationsEnabled), heroActions, leave)
        DeviceRole.Full -> CompositionLocalProvider(
            LocalShowAsClock provides (if (offersClock) ({ clockRequested = true }) else null),
            content = full,
        )
    }
}
