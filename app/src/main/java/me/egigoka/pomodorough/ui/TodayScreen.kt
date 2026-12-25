package me.egigoka.pomodorough.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.LaterPlannedTask
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.TodayPlannedTask

internal const val TodayWideLayoutTag = "todayWideLayout"
internal const val TodayPhoneLayoutTag = "todayPhoneLayout"
internal const val TodayCompactLandscapeLayoutTag = "todayCompactLandscapeLayout"
private const val CompactLandscapePanelShare = 0.4f

internal data class TodayScreenData(
    val dayKey: LocalDayKey,
    val finishedToday: List<HistoryItem>,
    val todayRows: List<TodayPlannedTask>,
    val laterRows: List<LaterPlannedTask>,
    val doneTasks: List<FocusTask>,
    val tasksById: Map<String, FocusTask>,
    val knownTaskTitles: Map<String, String>,
    val finishedCounts: Map<String, Int>,
)

internal class TodayInteractiveState(
    val selectedRowId: String?,
    val showEarlier: Boolean,
    val showDone: Boolean,
    val onSelectRow: (String?) -> Unit,
    val onToggleEarlier: () -> Unit,
    val onToggleDone: () -> Unit,
)

@Composable
internal fun rememberTodayScreenData(state: AppState, pendingDeletionTaskId: String?): TodayScreenData {
    val dayKey = rememberLocalDayKey()
    val finishedToday = remember(state.history, dayKey) { todayFinishedSessions(state.history, dayKey) }
    val tasksById = remember(state.tasks) { state.tasks.associateBy { it.id } }
    val knownTaskTitles = remember(state.knownTasks) { state.knownTasks.associateBy({ it.id }, { it.title }) }
    val finishedCounts = remember(state.history) {
        state.history.asSequence()
            .filter { it.phase == TimerPhase.Focus && it.status == TimerStatus.Completed && it.taskId != null }
            .groupingBy { it.taskId!! }
            .eachCount()
    }
    val todayRows = remember(state.todayPlan, state.tasks, state.completedTaskIds, pendingDeletionTaskId) {
        effectiveTodayRows(state, pendingDeletionTaskId)
    }
    val laterRows = remember(state.laterPlan, state.tasks, state.completedTaskIds, todayRows, pendingDeletionTaskId) {
        effectiveLaterRows(state, todayRows, pendingDeletionTaskId)
    }
    val doneTasks = remember(state.tasks, state.completedTaskIds, pendingDeletionTaskId) {
        state.tasks.filter { it.id in state.completedTaskIds && it.id != pendingDeletionTaskId }
    }
    return TodayScreenData(dayKey, finishedToday, todayRows, laterRows, doneTasks, tasksById, knownTaskTitles, finishedCounts)
}

private fun effectiveTodayRows(state: AppState, pendingDeletionId: String?): List<TodayPlannedTask> {
    val openIds = state.tasks.asSequence()
        .map { it.id }
        .filter { it !in state.completedTaskIds && it != pendingDeletionId }
        .toSet()
    return state.todayPlan.filter { it.taskId in openIds }
}

private fun effectiveLaterRows(
    state: AppState,
    todayRows: List<TodayPlannedTask>,
    pendingDeletionId: String?,
): List<LaterPlannedTask> {
    val todayIds = todayRows.map { it.taskId }.toSet()
    val openIds = state.tasks.asSequence()
        .map { it.id }
        .filter { it !in state.completedTaskIds && it != pendingDeletionId && it !in todayIds }
        .toSet()
    val fromPlan = state.laterPlan.filter { it.taskId in openIds }
    val plannedIds = fromPlan.map { it.taskId }.toSet()
    val missing = state.tasks
        .filter { it.id in openIds && it.id !in plannedIds }
        .map { LaterPlannedTask(taskId = it.id) }
    return fromPlan + missing
}

