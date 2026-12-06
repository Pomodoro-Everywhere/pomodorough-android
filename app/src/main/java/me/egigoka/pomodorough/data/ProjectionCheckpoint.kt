package me.egigoka.pomodorough.data

import java.time.Instant

/**
 * R55-AV18: a Shared Core `projection.checkpoint.v1` result for a signed-out
 * centralized queue.
 *
 * A signed-out device never receives acknowledgements, so every pending row
 * stays for a later bootstrap upload. Without a checkpoint each projection
 * replays every row and each tap costs more than the last. [base] already
 * contains the [folded] rows, so a projection that passes the check in
 * [reduce] replays only the other rows.
 *
 * Core keeps the projection equal only under two premises for rows that were
 * not part of a checkpoint call: (P) they sort after every folded row of their
 * domain, and timer commands and task operations do not happen before a folded
 * one; (P2) timer commands name the checkpoint's canonical timer or a timer no
 * folded session used. [kept] rows were passed to Core but not folded, so Core
 * already covers them. Any row outside these rules, any changed or missing
 * folded or kept row, or a base that no longer matches [source] makes
 * [reduce] return null, and the caller replays the full queue.
 *
 * Duration operations are never folded. The repository writes projected
 * durations and the selected task back into its base, so [reduce] takes
 * durations from the current base and compares the selected task only when
 * no selection row is queued.
 */
internal data class ProjectionCheckpoint(
    val source: CoreProjectionBase,
    val base: CoreProjectionBase,
    val folded: CoreProjectionPending,
    val kept: CoreProjectionPending,
) {
    /** Which projection the caller runs. */
    enum class Scope {
        /** Every queue. */
        Projection,

        /** Every queue except timer commands, which the caller leaves out. */
        Preferences,
    }

    /**
     * The base and queues to project instead of [current] and [pending], or
     * null when this checkpoint does not cover them.
     */
    fun reduce(
        current: CoreProjectionBase,
        pending: CoreProjectionPending,
        scope: Scope = Scope.Projection,
    ): CoreProjectionRequestParts? {
        val selectionQueued = pending.selectedTaskOperations.isNotEmpty()
        if (!sourceMatches(current, selectionQueued)) return null
        val latest = latestFoldedTime() ?: return null
        val commands = if (scope == Scope.Projection) {
            retained(pending.commands, folded.commands, kept.commands, latest, ::commandClock)
                ?.takeIf { commandsNameLiveTimers(it) }
                ?: return null
        } else {
            emptyList()
        }
        val tasks = retained(
            pending.taskOperations, folded.taskOperations, kept.taskOperations, latest, ::taskClock,
        )
        val autoStart = retained(
            pending.autoStartOperations, folded.autoStartOperations, kept.autoStartOperations, latest,
            ::autoStartClock,
        )
        val selected = retained(
            pending.selectedTaskOperations, folded.selectedTaskOperations, kept.selectedTaskOperations, latest,
            ::selectedClock,
        )
        if (tasks == null || autoStart == null || selected == null) return null
        return CoreProjectionRequestParts(
            base = base.copy(durationsMs = current.durationsMs),
            pending = CoreProjectionPending(
                commands = commands,
                taskOperations = tasks,
                durationOperations = pending.durationOperations,
                autoStartOperations = autoStart,
                selectedTaskOperations = selected,
            ),
        )
    }

    /** Folded plus kept rows: what a later checkpoint call must cover again. */
    fun coveredCount(): Int = folded.size() + kept.size()

    private fun sourceMatches(current: CoreProjectionBase, selectionQueued: Boolean): Boolean =
        current.canonicalTimer == source.canonicalTimer &&
            current.history == source.history &&
            current.tasks == source.tasks &&
            current.autoStartBreaks == source.autoStartBreaks &&
            // With no selection row at all, both replays keep the base
            // selection, so it must not have moved since the fold.
            (selectionQueued || current.selectedTaskId == source.selectedTaskId)

    /**
     * Rows of one domain after removing folded rows. Returns null when a
     * folded or kept row changed or is missing, or when another row breaks
     * (P).
     */
    private fun <T> retained(
        pending: List<DeviceOperation<T>>,
        folded: List<DeviceOperation<T>>,
        kept: List<DeviceOperation<T>>,
        latest: FoldedTime,
        clock: (DeviceOperation<T>) -> ItemClock,
    ): List<DeviceOperation<T>>? {
        val byId = pending.associateBy { clock(it).id }
        if (byId.size != pending.size) return null
        if (folded.any { byId[clock(it).id] != it } || kept.any { byId[clock(it).id] != it }) return null
        val foldedIds = folded.mapTo(HashSet()) { clock(it).id }
        val keptIds = kept.mapTo(HashSet()) { clock(it).id }
        val newest = folded.map(clock).maxWithOrNull(ItemClock.Order)
        val later = pending.filter { clock(it).id !in foldedIds && clock(it).id !in keptIds }
        if (later.any { !latest.allows(clock(it), newest) }) return null
        return pending.filter { clock(it).id !in foldedIds }
    }

    private fun commandsNameLiveTimers(retained: List<DeviceOperation<TimerCommand>>): Boolean {
        val keptIds = kept.commands.mapTo(HashSet()) { it.value.id }
        val foldedTimers = buildSet {
            source.canonicalTimer?.let { add(it.id) }
            source.history.forEach { add(it.timerId) }
            base.history.forEach { add(it.timerId) }
            folded.commands.forEach { add(it.value.timerId) }
        }
        val canonical = base.canonicalTimer?.id
        return retained.all { command ->
            command.value.id in keptIds || command.value.timerId == canonical ||
                command.value.timerId !in foldedTimers
        }
    }

    private fun latestFoldedTime(): FoldedTime? {
        val times = folded.commands.map { it.value.occurredAt } +
            folded.taskOperations.map { it.value.occurredAt }
        val parsed = times.map { parseInstant(it) ?: return null }
        return FoldedTime(parsed.maxOrNull())
    }

    /** The newest `occurredAt` among folded timer commands and task operations. */
    private class FoldedTime(private val latest: Instant?) {
        fun allows(item: ItemClock, newestFolded: ItemClock?): Boolean {
            if (newestFolded != null && ItemClock.Order.compare(item, newestFolded) <= 0) return false
            if (!item.timed || latest == null) return true
            val occurredAt = parseInstant(item.occurredAt) ?: return false
            return occurredAt >= latest
        }
    }
}

