package me.egigoka.pomodorough.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.NoticeAction
import me.egigoka.pomodorough.data.SyncStatus
import me.egigoka.pomodorough.data.iroh.IrohConnectionStatus
import me.egigoka.pomodorough.data.iroh.ReplicationMode

/**
 * DESIGN §4: the only sync states the screen speaks about, highest first. Synced,
 * syncing, retrying and offline with a queue say nothing outside the Sync tab.
 * "This version is too old for the server" has no case: neither the server nor this
 * client reports a version floor yet.
 */
internal enum class SyncAttention { SignInExpired, ChoiceNeeded, ChangeRefused, StorageFailed, ChangesWaiting }

internal const val ChangesWaitingLimitMs = 24L * 60L * 60L * 1000L

internal fun syncAttention(state: AppState, nowMs: Long): SyncAttention? = when {
    signInExpired(state) -> SyncAttention.SignInExpired
    state.historyResolution != null || state.accountSwitch != null -> SyncAttention.ChoiceNeeded
    changeRefused(state) -> SyncAttention.ChangeRefused
    state.localStorageReadFailed || state.localAccountResetRequired -> SyncAttention.StorageFailed
    syncRouteActive(state) && changesWaiting(state.oldestPendingAtMs, nowMs) -> SyncAttention.ChangesWaiting
    else -> null
}

private fun syncRouteActive(state: AppState): Boolean =
    state.network.mode == ReplicationMode.IROH ||
        (state.network.mode == ReplicationMode.CENTRALIZED && state.authStatus == AuthStatus.SignedIn)

// An expired or failed sign-in leaves the account signed out with a sign-in retry notice.
internal fun signInExpired(state: AppState): Boolean =
    state.network.mode == ReplicationMode.CENTRALIZED &&
        state.authStatus == AuthStatus.SignedOut && state.notice != null &&
        state.noticeAction == NoticeAction.RetrySignIn

private fun changeRefused(state: AppState): Boolean =
    state.conflict != null || state.completionSyncError || state.planSyncError ||
        state.syncStatus == SyncStatus.Conflict ||
        (state.network.mode == ReplicationMode.IROH && state.network.status == IrohConnectionStatus.CONFLICT)

internal fun changesWaiting(oldestPendingAtMs: Long?, nowMs: Long): Boolean =
    oldestPendingAtMs != null && nowMs - oldestPendingAtMs > ChangesWaitingLimitMs

/** Re-reads the clock once when the oldest queued change crosses the 24-hour limit. */
@Composable
internal fun rememberSyncAttention(state: AppState): SyncAttention? {
    val oldest = if (syncRouteActive(state)) state.oldestPendingAtMs else null
    var now by remember(oldest) { mutableLongStateOf(System.currentTimeMillis()) }
    if (oldest != null && !changesWaiting(oldest, now)) {
        LaunchedEffect(oldest) {
            delay(oldest + ChangesWaitingLimitMs - now + 1)
            now = System.currentTimeMillis()
        }
    }
    return syncAttention(state, now)
}

/** One sentence and one action, in the page flow below the top bar. */
@Composable
internal fun SyncAttentionCard(message: String, actionLabel: String, onAction: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = contentColorForContainer(MaterialTheme.colorScheme.tertiaryContainer),
        shape = MaterialTheme.shapes.large,
    ) {
        Column(Modifier.padding(start = 18.dp, top = 14.dp, end = 8.dp, bottom = 6.dp)) {
            Text(message, Modifier.padding(end = 10.dp), style = MaterialTheme.typography.bodyLarge)
            TextButton(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(actionLabel, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

internal fun showsSyncQueueSummary(state: AppState): Boolean =
    state.network.mode != ReplicationMode.OFFLINE

/** Settings → Sync: the calm states the main screen no longer shows. */
@Composable
internal fun SyncSummary(state: AppState, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        Text(syncLabel(state), style = MaterialTheme.typography.titleMedium)
        if (showsSyncQueueSummary(state)) {
            state.lastSyncAtMs?.let { at ->
                val time = DateUtils.formatDateTime(
                    LocalContext.current,
                    at,
                    DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH,
                )
                Text(stringResource(R.string.last_synced_at, time), style = MaterialTheme.typography.bodyMedium)
            }
            Text(queueSizeLabel(state.pendingCount), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun queueSizeLabel(count: Int): String =
    if (count == 0) {
        stringResource(R.string.nothing_waiting_to_sync)
    } else {
        catalogPluralStringResource(R.plurals.waiting_to_sync, count, count)
    }

/** The card a sync attention puts in the page flow. Sign-in uses the notice card it already has. */
internal enum class SyncMessage { Conflict, CompletionRefused, PlanRefused, ChangesWaiting }

internal fun syncMessage(state: AppState, attention: SyncAttention?): SyncMessage? = when (attention) {
    SyncAttention.ChangeRefused -> when {
        state.conflict != null -> SyncMessage.Conflict
        state.completionSyncError -> SyncMessage.CompletionRefused
        state.planSyncError -> SyncMessage.PlanRefused
        else -> null
    }
    SyncAttention.ChangesWaiting -> SyncMessage.ChangesWaiting
    else -> null
}

@Composable
internal fun SyncMessageCard(message: SyncMessage, actions: TimerContentActions, modifier: Modifier = Modifier) {
    when (message) {
        SyncMessage.Conflict -> ConflictCard(
            actions.onDismissConflict,
            modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        )
        SyncMessage.CompletionRefused -> SyncAttentionCard(
            stringResource(R.string.completion_sync_error),
            stringResource(R.string.retry),
            actions.onSyncNow,
            modifier,
        )
        SyncMessage.PlanRefused -> SyncAttentionCard(
            stringResource(R.string.plan_sync_error),
            stringResource(R.string.retry),
            actions.onSyncNow,
            modifier,
        )
        SyncMessage.ChangesWaiting -> SyncAttentionCard(
            stringResource(R.string.changes_waiting_more_than_a_day),
            stringResource(R.string.sync_now),
            actions.onSyncNow,
            modifier,
        )
    }
}
