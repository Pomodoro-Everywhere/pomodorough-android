package me.egigoka.pomodorough.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.TaskDailySummary

/** Presentation only. Sync owns the task identities and session history. */
internal class TaskBoard(context: Context, private val list: LazyListState) {
    private val preferences = context.getSharedPreferences("task-board", Context.MODE_PRIVATE)
    private var order by mutableStateOf(preferences.getString("order", null)?.split(",").orEmpty())
    private var completed by mutableStateOf(preferences.getStringSet("completed", null).orEmpty().toSet())
    private var expanded by mutableStateOf(false)
    private var target by mutableStateOf<String?>(null)

    fun isDone(id: String) = id in completed

    fun toggle(id: String) {
        completed = if (isDone(id)) completed - id else completed + id
        preferences.edit { putStringSet("completed", completed) }
        expanded = false
    }

    fun completedToggle(scope: LazyListScope, tasks: List<TaskDailySummary>) {
        val count = tasks.count { isDone(it.task.id) }
        if (count > 0) scope.item {
            TextButton(onClick = { expanded = !expanded }) {
                val arrow = if (expanded) "▾" else "▸"
                Text("$arrow ${stringResource(R.string.completed)} ($count)")
            }
        }
    }

    fun visibleTasks(tasks: List<TaskDailySummary>): List<TaskDailySummary> {
        val rank = order.withIndex().associate { it.value to it.index }
        return tasks.filter { expanded || !isDone(it.task.id) }
            .sortedWith(compareBy({ isDone(it.task.id) }, { rank[it.task.id] ?: Int.MAX_VALUE }))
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
        if (id == to || to !in ids || isDone(id) != isDone(to)) return
        order = ids.toMutableList().apply {
            remove(id)
            add(ids.indexOf(to), id)
        } + order.filterNot { it in ids }
        preferences.edit { putString("order", order.joinToString(",")) }
    }
}
