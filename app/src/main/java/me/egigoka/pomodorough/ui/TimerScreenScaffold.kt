package me.egigoka.pomodorough.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlinx.coroutines.CancellationException
import me.egigoka.pomodorough.AppDestinationRoute
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AccountSwitchState
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.BootstrapStrategy
import me.egigoka.pomodorough.data.HistoryResolutionState
import me.egigoka.pomodorough.data.NoticeAction
import me.egigoka.pomodorough.data.PendingTaskDeletion
import me.egigoka.pomodorough.data.ResolutionRecovery
import me.egigoka.pomodorough.data.SyncStatus
import me.egigoka.pomodorough.data.WorkspacePreview

internal val LocalTimerImmersive = compositionLocalOf { false }
internal val LocalRevealTimerControls = compositionLocalOf<() -> Unit> { {} }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimerScreen(
    state: AppState,
    actions: TimerScreenActions,
    launchDestination: AppDestinationRoute? = null,
    onConsumeLaunchDestination: () -> Unit = {},
) {
    val ui = rememberTimerScreenUiState(state)
    LaunchedEffect(launchDestination) {
        if (launchDestination != null) {
            ui.activeRoute = launchDestination.toAppRoute()
            onConsumeLaunchDestination()
        }
    }
    CompletionHaptic(state.completionAlertTimerId)
    val mutationsEnabled = mutationsEnabled(state)
    BackHandler(enabled = ui.activeRoute != AppRoute.Today) { ui.activeRoute = AppRoute.Today }
    AutoDismissSeenNotice(state.notice, actions.onDismissNotice, offersRetry = state.noticeAction != null) {
        val choices = focusChoices(state, actions)
        ContinueWorkOffer(state, ui, actions, mutationsEnabled)
        val context = LocalContext.current
        val preferences = remember(context) { TimerPreferences(context) }
        FocusRain(preferences, state.timer)
        SessionTransition(state, ui, actions.taskEditing.pendingDeletion != null)
        CompositionLocalProvider(
            LocalTimerPreferences provides preferences,
            LocalApplyPreset provides actions.onApplyPreset,
            LocalSyncNeedsAttention provides (rememberSyncAttention(state) != null),
        ) {
            DeviceRoleScreen(state, timerContentActions(choices, ui.dialogs).hero, mutationsEnabled, preferences) {
                TimerScreenLayout(state, choices, ui, mutationsEnabled)
            }
        }
        TimerScreenDialogs(state, actions, ui)
    }
}