@Composable
internal fun TodayScreen(
    state: AppState,
    actions: TimerScreenActions,
    contentActions: TimerContentActions,
    ui: TimerScreenUiState,
    mutationsEnabled: Boolean,
    padding: PaddingValues,
    onOpenMountains: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val data = rememberTodayScreenData(state, actions.taskEditing.pendingDeletion?.taskId)
    val heroState = rememberTimerHeroState(state, mutationsEnabled)
    var selectedRowId by rememberSaveable { mutableStateOf<String?>(null) }
    var showEarlier by rememberSaveable { mutableStateOf(false) }
    var showDone by rememberSaveable { mutableStateOf(false) }
    var estimateTask by remember { mutableStateOf<FocusTask?>(null) }
    val listActions = rememberTodayListActions(state, actions) { estimateTask = it }
    val interactive = TodayInteractiveState(
        selectedRowId, showEarlier, showDone,
        { selectedRowId = it }, { showEarlier = !showEarlier }, { showDone = !showDone },
    )
    estimateTask?.let { task ->
        val current = state.todayPlan.firstOrNull { it.taskId == task.id }?.estimate
            ?: state.laterPlan.firstOrNull { it.taskId == task.id }?.estimate
        TaskEstimateDialog(task, current, { actions.onSetTaskEstimate(task.id, it) }) { estimateTask = null }
    }
    BoxWithConstraints(Modifier.fillMaxSize().scaffoldContentAboveKeyboard(padding)) {
        val wide = maxWidth >= ExpandedWindowWidthBreakpoint && maxHeight >= MediumWindowHeightBreakpoint
        val compactLandscape = maxHeight < MediumWindowHeightBreakpoint && maxWidth > maxHeight
        TimerPullToRefresh(state, actions.onRefresh, Modifier.fillMaxSize()) {
            when {
                compactLandscape -> TodayCompactLandscapeContent(
                    state, heroState, data, actions, contentActions, listActions, ui,
                    interactive, mutationsEnabled, onOpenMountains, onOpenSettings,
                )
                wide -> TodayWideContent(
                    state, heroState, data, actions, contentActions, listActions, ui,
                    interactive, mutationsEnabled, maxWidth, maxHeight, onOpenMountains, onOpenSettings,
                )
                else -> TodayPhoneContent(
                    state, heroState, data, actions, contentActions, listActions, ui,
                    interactive, mutationsEnabled, maxWidth, maxHeight, onOpenMountains, onOpenSettings,
                )
            }
        }
    }
}

@Composable
private fun TodayCompactLandscapeContent(
    state: AppState, heroState: TimerHeroState, data: TodayScreenData,
    actions: TimerScreenActions, contentActions: TimerContentActions, listActions: TodayListActions,
    ui: TimerScreenUiState, interactive: TodayInteractiveState, mutationsEnabled: Boolean,
    onOpenMountains: () -> Unit, onOpenSettings: () -> Unit,
) {
    val hushAlpha = breakHushAlpha()
    val dayLandscape = rememberTodayLandscape(data.dayKey, state.history, actions.onComputeLandscape)
    var showLater by rememberSaveable { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .padding(horizontal = 16.dp)
            .testTag(TodayCompactLandscapeLayoutTag),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TodayCompactLandscapePanel(
            state, data, dayLandscape, actions, contentActions, listActions, ui, interactive,
            showLater, { showLater = !showLater }, mutationsEnabled, hushAlpha,
            onOpenMountains, onOpenSettings,
            Modifier.weight(CompactLandscapePanelShare).fillMaxHeight(),
        )
        TimerHero(
            state = heroState,
            actions = contentActions.hero,
            landscape = true,
            modifier = Modifier
                .weight(1f - CompactLandscapePanelShare)
                .fillMaxHeight()
                .padding(vertical = 8.dp),
        )
    }
}

