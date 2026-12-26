package me.egigoka.pomodorough.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.compositionLocalOf
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.TimerStatus

/** DESIGN §6: "This device is". [wire] is the stored value and matches the other clients. */
internal enum class DeviceRole(val wire: String, @StringRes val label: Int) {
    Full("full", R.string.device_role_full),
    Dial("dial", R.string.device_role_dial),
    Remote("remote", R.string.device_role_remote),
    ;

    companion object {
        /** An unknown or missing value shows the whole app. */
        fun fromWire(value: String?): DeviceRole = entries.firstOrNull { it.wire == value } ?: Full
    }
}

/** What the screen shows: the stored role, or the clock the user asked for from the top bar. */
internal fun shownDeviceRole(role: DeviceRole, clockRequested: Boolean): DeviceRole =
    if (role == DeviceRole.Full && clockRequested) DeviceRole.Dial else role

/**
 * DESIGN §6: phone and tablet offer "Show as clock" while a timer that
 * another device started runs. The core records the starting device on the
 * timer; an unknown starter or an unknown local device makes no offer.
 */
internal fun offersShowAsClock(state: AppState): Boolean {
    val timer = state.timer ?: return false
    if (timer.status != TimerStatus.Running && timer.status != TimerStatus.Paused) return false
    val starter = timer.startedByDeviceId?.takeIf { it.isNotBlank() } ?: return false
    return state.deviceId.isNotBlank() && starter != state.deviceId
}

/** Set while the top bar offers "Show as clock"; null hides the button. */
internal val LocalShowAsClock = compositionLocalOf<(() -> Unit)?> { null }
