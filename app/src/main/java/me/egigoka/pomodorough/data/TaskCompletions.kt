package me.egigoka.pomodorough.data

import android.content.Context
import android.content.SharedPreferences
import java.io.IOException
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class TaskCompletion(val taskId: String, val done: Boolean, val editId: String, val updatedAtMs: Long)

@Serializable
data class TaskCompletionRequest(val changes: List<TaskCompletion>)

@Serializable
data class TaskCompletionResponse(val completions: List<TaskCompletion>)

private const val MAX_COMPLETION_TIME = 9_007_199_254_740_991L

private fun canonicalUuid(value: String, version: Int): Boolean {
    val id = UUID.fromString(value)
    return id.toString() == value && id.variant() == 2 && id.version() == version
}

private fun TaskCompletion.validateWinner(previous: TaskCompletion?) {
    require(canonicalUuid(taskId, 8) && canonicalUuid(editId, 4))
    require(updatedAtMs in 0..MAX_COMPLETION_TIME && (updatedAtMs != 0L || done))
    if (previous == null) return
    if (previous.editId == editId) {
        require(this == previous)
    } else {
        require(updatedAtMs > previous.updatedAtMs || updatedAtMs == previous.updatedAtMs && editId > previous.editId)
    }
}

@Serializable
internal data class TaskCompletionJournal(
    val incarnation: String? = null,
    val flags: Map<String, TaskCompletion> = emptyMap(),
    val waiting: Set<String> = emptySet(),
) {
    val completed get() = flags.values.filter { it.done }.mapTo(mutableSetOf()) { it.taskId }

    fun edit(id: String, done: Boolean, timestamp: Long): TaskCompletionJournal {
        // A local edit follows the last observed version even after a clock rollback.
        val previous = flags[id]?.updatedAtMs ?: 0L
        if (previous >= MAX_COMPLETION_TIME || timestamp > MAX_COMPLETION_TIME) {
            throw IOException("Task completion timestamp exceeds the protocol limit")
        }
        val change = TaskCompletion(id, done, UUID.randomUUID().toString(), maxOf(timestamp, previous + 1))
        return copy(flags = flags + (id to change), waiting = waiting + id)
    }

    fun migrate(ids: Set<String>): TaskCompletionJournal {
        val imported = (ids - flags.keys).associateWith { TaskCompletion(it, true, UUID.randomUUID().toString(), 0L) }
        return copy(flags = flags + imported, waiting = waiting + imported.keys)
    }

    fun bind(account: String) = when (incarnation) {
        null -> copy(incarnation = account)
        account -> this
        else -> TaskCompletionJournal(incarnation = account)
    }

    fun request(tasks: Set<String>) = TaskCompletionRequest(
        waiting.asSequence().filter { it in tasks }.take(256).map { flags.getValue(it) }.toList(),
    )

    // Core on the server settles concurrent edits. Only retire a submitted edit if the
    // server returned its task and the user did not change it again during the request.
    fun receive(sent: TaskCompletionRequest, response: TaskCompletionResponse): TaskCompletionJournal {
        val account = response.completions.associateBy { it.taskId }
        require(account.size == response.completions.size)
        val submitted = sent.changes.associateBy { it.taskId }
        account.forEach { (id, item) ->
            // The server cannot have seen a newer local edit made during this request.
            val local = flags[id]
            if (local?.editId == item.editId) require(item == local)
            item.validateWinner(submitted[id] ?: local?.takeUnless { id in waiting })
        }
        val confirmed = sent.changes.filter { it.taskId in account && flags[it.taskId] == it }
        val pending = waiting - confirmed.map { it.taskId }.toSet()
        return copy(flags = account + flags.filterKeys { it in pending }, waiting = pending)
    }
}

/** Only accessed under the workspace lock. A single write persists the flags and the outbox. */
internal class TaskCompletionStore(private val preferences: SharedPreferences) {
    private var key = ""
    var journal = TaskCompletionJournal()
        private set

    /** The saved marks of a workspace that is not open here. */
    fun saved(scope: String): List<TaskCompletion> = preferences.getString("completion:$scope", null)
        ?.let { Json.decodeFromString<TaskCompletionJournal>(it).flags.values.toList() }
        .orEmpty()

    fun open(scope: String, tasks: List<FocusTask>, adoptLocal: Boolean = false, reset: Boolean = false) {
        val nextKey = "completion:$scope"
        val saved = preferences.getString(nextKey, null)
        val previous = when {
            reset -> TaskCompletionJournal()
            adoptLocal && key.startsWith("completion:device:") && nextKey != key -> journal
            saved != null -> Json.decodeFromString<TaskCompletionJournal>(saved)
            else -> TaskCompletionJournal()
        }
        val old = preferences.getStringSet("completed", null)
        val migrated = if (reset || old.isNullOrEmpty()) previous else {
            previous.migrate(old.intersect(tasks.map { it.id }.toSet()))
        }
        if (old != null || reset || migrated != previous || adoptLocal && nextKey != key) {
            val editor = preferences.edit().remove("completed")
            if (adoptLocal && key.startsWith("completion:device:")) editor.remove(key)
            persist(editor, nextKey, migrated)
        }
        key = nextKey
        journal = migrated
    }

    fun save(value: TaskCompletionJournal) {
        if (value == journal) return
        require(key.isNotEmpty())
        persist(preferences.edit(), key, value)
        journal = value
    }

    fun installEventLogCompletions(completions: List<TaskCompletion>, liveTaskIds: Set<String>) {
        if (key.isEmpty()) return
        val flags = completions.filter { it.taskId in liveTaskIds }.associateBy { it.taskId }
        save(journal.copy(flags = flags, waiting = emptySet()))
    }

    fun clear() {
        if (!preferences.edit().remove(key).remove("completed").commit()) {
            throw IOException("Could not clear task completions")
        }
        key = ""
        journal = TaskCompletionJournal()
    }

    private fun persist(editor: SharedPreferences.Editor, name: String, value: TaskCompletionJournal) {
        if (!editor.putString(name, Json.encodeToString(value)).commit()) {
            throw IOException("Could not save task completions")
        }
    }

    companion object {
        fun of(context: Context) =
            TaskCompletionStore(context.getSharedPreferences("task-board", Context.MODE_PRIVATE))
    }
}
