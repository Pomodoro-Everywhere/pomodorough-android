package me.egigoka.pomodorough.domain

import java.time.Instant
import java.time.ZoneId
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus

object TimerPresentation {
    fun occursOnLocalDay(
        timestamp: String?,
        reference: Instant,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        val instant = timestamp?.let { value -> runCatching { Instant.parse(value) }.getOrNull() }
            ?: return false
        return instant.atZone(zoneId).toLocalDate() == reference.atZone(zoneId).toLocalDate()
    }

    fun completedFocusCountForDay(
        history: List<HistoryItem>,
        reference: Instant = Instant.now(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Int = completedFocusForDay(history, reference, zoneId).count()

    internal fun completedFocusForDay(history: List<HistoryItem>, reference: Instant, zoneId: ZoneId): Sequence<HistoryItem> {
        val today = reference.atZone(zoneId).toLocalDate()
        return history.asSequence().filter { item ->
            if (item.status != TimerStatus.Completed || item.phase != TimerPhase.Focus) return@filter false
            val timestamp = item.completedAt ?: item.endedAt ?: return@filter false
            val instant = runCatching { Instant.parse(timestamp) }.getOrNull() ?: return@filter false
            instant.atZone(zoneId).toLocalDate() == today
        }
    }

    fun longBreakProgress(completedFocusCount: Int): Int =
        if (completedFocusCount <= 0) 0 else ((completedFocusCount - 1) % 4) + 1

    fun elapsedAt(timer: CanonicalTimer?, nowMs: Long = System.currentTimeMillis()): Long {
        if (timer == null) return 0
        val limit = timer.elapsedLimitMs
        var elapsed = timer.elapsedAtAnchorMs.coerceIn(0, limit)
        if (timer.status == TimerStatus.Running) {
            val anchorMs = runCatching { Instant.parse(timer.anchorAt).toEpochMilli() }.getOrNull()
            if (anchorMs != null) elapsed += (nowMs - anchorMs).coerceAtLeast(0)
        }
        return elapsed.coerceIn(0, limit)
    }

    fun isFlowPastPlan(timer: CanonicalTimer?, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (timer == null || !timer.isOpenEndedFocus) return false
        if (timer.status != TimerStatus.Running && timer.status != TimerStatus.Paused) return false
        return elapsedAt(timer, nowMs) >= timer.plannedDurationMs
    }
}