@Composable
private fun CompletionHaptic(completionAlertTimerId: String?) {
    val feedback = LocalHapticFeedback.current
    var previousAlert by remember { mutableStateOf(completionAlertTimerId) }
    LaunchedEffect(completionAlertTimerId) {
        if (completionAlertTimerId != null && completionAlertTimerId != previousAlert) {
            feedback.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        previousAlert = completionAlertTimerId
    }
}

internal class TimerDialogState {
    var showLogout by mutableStateOf(false)
    var showLocalReset by mutableStateOf(false)
    var showDelete by mutableStateOf(false)
    var deleteConfirmation by mutableStateOf("")
}

internal val TimerDialogSaver: Saver<TimerDialogState, Any> = listSaver(
    save = {
        listOf(
            it.showLogout,
            false,
            it.showLocalReset,
            it.showDelete,
            it.deleteConfirmation,
        )
    },
    restore = ::restoreTimerDialogState,
)

internal fun restoreTimerDialogState(saved: List<Any?>): TimerDialogState? {
    if (saved.size != 5) return null
    return TimerDialogState().apply {
        showLogout = saved[0] as? Boolean ?: return null
        if (saved[1] !is Boolean) return null
        showLocalReset = saved[2] as? Boolean ?: return null
        showDelete = saved[3] as? Boolean ?: return null
        deleteConfirmation = saved[4] as? String ?: return null
    }
}

internal data class TimerScreenUiState(
    val dialogs: TimerDialogState,
    private val activeRouteState: MutableState<AppRoute>,
    val confirmationStrategy: MutableState<BootstrapStrategy?>,
    val roomNameDraft: RoomNameDraftState,
    val snackbarHost: SnackbarHostState,
    val snackbarHeightPx: MutableIntState,
    val todayListState: LazyListState,
    val settingsListState: LazyListState,
) {
    var activeRoute by activeRouteState
}

@Composable
private fun rememberTimerScreenUiState(state: AppState): TimerScreenUiState {
    val dialogs = rememberSaveable(saver = TimerDialogSaver) { TimerDialogState() }
    val activeRouteState = rememberSaveable(stateSaver = AppRouteSaver) { mutableStateOf(AppRoute.Today) }
    val roomNameDraft = rememberSaveable(saver = RoomNameDraftSaver) { RoomNameDraftState() }
    val snackbarHost = remember { SnackbarHostState() }
    val snackbarHeightPx = remember { mutableIntStateOf(0) }
    val todayListState = rememberLazyListState()
    val settingsListState = rememberLazyListState()
    val confirmation = remember(
        state.historyResolution?.requestId,
        state.historyResolution?.pendingStrategy,
        state.historyResolution?.recovery,
    ) { mutableStateOf<BootstrapStrategy?>(null) }
    return remember(dialogs, activeRouteState, confirmation, roomNameDraft, snackbarHost, todayListState, settingsListState) {
        TimerScreenUiState(
            dialogs, activeRouteState, confirmation, roomNameDraft, snackbarHost, snackbarHeightPx,
            todayListState, settingsListState,
        )
    }
}

internal fun mutationsEnabled(state: AppState): Boolean =
    state.authStatus != AuthStatus.Loading &&
        state.authStatus != AuthStatus.SigningIn &&
        !state.localAccountResetRequired &&
        state.historyResolution == null &&
        state.accountSwitch == null

@Composable
private fun TimerScreenLayout(
    state: AppState,
    actions: TimerScreenActions,
    ui: TimerScreenUiState,
    mutationsEnabled: Boolean,
) {
    val contentActions = remember(actions, ui.dialogs) { timerContentActions(actions, ui.dialogs) }
    val foldState = rememberFoldWindowState()
    val editing = actions.taskEditing
    TaskDeletionUndoSnackbar(
        editing.pendingDeletion, ui.snackbarHost, editing.onUndoDeletion, editing.onConfirmDeletion,
        onTasksScreen = ui.activeRoute == AppRoute.Today,
    )
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val timerLayout = timerLayoutDecision(maxWidth, maxHeight, foldState.posture, foldState.isSeparating)
        if (ui.activeRoute == AppRoute.Today && timerLayout == TimerLayoutDecision.FoldHalfOpen) {
            HalfOpenTimerScreen(state, mutationsEnabled, contentActions, foldState, ui.snackbarHost)
            return@BoxWithConstraints
        }
        val showBottomBar = !LocalTimerImmersive.current &&
            (ui.activeRoute == AppRoute.Today || ui.activeRoute == AppRoute.Mountains)
        Scaffold(
            modifier = Modifier.fillMaxSize().systemBarsPadding(),
            bottomBar = {
                if (showBottomBar) {
                    PrimaryBottomBar(ui.activeRoute, onSelectRoute = { ui.activeRoute = it })
                }
            },
            snackbarHost = {
                UndoSnackbarHost(ui.snackbarHost, Modifier.onSizeChanged { ui.snackbarHeightPx.intValue = it.height })
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().fadeOnChange(ui.activeRoute)) {
                when (ui.activeRoute) {
                    AppRoute.Today -> TodayScreen(
                        state, actions, contentActions, ui, mutationsEnabled, padding,
                        onOpenSettings = { ui.activeRoute = AppRoute.Settings },
                    )
                    AppRoute.Mountains -> MountainsScreen(
                        state, actions.onComputeLandscape, padding,
                        onBack = { ui.activeRoute = AppRoute.Today },
                        onOpenSettings = { ui.activeRoute = AppRoute.Settings },
                    )
                    AppRoute.Settings -> SettingsScreen(
                        state, actions, contentActions, ui, mutationsEnabled, padding,
                        onBack = { ui.activeRoute = AppRoute.Today },
                    )
                }
            }
        }
    }
}