@Composable
private fun TodayCompactLandscapePanel(
    state: AppState, data: TodayScreenData, dayLandscape: me.egigoka.pomodorough.data.LandscapeResult?,
    actions: TimerScreenActions, contentActions: TimerContentActions, listActions: TodayListActions,
    ui: TimerScreenUiState, interactive: TodayInteractiveState, showLater: Boolean, onToggleLater: () -> Unit,
    mutationsEnabled: Boolean, hushAlpha: Float, onOpenMountains: () -> Unit, onOpenSettings: () -> Unit,
    modifier: Modifier,
) {
    LazyColumn(
        state = ui.todayListState,
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(top = 4.dp, bottom = tabListBottomPadding(ui)),
    ) {
        item(key = "top_bar") { TodayTopBar(data.dayKey, onOpenSettings, compact = true) }
        item(key = "mountains_strip") { TodayMountainsStrip(dayLandscape, onOpenMountains, showNowMark = true) }
        if (state.localAccountResetRequired && state.authStatus != AuthStatus.SignedOut) {
            item(key = "reset_local") { ResetLocalAccountButton(contentActions.header.onResetLocalAccount) }
        }
        item(key = "compact_messages") { TimerScreenMessages(state, contentActions) }
        item(key = "typed_start") { TodayTypedStart(state, mutationsEnabled, actions, Modifier.alpha(hushAlpha)) }
        finishedSessionsSection(
            data.finishedToday, data.knownTaskTitles, data.dayKey.zone,
            interactive.showEarlier, interactive.onToggleEarlier, Modifier.alpha(hushAlpha),
        )
        todayTaskSections(
            data, interactive, actions.taskEditing.editingTaskId, mutationsEnabled, listActions,
            Modifier.alpha(hushAlpha), laterExpanded = showLater, onToggleLater = onToggleLater,
        )
    }
}

@Composable
private fun rememberTodayListActions(
    state: AppState,
    actions: TimerScreenActions,
    onOpenEstimate: (FocusTask) -> Unit,
): TodayListActions = remember(state.timer, actions) {
    TodayListActions(
        onStartTask = { taskId ->
            val start = actions.taskEditing.onStartFocus
            if (!state.hasActiveTimer() && start != null) start(taskId) else actions.onSelectTask(taskId)
        },
        onPlanToday = actions.onPlanTaskForToday,
        onMoveToLater = actions.onUnplanTask,
        onSetDone = actions.taskEditing.onSetTaskDone,
        onBeginRename = actions.taskEditing.onBeginRename,
        onCancelRename = actions.taskEditing.onCancelRename,
        onRename = actions.taskEditing.onRename,
        onOpenEstimate = onOpenEstimate,
        onDelete = actions.onDeleteTask,
    )
}

@Composable
private fun TodayPhoneContent(
    state: AppState, heroState: TimerHeroState, data: TodayScreenData,
    actions: TimerScreenActions, contentActions: TimerContentActions, listActions: TodayListActions,
    ui: TimerScreenUiState, interactive: TodayInteractiveState, mutationsEnabled: Boolean,
    viewportWidth: Dp, viewportHeight: Dp, onOpenMountains: () -> Unit, onOpenSettings: () -> Unit,
) {
    val fontScale = LocalConfiguration.current.fontScale
    var messagesHeightPx by remember { mutableIntStateOf(0) }
    val messagesHeight = with(LocalDensity.current) { messagesHeightPx.toDp() }
    val messagesBelowDial = messagesHeight > viewportHeight * 0.32f
    val dialSize = todayPhoneDialDiameter(
        viewportWidth, viewportHeight, fontScale, if (messagesBelowDial) 0.dp else messagesHeight,
    )
    val hushAlpha = breakHushAlpha()
    val pad = Modifier.padding(horizontal = 16.dp)
    val dayLandscape = rememberTodayLandscape(data.dayKey, state.history, actions.onComputeLandscape)
    LazyColumn(
        state = ui.todayListState,
        modifier = Modifier.fillMaxSize().testTag(TodayPhoneLayoutTag),
        contentPadding = PaddingValues(bottom = tabListBottomPadding(ui)),
    ) {
        item(key = "top_bar") { TodayTopBar(data.dayKey, onOpenSettings) }
        item(key = "mountains_strip") {
            TodayMountainsStrip(dayLandscape, onOpenMountains, pad.padding(bottom = 2.dp), showNowMark = true)
        }
        if (!messagesBelowDial) {
            item(key = "today_messages_box") {
                MeasuredTodayMessages(state, contentActions) { messagesHeightPx = it }
            }
        }
        finishedSessionsSection(
            data.finishedToday, data.knownTaskTitles, data.dayKey.zone,
            interactive.showEarlier, interactive.onToggleEarlier, pad.alpha(hushAlpha),
        )
        item(key = "dial_section") {
            TodayDialSection(state, heroState, contentActions.hero, dialSize, pad.padding(vertical = 2.dp))
        }
        if (messagesBelowDial) {
            item(key = "today_messages_box") {
                MeasuredTodayMessages(state, contentActions) { messagesHeightPx = it }
            }
        }
        item(key = "typed_start") {
            TodayTypedStart(state, mutationsEnabled, actions, pad.padding(top = 4.dp, bottom = 8.dp).alpha(hushAlpha))
        }
        todayTaskSections(data, interactive, actions.taskEditing.editingTaskId, mutationsEnabled, listActions, pad.alpha(hushAlpha))
    }
}

