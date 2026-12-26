package me.egigoka.pomodorough.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.NoticeAction
import me.egigoka.pomodorough.launchNotificationSettings

internal const val SettingsScreenTag = "settingsScreen"

@Composable
internal fun SettingsScreen(
    state: AppState,
    actions: TimerScreenActions,
    contentActions: TimerContentActions,
    ui: TimerScreenUiState,
    mutationsEnabled: Boolean,
    padding: PaddingValues,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val signInNotice = state.notice?.takeIf { state.noticeAction == NoticeAction.RetrySignIn }
    LaunchedEffect(signInNotice) {
        if (signInNotice != null) ui.settingsListState.scrollToItem(0)
    }
    val settingsActions = actions.copy(onSignIn = {
        // An identical retry failure may not trigger another state emission.
        if (signInNotice != null) scope.launch { ui.settingsListState.scrollToItem(0) }
        actions.onSignIn()
    })
    Box(
        modifier = Modifier.fillMaxSize().scaffoldContentAboveKeyboard(padding),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            state = ui.settingsListState,
            modifier = Modifier.widthIn(max = SecondaryTabMaxWidth).fillMaxSize().testTag(SettingsScreenTag),
            contentPadding = PaddingValues(bottom = tabListBottomPadding(ui)),
        ) {
            item(key = "settings_bar") { SubRouteTopBar(stringResource(R.string.settings), onBack) }
            settingsMessages(state, contentActions)
            settingsBodyItems(state, settingsActions, ui, mutationsEnabled) {
                launchNotificationSettings(context.packageName) { context.startActivity(it) }
            }
        }
    }
}

private fun LazyListScope.settingsMessages(state: AppState, contentActions: TimerContentActions) {
    item(key = "settings_sync_message") {
        syncMessage(state, rememberSyncAttention(state))?.let {
            SyncMessageCard(it, contentActions, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }
    }
    state.notice?.let { notice ->
        item(key = "settings_notice") {
            NoticeCard(
                notice,
                contentActions.onDismissNotice,
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                noticeRetry(state, contentActions),
            )
        }
    }
}

private fun LazyListScope.settingsBodyItems(
    state: AppState,
    actions: TimerScreenActions,
    ui: TimerScreenUiState,
    mutationsEnabled: Boolean,
    onOpenNotifications: () -> Unit,
) {
    item(key = "settings_alerts") {
        TextButton(
            onClick = onOpenNotifications,
            modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.alert_settings)) }
    }
    item(key = "settings_pattern") {
        PatternSection(
            state.settings, state.timer, mutationsEnabled,
            actions.onSelectPhase, actions.onChangeDuration, actions.onSetAutoStart,
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
    item(key = "settings_account") {
        SettingsAccountCard(state, actions, ui.dialogs, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    }
    item(key = "settings_network") {
        NetworkSection(
            state, mutationsEnabled, networkActions(actions), ui.roomNameDraft,
            actions.joinInviteDraft, actions.onJoinInviteChange,
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            joinInviteFailed = actions.joinInviteFailed,
        )
    }
}

@Composable
private fun SettingsAccountCard(
    state: AppState,
    actions: TimerScreenActions,
    dialogs: TimerDialogState,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.account_sync),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            SettingsAccountStatus(state, actions, dialogs)
            if (state.completionSyncError) {
                Text(stringResource(R.string.completion_sync_error), color = dangerTextColor())
            }
            if (state.planSyncError) {
                Text(stringResource(R.string.plan_sync_error), color = dangerTextColor())
            }
            if ((state.completionSyncError || state.planSyncError) && state.authStatus == AuthStatus.SignedIn) {
                TextButton(onClick = actions.onRefresh, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.retry))
                }
            }
        }
    }
}

@Composable
private fun SettingsAccountStatus(
    state: AppState,
    actions: TimerScreenActions,
    dialogs: TimerDialogState,
) {
    when (state.authStatus) {
        AuthStatus.SignedIn -> {
            val label = state.user?.email?.ifBlank { state.user.name }.orEmpty()
            if (label.isNotEmpty()) Text(label, style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = actions.onOpenPrivacy, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.privacy_policy))
                }
                TextButton(onClick = { dialogs.showLogout = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.sign_out))
                }
                TextButton(onClick = { dialogs.showDelete = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.delete_account), color = dangerTextColor())
                }
            }
        }
        AuthStatus.SigningIn -> Text(stringResource(R.string.signing_in_2))
        AuthStatus.Loading -> Text(stringResource(R.string.checking_account_2))
        AuthStatus.SignedOut -> {
            if (state.localAccountResetRequired) {
                OutlinedButton(onClick = { dialogs.showLocalReset = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.reset_local_account), color = dangerTextColor())
                }
            } else {
                Button(onClick = actions.onSignIn, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.sign_in))
                }
            }
        }
    }
}