internal data class FoldWindowState(
    val posture: FoldPosture = FoldPosture.Flat,
    val hinge: FoldHingeOrientation = FoldHingeOrientation.Unknown,
    val hingeBounds: HingeBoundsPx? = null,
    val isSeparating: Boolean = false,
    val occlusionFull: Boolean = false,
)

@Composable
internal fun rememberFoldWindowState(): FoldWindowState {
    val context = LocalContext.current
    var foldState by remember { mutableStateOf(FoldWindowState()) }
    LaunchedEffect(context) {
        val activity = context as? Activity ?: return@LaunchedEffect
        try {
            WindowInfoTracker.getOrCreate(context).windowLayoutInfo(activity).collect { info ->
                val feature = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
                val bounds = feature?.bounds
                foldState = FoldWindowState(
                    posture = foldPostureForState(feature?.state == FoldingFeature.State.HALF_OPENED),
                    hinge = foldHingeOrientation(
                        feature?.orientation?.let { it == FoldingFeature.Orientation.VERTICAL },
                    ),
                    hingeBounds = bounds?.let { HingeBoundsPx(it.left, it.top, it.right, it.bottom) },
                    isSeparating = feature?.isSeparating == true,
                    occlusionFull = feature?.occlusionType == FoldingFeature.OcclusionType.FULL,
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: UnsupportedOperationException) {
            // expected-silent: unsupported window extensions stay flat; no report
            foldState = FoldWindowState()
        } catch (error: Exception) {
            // Fold-tracker diagnostics: one bounded unexpected report
            // via CrashReporter (deduplicated, no window payload).
            handleFoldTrackerFailure(error)
            foldState = FoldWindowState()
        }
    }
    return foldState
}

@Composable
internal fun HalfOpenTimerScreen(
    state: AppState,
    mutationsEnabled: Boolean,
    actions: TimerContentActions,
    foldState: FoldWindowState,
    snackbarHost: SnackbarHostState = remember { SnackbarHostState() },
) {
    Scaffold(
        modifier = Modifier.fillMaxSize().systemBarsPadding(),
        snackbarHost = { UndoSnackbarHost(snackbarHost) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            MeasuredFoldContent(state, mutationsEnabled, actions, foldState)
        }
    }
}

@Composable
private fun MeasuredFoldContent(
    state: AppState,
    mutationsEnabled: Boolean,
    actions: TimerContentActions,
    foldState: FoldWindowState,
) {
    var contentBounds by remember { mutableStateOf<ContentBoundsInWindow?>(null) }
    Box(Modifier.fillMaxSize().testTag("timer_fold_content").onGloballyPositioned { coordinates ->
        val origin = coordinates.positionInWindow()
        contentBounds = ContentBoundsInWindow(
            origin.x, origin.y, coordinates.size.width, coordinates.size.height,
        )
    }) {
        val bounds = contentBounds ?: return@Box
        val hinge = windowHingeToContent(foldState.hingeBounds, bounds)
        val panes = hinge?.let { physicalFoldPanes(bounds, it, foldState.hinge) }
        if (panes == null) {
            FoldSinglePane(state, mutationsEnabled, actions)
        } else {
            val spacing = with(LocalDensity.current) { foldTimerSpacing(bounds.width.toDp(), bounds.height.toDp()) }
            FoldPhysicalPanes(state, mutationsEnabled, actions, foldContentLayout(panes), spacing)
        }
    }
}

@Composable
private fun FoldPhysicalPanes(
    state: AppState,
    mutationsEnabled: Boolean,
    actions: TimerContentActions,
    contentLayout: FoldContentLayout,
    spacing: LandscapeTimerSpacing,
) {
    val hero = rememberTimerHeroState(state, mutationsEnabled)
    val regions = when (contentLayout) {
        is FoldContentLayout.Split -> listOf(contentLayout.panes.first, contentLayout.panes.second)
        is FoldContentLayout.Single -> listOf(contentLayout.region)
        FoldContentLayout.Occluded -> emptyList()
    }
    Layout(
        modifier = Modifier.fillMaxSize().testTag("timer_half_open"),
        content = {
            when (contentLayout) {
                is FoldContentLayout.Split -> FoldTimerPanes(state, actions, hero, spacing)
                is FoldContentLayout.Single -> FoldAvailablePane(state, hero, actions, spacing)
                FoldContentLayout.Occluded -> Unit
            }
        },
    ) { measurables, constraints ->
        val placeables = measurables.zip(regions).map { (measurable, region) ->
            measurable.measure(Constraints.fixed(region.width, region.height))
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeables.zip(regions).forEach { (placeable, region) ->
                placeable.place(region.left, region.top)
            }
        }
    }
    if (contentLayout == FoldContentLayout.Occluded) {
        Box(Modifier.fillMaxSize().testTag("timer_fold_occluded"))
    }
}

@Composable
private fun FoldTimerPanes(
    state: AppState, actions: TimerContentActions, hero: TimerHeroState, spacing: LandscapeTimerSpacing,
) {
    FoldScrollablePane(
        Modifier.testTag("timer_fold_readout"),
        messages = { pane -> FoldMessages(state, actions, pane) },
    ) { pane ->
        FoldTimerSurface(pane) { surface -> FoldReadoutPane(hero, surface, spacing) }
    }
    FoldScrollablePane(Modifier.testTag("timer_fold_controls")) { pane ->
        FoldTimerSurface(pane) { surface -> FoldControlsPane(hero, actions.hero, surface, spacing) }
    }
}

@Composable
private fun FoldAvailablePane(
    state: AppState,
    hero: TimerHeroState,
    actions: TimerContentActions,
    spacing: LandscapeTimerSpacing,
) {
    FoldScrollablePane(
        Modifier.fillMaxSize().testTag("timer_fold_available"),
        messages = { pane -> FoldMessages(state, actions, pane) },
    ) { pane ->
        FoldTimerSurface(pane) { surface ->
            Box(Modifier.fillMaxWidth().testTag("timer_fold_readout")) { FoldReadoutPane(hero, surface, spacing) }
            Box(Modifier.fillMaxWidth().testTag("timer_fold_controls")) {
                FoldControlsPane(hero, actions.hero, surface, spacing)
            }
        }
    }
}

@Composable
private fun FoldMessages(state: AppState, actions: TimerContentActions, pane: FoldViewport) {
    TimerScreenMessages(state, actions, Modifier.padding(top = pane.shorterSide * FoldPanePaddingShare))
}

private data class FoldViewport(val width: Dp, val height: Dp) {
    val shorterSide get() = minOf(width, height)

    fun inset(by: Dp) = FoldViewport(width - by * 2, height - by * 2)
}

private const val FoldPanePaddingShare = 0.02f
private const val FoldSurfaceInsetShare = 0.02f

@Composable
private fun FoldTimerSurface(viewport: FoldViewport, content: @Composable ColumnScope.(FoldViewport) -> Unit) {
    val inset = viewport.shorterSide * FoldSurfaceInsetShare
    LandscapeTimerSurface {
        Column(Modifier.fillMaxWidth().padding(inset)) { content(viewport.inset(inset)) }
    }
}

@Composable
private fun FoldScrollablePane(
    modifier: Modifier,
    messages: (@Composable (FoldViewport) -> Unit)? = null,
    content: @Composable ColumnScope.(FoldViewport) -> Unit,
) {
    val scroll = rememberScrollState()
    val below = remember(scroll) { FoldMessagesBelow(scroll) }
    BoxWithConstraints(modifier.clipToBounds()) {
        val panePadding = minOf(maxWidth, maxHeight) * FoldPanePaddingShare
        val viewport = FoldViewport(maxWidth, maxHeight).inset(panePadding)
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(panePadding)) {
                content(viewport)
                if (messages != null) {
                    Column(Modifier.onSizeChanged { below.messagesHeight = it.height }.animateResize()) {
                        messages(viewport)
                    }
                }
            }
            if (messages != null) FoldMessagesBelowCue(below, panePadding)
        }
    }
}

