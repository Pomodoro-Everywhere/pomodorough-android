package me.egigoka.pomodorough.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.DurationLimits
import me.egigoka.pomodorough.data.DurationsMs

@Composable
internal fun LocalTimerSettings() {
    val preferences = LocalTimerPreferences.current ?: return
    Text(
        stringResource(R.string.on_this_device), Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleLarge,
    )
    Text(stringResource(R.string.local_preferences_hint), style = MaterialTheme.typography.bodyMedium)
    val rainLabel = stringResource(R.string.rain_sound)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(rainLabel, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.rain_hint), style = MaterialTheme.typography.bodyMedium)
        }
        Switch(
            checked = preferences.rain, onCheckedChange = preferences::chooseRain,
            modifier = Modifier.semantics { contentDescription = rainLabel },
        )
    }
    if (preferences.playbackFailed) Text(stringResource(R.string.rain_failed), color = MaterialTheme.colorScheme.error)
    FlowModeToggle(preferences)
    DeviceRoleChoice(preferences)
}

@Composable
private fun FlowModeToggle(preferences: TimerPreferences) {
    val label = stringResource(R.string.flow_mode_title)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.flow_mode_hint), style = MaterialTheme.typography.bodyMedium)
        }
        Switch(
            checked = preferences.flowMode,
            onCheckedChange = preferences::chooseFlowMode,
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}

/** DESIGN §6: "This device is", stored on this device only. */
@Composable
private fun DeviceRoleChoice(preferences: TimerPreferences) {
    Text(stringResource(R.string.device_role_title), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.device_role_hint), style = MaterialTheme.typography.bodyMedium)
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        DeviceRole.entries.forEach { role ->
            val selected = preferences.deviceRole == role
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(selected, role = Role.RadioButton) { preferences.chooseDeviceRole(role) },
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = selected, onClick = null)
                Text(stringResource(role.label), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
internal fun DurationPresets(current: DurationsMs, enabled: Boolean) {
    val preferences = LocalTimerPreferences.current ?: return
    val apply = LocalApplyPreset.current ?: return
    Text(stringResource(R.string.duration_presets), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.preset_hint), style = MaterialTheme.typography.bodyMedium)
    if (current !in preferences.presets) {
        TextButton(onClick = { preferences.togglePreset(current) }, enabled = current.isValid()) {
            Text(stringResource(R.string.save_durations))
        }
    }
    preferences.presets.sortedWith(compareBy({ it.focus }, { it.shortBreak }, { it.longBreak })).forEach { preset ->
        val minute = DurationLimits.MinuteMs
        val label = catalogStringResource(
            R.string.preset_label, preset.focus / minute, preset.shortBreak / minute, preset.longBreak / minute,
        )
        val remove = catalogStringResource(R.string.remove_preset, label)
        FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(enabled = enabled && current != preset, onClick = { apply(preset) }) {
                Text(if (preset == current) catalogStringResource(R.string.current_preset, label) else label)
            }
            TextButton(
                onClick = { preferences.togglePreset(preset) },
                modifier = Modifier.semantics { contentDescription = remove },
            ) { Text(stringResource(R.string.remove_saved)) }
        }
    }
}
