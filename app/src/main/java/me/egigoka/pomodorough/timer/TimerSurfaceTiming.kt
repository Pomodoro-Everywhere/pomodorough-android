package me.egigoka.pomodorough.timer

import java.time.Instant
import java.util.Locale
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.domain.TimerPresentation

/** Timer progress as shown by the home-screen widget and the Quick Settings tile. */
internal sealed interface TimerSurfaceTiming {
    data class Running(val endsAtMs: Long) : TimerSurfaceTiming

    /**
     * The timer is still running in stored state, but its planned end has passed. Only the Core
     * completes a timer (with trusted time), so a surface says the end passed instead of
     * offering Pause or claiming the timer ends at a time already behind it.
     */
    data class PlannedEndPassed(val plannedEndMs: Long) : TimerSurfaceTiming
    data class Paused(val remainingMs: Long) : TimerSurfaceTiming
    data object Idle : TimerSurfaceTiming

    companion object {
        fun from(timer: CanonicalTimer?, nowMs: Long): TimerSurfaceTiming {
            if (timer == null) return Idle
            val remainingMs = timer.plannedDurationMs - TimerPresentation.elapsedAt(timer, nowMs)
            return when (timer.status) {
                TimerStatus.Running -> running(timer, nowMs, remainingMs)
                TimerStatus.Paused -> Paused(remainingMs = remainingMs.coerceAtLeast(0))
                else -> Idle
            }
        }

        // Same presentation-clock rule as the repository's expiry pre-check: elapsed time at
        // now reaching the planned duration. Elapsed time is clamped there, so the planned end
        // comes from the anchor rather than from now.
        private fun running(timer: CanonicalTimer, nowMs: Long, remainingMs: Long): TimerSurfaceTiming {
            if (remainingMs > 0) return Running(endsAtMs = nowMs + remainingMs)
            val anchorMs = runCatching { Instant.parse(timer.anchorAt).toEpochMilli() }.getOrNull()
                ?: return PlannedEndPassed(plannedEndMs = nowMs)
            val elapsedAtAnchorMs = timer.elapsedAtAnchorMs.coerceIn(0, timer.plannedDurationMs)
            return PlannedEndPassed(plannedEndMs = anchorMs + timer.plannedDurationMs - elapsedAtAnchorMs)
        }

        /** Formats a duration as MM:SS, matching the in-app countdown. */
        fun formatClock(durationMs: Long): String {
            val totalSeconds = (durationMs.coerceAtLeast(0) + 999) / 1_000
            return String.format(Locale.ROOT, "%02d:%02d", totalSeconds / 60, totalSeconds % 60)
        }
    }
}