@Composable
private fun FoldReadoutPane(hero: TimerHeroState, viewport: FoldViewport, spacing: LandscapeTimerSpacing) {
    LandscapeFirstViewport(
        viewportHeight = viewport.height,
        spacing = 0.dp,
        label = {},
        readout = { LandscapeTimerReadout(hero, viewport.width, viewport.height, spacing) },
        controls = {
            Column {
                TimerEndHint(hero, panelInk(Cloud))
                LandscapeLongBreakProgress(hero)
            }
        },
    )
}

private const val FoldControlsGapShare = 0.05f

@Composable
private fun FoldControlsPane(
    hero: TimerHeroState,
    actions: TimerHeroActions,
    viewport: FoldViewport,
    spacing: LandscapeTimerSpacing,
) {
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(viewport.shorterSide * FoldControlsGapShare),
    ) {
        LandscapeTaskSelector(hero.taskSelectorState, spacing, actions.onSelectTask, actions.onAddTask)
        LandscapeTimerActions(hero, actions, spacing)
    }
}

@Composable
private fun FoldSinglePane(
    state: AppState,
    mutationsEnabled: Boolean,
    actions: TimerContentActions,
) {
    Box(Modifier.fillMaxSize().testTag("timer_half_open")) {
        LandscapeTimerScreen(state, mutationsEnabled, actions)
    }
}

