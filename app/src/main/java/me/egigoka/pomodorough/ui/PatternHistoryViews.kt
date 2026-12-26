package me.egigoka.pomodorough.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.egigoka.pomodorough.BuildConfig
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.DurationLimits
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus

@Composable
internal fun PatternSection(
    settings: TimerSettings,
    timer: CanonicalTimer?,
    mutationsEnabled: Boolean,
    onSelectPhase: (String) -> Unit,
    onChangeDuration: (String, Int) -> Unit,
    onSetAutoStart: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    versionName: String = BuildConfig.VERSION_NAME,
) {
    Column(modifier) {
        PatternPhaseList(settings, timer, mutationsEnabled, onSelectPhase, onChangeDuration)
        Spacer(Modifier.height(12.dp))
        PatternWideSettings(settings.autoStartBreaks, mutationsEnabled, onSetAutoStart, versionName = versionName)
    }
}

@Composable
internal fun PatternPhaseList(
    settings: TimerSettings,
    timer: CanonicalTimer?,
    mutationsEnabled: Boolean,
    onSelectPhase: (String) -> Unit,
    onChangeDuration: (String, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = timer?.status == TimerStatus.Running || timer?.status == TimerStatus.Paused
    Column(modifier) {
        PatternHeader()
        Spacer(Modifier.height(16.dp))
        PhaseCards(settings, mutationsEnabled && !active, onSelectPhase, onChangeDuration)
        Column(Modifier.animateResize()) {
            DurationPresets(settings.effectiveDurationsMs(), mutationsEnabled && !active)
        }
    }
}

@Composable
internal fun PatternWideSettings(
    autoStartBreaks: Boolean,
    mutationsEnabled: Boolean,
    onSetAutoStart: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    versionName: String = BuildConfig.VERSION_NAME,
) {
    Column(modifier) {
        AutoStartBreaksCard(autoStartBreaks, mutationsEnabled, onSetAutoStart)
        Spacer(Modifier.height(12.dp))
        LocalTimerSettings()
        VersionFooter(versionName = versionName)
    }
}

@Composable
private fun PatternHeader() {
    Text(
        stringResource(R.string.service_pattern),
        modifier = Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineMedium,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        stringResource(R.string.choose_a_mode_and_duration),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun PhaseCards(
    settings: TimerSettings,
    enabled: Boolean,
    onSelect: (String) -> Unit,
    onChangeDuration: (String, Int) -> Unit,
) {
    val phases = listOf(TimerPhase.Focus, TimerPhase.ShortBreak, TimerPhase.LongBreak)
    phases.forEachIndexed { index, phase ->
        if (index > 0) Spacer(Modifier.height(10.dp))
        PhaseCard(phase, settings, enabled, onSelect, onChangeDuration)
    }
}

@Composable
private fun AutoStartBreaksCard(checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val name = stringResource(R.string.auto_start_breaks)
    val state = stringResource(if (checked) R.string.switch_on else R.string.switch_off)
    Surface(
        color = panelSurface(),
        contentColor = panelInk(),
        shape = MaterialTheme.shapes.large,
    ) {
        LabelledSwitchLayout(
            spacing = 12.dp,
            modifier = Modifier
                .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
                .semantics(mergeDescendants = true) {
                    contentDescription = name
                    stateDescription = state
                }
                .padding(horizontal = 18.dp, vertical = 16.dp),
            label = { AutoStartBreaksLabel() },
            switch = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
        )
    }
}

@Composable
private fun AutoStartBreaksLabel() {
    Column {
        Text(stringResource(R.string.auto_start_breaks), style = MaterialTheme.typography.titleLarge)
        Text(
            stringResource(R.string.short_after_focus_long_every_fourth_completed_focus),
            color = panelInk(),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
internal fun PhaseCard(
    phase: String,
    settings: TimerSettings,
    enabled: Boolean,
    onSelect: (String) -> Unit,
    onChangeDuration: (String, Int) -> Unit,
) {
    val selected = settings.selectedPhase == phase
    val minutes = settings.minutesFor(phase)
    val palette = phasePalette(phase)
    val selectedTextColor = contentColorForContainer(palette.container)
    val durationDescription = catalogPluralStringResource(R.plurals.minutes_long, minutes, minutes)
    Surface(
        onClick = { onSelect(phase) },
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().semantics {
            this.selected = selected
            stateDescription = durationDescription
        },
        color = selectionColor(if (selected) palette.container else MaterialTheme.colorScheme.surfaceVariant),
        contentColor = selectionColor(if (selected) selectedTextColor else MaterialTheme.colorScheme.onSurfaceVariant),
        shape = phaseCardShape(selected),
        border = if (selected) BorderStroke(2.dp, palette.accent) else null,
    ) {
        PhaseCardContent(
            phase, minutes, enabled, selected, palette,
            selectedTextColor, onChangeDuration,
        )
    }
}

@Composable
private fun phaseCardShape(selected: Boolean) = if (selected) {
    RoundedCornerShape(topStart = 36.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 36.dp)
} else {
    MaterialTheme.shapes.large
}

@Composable
private fun PhaseCardContent(
    phase: String,
    minutes: Int,
    enabled: Boolean,
    selected: Boolean,
    palette: PhasePalette,
    selectedTextColor: Color,
    onChangeDuration: (String, Int) -> Unit,
) {
    if (LocalConfiguration.current.fontScale >= 1.3f) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PhaseCardHeader(phase, selected, palette)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PhaseDurationControls(phase, minutes, enabled, selected, selectedTextColor, onChangeDuration)
            }
        }
    } else {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            PhaseCardHeader(
                phase, selected, palette,
                modifier = Modifier.weight(1f),
            )
            PhaseDurationControls(phase, minutes, enabled, selected, selectedTextColor, onChangeDuration)
        }
    }
}

@Composable
internal fun PhaseCardHeader(
    phase: String,
    selected: Boolean,
    palette: PhasePalette,
    modifier: Modifier = Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(14.dp)
                .background(if (selected) palette.accent else MaterialTheme.colorScheme.outline, CircleShape),
        )
        Spacer(Modifier.width(12.dp))
        Text(phaseLabel(phase), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
internal fun PhaseDurationControls(
    phase: String,
    minutes: Int,
    enabled: Boolean,
    selected: Boolean,
    selectedTextColor: Color,
    onChangeDuration: (String, Int) -> Unit,
) {
    val durationDescription = catalogPluralStringResource(R.plurals.minutes_long, minutes, minutes)
    val canDecrease = enabled && canDecreaseDuration(minutes)
    StepButton("−", stringResource(R.string.decrease_phase_duration, phaseLabel(phase)), canDecrease) {
        onChangeDuration(phase, -1)
    }
    Text(
        "$minutes",
        modifier = Modifier.fadeOnChange(minutes)
            .clearAndSetSemantics {
                contentDescription = durationDescription
            }
            .widthIn(min = 48.dp)
            .padding(horizontal = 8.dp),
        color = if (selected) selectedTextColor else MaterialTheme.colorScheme.onSurfaceVariant,
        fontFamily = Signage,
        fontWeight = FontWeight.Black,
        fontSize = 22.sp,
        textAlign = TextAlign.Center,
    )
    val canIncrease = enabled && canIncreaseDuration(minutes)
    StepButton("+", stringResource(R.string.increase_phase_duration, phaseLabel(phase)), canIncrease) {
        onChangeDuration(phase, 1)
    }
}

internal fun canDecreaseDuration(minutes: Int): Boolean = minutes > DurationLimits.MinMs / DurationLimits.MinuteMs

internal fun canIncreaseDuration(minutes: Int): Boolean = minutes < DurationLimits.MaxMs / DurationLimits.MinuteMs

@Composable
internal fun StepButton(
    text: String,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .semantics { contentDescription = description },
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(text, fontSize = 22.sp, fontWeight = FontWeight.Black)
    }
}