@Composable
private fun rememberTodayLandscape(
    dayKey: LocalDayKey,
    history: List<HistoryItem>,
    compute: (List<me.egigoka.pomodorough.data.LandscapeSpan>, List<HistoryItem>) -> me.egigoka.pomodorough.data.LandscapeResult?,
): me.egigoka.pomodorough.data.LandscapeResult? = remember(dayKey, history) {
    val spans = me.egigoka.pomodorough.data.buildLandscapeSpans(
        me.egigoka.pomodorough.data.LandscapeRange.Day, dayKey.day, dayKey.zone,
    )
    compute(spans, history)
}

@Composable
private fun MeasuredTodayMessages(
    state: AppState,
    contentActions: TimerContentActions,
    onHeight: (Int) -> Unit,
) {
    Column(Modifier.onSizeChanged { onHeight(it.height) }) {
        TimerScreenMessages(state, contentActions, Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
    }
}

@Composable
private fun TodayWideContent(
    state: AppState, heroState: TimerHeroState, data: TodayScreenData,
    actions: TimerScreenActions, contentActions: TimerContentActions, listActions: TodayListActions,
    ui: TimerScreenUiState, interactive: TodayInteractiveState, mutationsEnabled: Boolean,
    viewportWidth: Dp, viewportHeight: Dp, onOpenMountains: () -> Unit, onOpenSettings: () -> Unit,
) {
    val dialSize = todayWideDialDiameter(viewportWidth * 0.45f, viewportHeight)
    val hushAlpha = breakHushAlpha()
    val dayLandscape = remember(data.dayKey, state.history) {
        val spans = me.egigoka.pomodorough.data.buildLandscapeSpans(
            me.egigoka.pomodorough.data.LandscapeRange.Day, data.dayKey.day, data.dayKey.zone,
        )
        actions.onComputeLandscape(spans, state.history)
    }
    Column(Modifier.fillMaxSize().testTag(TodayWideLayoutTag)) {
        TodayTopBar(data.dayKey, onOpenSettings)
        TodayMountainsStrip(
            dayLandscape,
            onOpenMountains,
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            showNowMark = true,
        )
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            TodayWideLeftPane(state, heroState, actions, contentActions, mutationsEnabled, dialSize, hushAlpha, Modifier.weight(0.45f))
            TodayWideRightPane(state, data, contentActions, listActions, ui, interactive, actions.taskEditing.editingTaskId, mutationsEnabled, hushAlpha, Modifier.weight(0.55f))
        }
    }
}

@Composable
private fun TodayWideLeftPane(
    state: AppState, heroState: TimerHeroState, actions: TimerScreenActions,
    contentActions: TimerContentActions, mutationsEnabled: Boolean,
    dialSize: Dp, hushAlpha: Float, modifier: Modifier,
) {
    Column(
        modifier = modifier.fillMaxHeight().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TodayDialSection(state, heroState, contentActions.hero, dialSize, Modifier.padding(top = 8.dp))
        TodayTypedStart(state, mutationsEnabled, actions, Modifier.padding(bottom = 16.dp).alpha(hushAlpha))
    }
}