private fun timerContentActions(actions: TimerScreenActions, dialogs: TimerDialogState) = TimerContentActions(
    header = AppHeaderActions(
        onSignIn = actions.onSignIn,
        onLogout = { dialogs.showLogout = true },
        onResetLocalAccount = { dialogs.showLocalReset = true },
    ),
    hero = TimerHeroActions(
        onToggleTimer = actions.onToggleTimer,
        onFinishTimer = actions.onFinishTimer,
        onCancelTimer = actions.onCancelTimer,
        onStopSound = actions.onStopSound,
        onSelectTask = actions.onSelectTask,
        onAddTask = actions.onAddTask,
        onSelectPhase = actions.onSelectPhase,
        onSkipPhase = actions.onSkipPhase,
        onContinueFocus = { taskId -> actions.taskEditing.onRepeatFocus?.invoke(taskId) },
        onStopForNow = actions.onClearTimer,
    ),
    onDismissConflict = actions.onDismissConflict,
    onDismissNotice = actions.onDismissNotice,
    onRetryNotice = { retry -> retryNotice(actions, retry) },
    onSyncNow = actions.onRefresh,
)

private fun retryNotice(actions: TimerScreenActions, retry: NoticeAction) {
    when (retry) {
        NoticeAction.RetrySignIn -> actions.onSignIn()
        NoticeAction.RetryAccountRestore -> actions.onRefresh()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimerPullToRefresh(
    state: AppState,
    onRefresh: () -> Unit,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    if (state.authStatus == AuthStatus.SignedIn) {
        PullToRefreshBox(
            isRefreshing = state.syncStatus == SyncStatus.Syncing,
            onRefresh = onRefresh,
            modifier = modifier.testTag("timer_pull_to_refresh"),
        ) {
            content()
        }
    } else {
        Box(modifier) { content() }
    }
}

internal val SecondaryTabMaxWidth = 840.dp

@Composable
internal fun tabListBottomPadding(ui: TimerScreenUiState): Dp =
    20.dp + with(LocalDensity.current) { ui.snackbarHeightPx.intValue.toDp() }

internal fun networkActions(actions: TimerScreenActions) = NetworkActions(
    onSetMode = actions.onSetReplicationMode,
    onCreateRoom = actions.onCreateIrohRoom,
    onJoinRoom = actions.onJoinIrohRoom,
    onLeaveRoom = actions.onLeaveIrohRoom,
    onRefreshInvite = actions.onRefreshIrohInvite,
    onSyncNow = actions.onSyncIrohNow,
    onConfirmIdentityRecovery = actions.onConfirmIrohIdentityRecovery,
    onShareInvite = actions.onShareIrohInvite,
    onSignIn = actions.onSignIn,
)

@Composable
private fun TimerScreenDialogs(state: AppState, actions: TimerScreenActions, ui: TimerScreenUiState) {
    val dialogs = ui.dialogs
    if (dialogs.showDelete && state.authStatus == AuthStatus.SignedIn) {
        DeleteAccountDialog(actions, dialogs)
    }
    if (dialogs.showLogout && state.authStatus == AuthStatus.SignedIn) {
        val unsyncedWork = signOutPendingWork(state.pendingCount, actions.taskEditing.pendingDeletion)
        LogoutDialog(unsyncedWork, actions.onLogout) { dialogs.showLogout = false }
    }
    if (dialogs.showLocalReset && state.localAccountResetRequired) {
        LocalResetDialog(actions.onResetLocalAccount) { dialogs.showLocalReset = false }
    }
    state.accountSwitch?.let {
        AccountSwitchDialog(it, actions.onConfirmAccountSwitch, actions.onCancelAccountSwitch)
    }
    state.historyResolution?.takeUnless { state.localAccountResetRequired }?.let {
        HistoryResolutionDialog(state.authStatus, it, ui.confirmationStrategy, actions)
    }
}

@Composable
private fun DeleteAccountDialog(actions: TimerScreenActions, dialogs: TimerDialogState) {
    AlertDialog(
        onDismissRequest = { dialogs.showDelete = false },
        title = { Text(stringResource(R.string.permanently_delete_account)) },
        text = { DeleteAccountContent(dialogs) },
        confirmButton = {
            TextButton(
                onClick = {
                    dialogs.showDelete = false
                    actions.onDeleteAccount(dialogs.deleteConfirmation)
                    dialogs.deleteConfirmation = ""
                },
                enabled = dialogs.deleteConfirmation == "DELETE",
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.delete_forever), color = dangerTextColor())
            }
        },
        dismissButton = {
            TextButton(
                onClick = { dialogs.showDelete = false },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.cancel)) }
        },
    )
}

