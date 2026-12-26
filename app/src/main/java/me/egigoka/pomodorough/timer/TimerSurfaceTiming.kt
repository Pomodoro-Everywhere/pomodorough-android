package me.egigoka.pomodorough.timer

import java.time.Instant
import java.util.Locale
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.domain.TimerPresentation

/** Timer progress as shown by the home-screen widget and the Quick Settings tile. */
internal sealed interface TimerSurfaceTiming {
    data class Running(val endsAtMs: Long) : TimerSurfaceTiming

    /** DESIGN §7: open-ended focus past its plan, counting up toward the 4-hour limit. */
    data class Flowing(val overtimeMs: Long, val limitAtMs: Long) : TimerSurfaceTiming

    /**
     * The timer is still running in stored state, but its hard limit has passed. Only the Core
     * completes a timer (with trusted time), so a surface says the end passed instead of
     * offering Pause or claiming the timer ends at a time already behind it.
     */
    data class PlannedEndPassed(val plannedEndMs: Long) : TimerSurfaceTiming
    data class Paused(val remainingMs: Long) : TimerSurfaceTiming
    data class PausedFlow(val overtimeMs: Long) : TimerSurfaceTiming
    data object Idle : TimerSurfaceTiming

    companion object {
        fun from(timer: CanonicalTimer?, nowMs: Long): TimerSurfaceTiming {
            if (timer == null) return Idle
            val elapsedMs = TimerPresentation.elapsedAt(timer, nowMs)
            return when (timer.status) {
                TimerStatus.Running -> running(timer, nowMs, elapsedMs)
                TimerStatus.Paused -> paused(timer, elapsedMs)
                else -> Idle
            }
        }

        private fun paused(timer: CanonicalTimer, elapsedMs: Long): TimerSurfaceTiming {
            if (timer.isOpenEndedFocus && elapsedMs >= timer.plannedDurationMs) {
                return PausedFlow(overtimeMs = (elapsedMs - timer.plannedDurationMs).coerceAtLeast(0))
            }
            return Paused(remainingMs = (timer.plannedDurationMs - elapsedMs).coerceAtLeast(0))
        }

        private fun running(timer: CanonicalTimer, nowMs: Long, elapsedMs: Long): TimerSurfaceTiming {
            if (elapsedMs < timer.plannedDurationMs) {
                return Running(endsAtMs = nowMs + (timer.plannedDurationMs - elapsedMs))
            }
            if (timer.isOpenEndedFocus && elapsedMs < timer.elapsedLimitMs) {
                return Flowing(
                    overtimeMs = (elapsedMs - timer.plannedDurationMs).coerceAtLeast(0),
                    limitAtMs = nowMs + (timer.elapsedLimitMs - elapsedMs),
                )
            }
            val anchorMs = runCatching { Instant.parse(timer.anchorAt).toEpochMilli() }.getOrNull()
                ?: return PlannedEndPassed(plannedEndMs = nowMs)
            val limit = timer.elapsedLimitMs
            val elapsedAtAnchorMs = timer.elapsedAtAnchorMs.coerceIn(0, limit)
            return PlannedEndPassed(plannedEndMs = anchorMs + limit - elapsedAtAnchorMs)
        }

        /** Formats a duration as MM:SS, matching the in-app countdown. */
        fun formatClock(durationMs: Long): String {
            val totalSeconds = (durationMs.coerceAtLeast(0) + 999) / 1_000
            return String.format(Locale.ROOT, "%02d:%02d", totalSeconds / 60, totalSeconds % 60)
        }

        /** Formats overtime past zero as +MM:SS for flow mode. */
        fun formatOvertimeClock(overtimeMs: Long): String {
            val totalSeconds = overtimeMs.coerceAtLeast(0) / 1_000
            return String.format(Locale.ROOT, "+%02d:%02d", totalSeconds / 60, totalSeconds % 60)
        }
    }
}