internal data class CoreProjectionRequestParts(
    val base: CoreProjectionBase,
    val pending: CoreProjectionPending,
)

/** The clock Core sorts a pending row by, plus its `occurredAt`. */
internal data class ItemClock(
    val wallMs: Long,
    val counter: Long,
    val deviceId: String,
    val id: String,
    val occurredAt: String,
    /** Timer commands and task operations: the rows whose time Core reads. */
    val timed: Boolean,
) {
    companion object {
        /** Core's `(hlcWallMs, hlcCounter, deviceId, id)` order; strings by UTF-8 bytes. */
        val Order = Comparator<ItemClock> { left, right ->
            compareValues(left.wallMs, right.wallMs).takeUnless { it == 0 }
                ?: compareValues(left.counter, right.counter).takeUnless { it == 0 }
                ?: SyncWireBounds.compareUtf8(left.deviceId, right.deviceId).takeUnless { it == 0 }
                ?: SyncWireBounds.compareUtf8(left.id, right.id)
        }
    }
}

internal fun commandClock(item: DeviceOperation<TimerCommand>) = item.value.let {
    ItemClock(it.hlcWallMs, it.hlcCounter, item.deviceId, it.id, it.occurredAt, timed = true)
}

internal fun taskClock(item: DeviceOperation<TaskOperation>) = item.value.let {
    ItemClock(it.hlcWallMs, it.hlcCounter, item.deviceId, it.id, it.occurredAt, timed = true)
}

internal fun durationClock(item: DeviceOperation<DurationOperation>) = item.value.let {
    ItemClock(it.hlcWallMs, it.hlcCounter, item.deviceId, it.id, it.occurredAt, timed = false)
}

internal fun autoStartClock(item: DeviceOperation<AutoStartOperation>) = item.value.let {
    ItemClock(it.hlcWallMs, it.hlcCounter, item.deviceId, it.id, it.occurredAt, timed = false)
}

internal fun selectedClock(item: DeviceOperation<SelectedTaskOperation>) = item.value.let {
    ItemClock(it.hlcWallMs, it.hlcCounter, item.deviceId, it.id, it.occurredAt, timed = false)
}

internal fun CoreProjectionPending.size(): Int =
    commands.size + taskOperations.size + durationOperations.size +
        autoStartOperations.size + selectedTaskOperations.size

private fun parseInstant(value: String): Instant? = runCatching { Instant.parse(value) }.getOrNull()
