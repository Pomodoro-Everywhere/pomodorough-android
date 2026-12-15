package me.egigoka.pomodorough.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.core.content.edit
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.TaskDailySummary

/** Presentation only. Sync owns the task identities and session history. */
internal class TaskBoard(
    context: Context, private val list: LazyListState, private val workspace: String,
    private val day: String, private val completed: State<Set<String>>,
) {
    private val preferences = context.getSharedPreferences("task-board", Context.MODE_PRIVATE)
    private val orderKey = "order:$workspace"
    private var order by mutableStateOf(
        preferences.getString(orderKey, preferences.getString("order", null))?.split(",").orEmpty(),
    )
    private val pinKey = "today:$workspace"
    private var today by mutableStateOf(
        preferences.getStringSet(pinKey, null).orEmpty().takeIf {
            preferences.getString("day:$workspace", null) == day
        }.orEmpty().toSet(),
    )
    private var expanded by mutableStateOf(false)
    private var backlog by mutableStateOf(preferences.getBoolean("backlog:$workspace", true))
    private var target by mutableStateOf<String?>(null)
    private var query by mutableStateOf("")
    private var searching by mutableStateOf(false)

    fun isDone(id: String) = id in completed.value
    fun pinned(id: String) = id in today

    fun togglePin(id: String) {
        today = if (pinned(id)) today - id else today + id
        preferences.edit {
            putString("day:$workspace", day)
            putStringSet(pinKey, today)
        }
    }

    fun estimate(id: String) = preferences.getInt("estimate:$workspace:$id", 0)

    fun estimate(id: String, count: Int) {
        preferences.edit { putInt("estimate:$workspace:$id", count) }
    }

    @Composable
    fun Filters(tasks: List<TaskDailySummary>) {
        val count = tasks.count { isDone(it.task.id) }
        val remaining = tasks.count { !isDone(it.task.id) && !pinned(it.task.id) }
        FlowRow {
            TextButton(onClick = { searching = !searching; query = "" }) {
                Text(stringResource(if (searching) R.string.close_search else R.string.search_tasks))
            }
            if (remaining > 0) TextButton(onClick = {
                backlog = !backlog
                preferences.edit { putBoolean("backlog:$workspace", backlog) }
            }) {
                Text(catalogStringResource(R.string.task_backlog, if (backlog) "▾" else "▸", remaining))
            }
            if (count > 0) TextButton(onClick = { expanded = !expanded }) {
                Text(catalogStringResource(R.string.task_board_completed_section, if (expanded) "▾" else "▸", count))
            }
        }
        if (searching) OutlinedTextField(
            query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.search_tasks)) },
        )
    }

    fun visibleTasks(tasks: List<TaskDailySummary>): List<TaskDailySummary> {
        val rank = order.withIndex().associate { it.value to it.index }
        return tasks.filter {
            when {
                query.isNotBlank() -> it.task.title.contains(query.trim(), ignoreCase = true)
                isDone(it.task.id) -> expanded
                else -> pinned(it.task.id) || backlog
            }
        }.sortedWith(compareBy({ isDone(it.task.id) }, { !pinned(it.task.id) }, { rank[it.task.id] ?: Int.MAX_VALUE }))
    }

    fun Modifier.dragTask(id: String, tasks: List<TaskDailySummary>): Modifier {
        val ids = tasks.map { it.task.id }
        val highlight = if (target == id) background(Butter.copy(alpha = 0.22f)) else this
        return highlight.pointerInput(id, ids) {
            var position = 0f
            detectDragGesturesAfterLongPress(
                onDragStart = { point ->
                    position = (list.layoutInfo.visibleItemsInfo.find { it.key == id }?.offset ?: 0) + point.y
                },
                onDragCancel = { target = null },
                onDragEnd = {
                    target?.let { move(ids, id, it) }
                    target = null
                },
            ) { change, drag ->
                change.consume()
                position += drag.y
                target = list.layoutInfo.visibleItemsInfo.find {
                    position >= it.offset && position < it.offset + it.size
                }?.key as? String
            }
        }
    }

    private fun move(ids: List<String>, id: String, to: String) {
        if (id == to || to !in ids || isDone(id) != isDone(to) || pinned(id) != pinned(to)) return
        order = ids.toMutableList().apply {
            remove(id)
            add(ids.indexOf(to), id)
        } + order.filterNot { it in ids }
        preferences.edit { putString(orderKey, order.joinToString(",")) }
    }
}
