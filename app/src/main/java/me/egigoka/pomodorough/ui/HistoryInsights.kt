package me.egigoka.pomodorough.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.domain.countedElapsedMs
import me.egigoka.pomodorough.locale.CatalogLocale

internal val LocalRepeatFocus = compositionLocalOf<((String?) -> Unit)?> { null }

internal fun repeatAction(ui: TimerScreenUiState, actions: TimerScreenActions, enabled: Boolean): ((String?) -> Unit)? {
    val repeat = actions.taskEditing.onRepeatFocus ?: return null
    if (!enabled) return null
    return { id ->
        if (id == null || id != actions.taskEditing.pendingDeletion?.taskId) {
            repeat(id)
            ui.navigation.activeTab = MainTab.Timer
        }
    }
}

@Composable
internal fun RepeatFocusAction(state: AppState, item: HistoryItem) {
    val repeat = LocalRepeatFocus.current ?: return
    if (item.phase != TimerPhase.Focus || state.hasActiveTimer()) return
    if (item.taskId != null && state.tasks.none { it.id == item.taskId }) {
        Text(stringResource(R.string.repeat_unavailable), style = MaterialTheme.typography.labelMedium)
    } else {
        TextButton(onClick = { repeat(item.taskId) }) { Text(stringResource(R.string.repeat_focus)) }
    }
}

internal fun weeklyFocus(history: List<HistoryItem>, today: LocalDate, zone: ZoneId): List<HistoryItem> {
    val from = today.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli()
    val endExclusive = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    return history.filter {
        it.phase == TimerPhase.Focus && it.status == TimerStatus.Completed && historyEpoch(it) in from until endExclusive
    }
}

@Composable
internal fun WeeklyFocus(state: AppState, modifier: Modifier = Modifier) {
    val day = rememberLocalDayKey()
    val week = remember(state.history, day) { weeklyFocus(state.history, day.day, day.zone) }
    val tasks = remember(week) {
        week.filter { it.taskId != null }.groupBy { it.taskId }.mapValues { (_, items) ->
            items.sumOf { it.countedElapsedMs() }
        }.entries.sortedByDescending { it.value }.take(3)
    }
    Column(modifier) {
        Text(stringResource(R.string.last_seven_days), style = MaterialTheme.typography.titleMedium)
        val duration = formatTaskDuration(week.sumOf { it.countedElapsedMs() })
        Text(catalogPluralStringResource(R.plurals.weekly_focus, week.size, duration, week.size))
        SevenDayTrend(week, day.day, day.zone)
        tasks.forEach { (id, time) ->
            val name = state.knownTasks.find { it.id == id }?.title ?: stringResource(R.string.deleted_task)
            Text(catalogStringResource(R.string.weekly_task, name, formatTaskDuration(time)))
        }
    }
}

// History gives us active duration and the end instant, but no pause intervals.
// Keep the estimate explicit and calculate proportions from actual local midnight boundaries.
internal data class DayBlock(val item: HistoryItem, val start: Long?, val end: Long, val left: Float, val right: Float)

internal fun dayBlocks(history: List<HistoryItem>, day: LocalDate, zone: ZoneId): List<DayBlock> {
    val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
    val until = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    fun position(time: Long) = ((time - from) / (until - from).toFloat()).coerceIn(0f, 1f)
    return history.mapNotNull { item ->
        val end = historyEpoch(item)
        val start = item.elapsedMs?.let { end - it }
        if (end <= 0L || (start ?: end) >= until || end < from || end == from && start != null && start < from) null
        else DayBlock(item, start, end, position(start ?: end), position(end))
    }.sortedBy { it.end }
}

@Composable
internal fun DailyTimetable(state: AppState, modifier: Modifier = Modifier) {
    val today = rememberLocalDayKey()
    val locale = CatalogLocale.of(LocalContext.current)
    val days = remember(today, state.history) {
        (state.history.mapNotNull {
            historyEpoch(it).takeIf { time -> time > 0 }?.let { time -> Instant.ofEpochMilli(time).atZone(today.zone).toLocalDate() }
        } + today.day).distinct().sorted()
    }
    var day by remember(today, state.taskWorkspace) { mutableStateOf(days.last()) }
    val blocks = remember(day, today, state.history) { dayBlocks(state.history, day, today.zone) }
    val focuses = remember(day, today.zone, state.history) {
        state.history.filter {
            it.status == TimerStatus.Completed && it.phase == TimerPhase.Focus &&
                Instant.ofEpochMilli(historyEpoch(it)).atZone(today.zone).toLocalDate() == day
        }
    }
    var selected by remember(day, blocks) { mutableIntStateOf(0) }
    val earlier = days.lastOrNull { it < day }
    val later = days.firstOrNull { it > day }
    Column(modifier.animateResize().fadeOnChange(day to selected)) {
        Text(day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)),
            style = MaterialTheme.typography.titleMedium)
        FlowRow {
            TextButton(onClick = { earlier?.let { day = it } }, enabled = earlier != null) {
                Text(stringResource(R.string.previous_day))
            }
            TextButton(onClick = { later?.let { day = it } }, enabled = later != null) {
                Text(stringResource(R.string.next_day))
            }
        }
        val duration = formatTaskDuration(focuses.sumOf { it.countedElapsedMs() })
        Text(catalogPluralStringResource(R.plurals.weekly_focus, focuses.size, duration, focuses.size))
        if (blocks.isEmpty() && focuses.isEmpty()) Text(stringResource(R.string.no_sessions_day))
        if (blocks.isNotEmpty()) {
            DayTimeline(blocks, day, today.zone, selected) { selected = it }
            BlockDetails(state, blocks[selected], today.zone)
            FlowRow {
                TextButton(onClick = { selected-- }, enabled = selected > 0) {
                    Text(stringResource(R.string.previous_session))
                }
                TextButton(onClick = { selected++ }, enabled = selected < blocks.lastIndex) {
                    Text(stringResource(R.string.next_session))
                }
            }
        }
    }
}