internal const val DeleteConfirmationListTag = "deleteConfirmationList"

@Composable
private fun DeleteAccountContent(dialogs: TimerDialogState) {
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()).testTag(DeleteConfirmationListTag),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(stringResource(R.string.this_permanently_deletes_profile_sessions_timers_history_tasks))
        Text(stringResource(R.string.type_delete_exactly_to_confirm), fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = dialogs.deleteConfirmation,
            onValueChange = { dialogs.deleteConfirmation = it },
            label = { Text(stringResource(R.string.confirmation)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

internal fun signOutPendingWork(pendingCount: Int, pendingDeletion: PendingTaskDeletion?): Int =
    pendingCount + if (pendingDeletion != null) 1 else 0

@Composable
private fun LogoutDialog(pendingCount: Int, onLogout: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surface,
        icon = { BrandOrb(42.dp) },
        title = { Text(stringResource(R.string.sign_out_of_pomodorough)) },
        text = { LogoutWarning(pendingCount) },
        confirmButton = {
            TextButton(
                onClick = { onDismiss(); onLogout() },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.sign_out), color = dangerTextColor(), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.stay_signed_in))
            }
        },
    )
}

@Composable
private fun LogoutWarning(pendingCount: Int) {
    Text(
        if (pendingCount > 0) {
            catalogPluralStringResource(R.plurals.pending_sign_out_warning, pendingCount, pendingCount)
        } else {
            stringResource(R.string.local_account_data_will_be_removed_your_synced)
        },
    )
}

@Composable
private fun LocalResetDialog(onReset: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(stringResource(R.string.reset_local_account_title)) },
        text = { Text(stringResource(R.string.reset_local_account_message)) },
        confirmButton = {
            TextButton(
                onClick = { onDismiss(); onReset() },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(R.string.reset_and_sign_out),
                    color = dangerTextColor(),
                    fontWeight = FontWeight.Bold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun AccountSwitchDialog(
    accountSwitch: AccountSwitchState,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = {},
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(stringResource(R.string.different_account_detected)) },
        text = { AccountSwitchContent(accountSwitch) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !accountSwitch.submitting,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(R.string.switch_and_remove_local_data),
                    color = dangerTextColor(),
                    fontWeight = FontWeight.Bold,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onCancel,
                enabled = !accountSwitch.submitting,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.keep_local_data))
            }
        },
    )
}

