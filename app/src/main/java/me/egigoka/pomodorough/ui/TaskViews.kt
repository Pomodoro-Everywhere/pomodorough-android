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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Checkbox
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonColors
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.TextStyle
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
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.BootstrapStrategy
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.ResolutionRecovery
import me.egigoka.pomodorough.data.TaskDailySummary
import me.egigoka.pomodorough.data.SyncStatus
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.iroh.IrohConnectionStatus
import me.egigoka.pomodorough.data.iroh.ReplicationMode

@Composable
internal fun RunningTaskTitle(state: TaskSelectorState, color: androidx.compose.ui.graphics.Color) {
    state.tasks.firstOrNull { it.id == state.selectedTaskId }?.let {
        Text(
            it.title, Modifier.fillMaxWidth().fadeOnChange(it.title), color = color, maxLines = 1,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun TaskSelector(
    state: TaskSelectorState,
    onSelectTask: (String?) -> Unit,
    onAddTask: AddTimerTask? = null,
) {
    if (LocalTimerImmersive.current) {
        RunningTaskTitle(state, androidx.compose.material3.LocalContentColor.current)
        return
    }
    var expanded by remember { mutableStateOf(false) }
    val presentation = taskSelectorPresentation(state)
    Box(Modifier.fillMaxWidth()) {
        TaskSelectorButton(presentation, onClick = { expanded = true })
        TaskSelectionMenu(state, expanded, onSelectTask, onAddTask) { expanded = false }
    }
}

internal data class TaskSelectorState(
    val tasks: List<FocusTask>,
    val selectedTaskId: String?,
    val mutationsEnabled: Boolean,
)

internal data class TaskSelectorPresentation(val title: String, val enabled: Boolean)

/** Single title source: the selected task. Applies to the running focus timer and the next timer. */
internal fun taskSelectorTitle(
    tasks: List<FocusTask>,
    selectedTaskId: String?,
    noTaskLabel: String,
): String = tasks.firstOrNull { it.id == selectedTaskId }?.title ?: noTaskLabel

@Composable
internal fun taskSelectorPresentation(state: TaskSelectorState): TaskSelectorPresentation =
    TaskSelectorPresentation(
        title = taskSelectorTitle(state.tasks, state.selectedTaskId, stringResource(R.string.no_task)),
        enabled = state.mutationsEnabled,
    )

@Composable
private fun TaskSelectorButton(state: TaskSelectorPresentation, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = state.enabled,
        // R52-A05: minimum touch target only. The button grows with
        // enlarged text instead of clipping it inside a fixed height.
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        // The hero surface supplies the legible color for its card (Cloud
        // on the navy focus card, Ink on Lavender breaks); the outlined
        // default primary would vanish on navy.
        colors = outlinedHeroButtonColors(),
        border = BorderStroke(1.dp, LocalContentColor.current.copy(alpha = ControlOutlineAlpha)),
    ) {
        Text(stringResource(R.string.focus_task), style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.width(10.dp))
        Text(
            state.title,
            modifier = Modifier.weight(1f).fadeOnChange(state.title),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
        )
    }
}

@Composable
internal fun TaskSelectionMenu(
    state: TaskSelectorState,
    expanded: Boolean,
    onSelectTask: (String?) -> Unit,
    onAddTask: AddTimerTask? = null,
    onDismiss: () -> Unit,
) {
    var creating by rememberSaveable { mutableStateOf(false) }
    if (creating && onAddTask != null) {
        TimerTaskDialog(state, onAddTask) { creating = false }
    }
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (onAddTask != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.new_task)) },
                enabled = state.mutationsEnabled,
                onClick = { onDismiss(); creating = true },
            )
        }
        TaskSelectionItem(stringResource(R.string.no_task), state.selectedTaskId == null) {
            onDismiss(); onSelectTask(null)
        }
        state.tasks.forEach { task ->
            TaskSelectionItem(task.title, state.selectedTaskId == task.id) {
                onDismiss(); onSelectTask(task.id)
            }
        }
    }
}

