package me.egigoka.pomodorough.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.LaterPlannedTask
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.TodayPlannedTask
import me.egigoka.pomodorough.domain.elapsedMinutes

internal const val TodayShowEarlierTag = "todayShowEarlier"
internal const val TodayDoneToggleTag = "todayDoneToggle"
internal const val TodayLaterToggleTag = "todayLaterToggle"
internal const val TodayNowLineTag = "todayNowLine"
internal const val TodayPlannedRowTagPrefix = "todayPlannedRow_"
internal const val LaterRowTagPrefix = "laterRow_"
internal const val FinishedRowTagPrefix = "finishedRow_"
private const val DefaultVisibleFinishedCount = 2

internal data class TodayListActions(
    val onStartTask: (String) -> Unit,
    val onPlanToday: (String, String, String?) -> Unit,
    val onMoveToLater: (String) -> Unit,
    val onSetDone: (String, Boolean) -> Unit,
    val onBeginRename: (String) -> Unit,
    val onCancelRename: () -> Unit,
    val onRename: (String, String) -> Unit,
    val onOpenEstimate: (FocusTask) -> Unit,
    val onDelete: (String) -> Unit,
)

private data class PlannedRowMeta(
    val inToday: Boolean,
    val estimate: Int?,
    val futureDay: String?,
    val finishedCount: Int,
    val prevTaskId: String?,
    val nextTaskId: String?,
)

internal fun todayFinishedSessions(history: List<HistoryItem>, dayKey: LocalDayKey): List<HistoryItem> =
    history.asSequence()
        .filter { it.phase == TimerPhase.Focus && it.status == TimerStatus.Completed }
        .filter { historyLocalDate(it, dayKey.zone) == dayKey.day }
        .sortedBy(::historyEpoch)
        .toList()

private fun historyLocalDate(item: HistoryItem, zone: ZoneId): LocalDate? {
    val iso = item.endedAt ?: item.completedAt ?: item.startedAt ?: return null
    // expected-silent: ignore malformed ISO timestamp when filtering today's rows.
    return runCatching { Instant.parse(iso).atZone(zone).toLocalDate() }.getOrNull()
}

internal fun finishedSessionClockText(item: HistoryItem, zone: ZoneId): String {
    // DESIGN §7 & LANDSCAPE.md: never present an estimated start as a fact.
    val timestamp = if (item.startedAt != null && item.startEstimated != true) {
        item.startedAt
    } else {
        item.endedAt ?: item.completedAt
    } ?: return ""
    // expected-silent: fallback to blank clock text if timestamp is malformed.
    return runCatching {
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
            .withLocale(Locale.getDefault())
            .format(Instant.parse(timestamp).atZone(zone))
    }.getOrDefault("")
}

internal fun LazyListScope.finishedSessionsSection(
    finished: List<HistoryItem>,
    knownTaskTitles: Map<String, String>,
    zone: ZoneId,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    rowModifier: Modifier,
) {
    if (finished.isEmpty()) return
    val hiddenCount = (finished.size - DefaultVisibleFinishedCount).coerceAtLeast(0)
    val visible = if (expanded || hiddenCount == 0) finished else finished.takeLast(DefaultVisibleFinishedCount)
    if (hiddenCount > 0) {
        item(key = "finished_toggle") {
            TextButton(
                onClick = onToggleExpanded,
                modifier = rowModifier.heightIn(min = 48.dp).testTag(TodayShowEarlierTag),
            ) {
                Text(
                    if (expanded) {
                        stringResource(R.string.today_hide_earlier)
                    } else {
                        stringResource(R.string.today_show_earlier, hiddenCount)
                    },
                )
            }
        }
    }
    items(visible, key = { "finished_${it.id}" }) { item ->
        FinishedSessionRow(item, item.taskId?.let(knownTaskTitles::get), zone, rowModifier)
    }
}

