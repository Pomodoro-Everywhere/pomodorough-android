package me.egigoka.pomodorough.ui

import android.app.Activity
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import kotlinx.coroutines.CancellationException
import androidx.window.layout.WindowInfoTracker
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AccountSwitchState
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.BootstrapStrategy
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.HistoryResolutionState
import me.egigoka.pomodorough.data.WorkspacePreview
import me.egigoka.pomodorough.launchNotificationSettings
import me.egigoka.pomodorough.data.NoticeAction
import me.egigoka.pomodorough.data.PendingTaskDeletion
import me.egigoka.pomodorough.data.ResolutionRecovery
import me.egigoka.pomodorough.data.SyncStatus
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.TimerPhase

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimerScreen(state: AppState, actions: TimerScreenActions) {
    val ui = rememberTimerScreenUiState(state)
    val feedback = LocalHapticFeedback.current
    var previousAlert by remember { mutableStateOf(state.completionAlertTimerId) }
    LaunchedEffect(state.completionAlertTimerId) {
        val id = state.completionAlertTimerId
        if (id != null && id != previousAlert) feedback.performHapticFeedback(HapticFeedbackType.LongPress)
        previousAlert = id
    }
    val mutationsEnabled = mutationsEnabled(state)
    val recentHistory = remember(state.history) { sortedRecentHistory(state.history) }
    // AND-32: Back from another tab returns to Timer first. Back on Timer
    // leaves the app as usual. The rename editor registers its own handler
    // deeper in the tree, so its Back still cancels the rename first.
    BackHandler(enabled = ui.navigation.activeTab != MainTab.Timer) {
        ui.navigation.activeTab = MainTab.Timer
    }
    AutoDismissSeenNotice(state.notice, actions.onDismissNotice, offersRetry = state.noticeAction != null) {
        val choices = focusChoices(state, actions)
        ContinueWorkOffer(state, ui, actions, mutationsEnabled)
        val context = LocalContext.current
        val preferences = remember(context) { TimerPreferences(context) }
        FocusRain(preferences, state.timer)
        SessionTransition(state, ui, actions.taskEditing.pendingDeletion != null)
        CompositionLocalProvider(
            LocalRepeatFocus provides repeatAction(ui, actions, mutationsEnabled),
            LocalTimerPreferences provides preferences,
            LocalApplyPreset provides actions.onApplyPreset,
        ) {
            TimerScreenLayout(state, choices, ui, mutationsEnabled, recentHistory)
        }
        TimerScreenDialogs(state, actions, ui)
    }
}

internal class TimerDialogState {
    var showLogout by mutableStateOf(false)
    var showAccount by mutableStateOf(false)
    var showLocalReset by mutableStateOf(false)
    var showDelete by mutableStateOf(false)
    var deleteConfirmation by mutableStateOf("")
}

