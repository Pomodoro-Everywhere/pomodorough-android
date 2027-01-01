package me.egigoka.pomodorough.ui

import android.content.Context
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import me.egigoka.pomodorough.data.DurationsMs

internal val LocalTimerPreferences = compositionLocalOf<TimerPreferences?> { null }
internal val LocalApplyPreset = compositionLocalOf<((DurationsMs) -> Unit)?> { null }

internal class TimerPreferences(context: Context) {
    private val file = context.getSharedPreferences("timer_preferences", Context.MODE_PRIVATE)

    var rain by mutableStateOf(file.getBoolean("rain", false))
        private set
    var playbackFailed by mutableStateOf(false)
        private set
    var presets by mutableStateOf(
        file.getStringSet("presets", emptySet()).orEmpty().mapNotNull(::parsePreset).toSet(),
    )
        private set

    /** DESIGN §6: what this device shows. Stored here only, never synced or backed up. */
    var deviceRole by mutableStateOf(DeviceRole.fromWire(file.getString("device_role", null)))
        private set

    /** DESIGN §7: keep counting after zero on focus sessions. Off by default, never synced. */
    var flowMode by mutableStateOf(file.getBoolean(FlowModeKey, false))
        private set

    fun chooseFlowMode(enabled: Boolean) {
        if (enabled == flowMode) return
        flowMode = enabled
        file.edit { putBoolean(FlowModeKey, enabled) }
    }

    /** A role change is a local view choice: it never creates a timer command. */
    fun chooseDeviceRole(role: DeviceRole) {
        if (role == deviceRole) return
        deviceRole = role
        file.edit { putString("device_role", role.wire) }
    }

    fun chooseRain(enabled: Boolean) {
        rain = enabled
        playbackFailed = false
        file.edit { putBoolean("rain", enabled) }
    }

    fun rainUnavailable() {
        chooseRain(false)
        playbackFailed = true
    }

    fun togglePreset(durations: DurationsMs) {
        if (!durations.isValid()) return
        presets = if (durations in presets) presets - durations else presets + durations
        file.edit {
            putStringSet("presets", presets.map { "${it.focus},${it.shortBreak},${it.longBreak}" }.toSet())
        }
    }

    companion object {
        private const val PreferencesName = "timer_preferences"
        private const val FlowModeKey = "flow_mode"

        fun isFlowModeEnabled(context: Context): Boolean =
            context.applicationContext
                .getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
                .getBoolean(FlowModeKey, false)
    }
}

internal fun parsePreset(raw: String): DurationsMs? {
    val parts = raw.split(',')
    if (parts.size != 3) return null
    val values = parts.map { it.toLongOrNull() ?: return null }
    return DurationsMs(values[0], values[1], values[2]).takeIf { it.isValid() }
}