@Composable
private fun FinishedSessionRow(
    item: HistoryItem,
    taskTitle: String?,
    zone: ZoneId,
    modifier: Modifier,
) {
    val timeText = remember(item.startedAt, item.startEstimated, item.endedAt, item.completedAt, zone) {
        finishedSessionClockText(item, zone)
    }
    val minutes = item.elapsedMinutes() ?: (item.plannedDurationMs / 60_000L).toInt().coerceAtLeast(1)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .testTag(FinishedRowTagPrefix + item.id),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (timeText.isNotEmpty()) {
            Text(
                timeText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            taskTitle ?: stringResource(R.string.focus),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            stringResource(R.string.today_minutes_short, minutes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun TodayNowDivider(zone: ZoneId, modifier: Modifier = Modifier) {
    val nowText = remember(zone) {
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
            .withLocale(Locale.getDefault())
            .format(Instant.now().atZone(zone))
    }
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 8.dp).testTag(TodayNowLineTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(nowText, style = MaterialTheme.typography.labelMedium, color = DialSpec.focus.ring)
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            thickness = 1.5.dp,
            color = DialSpec.focus.ring.copy(alpha = 0.65f),
        )
    }
}

internal fun LazyListScope.todayPlanSection(
    todayRows: List<TodayPlannedTask>,
    tasksById: Map<String, FocusTask>,
    finishedCounts: Map<String, Int>,
    selectedRowId: String?,
    editingTaskId: String?,
    enabled: Boolean,
    onSelectRow: (String?) -> Unit,
    actions: TodayListActions,
    rowModifier: Modifier,
) {
    item(key = "today_heading") { SectionHeading(stringResource(R.string.today), rowModifier) }
    if (todayRows.isEmpty()) {
        item(key = "today_empty") {
            Text(
                stringResource(R.string.today_empty_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = rowModifier.padding(vertical = 8.dp),
            )
        }
        return
    }
    itemsIndexed(todayRows, key = { _, row -> "today_${row.taskId}" }) { index, row ->
        val task = tasksById[row.taskId] ?: return@itemsIndexed
        val meta = PlannedRowMeta(
            inToday = true,
            estimate = row.estimate,
            futureDay = null,
            finishedCount = finishedCounts[task.id] ?: 0,
            prevTaskId = todayRows.getOrNull(index - 1)?.taskId,
            nextTaskId = todayRows.getOrNull(index + 1)?.taskId,
        )
        PlannedTaskRow(
            task, meta, selected = selectedRowId == task.id, editing = editingTaskId == task.id,
            enabled = enabled, onToggleSelect = { onSelectRow(if (selectedRowId == task.id) null else task.id) },
            actions = actions, modifier = rowModifier.animateItem().testTag(TodayPlannedRowTagPrefix + task.id),
        )
    }
}

internal fun LazyListScope.laterPlanSection(
    laterRows: List<LaterPlannedTask>,
    tasksById: Map<String, FocusTask>,
    finishedCounts: Map<String, Int>,
    selectedRowId: String?,
    editingTaskId: String?,
    enabled: Boolean,
    onSelectRow: (String?) -> Unit,
    actions: TodayListActions,
    rowModifier: Modifier,
    expanded: Boolean = true,
    onToggleExpanded: (() -> Unit)? = null,
) {
    if (laterRows.isEmpty()) return
    if (onToggleExpanded != null) {
        item(key = "later_toggle") {
            TextButton(
                onClick = onToggleExpanded,
                modifier = rowModifier.padding(top = 4.dp).heightIn(min = 48.dp).testTag(TodayLaterToggleTag),
            ) { Text(stringResource(R.string.later)) }
        }
        if (!expanded) return
    } else {
        item(key = "later_heading") { SectionHeading(stringResource(R.string.later), rowModifier.padding(top = 8.dp)) }
    }
    items(laterRows, key = { "later_${it.taskId}" }) { row ->
        val task = tasksById[row.taskId] ?: return@items
        val meta = PlannedRowMeta(
            inToday = false,
            estimate = row.estimate,
            futureDay = row.day,
            finishedCount = finishedCounts[task.id] ?: 0,
            prevTaskId = null,
            nextTaskId = null,
        )
        PlannedTaskRow(
            task, meta, selected = selectedRowId == task.id, editing = editingTaskId == task.id,
            enabled = enabled, onToggleSelect = { onSelectRow(if (selectedRowId == task.id) null else task.id) },
            actions = actions, modifier = rowModifier.animateItem().testTag(LaterRowTagPrefix + task.id),
        )
    }
}

internal fun LazyListScope.doneTasksSection(
    doneTasks: List<FocusTask>,
    finishedCounts: Map<String, Int>,
    expanded: Boolean,
    enabled: Boolean,
    onToggleExpanded: () -> Unit,
    actions: TodayListActions,
    rowModifier: Modifier,
) {
    if (doneTasks.isEmpty()) return
    item(key = "done_toggle") {
        TextButton(
            onClick = onToggleExpanded,
            modifier = rowModifier.padding(top = 6.dp).heightIn(min = 48.dp).testTag(TodayDoneToggleTag),
        ) {
            Text(stringResource(R.string.today_done_count, doneTasks.size))
        }
    }
    if (!expanded) return
    items(doneTasks, key = { "done_${it.id}" }) { task ->
        DoneTaskRow(task, finishedCounts[task.id] ?: 0, enabled, actions, rowModifier.animateItem())
    }
}

@Composable
private fun SectionHeading(text: String, modifier: Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(top = 6.dp, bottom = 2.dp).semantics { heading() },
    )
}

@Composable
private fun PlannedTaskRow(
    task: FocusTask,
    meta: PlannedRowMeta,
    selected: Boolean,
    editing: Boolean,
    enabled: Boolean,
    onToggleSelect: () -> Unit,
    actions: TodayListActions,
    modifier: Modifier,
) {
    val a11yActions = buildRowCustomActions(task, meta, enabled, actions)
    val bg = if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLowest
    Surface(
        color = bg,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .onPreviewKeyEvent { handleRowReorderKey(it, task.id, meta, enabled, actions) }
            .semantics { customActions = a11yActions },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
            if (editing) {
                TaskTitleEditor(task.title, { actions.onRename(task.id, it) }, actions.onCancelRename)
            } else {
                TaskRestLine(task, meta, enabled, onToggleSelect, actions)
                if (selected) TaskRevealActions(task, meta, enabled, actions)
            }
        }
    }
}

@Composable
private fun TaskRestLine(
    task: FocusTask,
    meta: PlannedRowMeta,
    enabled: Boolean,
    onClick: () -> Unit,
    actions: TodayListActions,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TaskDragHandle(
            taskTitle = task.title,
            enabled = enabled,
            onDragUp = { dragTaskUp(task.id, meta, actions) },
            onDragDown = { dragTaskDown(task.id, meta, actions) },
        )
        Column(Modifier.weight(1f)) {
            Text(task.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!meta.inToday && meta.futureDay != null) {
                Text(
                    formatFutureDay(meta.futureDay),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        SessionMarks(meta.finishedCount, meta.estimate)
    }
}

private fun dragTaskUp(taskId: String, meta: PlannedRowMeta, actions: TodayListActions) {
    if (meta.inToday && meta.prevTaskId != null) {
        actions.onPlanToday(taskId, "before", meta.prevTaskId)
    } else if (!meta.inToday) {
        actions.onPlanToday(taskId, "last", null)
    }
}

private fun dragTaskDown(taskId: String, meta: PlannedRowMeta, actions: TodayListActions) {
    if (meta.inToday && meta.nextTaskId != null) {
        actions.onPlanToday(taskId, "after", meta.nextTaskId)
    } else if (meta.inToday) {
        actions.onMoveToLater(taskId)
    }
}

@Composable
private fun TaskDragHandle(
    taskTitle: String,
    enabled: Boolean,
    onDragUp: () -> Unit,
    onDragDown: () -> Unit,
) {
    var accumulated by remember { mutableFloatStateOf(0f) }
    val label = stringResource(R.string.drag_to_reorder, taskTitle)
    val dotColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    Box(
        modifier = Modifier
            .sizeIn(minWidth = 32.dp, minHeight = 48.dp)
            .semantics { contentDescription = label }
            .pointerInput(enabled, onDragUp, onDragDown) {
                if (!enabled) return@pointerInput
                detectVerticalDragGestures(
                    onDragStart = { accumulated = 0f },
                    onDragEnd = { accumulated = 0f },
                    onDragCancel = { accumulated = 0f },
                ) { _, dragAmount ->
                    accumulated += dragAmount
                    val threshold = 48.dp.toPx()
                    if (accumulated <= -threshold) {
                        accumulated = 0f
                        onDragUp()
                    } else if (accumulated >= threshold) {
                        accumulated = 0f
                        onDragDown()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(12.dp, 18.dp)) {
            val r = 1.5.dp.toPx()
            val xs = listOf(size.width * 0.3f, size.width * 0.7f)
            val ys = listOf(size.height * 0.2f, size.height * 0.5f, size.height * 0.8f)
            for (x in xs) for (y in ys) drawCircle(dotColor, r, Offset(x, y))
        }
    }
}

@Composable
private fun SessionMarks(finishedCount: Int, estimate: Int?) {
    if (finishedCount <= 0 && (estimate == null || estimate <= 0)) return
    val text = buildSessionMarks(finishedCount, estimate)
    val description = if (estimate != null && estimate > 0) {
        stringResource(R.string.session_marks_description, finishedCount, estimate)
    } else {
        stringResource(R.string.session_marks_finished_only, finishedCount)
    }
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { contentDescription = description },
    )
}

internal fun buildSessionMarks(finishedCount: Int, estimate: Int?): String {
    if (estimate != null && estimate > 0) {
        val total = maxOf(estimate, finishedCount)
        if (total <= 6) {
            return "●".repeat(finishedCount) + "○".repeat((estimate - finishedCount).coerceAtLeast(0))
        }
        return "$finishedCount/$estimate"
    }
    return if (finishedCount <= 4) "●".repeat(finishedCount) else "$finishedCount●"
}

@Composable
private fun TaskRevealActions(
    task: FocusTask,
    meta: PlannedRowMeta,
    enabled: Boolean,
    actions: TodayListActions,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val moreLabel = stringResource(R.string.more_task_actions, task.title)
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(start = 8.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = { actions.onStartTask(task.id) }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.action_start))
        }
        TextButton(
            onClick = {
                if (meta.inToday) actions.onMoveToLater(task.id) else actions.onPlanToday(task.id, "last", null)
            },
            enabled = enabled,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(stringResource(if (meta.inToday) R.string.move_to_later else R.string.do_today))
        }
        TextButton(onClick = { actions.onSetDone(task.id, true) }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.done))
        }
        Box {
            IconButton(
                onClick = { menuOpen = true },
                enabled = enabled,
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
            ) { Icon(Icons.Outlined.MoreVert, contentDescription = moreLabel) }
            TaskOverflowMenu(menuOpen, { menuOpen = false }, task, meta, actions)
        }
    }
}

