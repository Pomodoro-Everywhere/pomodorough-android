package me.egigoka.pomodorough.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import kotlinx.coroutines.delay
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus

internal fun runningDeadline(timer: CanonicalTimer): Instant? {
    if (timer.status != TimerStatus.Running) return null
    return timerAnchor(timer)?.plusMillis(timer.plannedDurationMs - timer.elapsedAtAnchorMs)
}

internal fun upcomingBreak(state: TimerHeroState, end: Instant, now: Instant, zone: ZoneId): String? {
    if (state.timer?.phase != TimerPhase.Focus || state.settings.selectedPhase != TimerPhase.Focus) return null
    if (end.atZone(zone).toLocalDate() != now.atZone(zone).toLocalDate()) return null
    return state.skipDestinationPhase?.takeIf { it == TimerPhase.ShortBreak || it == TimerPhase.LongBreak }
}

@Composable
internal fun TimerEndHint(state: TimerHeroState, color: Color) {
    val timer = state.timer ?: return
    val end = runningDeadline(timer) ?: return
    val expired by produceState(false, end) {
        value = false
        delay(end.toEpochMilli() - System.currentTimeMillis())
        value = true
    }
    val now = Instant.now()
    if (expired || !end.isAfter(now)) {
        if (timer.isOpenEndedFocus) {
            Text(
                stringResource(R.string.flow_zero_alert),
                Modifier.fillMaxWidth(),
                color,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        return
    }
    val time = DateFormat.getTimeFormat(LocalContext.current).format(Date.from(end))
    val next = upcomingBreak(state, end, now, ZoneId.systemDefault())
    val hint = if (next == null) stringResource(R.string.timer_ends_at, time)
    else stringResource(R.string.timer_ends_at_next, time, phaseLabel(next))
    Text(hint, Modifier.fillMaxWidth(), color, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
}
