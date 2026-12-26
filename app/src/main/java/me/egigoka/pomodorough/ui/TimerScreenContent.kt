package me.egigoka.pomodorough.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.NoticeAction
import me.egigoka.pomodorough.domain.TimerPresentation

@Composable
internal fun LandscapeTimerScreen(
    state: AppState,
    mutationsEnabled: Boolean,
    actions: TimerContentActions,
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LandscapeSidePanel(
            state,
            actions,
            Modifier.weight(LandscapeSidePanelWidthShare).fillMaxHeight(),
        )
        TimerHero(
            state = rememberTimerHeroState(state, mutationsEnabled),
            actions = actions.hero,
            landscape = true,
            modifier = Modifier
                .weight(1f - LandscapeSidePanelWidthShare)
                .fillMaxHeight()
                .padding(vertical = 8.dp),
        )
    }
}

@Composable
private fun LandscapeSidePanel(state: AppState, actions: TimerContentActions, modifier: Modifier) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).animateResize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state.localAccountResetRequired && state.authStatus != AuthStatus.SignedOut) {
            ResetLocalAccountButton(actions.header.onResetLocalAccount, Modifier.align(Alignment.End))
        }
        TimerScreenMessages(state, actions)
    }
}

private const val LandscapeSidePanelWidthShare = 0.4f

internal data class AppHeaderActions(
    val onSignIn: () -> Unit,
    val onLogout: () -> Unit,
    val onResetLocalAccount: () -> Unit,
)

internal data class TimerContentActions(
    val header: AppHeaderActions,
    val hero: TimerHeroActions,
    val onDismissConflict: () -> Unit,
    val onDismissNotice: () -> Unit,
    val onRetryNotice: (NoticeAction) -> Unit = {},
    val onSyncNow: () -> Unit = {},
)

// Null when the notice offers no retry, so the card shows Dismiss only.
internal fun noticeRetry(state: AppState, actions: TimerContentActions): (() -> Unit)? =
    state.noticeAction?.let { retry -> { actions.onRetryNotice(retry) } }

internal data class LocalDayKey(val day: LocalDate, val zone: ZoneId) {
    fun startOfDayInstant(): Instant = day.atStartOfDay(zone).toInstant()

    companion object {
        fun current(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()) =
            LocalDayKey(now.atZone(zone).toLocalDate(), zone)
    }
}

// Tracks local calendar date and time zone so day-scoped memos invalidate across
// midnight or zone changes even while state.history is unchanged (R56-A03).
@Composable
internal fun rememberLocalDayKey(
    now: () -> Instant = Instant::now,
    zoneId: () -> ZoneId = ZoneId::systemDefault,
): LocalDayKey {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentNow by rememberUpdatedState(now)
    val currentZone by rememberUpdatedState(zoneId)
    val observed = remember { mutableStateOf(LocalDayKey.current(now(), zoneId())) }
    DisposableEffect(context, lifecycleOwner) {
        val refresh = { observed.value = LocalDayKey.current(currentNow(), currentZone()) }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) = refresh()
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            context.unregisterReceiver(receiver)
        }
    }
    val current = LocalDayKey.current(now(), zoneId())
    SideEffect { if (observed.value != current) observed.value = current }
    return if (observed.value == current) observed.value else current
}

internal fun timerHeroState(
    state: AppState,
    mutationsEnabled: Boolean,
    reference: Instant = Instant.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
) = TimerHeroState(
    timer = state.timer,
    activeCompletionAlertTimerId = state.completionAlertTimerId,
    settings = state.settings,
    longBreakProgress = TimerPresentation.longBreakProgress(
        TimerPresentation.completedFocusCountForDay(state.history, reference, zoneId),
    ),
    ready = state.ready && mutationsEnabled,
    tasks = state.tasks,
    selectedTaskId = state.displayedTaskId(),
    mutationsEnabled = mutationsEnabled,
    skipDestinationPhase = state.skipDestinationPhase,
    nextBreakDurationMs = state.nextBreakDurationMs,
)

@Composable
internal fun rememberTimerHeroState(
    state: AppState,
    mutationsEnabled: Boolean,
    now: () -> Instant = Instant::now,
    zoneId: () -> ZoneId = ZoneId::systemDefault,
): TimerHeroState {
    val dayKey = rememberLocalDayKey(now, zoneId)
    val completed = remember(state.history, dayKey) {
        TimerPresentation.completedFocusForDay(state.history, dayKey.startOfDayInstant(), dayKey.zone)
            .map { it.timerId }.toList()
    }
    val longBreakProgress = TimerPresentation.longBreakProgress(completed.size)
    val firework = rememberFocusFirework(state, completed)
    return remember(
        state.timer,
        state.completionAlertTimerId,
        state.settings,
        longBreakProgress,
        firework,
        state.ready,
        state.tasks,
        state.selectedTaskId,
        mutationsEnabled,
        state.skipDestinationPhase,
        state.nextBreakDurationMs,
    ) {
        TimerHeroState(
            timer = state.timer,
            activeCompletionAlertTimerId = state.completionAlertTimerId,
            settings = state.settings,
            longBreakProgress = longBreakProgress,
            firework = firework,
            ready = state.ready && mutationsEnabled,
            tasks = state.tasks,
            selectedTaskId = state.displayedTaskId(),
            mutationsEnabled = mutationsEnabled,
            skipDestinationPhase = state.skipDestinationPhase,
            nextBreakDurationMs = state.nextBreakDurationMs,
        )
    }
}

@Composable
internal fun TimerScreenMessages(state: AppState, actions: TimerContentActions, modifier: Modifier = Modifier) {
    syncMessage(state, rememberSyncAttention(state))?.let { SyncMessageCard(it, actions, modifier) }
    state.notice?.let { NoticeCard(it, actions.onDismissNotice, modifier.fadeOnChange(it), noticeRetry(state, actions)) }
}

@Composable
internal fun ConflictCard(onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    MessageCard(
        title = stringResource(R.string.changes_resolved_on_another_device),
        message = stringResource(R.string.conflict_card_sentence),
        containerColor = Lavender,
        onDismiss = onDismiss,
        modifier = modifier,
    )
}

@Composable
internal fun ResetLocalAccountButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(onClick = onClick, modifier = modifier.heightIn(min = 48.dp)) {
        Text(
            stringResource(R.string.reset_local_account),
            color = dangerTextColor(),
            fontWeight = FontWeight.Bold,
        )
    }
}

/** True when DESIGN §4 has something for the user to fix; Settings carries the attention dot. */
internal val LocalSyncNeedsAttention = compositionLocalOf { false }

internal const val SyncAttentionBadgeTag = "syncAttentionBadge"