@Composable
private fun TaskOverflowMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    task: FocusTask,
    meta: PlannedRowMeta,
    actions: TodayListActions,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (meta.inToday && meta.prevTaskId != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_move_up)) },
                onClick = { onDismiss(); actions.onPlanToday(task.id, "before", meta.prevTaskId) },
            )
        }
        if (meta.inToday && meta.nextTaskId != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_move_down)) },
                onClick = { onDismiss(); actions.onPlanToday(task.id, "after", meta.nextTaskId) },
            )
        }
        DropdownMenuItem(
            text = { Text(stringResource(R.string.action_rename)) },
            onClick = { onDismiss(); actions.onBeginRename(task.id) },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.action_estimate)) },
            onClick = { onDismiss(); actions.onOpenEstimate(task) },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.delete), color = dangerTextColor()) },
            onClick = { onDismiss(); actions.onDelete(task.id) },
        )
    }
}

@Composable
private fun DoneTaskRow(
    task: FocusTask,
    finishedCount: Int,
    enabled: Boolean,
    actions: TodayListActions,
    modifier: Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            task.title,
            style = MaterialTheme.typography.bodyMedium.copy(textDecoration = TextDecoration.LineThrough),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        SessionMarks(finishedCount, estimate = null)
        TextButton(onClick = { actions.onSetDone(task.id, false) }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.action_reopen))
        }
        TextButton(onClick = { actions.onDelete(task.id) }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.delete), color = dangerTextColor())
        }
    }
}