internal val TimerDialogSaver: Saver<TimerDialogState, Any> = listSaver(
    save = {
        listOf(
            it.showLogout,
            it.showAccount,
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
        showAccount = saved[1] as? Boolean ?: return null
        showLocalReset = saved[2] as? Boolean ?: return null
        showDelete = saved[3] as? Boolean ?: return null
        deleteConfirmation = saved[4] as? String ?: return null
    }
}

internal val MainTabSaver: Saver<MainTab, String> = Saver(
    save = { it.name },
    restore = ::restoreMainTab,
)

internal fun restoreMainTab(saved: String?): MainTab? {
    if (saved == null) return null
    return MainTab.entries.firstOrNull { it.name == saved }
}

internal class TimerNavigationState(
    // AND-29: also the list of the task board pane beside the Timer.
    val tasks: LazyListState,
    private val pattern: LazyListState,
    private val arrivals: LazyListState,
    private val network: LazyListState,
    activeTabState: MutableState<MainTab>,
) {
    var activeTab by activeTabState

    fun listState(): LazyListState = when (activeTab) {
        MainTab.Timer -> error("Timer tab does not use a list")
        MainTab.Tasks -> tasks
        MainTab.Pattern -> pattern
        MainTab.Arrivals -> arrivals
        MainTab.Network -> network
    }
}

internal data class TimerScreenUiState(
    val dialogs: TimerDialogState,
    val navigation: TimerNavigationState,
    val confirmationStrategy: MutableState<BootstrapStrategy?>,
    val taskDraft: TaskDraftUiState,
    val roomNameDraft: RoomNameDraftState,
    val snackbarHost: SnackbarHostState,
    // Measured height of the shown snackbar, zero when none is up. The
    // secondary lists add it to their end padding so the undo snackbar,
    // which has no time limit, never keeps the last rows out of reach.
    val snackbarHeightPx: MutableIntState,
    val board: TaskBoard,
)

@Composable
private fun rememberTimerScreenUiState(state: AppState): TimerScreenUiState {
    val dialogs = rememberSaveable(saver = TimerDialogSaver) { TimerDialogState() }
    val activeTabState = rememberSaveable(stateSaver = MainTabSaver) { mutableStateOf(MainTab.Timer) }
    // R43-A07: drafts live above key(activeTab) so tab switches keep
    // them. Non-sensitive drafts use SavedState to survive recreation.
    val taskDraft = rememberSaveable(saver = TaskDraftSaver) { TaskDraftUiState() }
    val roomNameDraft = rememberSaveable(saver = RoomNameDraftSaver) { RoomNameDraftState() }
    val snackbarHost = remember { SnackbarHostState() }
    val snackbarHeightPx = remember { mutableIntStateOf(0) }
    val tasks = rememberLazyListState()
    val board = rememberTaskBoard(state, tasks)
    val pattern = rememberLazyListState()
    val arrivals = rememberLazyListState()
    val network = rememberLazyListState()
    val navigation = remember(tasks, pattern, arrivals, network, activeTabState) {
        TimerNavigationState(
            tasks = tasks,
            pattern = pattern,
            arrivals = arrivals,
            network = network,
            activeTabState = activeTabState,
        )
    }
    val confirmation = remember(
        state.historyResolution?.requestId,
        state.historyResolution?.pendingStrategy,
        state.historyResolution?.recovery,
    ) { mutableStateOf<BootstrapStrategy?>(null) }
    return remember(dialogs, navigation, confirmation, taskDraft, roomNameDraft, snackbarHost, board) {
        TimerScreenUiState(
            dialogs, navigation, confirmation, taskDraft, roomNameDraft, snackbarHost, snackbarHeightPx, board,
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
    recentHistory: List<HistoryItem>,
) {
    val contentActions = remember(actions, ui.dialogs) { timerContentActions(actions, ui.dialogs) }
    val foldState = rememberFoldWindowState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // A separating hinge still divides the window when fully open.
        val timerLayout = timerLayoutDecision(maxWidth, maxHeight, foldState.posture, foldState.isSeparating)
        val foldSplit = timerLayout == TimerLayoutDecision.FoldHalfOpen
        val panes = windowPaneLayout(maxWidth, maxHeight, foldSplit)
        val activeTab = ui.navigation.activeTab
        val book = foldSplit && foldState.hinge == FoldHingeOrientation.Vertical
        val sharedBoard = book && (activeTab == MainTab.Timer || activeTab == MainTab.Tasks)
        val editing = actions.taskEditing
        TaskDeletionUndoSnackbar(
            editing.pendingDeletion, ui.snackbarHost, editing.onUndoDeletion, editing.onConfirmDeletion,
            onTasksScreen = sharedBoard || taskBoardShown(activeTab, panes),
        )
        if (activeTab == MainTab.Timer && foldSplit || sharedBoard) {
            HalfOpenTimerScreen(
                state, mutationsEnabled, contentActions, foldState, ui.navigation.activeTab,
                onSelectTab = { ui.navigation.activeTab = it },
                snackbarHost = ui.snackbarHost,
                boardTabs = if (book) MainTabInputs(
                    state, actions, contentActions, ui, mutationsEnabled, recentHistory, PaddingValues(),
                ) else null,
            )
            return@BoxWithConstraints
        }
        MainScreenScaffold(
            mainNavigationStyle(maxWidth, maxHeight, foldSplit), ui,
            running = state.timer?.status == TimerStatus.Running,
            dock = {
                if (activeTab != MainTab.Timer && (activeTab != MainTab.Tasks || panes != WindowPaneLayout.TwoPane)) {
                    MiniTimer(state, mutationsEnabled, actions.onToggleTimer) { ui.navigation.activeTab = MainTab.Timer }
                }
            },
        ) { padding ->
            val tabs = MainTabInputs(state, actions, contentActions, ui, mutationsEnabled, recentHistory, padding)
            Box(Modifier.fillMaxSize().fadeOnChange(activeTab)) {
                MainTabContent(timerLayout, panes, tabs)
            }
        }
    }
}

// Everything a tab needs to draw itself, whichever layout the window picks.
internal class MainTabInputs(
    val state: AppState,
    val actions: TimerScreenActions,
    val contentActions: TimerContentActions,
    val ui: TimerScreenUiState,
    val mutationsEnabled: Boolean,
    val recentHistory: List<HistoryItem>,
    val padding: PaddingValues,
)

// Two-pane windows keep the dial visible while editing tasks.
@Composable
private fun MainTabContent(timerLayout: TimerLayoutDecision, panes: WindowPaneLayout, tabs: MainTabInputs) {
    val activeTab = tabs.ui.navigation.activeTab
    val state = tabs.state
    when {
        panes == WindowPaneLayout.TwoPane -> ExpandedTabPanes(tabs)
        activeTab != MainTab.Timer -> SecondaryTabList(
            state, tabs.actions, tabs.contentActions, tabs.ui, tabs.mutationsEnabled, tabs.recentHistory, tabs.padding,
        )
        timerLayout == TimerLayoutDecision.Landscape -> Box(Modifier.fillMaxSize().padding(tabs.padding)) {
            LandscapeTimerScreen(state, tabs.mutationsEnabled, tabs.contentActions)
        }
        else ->
            PortraitTimerTab(state, tabs.actions.onRefresh, tabs.contentActions, tabs.mutationsEnabled, tabs.padding)
    }
}

internal fun isNavigationSubdued(running: Boolean, activeTab: MainTab): Boolean =
    running && activeTab == MainTab.Timer

// AND-26: every tab shares one scaffold, so the navigation keeps its place
// when the user switches tabs. mainNavigationStyle picks a side rail or a
// bottom bar from the window size; both surfaces share MainTab so every
// destination stays reachable without rotating.
@Composable
private fun MainScreenScaffold(
    navigationStyle: MainNavigationStyle,
    ui: TimerScreenUiState,
    running: Boolean,
    dock: @Composable () -> Unit,
    content: @Composable (PaddingValues) -> Unit,
) {
    val navigation = ui.navigation
    var revealed by remember(running, navigation.activeTab) { mutableStateOf(false) }
    val subdued = isNavigationSubdued(running, navigation.activeTab) && !revealed
    BackHandler(enabled = subdued) { revealed = true }
    val reveal = if (subdued) Modifier.pointerInput(Unit) {
        detectTapGestures { revealed = true }
    } else Modifier
    CompositionLocalProvider(
        LocalTimerImmersive provides subdued,
        LocalRevealTimerControls provides { revealed = true },
    ) {
        TimerScaffold(navigationStyle, ui, subdued, reveal, dock, content)
    }
}

internal val LocalTimerImmersive = compositionLocalOf { false }
internal val LocalRevealTimerControls = compositionLocalOf<() -> Unit> { {} }

@Composable
private fun TimerScaffold(
    navigationStyle: MainNavigationStyle,
    ui: TimerScreenUiState,
    subdued: Boolean,
    modifier: Modifier,
    dock: @Composable () -> Unit,
    content: @Composable (PaddingValues) -> Unit,
) {
    val navigation = ui.navigation
    Scaffold(
        modifier = modifier.fillMaxSize().systemBarsPadding(),
        bottomBar = {
            Column {
                dock()
                if (navigationStyle == MainNavigationStyle.Bar) {
                    MainNavigationBar(navigation.activeTab, subdued = subdued) { navigation.activeTab = it }
                }
            }
        },
        snackbarHost = {
            UndoSnackbarHost(ui.snackbarHost, Modifier.onSizeChanged { ui.snackbarHeightPx.intValue = it.height })
        },
    ) { padding ->
        if (navigationStyle == MainNavigationStyle.Rail) {
            // R55-AV04: the padding already holds the display cutout. Consuming
            // it keeps the rail's own window insets from adding it again.
            Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                MainNavigationRail(navigation.activeTab, subdued = subdued) { navigation.activeTab = it }
                Box(Modifier.weight(1f).fillMaxHeight()) { content(PaddingValues()) }
            }
        } else {
            content(padding)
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
private fun rememberFoldWindowState(): FoldWindowState {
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

// Measure after system insets and Scaffold navigation padding. Translate
// the original physical hinge rather than scaling its window fractions.
@Composable
internal fun HalfOpenTimerScreen(
    state: AppState,
    mutationsEnabled: Boolean,
    actions: TimerContentActions,
    foldState: FoldWindowState,
    activeTab: MainTab,
    onSelectTab: (MainTab) -> Unit,
    snackbarHost: SnackbarHostState = remember { SnackbarHostState() },
    boardTabs: MainTabInputs? = null,
) {
    val subdued = isNavigationSubdued(state.timer?.status == TimerStatus.Running, activeTab)
    Scaffold(
        modifier = Modifier.fillMaxSize().systemBarsPadding(),
        bottomBar = {
            Box(Modifier.testTag("timer_fold_navigation")) {
                MainNavigationBar(activeTab, subdued = subdued, onSelect = onSelectTab)
            }
        },
        snackbarHost = { UndoSnackbarHost(snackbarHost) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            MeasuredFoldContent(state, mutationsEnabled, actions, foldState, boardTabs)
        }
    }
}

@Composable
private fun MeasuredFoldContent(
    state: AppState,
    mutationsEnabled: Boolean,
    actions: TimerContentActions,
    foldState: FoldWindowState,
    boardTabs: MainTabInputs?,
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
            if (boardTabs != null && boardTabs.ui.navigation.activeTab == MainTab.Tasks) {
                TaskBoardPane(boardTabs, FoldBoardModifier, includeHeader = true)
            } else FoldSinglePane(state, mutationsEnabled, actions)
        } else {
            val spacing = with(LocalDensity.current) { foldTimerSpacing(bounds.width.toDp(), bounds.height.toDp()) }
            FoldPhysicalPanes(state, mutationsEnabled, actions, foldContentLayout(panes), spacing, boardTabs)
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
    boardTabs: MainTabInputs?,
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
                is FoldContentLayout.Split -> if (boardTabs != null) {
                    Box(Modifier.fillMaxSize().testTag("timer_fold_readout")) {
                        TimerPane(hero, boardTabs.contentActions.hero)
                    }
                    TaskBoardPane(boardTabs, FoldBoardModifier, includeHeader = true)
                } else FoldTimerPanes(state, actions, hero, spacing)
                is FoldContentLayout.Single -> {
                    if (boardTabs != null && boardTabs.ui.navigation.activeTab == MainTab.Tasks) {
                        TaskBoardPane(boardTabs, FoldBoardModifier, includeHeader = true)
                    } else FoldAvailablePane(state, hero, actions, spacing)
                }
                FoldContentLayout.Occluded -> Unit
            }
        },
    ) { measurables, constraints ->
        val placeables = measurables.zip(regions).map { (measurable, region) ->
            measurable.measure(Constraints.fixed(region.width, region.height))
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeables.zip(regions).forEach { (placeable, region) ->
                // Absolute placement keeps physical left/right panes in RTL;
                // descendants still inherit the user's layout direction.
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

private val FoldBoardModifier = Modifier.fillMaxSize().testTag("timer_fold_controls")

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

// R55-AV14: on a fold the message cards follow the timer in its pane. Above
// it, a notice pushed the countdown below the pane's first screen at large
// text, and the countdown moved each time a card came or went. The cards keep
// their order, full text and actions; only they may need a scroll, and the
// pane then shows a cue below the scroll (FoldMessagesBelowCue). Each card
// keeps the page between it and the part above, a share of the pane like the
// page around the surface, so it reads as page content, not a timer part.
@Composable
private fun FoldMessages(state: AppState, actions: TimerContentActions, pane: FoldViewport) {
    TimerScreenMessages(state, actions, Modifier.padding(top = pane.shorterSide * FoldPanePaddingShare))
}

// R55-AV03: the box a fold pane's content may fill without scrolling. A pane
// scrolls, so its content is measured with unbounded height; the pane measures
// this box outside the scroll and hands it down, as LandscapeTimerHero does.
private data class FoldViewport(val width: Dp, val height: Dp) {
    val shorterSide get() = minOf(width, height)

    fun inset(by: Dp) = FoldViewport(width - by * 2, height - by * 2)
}

// R55-AV01 L5: before the timer surface, the pane padded its content by 4 % of
// its shorter side. The page around the surface and the surface's inset now
// split that padding, so the timer parts keep the width they had and the
// actions keep their row in a narrow book pane. Each is a share of the shorter
// side of the box it pads.
private const val FoldPanePaddingShare = 0.02f
private const val FoldSurfaceInsetShare = 0.02f

// R55-AV01: the fold panes reuse the landscape timer parts, so those parts sit
// on the landscape timer surface here too, not on the theme background.
@Composable
private fun FoldTimerSurface(viewport: FoldViewport, content: @Composable ColumnScope.(FoldViewport) -> Unit) {
    val inset = viewport.shorterSide * FoldSurfaceInsetShare
    LandscapeTimerSurface {
        Column(Modifier.fillMaxWidth().padding(inset)) { content(viewport.inset(inset)) }
    }
}

// The viewport stays the whole pane while the cue shows, so the readout keeps
// its size and place when a card comes, goes or scrolls into view (R55-AV14).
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

// R55-AV03: the readout takes the viewport height the long-break dots leave,
// like the countdown in the landscape hero's first viewport. The countdown so
// keeps its pane-derived size and its own row between the header and the bar.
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

// R55-AV09: the task selector and the action row are separate controls. With
// nothing between them they read as one block and invite a mis-tap. The gap
// is a share of the shorter side of the box the controls fill, like the fold
// insets, so it grows and shrinks with the pane.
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
        onLogout = { dialogs.showAccount = true },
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
    ),
    onDismissConflict = actions.onDismissConflict,
    onDismissNotice = actions.onDismissNotice,
    onRetryNotice = { retry -> retryNotice(actions, retry) },
)

// UX round 2, L1: the notice stays until the retry has an outcome. A retry
// the repository refuses leaves it on screen; a finished retry replaces it.
private fun retryNotice(actions: TimerScreenActions, retry: NoticeAction) {
    when (retry) {
        NoticeAction.RetrySignIn -> actions.onSignIn()
        NoticeAction.RetryAccountRestore -> actions.onRefresh()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PortraitTimerTab(
    state: AppState,
    onRefresh: () -> Unit,
    actions: TimerContentActions,
    mutationsEnabled: Boolean,
    padding: PaddingValues,
) {
    TimerPullToRefresh(state, onRefresh, Modifier.fillMaxSize().padding(padding)) {
        PortraitTimerScreen(state, mutationsEnabled, actions)
    }
}

// Pulling down on the Timer refreshes a signed-in account. Signed out, there
// is nothing to refresh, so the content sits in a plain box.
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

// Secondary tabs stay single-column centered with a width cap on
// tablets/unfolded 840dp+ so rows do not stretch full-bleed.
internal val SecondaryTabMaxWidth = 840.dp

@Composable
private fun SecondaryTabList(
    state: AppState,
    actions: TimerScreenActions,
    contentActions: TimerContentActions,
    ui: TimerScreenUiState,
    mutationsEnabled: Boolean,
    recentHistory: List<HistoryItem>,
    padding: PaddingValues,
) {
    val navigation = ui.navigation
    val activeTab = navigation.activeTab
    val knownTaskTitles = remember(state.knownTasks) { state.knownTasks.associateBy({ it.id }, { it.title }) }
    key(activeTab) {
        ProvideTaskTableColumnNeeds {
            Box(
                modifier = Modifier.fillMaxSize().scaffoldContentAboveKeyboard(padding),
                contentAlignment = Alignment.TopCenter,
            ) {
                LazyColumn(
                    state = navigation.listState(),
                    modifier = Modifier.widthIn(max = SecondaryTabMaxWidth).fillMaxSize(),
                    contentPadding = PaddingValues(bottom = tabListBottomPadding(ui)),
                ) {
                    secondaryHeader(state, contentActions)
                    when (activeTab) {
                        MainTab.Timer -> Unit
                        MainTab.Tasks -> taskTab(state, actions, mutationsEnabled, ui)
                        MainTab.Pattern -> patternTab(state, actions, mutationsEnabled)
                        MainTab.Arrivals -> arrivalsTab(state, recentHistory, knownTaskTitles)
                        MainTab.Network -> networkTab(state, actions, mutationsEnabled, ui.roomNameDraft)
                    }
                }
            }
        }
    }
}

// A tab's list ends clear of the undo snackbar.
@Composable
internal fun tabListBottomPadding(ui: TimerScreenUiState): Dp =
    20.dp + with(LocalDensity.current) { ui.snackbarHeightPx.intValue.toDp() }

private enum class HeaderMessage { Conflict, Notice }

internal fun LazyListScope.secondaryHeader(state: AppState, actions: TimerContentActions) {
    item { AppHeader(state, actions.header) }
    if (state.conflict != null) {
        item(key = HeaderMessage.Conflict) {
            ConflictCard(actions.onDismissConflict, Modifier.animateItem().padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }
    state.notice?.let { notice ->
        item(key = HeaderMessage.Notice) {
            NoticeCard(
                notice,
                actions.onDismissNotice,
                Modifier.animateItem().fadeOnChange(notice).padding(horizontal = 16.dp, vertical = 8.dp),
                noticeRetry(state, actions),
            )
        }
    }
}

internal fun LazyListScope.taskTab(
    state: AppState,
    actions: TimerScreenActions,
    mutationsEnabled: Boolean,
    ui: TimerScreenUiState,
) {
    val editing = actions.taskEditing
    val summaries = visibleTaskSummaries(state.taskSummaries, editing.pendingDeletion)
    item {
        TaskBoardHeader(
            summaries,
            mutationsEnabled,
            actions.onAddTask,
            ui.taskDraft,
            Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
        )
    }
    if (summaries.isEmpty()) {
        item {
            EmptyTabCard(
                stringResource(R.string.no_tasks_yet),
                stringResource(R.string.add_a_task_then_assign_it_before_starting),
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    } else {
        item { TaskColumnLabels(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
        val board = ui.board
        val ordered = board.visibleTasks(summaries)
        item { Column(Modifier.animateResize()) { board.Filters(summaries) } }
        items(ordered, key = { it.task.id }) { summary ->
            TaskSummaryRow(
                summary,
                mutationsEnabled,
                taskRowActions(actions, summary.task.id, ui, state),
                with(board) { Modifier.dragTask(summary.task.id, ordered) }
                    .animateItem().padding(horizontal = 16.dp, vertical = 5.dp),
                isFocusTask = state.displayedTaskId() == summary.task.id,
                editing = editing.editingTaskId == summary.task.id,
            )
        }
    }
}

private fun taskRowActions(
    actions: TimerScreenActions, taskId: String, ui: TimerScreenUiState, state: AppState,
) = TaskRowActions(
    completed = ui.board.isDone(taskId),
    queued = state.selectedTaskId == taskId,
    canReassign = state.hasActiveTimer() && state.timer?.phase == TimerPhase.Focus,
    onNext = if (state.hasActiveTimer()) ({ actions.taskEditing.onSelectNextTask(taskId) }) else null,
    plan = if (ui.board.isDone(taskId)) null else TaskPlan(ui.board, state.history),
    onComplete = { actions.taskEditing.onSetTaskDone(taskId, !ui.board.isDone(taskId)) },
    onStart = actions.taskEditing.onStartFocus?.takeUnless {
        state.hasActiveTimer() || ui.board.isDone(taskId)
    }?.let { start ->
        {
            start(taskId)
            ui.navigation.activeTab = MainTab.Timer
        }
    },
    onDelete = { actions.onDeleteTask(taskId) },
    onSelectFocus = { actions.onSelectTask(taskId) },
    onBeginRename = { actions.taskEditing.onBeginRename(taskId) },
    onCancelRename = actions.taskEditing.onCancelRename,
    onRename = { title -> actions.taskEditing.onRename(taskId, title) },
)

private fun LazyListScope.patternTab(
    state: AppState,
    actions: TimerScreenActions,
    mutationsEnabled: Boolean,
) {
    item {
        val context = LocalContext.current
        TextButton(onClick = { launchNotificationSettings(context.packageName) { context.startActivity(it) } }) {
            Text(stringResource(R.string.alert_settings))
        }
    }
    item {
        PatternSection(
            state.settings,
            state.timer,
            mutationsEnabled,
            actions.onSelectPhase,
            actions.onChangeDuration,
            actions.onSetAutoStart,
            Modifier.padding(horizontal = 16.dp, vertical = 18.dp),
        )
    }
}

private fun sortedRecentHistory(history: List<HistoryItem>): List<HistoryItem> {
    if (history.size <= 1) return history
    return history
        .map { item -> item to historyEpoch(item) }
        .sortedByDescending { it.second }
        .map { it.first }
}

private fun LazyListScope.arrivalsTab(
    state: AppState,
    history: List<HistoryItem>,
    knownTaskTitles: Map<String, String>,
) {
    arrivalsSummary(state, history)
    arrivalsRunLog(state, history, knownTaskTitles = knownTaskTitles)
}

// The summary title sits this far below the top of its list. Beside it, the
// run log pane starts its first row at the same depth.
internal val ArrivalsTitleVerticalPadding = 18.dp

// Each run log row is padded this much above and below, so two rows sit
// twice this apart.
internal val RunLogRowVerticalPadding = 5.dp

internal fun LazyListScope.arrivalsSummary(state: AppState, history: List<HistoryItem>) {
    item {
        HistoryTitle(
            history.size,
            runLogLabel(state),
            Modifier.padding(horizontal = 16.dp, vertical = ArrivalsTitleVerticalPadding),
        )
    }
    if (history.isNotEmpty()) {
        item { DailyTimetable(state, Modifier.padding(horizontal = 16.dp)) }
        item { WeeklyFocus(state, Modifier.padding(horizontal = 16.dp)) }
    }
    item {
        CompletedFocusBreakdown(
            history,
            state.knownTasks,
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
}

internal fun LazyListScope.arrivalsRunLog(
    state: AppState,
    history: List<HistoryItem>,
    rowVerticalPadding: Dp = RunLogRowVerticalPadding,
    knownTaskTitles: Map<String, String> = state.knownTasks.associateBy({ it.id }, { it.title }),
) {
    if (history.isEmpty()) {
        item {
            EmptyTabCard(
                stringResource(R.string.no_arrivals_yet),
                stringResource(R.string.your_first_run_appears_here),
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
        }
    } else {
        items(history, key = { it.id }) { historyItem ->
            Column(Modifier.animateItem().animateResize().fadeOnChange(historyItem)) {
                HistoryRow(
                    historyItem,
                    historyItem.taskId?.let { knownTaskTitles[it] },
                    state.authStatus == AuthStatus.SignedIn,
                    Modifier.padding(horizontal = 16.dp, vertical = rowVerticalPadding),
                )
                RepeatFocusAction(state, historyItem)
            }
        }
    }
}

private fun LazyListScope.networkTab(
    state: AppState,
    actions: TimerScreenActions,
    mutationsEnabled: Boolean,
    roomNameDraft: RoomNameDraftState,
) {
    if (state.completionSyncError) item {
        Text(stringResource(R.string.completion_sync_error), color = dangerTextColor())
        if (state.authStatus == AuthStatus.SignedIn) {
            TextButton(onClick = actions.onRefresh) { Text(stringResource(R.string.retry)) }
        }
    }
    item {
        NetworkSection(
            state,
            mutationsEnabled,
            networkActions(actions),
            roomNameDraft,
            actions.joinInviteDraft,
            actions.onJoinInviteChange,
            Modifier.padding(horizontal = 16.dp, vertical = 18.dp),
            joinInviteFailed = actions.joinInviteFailed,
        )
    }
}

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
private fun EmptyTabCard(title: String, description: String, modifier: Modifier) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Text(
                description,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun TimerScreenDialogs(state: AppState, actions: TimerScreenActions, ui: TimerScreenUiState) {
    val dialogs = ui.dialogs
    if (dialogs.showAccount && state.authStatus == AuthStatus.SignedIn) {
        AccountDialog(state, actions, dialogs, ui.navigation)
    }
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
private fun AccountDialog(
    state: AppState,
    actions: TimerScreenActions,
    dialogs: TimerDialogState,
    navigation: TimerNavigationState,
) {
    AlertDialog(
        onDismissRequest = { dialogs.showAccount = false },
        title = { Text(stringResource(R.string.account_sync)) },
        text = { AccountDialogContent(state, actions, dialogs, navigation) },
        confirmButton = {
            TextButton(
                onClick = { dialogs.showAccount = false },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.done))
            }
        },
    )
}

@Composable
private fun AccountDialogContent(
    state: AppState,
    actions: TimerScreenActions,
    dialogs: TimerDialogState,
    navigation: TimerNavigationState,
) {
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(state.user?.email.orEmpty(), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.cloud_sync_value, syncLabel(state)))
        Text(stringResource(R.string.peer_route_value, networkStatusTitle(state.network.status)))
        AccountDialogLinks(actions, dialogs, navigation)
    }
}

@Composable
private fun AccountDialogLinks(
    actions: TimerScreenActions,
    dialogs: TimerDialogState,
    navigation: TimerNavigationState,
) {
    AccountLink(R.string.open_network_routes) {
        dialogs.showAccount = false
        navigation.activeTab = MainTab.Network
    }
    AccountLink(R.string.privacy_policy, onClick = actions.onOpenPrivacy)
    AccountLink(R.string.sign_out) {
        dialogs.showAccount = false
        dialogs.showLogout = true
    }
    AccountLink(R.string.delete_account, destructive = true) {
        dialogs.showAccount = false
        dialogs.showDelete = true
    }
}

@Composable
private fun AccountLink(labelRes: Int, destructive: Boolean = false, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(
            stringResource(labelRes),
            color = if (destructive) dangerTextColor() else androidx.compose.ui.graphics.Color.Unspecified,
        )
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
                Text(
                    stringResource(R.string.delete_forever),
                    color = dangerTextColor(),
                )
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

// UX round 2: sign-out completes a task delete that waits for Undo, so the
// warning counts it with the changes that have not synced.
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
                Text(
                    stringResource(R.string.sign_out),
                    color = dangerTextColor(),
                    fontWeight = FontWeight.Bold,
                )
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
        if (resolution.pendingStrategy != null) {
            Text(stringResource(R.string.retry_sends_the_exact_saved_request_id_and))
        }
    }
}

@Composable
private fun WorkspaceSummary(source: String, preview: WorkspacePreview, sessions: Int) {
    val durations = preview.durations
    Text(catalogStringResource(R.string.workspace_summary, source, preview.taskCount, sessions),
        style = MaterialTheme.typography.titleSmall)
    Text(catalogStringResource(
        R.string.workspace_settings,
        formatTaskDuration(durations.focus),
        formatTaskDuration(durations.shortBreak),
        formatTaskDuration(durations.longBreak),
        stringResource(if (preview.autoStartBreaks) R.string.automatic_breaks else R.string.manual_breaks),
    ))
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
        ) {
            Text(stringResource(R.string.keep_local))
        }
        TextButton(
            onClick = { onSelect(BootstrapStrategy.KeepRemote) },
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.keep_remote))
        }
        TextButton(
            onClick = { onSelect(BootstrapStrategy.Merge) },
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.keep_both))
        }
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