// AND-12: the current choice carries a radio indicator and the selected state, so the open menu
// says which task the timer uses.
@Composable
private fun TaskSelectionItem(title: String, selected: Boolean, onClick: () -> Unit) {
    val selectionDescription = stringResource(if (selected) R.string.selected else R.string.not_selected)
    DropdownMenuItem(
        text = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        onClick = onClick,
        modifier = Modifier.semantics {
            this.selected = selected
            stateDescription = selectionDescription
        },
        trailingIcon = if (selected) {
            { RadioButton(selected = true, onClick = null) }
        } else null,
    )
}

@Composable
internal fun TaskBoardHeader(
    summaries: List<TaskDailySummary>,
    mutationsEnabled: Boolean,
    onAddTask: (String, (Boolean) -> Unit) -> Unit,
    draftState: TaskDraftUiState,
    modifier: Modifier = Modifier,
) {
    val existingTitles = remember(summaries) { summaries.map { it.task.title } }
    val validationErrorKey = TaskDraftPolicy.validate(draftState.draft, existingTitles)
    val validationError = if (validationErrorKey == null) null else stringResource(validationErrorKey.messageRes)
    val submissionFailureCopy = stringResource(R.string.task_could_not_be_saved_try_again)
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(modifier) {
        TaskBoardSummary(summaries)
        if (summaries.isNotEmpty() && !expanded && draftState.draft.isEmpty()) {
            TextButton(onClick = { expanded = true }, enabled = mutationsEnabled) {
                Text(stringResource(R.string.add_task))
            }
            return@Column
        }
        TaskDraftCard(
            requestFocus = expanded,
            onCancel = if (summaries.isEmpty()) null else ({
                expanded = false
                draftState.onDraftChange("")
            }),
            draft = draftState.draft,
            error = draftState.submissionError ?: validationError?.takeIf { draftState.draft.isNotEmpty() },
            valid = validationError == null,
            enabled = mutationsEnabled,
            onDraftChange = draftState::onDraftChange,
            onSubmit = {
                onAddTask(draftState.draft) { accepted ->
                    draftState.onSubmissionResult(accepted, submissionFailureCopy)
                    // An accepted task closes the composer so the keyboard
                    // stops covering the tab bar. A rejected draft keeps
                    // focus for an immediate correction.
                    if (accepted) {
                        expanded = false
                        focusManager.clearFocus()
                        keyboard?.hide()
                    }
                }
            },
        )
    }
}

@Composable
private fun TaskBoardSummary(summaries: List<TaskDailySummary>) {
    val totalFinished = summaries.sumOf(TaskDailySummary::finishedPomodoros)
    val totalTime = summaries.sumOf(TaskDailySummary::timeSpentMs)
    Text(
        stringResource(R.string.task_board_2),
        modifier = Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineMedium,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        catalogPluralStringResource(
            R.plurals.pomodoro_today,
            totalFinished,
            totalFinished,
            formatTaskDuration(totalTime),
        ),
        color = darkModeTextColor(MaterialTheme.colorScheme.primary),
        style = MaterialTheme.typography.titleLarge,
    )
}

@Composable
private fun TaskDraftCard(
    requestFocus: Boolean,
    onCancel: (() -> Unit)?,
    draft: String,
    error: String?,
    valid: Boolean,
    enabled: Boolean,
    onDraftChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(requestFocus) { if (requestFocus) requester.requestFocus() }
    OutlinedTextField(
        value = draft,
        onValueChange = onDraftChange,
        modifier = Modifier.fillMaxWidth().focusRequester(requester),
        label = { Text(stringResource(R.string.task)) },
        placeholder = { Text(stringResource(R.string.write_release_notes)) },
        singleLine = true,
        enabled = enabled,
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (enabled && valid) onSubmit() }),
    )
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        onCancel?.let { TextButton(onClick = it) { Text(stringResource(R.string.cancel)) } }
        Button(
            onClick = onSubmit,
            enabled = enabled && valid,
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.add_task)) }
    }
}