@Composable
internal fun TaskEstimateDialog(
    task: FocusTask,
    currentEstimate: Int?,
    onSelect: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.estimate_dialog_title, task.title)) },
        text = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = currentEstimate == null,
                    onClick = { onSelect(null); onDismiss() },
                    label = { Text(stringResource(R.string.estimate_none)) },
                )
                for (count in 1..8) {
                    FilterChip(
                        selected = currentEstimate == count,
                        onClick = { onSelect(count); onDismiss() },
                        label = { Text(count.toString()) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.done))
            }
        },
    )
}

@Composable
private fun buildRowCustomActions(
    task: FocusTask,
    meta: PlannedRowMeta,
    enabled: Boolean,
    actions: TodayListActions,
): List<CustomAccessibilityAction> {
    if (!enabled) return emptyList()
    val startLabel = stringResource(R.string.action_start)
    val moveLabel = stringResource(if (meta.inToday) R.string.move_to_later else R.string.do_today)
    val doneLabel = stringResource(R.string.done)
    val upLabel = stringResource(R.string.action_move_up)
    val downLabel = stringResource(R.string.action_move_down)
    val renameLabel = stringResource(R.string.action_rename)
    val estimateLabel = stringResource(R.string.action_estimate)
    val deleteLabel = stringResource(R.string.delete)
    return buildList {
        add(CustomAccessibilityAction(startLabel) { actions.onStartTask(task.id); true })
        add(CustomAccessibilityAction(moveLabel) {
            if (meta.inToday) actions.onMoveToLater(task.id) else actions.onPlanToday(task.id, "last", null)
            true
        })
        if (meta.inToday && meta.prevTaskId != null) {
            add(CustomAccessibilityAction(upLabel) { actions.onPlanToday(task.id, "before", meta.prevTaskId); true })
        }
        if (meta.inToday && meta.nextTaskId != null) {
            add(CustomAccessibilityAction(downLabel) { actions.onPlanToday(task.id, "after", meta.nextTaskId); true })
        }
        add(CustomAccessibilityAction(doneLabel) { actions.onSetDone(task.id, true); true })
        add(CustomAccessibilityAction(renameLabel) { actions.onBeginRename(task.id); true })
        add(CustomAccessibilityAction(estimateLabel) { actions.onOpenEstimate(task); true })
        add(CustomAccessibilityAction(deleteLabel) { actions.onDelete(task.id); true })
    }
}

private fun handleRowReorderKey(
    event: androidx.compose.ui.input.key.KeyEvent,
    taskId: String,
    meta: PlannedRowMeta,
    enabled: Boolean,
    actions: TodayListActions,
): Boolean {
    if (!enabled || !meta.inToday || event.type != KeyEventType.KeyDown || !event.isAltPressed) return false
    return when (event.key) {
        Key.DirectionUp -> meta.prevTaskId?.let { actions.onPlanToday(taskId, "before", it); true } ?: false
        Key.DirectionDown -> meta.nextTaskId?.let { actions.onPlanToday(taskId, "after", it); true } ?: false
        else -> false
    }
}

private fun formatFutureDay(isoDay: String): String =
    // expected-silent: fallback to raw day string if ISO date is malformed.
    runCatching {
        DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()).format(LocalDate.parse(isoDay))
    }.getOrDefault(isoDay)