@Composable
private fun TodayWideRightPane(
    state: AppState, data: TodayScreenData, contentActions: TimerContentActions, listActions: TodayListActions,
    ui: TimerScreenUiState, interactive: TodayInteractiveState, editingTaskId: String?,
    mutationsEnabled: Boolean, hushAlpha: Float, modifier: Modifier,
) {
    LazyColumn(
        state = ui.todayListState,
        modifier = modifier.fillMaxHeight(),
        contentPadding = PaddingValues(top = 8.dp, bottom = tabListBottomPadding(ui)),
    ) {
        todayMessages(state, contentActions)
        finishedSessionsSection(
            data.finishedToday, data.knownTaskTitles, data.dayKey.zone,
            interactive.showEarlier, interactive.onToggleEarlier, Modifier.alpha(hushAlpha),
        )
        item(key = "now_divider") { TodayNowDivider(data.dayKey.zone) }
        todayTaskSections(data, interactive, editingTaskId, mutationsEnabled, listActions, Modifier.alpha(hushAlpha))
    }
}

@Composable
private fun TodayTypedStart(
    state: AppState,
    mutationsEnabled: Boolean,
    actions: TimerScreenActions,
    modifier: Modifier,
) {
    TypedStartField(
        tasks = state.tasks,
        enabled = state.ready && mutationsEnabled,
        parse = actions.onParseStartText,
        onSubmit = actions.onSubmitStartText,
        modifier = modifier,
    )
}

private fun LazyListScope.todayTaskSections(
    data: TodayScreenData,
    interactive: TodayInteractiveState,
    editingTaskId: String?,
    mutationsEnabled: Boolean,
    listActions: TodayListActions,
    rowModifier: Modifier,
    laterExpanded: Boolean = true,
    onToggleLater: (() -> Unit)? = null,
) {
    todayPlanSection(
        data.todayRows, data.tasksById, data.finishedCounts, interactive.selectedRowId,
        editingTaskId, mutationsEnabled, interactive.onSelectRow, listActions, rowModifier,
    )
    laterPlanSection(
        data.laterRows, data.tasksById, data.finishedCounts, interactive.selectedRowId,
        editingTaskId, mutationsEnabled, interactive.onSelectRow, listActions, rowModifier,
        expanded = laterExpanded, onToggleExpanded = onToggleLater,
    )
    doneTasksSection(
        data.doneTasks, data.finishedCounts, interactive.showDone,
        mutationsEnabled, interactive.onToggleDone, listActions, rowModifier,
    )
}

private fun LazyListScope.todayMessages(state: AppState, actions: TimerContentActions) {
    item(key = "today_sync_message") {
        syncMessage(state, rememberSyncAttention(state))?.let {
            SyncMessageCard(it, actions, Modifier.animateItem().padding(horizontal = 16.dp, vertical = 4.dp))
        }
    }
    state.notice?.let { notice ->
        item(key = "today_notice") {
            NoticeCard(
                notice,
                actions.onDismissNotice,
                Modifier.animateItem().fadeOnChange(notice).padding(horizontal = 16.dp, vertical = 4.dp),
                noticeRetry(state, actions),
            )
        }
    }
}

/**
 * Proportional dial sizing derived strictly from measured container bounds (no fixed layout sizes).
 * Keeps BOTH the dial AND the first planned task visible above the fold on 390x844 dp phones.
 */
internal fun todayPhoneDialDiameter(
    viewportWidth: Dp,
    viewportHeight: Dp,
    fontScale: Float = 1f,
    messagesHeight: Dp = 0.dp,
): Dp {
    val scaleTrim = viewportHeight * ((fontScale - 1f).coerceAtLeast(0f) * 0.08f)
    val heightBudget = viewportHeight * 0.36f - messagesHeight - scaleTrim
    return minOf(viewportWidth * 0.66f, heightBudget.coerceAtLeast(viewportWidth * 0.32f))
}

internal fun todayWideDialDiameter(paneWidth: Dp, viewportHeight: Dp): Dp =
    minOf(paneWidth * 0.68f, viewportHeight * 0.42f)

