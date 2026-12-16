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

    var dusk by mutableStateOf(file.getBoolean("dusk", false))
        private set
    var rain by mutableStateOf(file.getBoolean("rain", false))
        private set
    var playbackFailed by mutableStateOf(false)
        private set
    var presets by mutableStateOf(
        file.getStringSet("presets", emptySet()).orEmpty().mapNotNull(::parsePreset).toSet(),
    )
        private set

    fun chooseDusk(enabled: Boolean) {
        dusk = enabled
        file.edit { putBoolean("dusk", enabled) }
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
}

internal fun parsePreset(raw: String): DurationsMs? {
    val parts = raw.split(',')
    if (parts.size != 3) return null
    val values = parts.map { it.toLongOrNull() ?: return null }
    return DurationsMs(values[0], values[1], values[2]).takeIf { it.isValid() }
}
