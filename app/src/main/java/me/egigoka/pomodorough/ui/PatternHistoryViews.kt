package me.egigoka.pomodorough.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.delay
import me.egigoka.pomodorough.BuildConfig
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.BootstrapStrategy
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.DurationLimits
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.ResolutionRecovery
import me.egigoka.pomodorough.data.TaskDailySummary
import me.egigoka.pomodorough.data.SyncStatus
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.domain.countedElapsedMs
import me.egigoka.pomodorough.domain.elapsedMinutes
import me.egigoka.pomodorough.data.iroh.IrohConnectionStatus
import me.egigoka.pomodorough.data.iroh.ReplicationMode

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

// The header and one card for each phase. A card selects its phase and edits
// its duration. AND-29: with two panes this is the list pane.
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

// The settings that apply to the whole pattern, not to one phase. AND-29:
// with two panes this is the detail pane.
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
    val phases = listOf(
        TimerPhase.Focus to stringResource(R.string.deep_work),
        TimerPhase.ShortBreak to stringResource(R.string.quick_reset),
        TimerPhase.LongBreak to stringResource(R.string.full_recharge),
    )
    phases.forEachIndexed { index, (phase, supportingText) ->
        if (index > 0) Spacer(Modifier.height(10.dp))
        PhaseCard(phase, supportingText, settings, enabled, onSelect, onChangeDuration)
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
    supportingText: String,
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
            phase, supportingText, minutes, enabled, selected, palette,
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
    supportingText: String,
    minutes: Int,
    enabled: Boolean,
    selected: Boolean,
    palette: PhasePalette,
    selectedTextColor: Color,
    onChangeDuration: (String, Int) -> Unit,
) {
    if (LocalConfiguration.current.fontScale >= 1.3f) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PhaseCardHeader(phase, supportingText, selected, palette, selectedTextColor)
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
                phase, supportingText, selected, palette, selectedTextColor,
                modifier = Modifier.weight(1f),
            )
            PhaseDurationControls(phase, minutes, enabled, selected, selectedTextColor, onChangeDuration)
        }
    }
}

@Composable
internal fun PhaseCardHeader(
    phase: String,
    supportingText: String,
    selected: Boolean,
    palette: PhasePalette,
    selectedTextColor: Color,
    modifier: Modifier = Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(14.dp)
                .background(if (selected) palette.accent else MaterialTheme.colorScheme.outline, CircleShape),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(phaseLabel(phase), style = MaterialTheme.typography.titleLarge)
            Text(
                supportingText,
                color = if (selected) selectedTextColor.copy(alpha = SecondaryTextAlpha)
                else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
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
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Black,
        fontSize = 22.sp,
        textAlign = TextAlign.Center,
    )
    val canIncrease = enabled && canIncreaseDuration(minutes)
    StepButton("+", stringResource(R.string.increase_phase_duration, phaseLabel(phase)), canIncrease) {
        onChangeDuration(phase, 1)
    }
}

// UX round 2, B5 (AND-22): a step past a bound changes nothing, so the
// control that would take it is disabled. The bounds are the ones Core enforces.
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

@Composable
internal fun CompletedFocusBreakdown(
    history: List<HistoryItem>,
    tasks: List<FocusTask>,
    modifier: Modifier = Modifier,
) {
    val totals = completedFocusTotals(history, tasks)
    val summaryDescription = completedFocusDescription(totals)
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = MaterialTheme.shapes.large,
    ) {
        CompletedFocusContent(totals, summaryDescription)
    }
}

private data class CompletedFocusTotal(val title: String, val count: Int, val duration: Long)

@Composable
private fun completedFocusTotals(history: List<HistoryItem>, tasks: List<FocusTask>): List<CompletedFocusTotal> {
    val unassignedLabel = stringResource(R.string.unassigned)
    val deletedTaskLabel = stringResource(R.string.deleted_task)
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    return remember(history, tasks, unassignedLabel, deletedTaskLabel, locale) {
        val taskNames = tasks.associate { it.id to it.title }
        val completed = history.filter { it.phase == TimerPhase.Focus && it.status == TimerStatus.Completed }
        completed.groupBy { it.taskId }.map { (taskId, items) ->
            val title = when {
                taskId == null -> unassignedLabel
                taskNames[taskId] != null -> taskNames.getValue(taskId)
                else -> deletedTaskLabel
            }
            CompletedFocusTotal(title, items.size, items.sumOf { it.countedElapsedMs() })
        }.sortedBy { it.title.lowercase(locale) }
    }
}

@Composable
private fun completedFocusDescription(totals: List<CompletedFocusTotal>): String {
    if (totals.isEmpty()) {
        return stringResource(R.string.completed_focus_summary_no_completed_focus_sessions)
    }
    val parts = totals.map { total ->
        catalogPluralStringResource(
            R.plurals.summary_sessions,
            total.count,
            total.title,
            total.count,
            formatTaskDuration(total.duration),
        )
    }
    return stringResource(R.string.completed_focus_summary) + parts.joinToString(". ")
}