@Composable
private fun AccountSwitchContent(accountSwitch: AccountSwitchState) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            stringResource(
                R.string.account_switch_warning,
                accountSwitch.localAccount,
                accountSwitch.incomingAccount,
            ),
        )
        accountSwitch.error?.let {
            Text(it, color = dangerTextColor(), fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun HistoryResolutionDialog(
    authStatus: AuthStatus,
    resolution: HistoryResolutionState,
    confirmation: MutableState<BootstrapStrategy?>,
    actions: TimerScreenActions,
) {
    val selected = resolution.pendingStrategy ?: confirmation.value
    val confirmingKeepRemote = resolution.corrupted &&
        resolution.recovery == ResolutionRecovery.KeepRemote &&
        selected == BootstrapStrategy.KeepRemote
    AlertDialog(
        onDismissRequest = {
            if (resolution.pendingStrategy == null && !resolution.submitting) confirmation.value = null
        },
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(historyResolutionTitle(resolution, selected, confirmingKeepRemote)) },
        text = { HistoryResolutionContent(resolution, selected, confirmingKeepRemote) },
        confirmButton = {
            HistoryResolutionAction(authStatus, resolution, selected, confirmingKeepRemote, confirmation, actions)
        },
        dismissButton = if (canCancelHistoryChoice(resolution, selected, confirmingKeepRemote)) {
            { HistoryResolutionDismiss(resolution.submitting) { confirmation.value = null } }
        } else {
            null
        },
    )
}

private fun canCancelHistoryChoice(
    resolution: HistoryResolutionState,
    selected: BootstrapStrategy?,
    confirmingKeepRemote: Boolean,
) = selected != null &&
    resolution.pendingStrategy == null &&
    (!resolution.corrupted || confirmingKeepRemote)

@Composable
private fun historyResolutionTitle(
    resolution: HistoryResolutionState,
    selected: BootstrapStrategy?,
    confirmingKeepRemote: Boolean,
): String = when {
    confirmingKeepRemote -> stringResource(R.string.confirm_keep_remote)
    resolution.recovery == ResolutionRecovery.KeepRemote -> stringResource(R.string.local_changes_cannot_be_submitted)
    resolution.corrupted -> stringResource(R.string.saved_history_choice_is_corrupted)
    resolution.submitting -> stringResource(R.string.applying_history_choice)
    resolution.pendingStrategy != null -> stringResource(R.string.retry_history_choice)
    selected != null -> confirmationLabel(selected)
    else -> stringResource(R.string.choose_synchronized_state)
}

@Composable
private fun HistoryResolutionContent(
    resolution: HistoryResolutionState,
    selected: BootstrapStrategy?,
    confirmingKeepRemote: Boolean,
) {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(historyResolutionMessage(resolution, selected, confirmingKeepRemote))
        resolution.localPreview?.let {
            WorkspaceSummary(stringResource(R.string.this_device), it, resolution.localHistoryCount)
        }
        resolution.remotePreview?.let {
            WorkspaceSummary(stringResource(R.string.account), it, resolution.remoteHistoryCount)
        }
        resolution.error?.let {
            Text(it, color = dangerTextColor(), fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun WorkspaceSummary(source: String, preview: WorkspacePreview, sessions: Int) {
    val durations = preview.durations
    Text(
        catalogStringResource(R.string.workspace_summary, source, preview.taskCount, sessions),
        style = MaterialTheme.typography.titleSmall,
    )
    Text(
        catalogStringResource(
            R.string.workspace_settings,
            formatTaskDuration(durations.focus),
            formatTaskDuration(durations.shortBreak),
            formatTaskDuration(durations.longBreak),
            stringResource(if (preview.autoStartBreaks) R.string.automatic_breaks else R.string.manual_breaks),
        ),
    )
}

@Composable
private fun historyResolutionMessage(
    resolution: HistoryResolutionState,
    selected: BootstrapStrategy?,
    confirmingKeepRemote: Boolean,
): String = when {
    confirmingKeepRemote -> resolutionWarning(BootstrapStrategy.KeepRemote)
    resolution.recovery == ResolutionRecovery.KeepRemote ->
        stringResource(R.string.local_queues_exceed_the_safe_request_limit_or)
    resolution.corrupted -> stringResource(R.string.discard_only_the_corrupted_saved_request_then_fetch)
    selected == null -> stringResource(R.string.this_device_and_your_account_both_contain_synchronized)
    else -> resolutionWarning(selected)
}

@Composable
private fun HistoryResolutionAction(
    authStatus: AuthStatus,
    resolution: HistoryResolutionState,
    selected: BootstrapStrategy?,
    confirmingKeepRemote: Boolean,
    confirmation: MutableState<BootstrapStrategy?>,
    actions: TimerScreenActions,
) {
    when {
        resolution.corrupted && !confirmingKeepRemote ->
            CorruptedResolutionAction(authStatus, resolution, confirmation, actions)
        selected == null -> HistoryChoiceButtons { confirmation.value = it }
        else -> SubmitResolutionButton(authStatus, resolution, selected, actions)
    }
}

@Composable
private fun CorruptedResolutionAction(
    authStatus: AuthStatus,
    resolution: HistoryResolutionState,
    confirmation: MutableState<BootstrapStrategy?>,
    actions: TimerScreenActions,
) {
    when (resolution.recovery) {
        ResolutionRecovery.KeepRemote -> TextButton(
            onClick = { confirmation.value = BootstrapStrategy.KeepRemote },
            enabled = !resolution.submitting,
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.review_keep_remote), fontWeight = FontWeight.Bold) }
        ResolutionRecovery.Repreview -> RecoveryPreviewButton(authStatus, resolution.submitting, actions)
        null -> Unit
    }
}

@Composable
private fun RecoveryPreviewButton(
    authStatus: AuthStatus,
    submitting: Boolean,
    actions: TimerScreenActions,
) {
    TextButton(
        onClick = {
            if (authStatus == AuthStatus.SignedIn) actions.onRecoverHistoryResolution() else actions.onSignIn()
        },
        enabled = !submitting && (authStatus == AuthStatus.SignedIn || authStatus == AuthStatus.SignedOut),
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Text(recoveryActionLabel(authStatus), fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun recoveryActionLabel(authStatus: AuthStatus): String = when (authStatus) {
    AuthStatus.SignedOut -> stringResource(R.string.sign_in_to_re_check)
    AuthStatus.SigningIn -> stringResource(R.string.signing_in)
    AuthStatus.Loading -> stringResource(R.string.checking_account)
    AuthStatus.SignedIn -> stringResource(R.string.discard_request_and_re_check)
}

@Composable
private fun HistoryChoiceButtons(onSelect: (BootstrapStrategy) -> Unit) {
    Column(horizontalAlignment = Alignment.End) {
        TextButton(
            onClick = { onSelect(BootstrapStrategy.ReplaceRemote) },
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.keep_local)) }
        TextButton(
            onClick = { onSelect(BootstrapStrategy.KeepRemote) },
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.keep_remote)) }
        TextButton(
            onClick = { onSelect(BootstrapStrategy.Merge) },
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.keep_both)) }
    }
}