// The labels show only above table rows. They take the same width, padding,
// weights and minimum widths as WideTaskSummary so each label sits over its
// column (AND-28: at 320 dp the rows stack and the labels go away).
@Composable
internal fun TaskColumnLabels(modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        if (rememberTaskRowLayout(maxWidth) != TaskRowLayout.Table) return@BoxWithConstraints
        val weights = TableTaskRowWeights
        Row(Modifier.padding(horizontal = TaskRowHorizontalPadding), verticalAlignment = Alignment.Bottom) {
            Row(Modifier.weight(weights.content), verticalAlignment = Alignment.Bottom) {
                TaskColumnLabel(stringResource(R.string.task), Modifier.weight(weights.title), TextAlign.Start)
                TaskColumnLabel(
                    stringResource(R.string.finished),
                    Modifier.weight(weights.finished).widthIn(min = 44.dp),
                )
                TaskColumnLabel(stringResource(R.string.time), Modifier.weight(weights.time).widthIn(min = 56.dp))
            }
            TaskColumnLabel(
                stringResource(R.string.action),
                Modifier.weight(weights.action).widthIn(min = 64.dp),
                TextAlign.End,
            )
        }
    }
}

@Composable
private fun TaskColumnLabel(text: String, modifier: Modifier, textAlign: TextAlign = TextAlign.Center) {
    Text(
        text,
        modifier,
        style = MaterialTheme.typography.labelMedium,
        textAlign = textAlign,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Row callbacks the task board hands each summary row. */
internal data class TaskRowActions(
    val onDelete: () -> Unit,
    val onSelectFocus: () -> Unit = {},
    val onBeginRename: () -> Unit = {},
    val onCancelRename: () -> Unit = {},
    val onRename: (String) -> Unit = {},
    val completed: Boolean = false,
    val onComplete: (() -> Unit)? = null,
    val onStart: (() -> Unit)? = null,
    val onNext: (() -> Unit)? = null,
    val queued: Boolean = false,
    val canReassign: Boolean = false,
    val plan: TaskPlan? = null,
)

@Composable
internal fun TaskSummaryRow(
    summary: TaskDailySummary,
    mutationsEnabled: Boolean,
    actions: TaskRowActions,
    modifier: Modifier = Modifier,
    editing: Boolean = false,
    isFocusTask: Boolean = false,
) {
    val summaryDescription = taskSummaryDescription(summary)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val layout = rememberTaskRowLayout(maxWidth)
        Surface(
            modifier = Modifier.fillMaxWidth().animateResize()
                .fadeOnChange(Triple(summary, isFocusTask, editing)),
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            shape = MaterialTheme.shapes.large,
        ) {
            when {
                editing -> TaskTitleEditor(
                    summary.task.title,
                    actions.onRename,
                    actions.onCancelRename,
                    Modifier.padding(horizontal = TaskRowHorizontalPadding, vertical = 12.dp),
                )
                layout == TaskRowLayout.Stacked ->
                    StackedTaskSummary(summary, summaryDescription, mutationsEnabled, actions, isFocusTask)
                else -> WideTaskSummary(summary, summaryDescription, mutationsEnabled, actions, isFocusTask)
            }
        }
    }
}

internal enum class TaskRowLayout {
    Table,
    Stacked,
}

// AND-15: the table puts the title, the two counts and the buttons on one
// line. It is used only when every column can show its content on one line:
// the title column a typical short title, and each column its heading;
// otherwise the row stacks, and the title gets the full row width. Phones in
// portrait stack; tablets and landscape windows get the table. A narrow pane,
// such as the task board beside the timer, stacks when a heading would be cut.
// Enlarged text (font scale 1.3 and up) always stacks.
internal fun taskRowLayout(rowWidth: Dp, needs: TaskTableColumnNeeds, fontScale: Float): TaskRowLayout {
    if (fontScale >= TaskRowStackedFontScale) return TaskRowLayout.Stacked
    val content = rowWidth - TaskRowHorizontalPadding * 2
    val weights = TableTaskRowWeights
    val fits = content * weights.titleShare >= needs.title &&
        content * weights.finishedShare >= needs.finished &&
        content * weights.timeShare >= needs.time &&
        content * weights.actionShare >= needs.action
    return if (fits) TaskRowLayout.Table else TaskRowLayout.Stacked
}

/** The width each table column needs to show its content on one line. */
internal data class TaskTableColumnNeeds(val title: Dp, val finished: Dp, val time: Dp, val action: Dp)

internal val LocalTaskTableColumnNeeds = compositionLocalOf<TaskTableColumnNeeds?> { null }

@Composable
internal fun ProvideTaskTableColumnNeeds(content: @Composable () -> Unit) {
    val needs = measureTaskTableColumnNeeds()
    CompositionLocalProvider(LocalTaskTableColumnNeeds provides needs, content = content)
}

@Composable
private fun rememberTaskRowLayout(rowWidth: Dp): TaskRowLayout =
    taskRowLayout(rowWidth, rememberTaskTableColumnNeeds(), LocalConfiguration.current.fontScale)

// The typical title is measured in the title style and the headings in the
// label style, so the decision follows the font, the display density, the
// user's font scale and the language.
@Composable
private fun rememberTaskTableColumnNeeds(): TaskTableColumnNeeds =
    LocalTaskTableColumnNeeds.current ?: measureTaskTableColumnNeeds()

@Composable
private fun measureTaskTableColumnNeeds(): TaskTableColumnNeeds {
    val measurer = rememberTextMeasurer()
    val titleStyle = MaterialTheme.typography.titleLarge
    val headingStyle = MaterialTheme.typography.labelMedium
    val density = LocalDensity.current
    val task = stringResource(R.string.task)
    val finished = stringResource(R.string.finished)
    val time = stringResource(R.string.time)
    val action = stringResource(R.string.action)
    return remember(measurer, titleStyle, headingStyle, density, task, finished, time, action) {
        fun width(text: String, style: TextStyle): Dp {
            val layout = measurer.measure(text, style, maxLines = 1, softWrap = false)
            return with(density) { layout.size.width.toDp() }
        }
        TaskTableColumnNeeds(
            title = maxOf(width(TypicalTaskTitle, titleStyle), width(task, headingStyle)),
            finished = width(finished, headingStyle),
            time = width(time, headingStyle),
            action = width(action, headingStyle),
        )
    }
}

// A measuring sample only; it is never shown. It is the short title from the
// AND-15 audit, which the old table cut to "Write / releas / e no…" at 320 dp.
private const val TypicalTaskTitle = "Write release notes"

private const val TaskRowStackedFontScale = 1.3f

private val TaskRowHorizontalPadding = 14.dp

@Composable
private fun StackedTaskSummary(
    summary: TaskDailySummary,
    description: String,
    enabled: Boolean,
    actions: TaskRowActions,
    isFocusTask: Boolean,
) {
    Column(Modifier.padding(horizontal = TaskRowHorizontalPadding, vertical = 12.dp)) {
        Column(Modifier.clearAndSetSemantics { contentDescription = description }) {
            Text(
                summary.task.title,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                catalogPluralStringResource(
                    R.plurals.finished_today,
                    summary.finishedPomodoros,
                    summary.finishedPomodoros,
                    formatTaskDuration(summary.timeSpentMs),
                ),
                color = darkModeTextColor(MaterialTheme.colorScheme.primary),
                style = MaterialTheme.typography.labelLarge,
            )
        }
        TaskRowButtons(summary, actions, enabled, isFocusTask, Modifier.align(Alignment.End))
    }
}

@Composable
private fun WideTaskSummary(
    summary: TaskDailySummary,
    description: String,
    enabled: Boolean,
    actions: TaskRowActions,
    isFocusTask: Boolean,
) {
    val weights = TableTaskRowWeights
    Box(Modifier.padding(horizontal = TaskRowHorizontalPadding, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier.weight(weights.content).clearAndSetSemantics {
                    contentDescription = description
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    summary.task.title,
                    Modifier.weight(weights.title),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleLarge,
                )
                TaskSummaryMetric(
                    summary.finishedPomodoros.toString(),
                    Modifier.weight(weights.finished).widthIn(min = 44.dp),
                    true,
                )
                TaskSummaryMetric(
                    formatTaskDuration(summary.timeSpentMs),
                    Modifier.weight(weights.time).widthIn(min = 56.dp),
                    false,
                )
            }
            TaskRowButtons(summary, actions, enabled, isFocusTask, Modifier.weight(weights.action).widthIn(min = 64.dp))
        }
    }
}

