package me.egigoka.pomodorough.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.takeOrElse
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.delay
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.BootstrapStrategy
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.NoticeAction
import me.egigoka.pomodorough.data.ResolutionRecovery
import me.egigoka.pomodorough.data.TaskDailySummary
import me.egigoka.pomodorough.data.SyncStatus
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.iroh.IrohConnectionStatus
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import me.egigoka.pomodorough.domain.TimerPresentation

@Composable
internal fun PortraitTimerScreen(
    state: AppState,
    mutationsEnabled: Boolean,
    actions: TimerContentActions,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalConfiguration.current.fontScale
        // UX round 2, M2: the dial gives up the height the message cards really
        // take. A notice with Retry is taller than a plain one.
        var messagesHeightPx by remember { mutableIntStateOf(0) }
        val messagesHeight = with(LocalDensity.current) { messagesHeightPx.toDp() }
        val viewportHeight = maxHeight
        val orbitSize = portraitOrbitSize(viewportHeight, maxWidth, fontScale, messagesHeight)
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            PortraitFirstViewport(
                viewportHeight = viewportHeight,
                header = { AppHeader(state, actions.header) },
                messages = { PortraitMessages(state, actions) { messagesHeightPx = it } },
                hero = { PortraitHero(state, mutationsEnabled, actions, orbitSize) },
            )
        }
    }
}

// The cards report their full height. They do not scroll on their own: the
// outer screen is the only portrait scroll container (R43-A01).
@Composable
private fun PortraitMessages(state: AppState, actions: TimerContentActions, onMessagesHeight: (Int) -> Unit) {
    Column(Modifier.onSizeChanged { onMessagesHeight(it.height) }.animateResize()) {
        TimerScreenMessages(state, actions, Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
    }
}

@Composable
private fun PortraitHero(state: AppState, mutationsEnabled: Boolean, actions: TimerContentActions, orbitSize: Dp) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        TimerHero(
            state = rememberTimerHeroState(state, mutationsEnabled),
            actions = actions.hero,
            orbitMaxSize = orbitSize,
        )
    }
}

// Header-aware deduction replaces the fixed 230.dp: base chrome plus
// fontScale growth (header/buttons wrap taller) plus the measured height
// of the message cards.
internal fun portraitOrbitDeduction(fontScale: Float, messagesHeight: Dp): Dp {
    val base = 230.dp
    val fontExtra = when {
        fontScale >= 2f -> 72.dp
        fontScale >= 1.3f -> 40.dp
        fontScale >= 1.15f -> 20.dp
        else -> 0.dp
    }
    return base + fontExtra + messagesHeight
}

internal fun portraitOrbitSize(
    availableHeight: Dp,
    availableWidth: Dp,
    fontScale: Float,
    messagesHeight: Dp,
): Dp {
    val deduced = availableHeight - portraitOrbitDeduction(fontScale, messagesHeight)
    val byWidth = availableWidth - 24.dp
    return minOf(deduced, byWidth).coerceIn(132.dp, 318.dp)
}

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

// AND-26: landscape Timer shows the same header as every other screen, with
// sign-in, the account and the sync chip. B1: a landscape viewport is too
// short to stack the header and message cards above the hero and still show
// the primary timer control, so they scroll in a column beside the hero,
// which keeps the full height. The header offers the local reset only while
// signed out, so the side panel adds the reset button in the other states.
@Composable
private fun LandscapeSidePanel(state: AppState, actions: TimerContentActions, modifier: Modifier) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).animateResize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AppHeader(state, actions.header)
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
    // Reading observed.value subscribes this composition scope to broadcast and resume updates.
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

// UX round 2, L5: AppState.conflict is a diagnostic (the repository logs it).
// The card never renders it; it shows one authored sentence instead.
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
private fun ResetLocalAccountButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(onClick = onClick, modifier = modifier.heightIn(min = 48.dp)) {
        Text(
            stringResource(R.string.reset_local_account),
            color = dangerTextColor(),
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
internal fun AppHeader(
    state: AppState,
    actions: AppHeaderActions,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = panelSurface(),
        contentColor = panelInk(),
        shape = RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp),
    ) {
        Column(Modifier.padding(start = 16.dp, top = 8.dp, end = 10.dp, bottom = 10.dp)) {
            HeaderTopRow(state, actions)
            HeaderAccountRow(state)
        }
    }
}