@Composable
private fun CompletedFocusContent(totals: List<CompletedFocusTotal>, summaryDescription: String) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            stringResource(R.string.completed_focus),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
        // Keep the heading outside the cleared summary node so TalkBack heading
        // navigation lands on "Completed focus" before reading the summary body.
        Column(
            modifier = Modifier.clearAndSetSemantics { contentDescription = summaryDescription },
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (totals.isEmpty()) {
                Text(stringResource(R.string.no_completed_focus_sessions_yet))
            } else totals.forEach { total ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(total.title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(catalogStringResource(R.string.count_and_duration, total.count, formatTaskDuration(total.duration)))
                }
            }
        }
    }
}

// AND-09: the run log names the workspace it shows. A room keeps its own history, and
// without an account the history stays on this device.
@StringRes
internal fun runLogLabel(state: AppState): Int = when {
    state.network.mode == ReplicationMode.IROH -> R.string.run_log_this_room
    state.authStatus == AuthStatus.SignedIn -> R.string.run_log_this_account
    else -> R.string.run_log_this_device
}

@Composable
internal fun HistoryTitle(count: Int, @StringRes runLogLabel: Int, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
    ) {
        // The title column yields width so the count badge stays on screen at
        // large font scales instead of being pushed past the trailing edge.
        Column(modifier = Modifier.weight(1f, fill = false)) {
            SectionLabel(stringResource(runLogLabel))
            Text(
                stringResource(R.string.recent_arrivals),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineMedium,
            )
        }
        Surface(
            color = Violet,
            contentColor = darkModeTextColor(Cloud),
            shape = CircleShape,
        ) {
            // AND-09: the padded digits read as "zero three"; the badge speaks the arrival count.
            val countDescription = catalogPluralStringResource(R.plurals.arrivals_count, count, count)
            Text(
                count.toString().padStart(2, '0'),
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                    .clearAndSetSemantics { contentDescription = countDescription },
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Black,
            )
        }
    }
}

@Composable
internal fun HistoryRow(
    item: HistoryItem,
    taskTitle: String?,
    showPending: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = phasePalette(item.phase)
    val formattedDate = formatHistoryDate(item)
    val description = historyDescription(item, taskTitle, showPending, formattedDate)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clearAndSetSemantics {
                contentDescription = description
            },
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shape = MaterialTheme.shapes.large,
    ) {
        HistoryRowContent(item, taskTitle, showPending, palette, formattedDate)
    }
}

@Composable
private fun HistoryRowContent(
    item: HistoryItem,
    taskTitle: String?,
    showPending: Boolean,
    palette: PhasePalette,
    formattedDate: String,
) {
    HistoryRowLayout(
        stamp = { HistoryPhaseStamp(item.phase, palette) },
        details = { HistoryDetails(item, taskTitle, showPending, formattedDate) },
        duration = { HistoryDuration(item) },
        stampGap = 13.dp,
        modifier = Modifier.padding(14.dp),
    )
}

@Composable
private fun HistoryPhaseStamp(phase: String, palette: PhasePalette) {
    Surface(
        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
        color = palette.container,
        contentColor = contentColorForContainer(palette.container),
        shape = RoundedCornerShape(16.dp),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(phaseStamp(phase), fontWeight = FontWeight.Black)
        }
    }
}

@Composable
private fun HistoryDetails(
    item: HistoryItem,
    taskTitle: String?,
    showPending: Boolean,
    formattedDate: String,
) {
    val taskContext = when {
        taskTitle != null -> taskTitle
        item.taskId != null -> stringResource(R.string.deleted_task)
        else -> stringResource(R.string.unassigned)
    }
    Column {
        Text(
            phaseLabel(item.phase) + if (item.pending && showPending) stringResource(R.string.queued) else "",
            style = MaterialTheme.typography.titleLarge,
        )
        Text(historyStatusLabel(item), style = MaterialTheme.typography.labelLarge)
        Text(
            formattedDate,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            taskContext,
            color = darkModeTextColor(MaterialTheme.colorScheme.primary),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
private fun HistoryDuration(item: HistoryItem) {
    val elapsedMinutes = item.elapsedMinutes()
    val minutes = elapsedMinutes ?: (item.plannedDurationMs / 60_000).coerceAtLeast(1)
    val duration = catalogPluralStringResource(R.plurals.minutes_short, minutes.toInt(), minutes)
    val planned = elapsedMinutes == null && showsPlannedDuration(item.status)
    Text(
        if (planned) stringResource(R.string.history_planned_duration, duration) else duration,
        color = darkModeTextColor(MaterialTheme.colorScheme.primary),
        style = MaterialTheme.typography.labelLarge,
    )
}