@Composable
internal fun TodayDialSection(
    state: AppState,
    heroState: TimerHeroState,
    actions: TimerHeroActions,
    dialSize: Dp,
    modifier: Modifier = Modifier,
) {
    val palette = phasePalette(displayPhase(state.timer, state.settings))
    val ink = MaterialTheme.colorScheme.onBackground
    val flowing = rememberIsFlowPastPlan(state.timer)
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TimerOrbit(heroState, palette, dialSize)
        TodayDialCaption(state, heroState, flowing, ink)
        if (breakJustEnded(state.timer)) {
            if (timerControlState(heroState).hasActiveCompletionAlert) {
                TodayStopSoundButton(heroState.ready, actions.onStopSound)
            }
            BackToItQuestion(heroState, actions, ink)
        } else {
            TodayControlBar(heroState, actions, flowing)
        }
        TimerEndHint(heroState, MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TodayDialCaption(
    state: AppState,
    heroState: TimerHeroState,
    flowing: Boolean,
    ink: Color,
) {
    if (activeBreak(state.timer)) {
        BreakSuggestionText(state.timer, ink, Modifier.padding(vertical = 2.dp))
        return
    }
    val activeTitle = heroState.tasks.firstOrNull { it.id == heroState.selectedTaskId }?.title
    if (!activeTitle.isNullOrBlank()) {
        Text(
            activeTitle,
            style = MaterialTheme.typography.titleMedium,
            color = ink,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (flowing && heroState.timer?.status != TimerStatus.Running) {
        Text(
            stringResource(R.string.flow_zero_alert),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun TodayControlBar(
    state: TimerHeroState,
    actions: TimerHeroActions,
    flowing: Boolean,
) {
    val controls = timerControlState(state)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = maxWidth * PortraitActionsGapShare
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            Button(
                onClick = if (flowing) actions.onFinishTimer else actions.onToggleTimer,
                enabled = state.ready,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = primaryTimerButtonColors(),
            ) {
                val label = if (flowing) {
                    stringResource(R.string.finish)
                } else {
                    timerToggleLabel(controls.status, state.settings.selectedPhase)
                }
                Text(label, Modifier.fadeOnChange(label))
            }
            TodaySecondaryActions(state, controls, flowing, actions)
        }
    }
}

@Composable
private fun TodayStopSoundButton(enabled: Boolean, onStopSound: () -> Unit) {
    val border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = ControlOutlineAlpha))
    OutlinedButton(
        onClick = onStopSound,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp),
        border = border,
    ) { Text(stringResource(R.string.stop_sound)) }
}

@Composable
private fun TodaySecondaryActions(
    state: TimerHeroState,
    controls: TimerControlState,
    flowing: Boolean,
    actions: TimerHeroActions,
) {
    val border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = ControlOutlineAlpha))
    when {
        controls.active -> TodayActiveSecondaryActions(state, controls, flowing, border, actions)
        controls.hasActiveCompletionAlert -> TodayStopSoundButton(state.ready, actions.onStopSound)
        else -> skipDestinationPhase(state)?.let { destination ->
            OutlinedButton(
                onClick = { actions.onSelectPhase(destination) }, enabled = state.ready,
                modifier = Modifier.heightIn(min = 48.dp), border = border,
            ) { Text(stringResource(R.string.skip_to_phase, phaseLabel(destination).lowercase())) }
        }
    }
}

@Composable
private fun TodayActiveSecondaryActions(
    state: TimerHeroState,
    controls: TimerControlState,
    flowing: Boolean,
    border: BorderStroke,
    actions: TimerHeroActions,
) {
    val tonalLabel = when {
        !flowing -> R.string.finish
        controls.status == TimerStatus.Paused -> R.string.resume
        else -> R.string.pause
    }
    FilledTonalButton(
        onClick = if (flowing) actions.onToggleTimer else actions.onFinishTimer,
        enabled = state.ready,
        modifier = Modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            disabledContainerColor = disabledFilledContainerColor(),
            disabledContentColor = disabledFilledContentColor(),
        ),
    ) { Text(stringResource(tonalLabel)) }
    OutlinedButton(
        onClick = actions.onCancelTimer,
        enabled = state.ready,
        modifier = Modifier.heightIn(min = 48.dp),
        border = border,
    ) { Text(stringResource(R.string.cancel)) }
}
