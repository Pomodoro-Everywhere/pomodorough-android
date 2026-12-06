package me.egigoka.pomodorough.data

import java.time.Instant
import kotlinx.serialization.Serializable

/** R55-AV27: `projection.applyDelta.v1` response carrying only the delta history rows. */
@Serializable
internal data class CoreProjectionDeltaResult(
    val canonicalTimer: CanonicalTimer?,
    val historyDelta: List<HistoryItem>,
    val tasks: List<FocusTask>,
    val durationsMs: DurationsMs,
    val autoStartBreaks: Boolean,
    val selectedTaskId: String?,
    val timerOutcomes: Map<String, CoreTimerOutcome>,
    val winningOperationIds: CoreWinningOperationIds,
)

/** R55-AV27: `projection.checkpointDelta.v1` checkpoint state without the full history array. */
@Serializable
internal data class CoreCheckpointDeltaBase(
    val canonicalTimer: CanonicalTimer? = null,
    val tasks: List<FocusTask> = emptyList(),
    val durationsMs: DurationsMs = DurationsMs(),
    val autoStartBreaks: Boolean = false,
    val selectedTaskId: String? = null,
)

/** R55-AV27: `projection.checkpointDelta.v1` response. */
@Serializable
internal data class CoreCheckpointDeltaResult(
    val checkpoint: CoreCheckpointDeltaBase,
    val historyDelta: List<HistoryItem>,
    val folded: CoreCheckpointFoldedIds,
)

internal data class PartitionedHistory(
    val relevant: List<HistoryItem>,
    val untouched: List<HistoryItem>,
)

/**
 * R55-AV27: partitions `base.history` into rows a delta Core call needs versus
 * already-canonical untouched rows, and merges `historyDelta` back in Core's
 * `(endedAt DESC, timerId ASC)` order.
 */
internal object CoreHistoryDelta {
    private const val CoreMinDurationMs = 60_000L
    private const val CoreMaxDurationMs = 14_400_000L
    private val TerminalStatuses = setOf(
        TimerStatus.Completed,
        TimerStatus.Cancelled,
        TimerStatus.Superseded,
    )

    fun canUseDelta(base: CoreProjectionBase, pending: CoreProjectionPending): Boolean =
        pending.taskOperations.none { it.value.type == TaskOperationType.Rename } &&
            hasUniqueHistoryKeys(base.history)

    fun partition(base: CoreProjectionBase, pending: CoreProjectionPending): PartitionedHistory {
        val keys = relevantKeys(base, pending)
        val relevant = ArrayList<HistoryItem>()
        val untouched = ArrayList<HistoryItem>(base.history.size)
        for (item in base.history) {
            if (item.timerId in keys || item.id in keys || !canKeepUntouched(item)) {
                relevant.add(item)
            } else {
                untouched.add(item)
            }
        }
        return PartitionedHistory(relevant = relevant, untouched = untouched)
    }

    fun merge(
        baseHistory: List<HistoryItem>,
        partitioned: PartitionedHistory,
        delta: List<HistoryItem>,
    ): List<HistoryItem> {
        if (partitioned.untouched.isEmpty()) return delta
        if (delta == partitioned.relevant && isCanonicalOrder(baseHistory)) return baseHistory
        val merged = ArrayList<Pair<HistoryItem, Instant>>(partitioned.untouched.size + delta.size)
        for (item in partitioned.untouched) merged.add(item to endedInstant(item))
        for (item in delta) merged.add(item to endedInstant(item))
        merged.sortWith(IndexedHistoryOrder)
        return merged.map { it.first }
    }

    private fun relevantKeys(base: CoreProjectionBase, pending: CoreProjectionPending): Set<String> =
        buildSet(pending.commands.size + 1) {
            base.canonicalTimer?.let { add(it.id) }
            pending.commands.forEach { add(it.value.timerId) }
        }

    private fun hasUniqueHistoryKeys(history: List<HistoryItem>): Boolean {
        val ids = HashSet<String>(history.size)
        val timerIds = HashSet<String>(history.size)
        for (item in history) {
            if (!ids.add(item.id) || !timerIds.add(item.timerId)) return false
        }
        return true
    }

    // Only already-normalized rows produced by Core >= 0.55.0 stay untouched;
    // legacy rows (missing elapsedMs, pending flag, non-UTC timestamps, or
    // malformed entries) route into relevantHistory so Core normalizes or
    // rejects them identically to projection.apply.v2.
    private fun canKeepUntouched(item: HistoryItem): Boolean {
        if (item.pending || item.id.isBlank() || item.timerId.isBlank()) return false
        if (item.phase !in TimerPhase.all || item.status !in TerminalStatuses) return false
        if (item.plannedDurationMs !in CoreMinDurationMs..CoreMaxDurationMs) return false
        val elapsed = item.elapsedMs ?: return false
        if (elapsed !in 0..item.plannedDurationMs) return false
        val endedAt = item.endedAt ?: return false
        if (!endedAt.endsWith("Z") || parseInstant(endedAt) == null) return false
        return if (item.status == TimerStatus.Completed) {
            item.completedAt == endedAt
        } else {
            item.completedAt == null
        }
    }

    private fun isCanonicalOrder(history: List<HistoryItem>): Boolean {
        if (history.size < 2) return true
        var previousInstant = endedInstant(history[0])
        var previousTimerId = history[0].timerId
        for (index in 1 until history.size) {
            val current = history[index]
            val currentInstant = endedInstant(current)
            val timeCmp = currentInstant.compareTo(previousInstant)
            if (timeCmp > 0) return false
            if (timeCmp == 0 && SyncWireBounds.compareUtf8(previousTimerId, current.timerId) > 0) {
                return false
            }
            previousInstant = currentInstant
            previousTimerId = current.timerId
        }
        return true
    }

    private fun endedInstant(item: HistoryItem): Instant =
        item.endedAt?.let(::parseInstant) ?: Instant.EPOCH

    private fun parseInstant(value: String): Instant? = runCatching { Instant.parse(value) }.getOrNull()

    private val IndexedHistoryOrder = Comparator<Pair<HistoryItem, Instant>> { left, right ->
        right.second.compareTo(left.second).takeUnless { it == 0 }
            ?: SyncWireBounds.compareUtf8(left.first.timerId, right.first.timerId)
    }
}