@Composable
private fun HeaderTopRow(state: AppState, actions: AppHeaderActions) {
    // R52-A06: the unweighted wordmark starved Sign in to one pixel at
    // 320dp/font scale 2. Enlarged-text headers stack so the wordmark
    // and the auth action each keep full measured width; the default
    // row weights the wordmark with a single-line ellipsis so the
    // action always keeps its intrinsic width and 48dp touch target.
    // End alignment stays RTL-aware, as does the row.
    if (LocalConfiguration.current.fontScale >= 1.3f) {
        Column(Modifier.fillMaxWidth()) {
            BrandMark(compact = true, labelMaxLines = 1)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ShowAsClockButton()
                HeaderAuthAction(state, actions)
            }
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrandMark(compact = true, modifier = Modifier.weight(1f), labelMaxLines = 1)
            ShowAsClockButton()
            HeaderAuthAction(state, actions)
        }
    }
}

/** DESIGN §6: the offer is a top-bar button, shown only while another device's timer runs. */
@Composable
private fun ShowAsClockButton() {
    val show = LocalShowAsClock.current ?: return
    HeaderTextButton(stringResource(R.string.show_as_clock), show, enabled = true)
}

@Composable
private fun HeaderAuthAction(state: AppState, actions: AppHeaderActions) {
    when (state.authStatus) {
        AuthStatus.SignedIn -> HeaderTextButton(
            stringResource(R.string.account), actions.onLogout, enabled = true,
        )
        AuthStatus.SigningIn -> HeaderTextButton(stringResource(R.string.signing_in), {}, enabled = false)
        AuthStatus.Loading -> HeaderTextButton(stringResource(R.string.checking), {}, enabled = false)
        AuthStatus.SignedOut -> {
            val reset = state.localAccountResetRequired
            TextButton(
                onClick = if (reset) actions.onResetLocalAccount else actions.onSignIn,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(if (reset) R.string.reset_local_account else R.string.sign_in),
                    color = if (reset) dangerTextColor() else panelInk(),
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun HeaderTextButton(label: String, onClick: () -> Unit, enabled: Boolean) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(label, color = panelInk())
    }
}

// DESIGN §4: the header says nothing about sync. The sync status lives in the Sync tab.
@Composable
private fun HeaderAccountRow(state: AppState) {
    val accountLabel = headerAccountLabel(state)
    if (accountLabel.isBlank()) return
    Text(
        text = accountLabel,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp).fadeOnChange(accountLabel),
        color = panelInk(),
        style = MaterialTheme.typography.bodyMedium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.End,
    )
}

@Composable
private fun headerAccountLabel(state: AppState): String = when (state.authStatus) {
    AuthStatus.SignedIn -> state.user?.name?.ifBlank { state.user.email } ?: stringResource(R.string.signed_in)
    AuthStatus.Loading -> stringResource(R.string.checking_account_2)
    AuthStatus.SigningIn -> stringResource(R.string.signing_in_2)
    AuthStatus.SignedOut -> ""
}

internal enum class MainTab(val labelRes: Int) {
    Timer(R.string.timer),
    Tasks(R.string.tasks),
    Pattern(R.string.pattern),
    Arrivals(R.string.arrivals),
    Network(R.string.network),
}

// Compact mode shrinks labels instead of dropping them so the 5-icon
// bar stays understandable at large fontScale.
internal fun shouldCompactNavLabels(fontScale: Float): Boolean = fontScale >= 1.3f

internal fun navLabelFontSize(fontScale: Float): androidx.compose.ui.unit.TextUnit =
    if (shouldCompactNavLabels(fontScale)) 10.sp else androidx.compose.ui.unit.TextUnit.Unspecified

private fun mainTabIcon(tab: MainTab): ImageVector = when (tab) {
    MainTab.Timer -> TabIcons.Timer
    MainTab.Tasks -> TabIcons.Checklist
    MainTab.Pattern -> TabIcons.Tune
    MainTab.Arrivals -> TabIcons.History
    MainTab.Network -> TabIcons.Hub
}

internal const val RailListTag = "landscapeRailList"

// The bar and rail share the header palette and gold selection indicator.
@Composable
private fun stationBarItemColors(subdued: Boolean) = NavigationBarItemDefaults.colors(
    selectedIconColor = if (subdued) panelInk(Cloud) else Ink,
    selectedTextColor = if (subdued) panelInk(Cloud) else panelInk(Butter),
    indicatorColor = if (subdued) panelInk(Cloud).copy(alpha = 0.14f) else Butter,
    unselectedIconColor = panelInk(Lavender),
    unselectedTextColor = panelInk(Lavender),
)

@Composable
private fun stationRailItemColors(subdued: Boolean) = NavigationRailItemDefaults.colors(
    selectedIconColor = if (subdued) panelInk(Cloud) else Ink,
    selectedTextColor = if (subdued) panelInk(Cloud) else panelInk(Butter),
    indicatorColor = if (subdued) panelInk(Cloud).copy(alpha = 0.14f) else Butter,
    unselectedIconColor = panelInk(Lavender),
    unselectedTextColor = panelInk(Lavender),
)

/** True when DESIGN §4 has something for the user to fix; the Sync tab then carries a dot. */
internal val LocalSyncNeedsAttention = compositionLocalOf { false }

@Composable
private fun MainTabIcon(tab: MainTab, label: String) {
    val icon = @Composable { Icon(imageVector = mainTabIcon(tab), contentDescription = label) }
    if (tab != MainTab.Network || !LocalSyncNeedsAttention.current) return icon()
    val attention = stringResource(R.string.sync_needs_attention)
    BadgedBox(
        badge = { Badge(Modifier.semantics { contentDescription = attention }) },
        modifier = Modifier.testTag(SyncAttentionBadgeTag),
    ) { icon() }
}

internal const val SyncAttentionBadgeTag = "syncAttentionBadge"

@Composable
internal fun MainNavigationRail(
    active: MainTab,
    subdued: Boolean = false,
    onSelect: (MainTab) -> Unit,
) {
    val fontScale = LocalConfiguration.current.fontScale
    NavigationRail(containerColor = panelSurface(), contentColor = panelInk(Cloud)) {
        // The rail column is fixed-height and unscrollable, so short
        // landscape clips trailing destinations. Weight bounds this list
        // to the remaining rail height and scrolls it without touching
        // labels, order, selection, or targets.
        LazyColumn(Modifier.weight(1f).testTag(RailListTag)) {
            items(MainTab.entries, key = { it.name }) { tab ->
                val label = stringResource(tab.labelRes)
                NavigationRailItem(
                    selected = tab == active,
                    onClick = { onSelect(tab) },
                    colors = stationRailItemColors(subdued),
                    icon = { MainTabIcon(tab, label) },
                    label = navLabel(label, fontScale),
                )
            }
        }
    }
}

@Composable
internal fun MainNavigationBar(
    active: MainTab,
    subdued: Boolean = false,
    onSelect: (MainTab) -> Unit,
) {
    val fontScale = LocalConfiguration.current.fontScale
    NavigationBar(containerColor = panelSurface(), contentColor = panelInk(Cloud)) {
        MainTab.entries.forEach { tab ->
            val label = stringResource(tab.labelRes)
            NavigationBarItem(
                selected = tab == active,
                onClick = { onSelect(tab) },
                colors = stationBarItemColors(subdued),
                icon = { MainTabIcon(tab, label) },
                label = navLabel(label, fontScale),
            )
        }
    }
}

internal const val NavigationLabelTag = "navigationLabel"

// Shared by the bar and the rail. Labels stay visible at every font scale
// (v0.42.0 always-visible navigation labels). They compact from 1.3x, and a
// name wider than its item scales down to fit instead of being cut to "Patt…".
private fun navLabel(label: String, fontScale: Float): @Composable () -> Unit = {
    BoxWithConstraints {
        val style = LocalTextStyle.current
        val compact = style.copy(fontSize = navLabelFontSize(fontScale).takeOrElse { style.fontSize })
        Text(
            label,
            modifier = Modifier.testTag(NavigationLabelTag),
            style = fittedSingleLineStyle(label, compact, constraints.maxWidth),
            maxLines = 1,
            softWrap = false,
            // Only a label still too wide at the smallest size, such as a long
            // translation, reaches the ellipsis.
            overflow = TextOverflow.Ellipsis,
        )
    }
}