@Composable
private fun SubmitResolutionButton(
    authStatus: AuthStatus,
    resolution: HistoryResolutionState,
    selected: BootstrapStrategy,
    actions: TimerScreenActions,
) {
    TextButton(
        onClick = {
            if (authStatus == AuthStatus.SignedIn) actions.onResolveHistory(selected) else actions.onSignIn()
        },
        enabled = !resolution.submitting &&
            (authStatus == AuthStatus.SignedIn || authStatus == AuthStatus.SignedOut),
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Text(
            submitResolutionLabel(authStatus, resolution.pendingStrategy, selected),
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun submitResolutionLabel(
    authStatus: AuthStatus,
    pendingStrategy: BootstrapStrategy?,
    selected: BootstrapStrategy,
): String = when {
    authStatus == AuthStatus.SignedOut -> stringResource(R.string.sign_in_to_retry)
    authStatus == AuthStatus.SigningIn -> stringResource(R.string.signing_in_to_retry)
    authStatus == AuthStatus.Loading -> stringResource(R.string.checking_account)
    pendingStrategy != null -> stringResource(R.string.retry)
    else -> confirmationLabel(selected)
}

@Composable
private fun HistoryResolutionDismiss(submitting: Boolean, onDismiss: () -> Unit) {
    val description = stringResource(R.string.cancel_history_choice)
    TextButton(
        onClick = onDismiss,
        enabled = !submitting,
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = description },
    ) { Text(stringResource(R.string.cancel)) }
}