@Composable
private fun Timeline(blocks: List<DayBlock>, selected: Int, choose: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .background(colors.surfaceVariant)
            .drawBehind {
                val markerWidth = 2.dp.toPx()
                blocks.forEachIndexed { index, block ->
                    val color = when {
                        block.item.status != TimerStatus.Completed -> colors.error
                        block.item.phase == TimerPhase.Focus -> colors.primary
                        else -> colors.tertiary
                    }
                    val width = ((block.right - block.left) * size.width).coerceAtLeast(markerWidth)
                    val height = if (selected == index) size.height else size.height * 0.6f
                    val x = minOf(size.width - width, block.left * size.width)
                    drawRect(color, Offset(x, (size.height - height) / 2f), Size(width, height))
                }
            }
            .pointerInput(blocks) {
                detectTapGestures { tap ->
                    val x = tap.x / size.width
                    val index = blocks.indices.minByOrNull {
                        val block = blocks[it]
                        maxOf(0f, block.left - x, x - block.right)
                    }
                    if (index != null) choose(index)
                }
            },
    )
}

@Composable
private fun BlockDetails(state: AppState, block: DayBlock, zone: ZoneId) {
    val item = block.item
    val title = when (item.taskId) {
        null -> stringResource(R.string.unassigned)
        else -> state.knownTasks.find { it.id == item.taskId }?.title ?: stringResource(R.string.deleted_task)
    }
    val format = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
        .withLocale(CatalogLocale.of(LocalContext.current)).withZone(zone)
    val start = block.start?.let { format.format(Instant.ofEpochMilli(it)) } ?: stringResource(R.string.unknown_start)
    val end = format.format(Instant.ofEpochMilli(block.end))
    Text(catalogStringResource(R.string.session_details, phaseLabel(item.phase), title, historyStatusLabel(item)))
    Text(catalogStringResource(R.string.session_interval, start, end))
}

internal fun focusByDay(week: List<HistoryItem>, today: LocalDate, zone: ZoneId): Map<LocalDate, List<HistoryItem>> {
    val grouped = week.groupBy { Instant.ofEpochMilli(historyEpoch(it)).atZone(zone).toLocalDate() }
    return (6L downTo 0L).associate { offset ->
        val day = today.minusDays(offset)
        day to grouped[day].orEmpty()
    }
}

@Composable
private fun SevenDayTrend(week: List<HistoryItem>, today: LocalDate, zone: ZoneId) {
    val days = remember(week, today, zone) { focusByDay(week, today, zone) }
    val max = days.values.maxOf { items -> items.sumOf { it.countedElapsedMs() } }.coerceAtLeast(1L)
    val locale = CatalogLocale.of(LocalContext.current)
    val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth()) {
        days.forEach { (day, items) ->
            val total = items.sumOf { it.countedElapsedMs() }
            val progress = total.toFloat() / max
            val summary = catalogPluralStringResource(
                R.plurals.weekly_focus, items.size, formatTaskDuration(total), items.size,
            )
            val description = catalogStringResource(R.string.daily_trend_description, date.format(day), summary)
            Column(
                Modifier.weight(1f).clearAndSetSemantics { contentDescription = description },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.fillMaxWidth(0.6f).aspectRatio(0.55f).background(colors.surfaceVariant).drawBehind {
                    val height = size.height * progress
                    drawRect(colors.primary, Offset(0f, size.height - height), Size(size.width, height))
                })
                Text(day.dayOfMonth.toString(), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

internal data class TimelineWindow(val start: Long, val end: Long, val blocks: List<DayBlock>)

internal fun timelineWindow(blocks: List<DayBlock>, day: LocalDate, zone: ZoneId, full: Boolean): TimelineWindow {
    val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
    val until = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    if (full || blocks.isEmpty()) return TimelineWindow(from, until, blocks)
    val first = maxOf(from, blocks.minOf { it.start ?: it.end })
    val last = minOf(until, blocks.maxOf { it.end })
    val padding = maxOf(60_000L, (last - first) / 20)
    val start = maxOf(from, first - padding)
    val end = minOf(until, last + padding)
    fun position(time: Long) = ((time - start) / (end - start).toFloat()).coerceIn(0f, 1f)
    return TimelineWindow(start, end, blocks.map {
        it.copy(left = position(it.start ?: it.end), right = position(it.end))
    })
}

@Composable
private fun DayTimeline(blocks: List<DayBlock>, day: LocalDate, zone: ZoneId, selected: Int, choose: (Int) -> Unit) {
    var full by remember { mutableStateOf(false) }
    val window = remember(blocks, day, zone, full) { timelineWindow(blocks, day, zone, full) }
    TextButton(onClick = { full = !full }) {
        Text(stringResource(if (full) R.string.active_hours else R.string.full_day))
    }
    Column(Modifier.fadeOnChange(full)) { Timeline(window.blocks, selected, choose) }
    val formatter = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
        .withLocale(CatalogLocale.of(LocalContext.current)).withZone(zone)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (full) stringResource(R.string.day_start) else formatter.format(Instant.ofEpochMilli(window.start)))
            Text(if (full) stringResource(R.string.day_end) else formatter.format(Instant.ofEpochMilli(window.end)))
        }
    }
    Text(stringResource(R.string.timeline_key), style = MaterialTheme.typography.labelSmall)
}