internal data class TaskRowWeights(
    val content: Float,
    val title: Float,
    val finished: Float,
    val time: Float,
    val action: Float,
) {
    // Each share is of the row's inner width. A column in the content group
    // gets the group's share of the row, times its share of that group.
    val titleShare: Float get() = contentGroupShare * title / contentGroupWeight
    val finishedShare: Float get() = contentGroupShare * finished / contentGroupWeight
    val timeShare: Float get() = contentGroupShare * time / contentGroupWeight
    val actionShare: Float get() = action / (content + action)

    private val contentGroupShare: Float get() = content / (content + action)
    private val contentGroupWeight: Float get() = title + finished + time
}

// AND-15: the title takes the largest share of a table row. The counts keep
// minimum widths so they never squeeze. The action column wraps Focus, Rename and Delete
// together when the labels need more room.
internal val TableTaskRowWeights =
    TaskRowWeights(content = 1f, title = 2f, finished = 0.55f, time = 0.65f, action = 0.7f)

@Composable
private fun TaskSummaryMetric(text: String, modifier: Modifier, monospace: Boolean) {
    if (monospace) {
        Text(
            text,
            modifier,
            color = darkModeTextColor(MaterialTheme.colorScheme.primary),
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Black,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    } else {
        Text(
            text,
            modifier,
            color = darkModeTextColor(MaterialTheme.colorScheme.primary),
            style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// Accessible Delete label keeps the concise visible text while
// exposing task identity to TalkBack button navigation.
internal fun deleteTaskAccessibilityLabel(template: String, taskTitle: String): String =
    template.format(taskTitle)

// Let the actions wrap together when larger text needs another line.
@Composable
private fun TaskRowButtons(
    summary: TaskDailySummary,
    actions: TaskRowActions,
    enabled: Boolean,
    isFocusTask: Boolean,
    modifier: Modifier,
) {
    val title = summary.task.title
    var expanded by remember(summary.task.id) { mutableStateOf(false) }
    Column(modifier, horizontalAlignment = Alignment.End) {
        FlowRow(horizontalArrangement = Arrangement.End, itemVerticalAlignment = Alignment.CenterVertically) {
            actions.onComplete?.let { complete ->
                val label = catalogStringResource(if (actions.completed) R.string.reopen_task else R.string.complete_task, title)
                Checkbox(actions.completed, { complete() }, Modifier.semantics { contentDescription = label }, enabled)
            }
            if (!actions.completed) TaskStartAction(title, actions, enabled, isFocusTask)
            IconButton(onClick = { expanded = !expanded }) {
                Icon(Icons.Filled.MoreVert, contentDescription = catalogStringResource(
                    if (expanded) R.string.fewer_task_actions else R.string.more_task_actions, title,
                ))
            }
        }
        if (expanded) FlowRow(horizontalArrangement = Arrangement.End, itemVerticalAlignment = Alignment.CenterVertically) {
            if (!actions.completed && actions.onStart != null) {
                TaskFocusButton(title, actions.onSelectFocus, enabled, isFocusTask)
            }
            if (actions.canReassign && !isFocusTask && !actions.completed) {
                TextButton(onClick = actions.onSelectFocus, enabled = enabled) {
                    Text(stringResource(R.string.switch_current_session))
                }
            }
            RenameTaskButton(title, actions.onBeginRename, enabled)
            DeleteTaskButton(summary.task.title, actions.onDelete, enabled, Modifier)
        }
        actions.plan?.let { TaskPlanControls(it, summary.task, enabled, expanded) }
    }
}

@Composable
private fun TaskStartAction(title: String, actions: TaskRowActions, enabled: Boolean, current: Boolean) {
    when {
        actions.onStart != null -> Button(onClick = actions.onStart, enabled = enabled) {
            Text(stringResource(R.string.start_focus))
        }
        actions.onNext != null -> {
            if (current && actions.canReassign) Text(stringResource(R.string.focusing_now))
            TextButton(onClick = actions.onNext, enabled = enabled && !actions.queued) {
                Text(stringResource(if (actions.queued) R.string.next_focus else R.string.use_next))
            }
        }
        else -> TaskFocusButton(title, actions.onSelectFocus, enabled, current)
    }
}

private const val DisabledFocusAlpha = 0.38f

// R56-A05: light surfaceVariant and primaryContainer are both Lavender (1.00:1),
// and dark primaryContainer sits at 1.29:1 against surfaceVariant. primary/onPrimary
// keeps the active focus pill distinct in both themes (5.48:1 light, 6.79:1 dark)
// with readable content (11.76:1 light, 9.02:1 dark), while disabled states dim
// consistently at Material's 0.38 alpha alongside the inner RadioButton.
@Composable
internal fun taskFocusButtonColors(isFocusTask: Boolean): ButtonColors {
    val container = if (isFocusTask) MaterialTheme.colorScheme.primary else Color.Transparent
    val content = if (isFocusTask) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        darkModeTextColor(MaterialTheme.colorScheme.primary)
    }
    return ButtonDefaults.textButtonColors(
        containerColor = container,
        contentColor = content,
        disabledContainerColor = container,
        disabledContentColor = content.copy(alpha = DisabledFocusAlpha),
    )
}

@Composable
internal fun taskFocusRadioColors(): RadioButtonColors {
    val selected = MaterialTheme.colorScheme.onPrimary
    val unselected = darkModeTextColor(MaterialTheme.colorScheme.primary)
    return RadioButtonDefaults.colors(
        selectedColor = selected,
        unselectedColor = unselected,
        disabledSelectedColor = selected.copy(alpha = DisabledFocusAlpha),
        disabledUnselectedColor = unselected.copy(alpha = DisabledFocusAlpha),
    )
}

@Composable
private fun TaskFocusButton(title: String, onSelect: () -> Unit, enabled: Boolean, isFocusTask: Boolean) {
    val label = stringResource(R.string.focus_task_named, title)
    TextButton(
        onClick = { if (!isFocusTask) onSelect() },
        enabled = enabled,
        colors = taskFocusButtonColors(isFocusTask),
        modifier = Modifier.semantics {
            contentDescription = label
            selected = isFocusTask
            role = Role.RadioButton
        },
    ) {
        // Keep the control the same width so Rename and Delete stay put.
        RadioButton(
            selected = isFocusTask,
            onClick = null,
            enabled = enabled,
            colors = taskFocusRadioColors(),
        )
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(stringResource(R.string.focus))
    }
}

@Composable
private fun RenameTaskButton(taskTitle: String, onBeginRename: () -> Unit, enabled: Boolean) {
    IconButton(onClick = onBeginRename, enabled = enabled) {
        Icon(Icons.Outlined.Edit, contentDescription = stringResource(R.string.rename_task, taskTitle))
    }
}

@Composable
private fun DeleteTaskButton(taskTitle: String, onDelete: () -> Unit, enabled: Boolean, modifier: Modifier) {
    val deleteLabel = deleteTaskAccessibilityLabel(stringResource(R.string.delete_task), taskTitle)
    TextButton(
        onClick = onDelete,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp).semantics(mergeDescendants = true) {
            contentDescription = deleteLabel
        },
    ) {
        Text(stringResource(R.string.delete), color = dangerTextColor())
    }
}
