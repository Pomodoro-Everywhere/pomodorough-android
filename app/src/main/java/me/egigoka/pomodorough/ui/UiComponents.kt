package me.egigoka.pomodorough.ui

import android.animation.ValueAnimator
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
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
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
import me.egigoka.pomodorough.data.ResolutionRecovery
import me.egigoka.pomodorough.data.TaskDailySummary
import me.egigoka.pomodorough.data.SyncStatus
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.domain.elapsedMinutes
import me.egigoka.pomodorough.domain.finishedEarly
import me.egigoka.pomodorough.data.iroh.IrohConnectionStatus
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import me.egigoka.pomodorough.locale.CatalogClock
import me.egigoka.pomodorough.locale.CatalogLocale

@Composable
internal fun MessageCard(
    title: String,
    message: String,
    containerColor: Color,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = containerColor,
        contentColor = contentColorForContainer(containerColor),
        shape = MaterialTheme.shapes.large,
    ) {
        Row(
            modifier = Modifier.padding(start = 18.dp, top = 14.dp, bottom = 14.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Text(message, style = MaterialTheme.typography.bodyMedium)
            }
            MessageCardButtons(contentColorForContainer(containerColor), onDismiss, onRetry)
        }
    }
}

// Retry sits above Dismiss, so a second button never narrows the message.
@Composable
private fun MessageCardButtons(labelColor: Color, onDismiss: () -> Unit, onRetry: (() -> Unit)?) {
    Column(horizontalAlignment = Alignment.End) {
        if (onRetry != null) {
            TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.retry), color = labelColor)
            }
        }
        TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.dismiss), color = labelColor)
        }
    }
}

@Composable
internal fun NoticeCard(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
) {
    val description = stringResource(R.string.heads_up_message, message)
    val dismissLabel = stringResource(R.string.dismiss)
    val retryLabel = stringResource(R.string.retry)
    val exposure = rememberNoticeCardExposure()
    MessageCard(
        title = stringResource(R.string.heads_up),
        message = message,
        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        onDismiss = onDismiss,
        modifier = modifier.clearAndSetSemantics {
            contentDescription = description
            liveRegion = LiveRegionMode.Polite
            onClick(label = dismissLabel) {
                onDismiss()
                true
            }
            // The card is one node for a screen reader, so Retry is a named
            // action on it. The visible button stays for touch and keyboard.
            if (onRetry != null) {
                customActions = listOf(
                    CustomAccessibilityAction(retryLabel) {
                        onRetry()
                        true
                    },
                )
            }
        }.onGloballyPositioned { exposure?.report(it) },
        onRetry = onRetry,
    )
}

// A notice that offers Retry stays until the user chooses Retry or Dismiss.
// Every other notice goes away after the display time. The time runs only
// while [shown]; when it turns false the time starts again (R55-AV14).
@Composable
internal fun AutoDismissNotice(
    notice: String?,
    onDismiss: () -> Unit,
    offersRetry: Boolean = false,
    shown: Boolean = true,
) {
    val accessibilityManager = LocalAccessibilityManager.current
    val timeoutMillis = accessibilityManager?.calculateRecommendedTimeoutMillis(
        originalTimeoutMillis = 7_000,
        containsIcons = false,
        containsText = true,
        containsControls = true,
    ) ?: 7_000
    LaunchedEffect(notice, timeoutMillis, offersRetry, shown) {
        if (notice != null && !offersRetry && shown) {
            delay(timeoutMillis)
            onDismiss()
        }
    }
}

@Composable
internal fun BrandMark(
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    labelMaxLines: Int = Int.MAX_VALUE,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        BrandOrb(if (compact) 38.dp else 52.dp)
        Spacer(Modifier.width(if (compact) 10.dp else 14.dp))
        Text(
            stringResource(R.string.pomodorough),
            modifier = Modifier.semantics { heading() },
            color = darkModeTextColor(Cloud),
            style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
            maxLines = labelMaxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun BrandOrb(size: androidx.compose.ui.unit.Dp) {
    Box(
        modifier = Modifier
            .size(size)
            .background(
                MaterialTheme.colorScheme.tertiaryContainer,
                RoundedCornerShape(topStart = 50.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 50.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        val lamp = if (LocalPomodoroughDarkTheme.current) Danger else DangerAccent
        Box(Modifier.size(size * 0.4f).background(lamp, CircleShape))
    }
}

@Composable
internal fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelMedium,
    )
}

@Composable
internal fun darkModeTextColor(lightColor: Color): Color =
    if (LocalPomodoroughDarkTheme.current) Color.White else lightColor

// Destructive labels and error text keep a danger colour in both themes.
// The error role follows the theme: dark red on light surfaces, light red
// on dark ones. White would read as an ordinary action.
@Composable
internal fun dangerTextColor(): Color = MaterialTheme.colorScheme.error

// Ink stays dark in both themes, so the light error role (dark red,
// 1.44:1 on Ink) cannot label it. Coral reads on Ink in the light theme;
// the dark error role already does.
@Composable
internal fun dangerTextColorOnInk(): Color =
    if (LocalPomodoroughDarkTheme.current) MaterialTheme.colorScheme.error else Danger

// A77: Lavender keeps Ink text in both themes. White-on-Lavender is
// 2.48:1 (WCAG AA fail); Ink-on-Lavender is 7.13:1. The navy focus card
// keeps Cloud text in both themes (11.5:1). Other containers keep the
// dark-mode inversion (light Butter needs Ink, dark navy tertiary needs
// White).
internal fun textColorOnLavender(): Color = Ink

internal fun contrastRatio(foreground: Color, background: Color): Double {
    val light = relativeLuminance(foreground)
    val dark = relativeLuminance(background)
    val high = maxOf(light, dark)
    val low = minOf(light, dark)
    return (high + 0.05) / (low + 0.05)
}

internal fun relativeLuminance(color: Color): Double =
    0.2126 * linearChannel(color.red) +
        0.7152 * linearChannel(color.green) +
        0.0722 * linearChannel(color.blue)

internal fun linearChannel(value: Float): Double {
    val step = value.toDouble()
    return if (step <= 0.04045) step / 12.92 else Math.pow((step + 0.055) / 1.055, 2.4)
}

@Composable
internal fun contentColorForContainer(container: Color): Color = when (container) {
    Lavender -> textColorOnLavender()
    Violet -> darkModeTextColor(Cloud)
    else -> darkModeTextColor(Ink)
}

internal data class PhasePalette(
    val container: Color,
    val accent: Color,
    val onContainer: Color = Ink,
)

@Composable
internal fun phasePalette(phase: String): PhasePalette = when (phase) {
    TimerPhase.ShortBreak, TimerPhase.LongBreak -> PhasePalette(container = Lavender, accent = DangerAccent)
    else -> focusPalette()
}

// The focus card is platform navy in both themes, the same surface the
// web and Apple dials sit on: the progress arc lights up in signal red,
// the ticks read in Cloud, and ticket gold stays for digits and accents.
@Composable
private fun focusPalette(): PhasePalette =
    PhasePalette(container = Violet, accent = Danger, onContainer = Cloud)

@Composable
internal fun syncLabel(state: AppState): String {
    if (state.network.mode == ReplicationMode.OFFLINE) return stringResource(R.string.local_only)
    if (state.network.mode == ReplicationMode.IROH) return when (state.network.status) {
        IrohConnectionStatus.STARTING -> stringResource(R.string.opening_peer_route)
        IrohConnectionStatus.LISTENING -> stringResource(R.string.ready_for_peers)
        IrohConnectionStatus.SYNCING -> stringResource(R.string.syncing_with_peers)
        IrohConnectionStatus.WAITING_FOR_PEERS -> stringResource(R.string.waiting_for_peers)
        IrohConnectionStatus.CONFLICT -> stringResource(R.string.peer_conflict)
        IrohConnectionStatus.UNAVAILABLE -> stringResource(R.string.peer_route_unavailable)
        IrohConnectionStatus.STOPPED -> stringResource(R.string.peer_route_stopped)
    }
    if (state.historyResolution != null) return stringResource(R.string.history_choice_needed)
    if (state.authStatus != AuthStatus.SignedIn) {
        return when (state.authStatus) {
            AuthStatus.Loading -> stringResource(R.string.checking_account_2)
            AuthStatus.SigningIn -> stringResource(R.string.signing_in_2)
            else -> stringResource(R.string.local_only)
        }
    }
    if (state.completionSyncError) return stringResource(R.string.completion_sync_failed)
    return when (state.syncStatus) {
        SyncStatus.Offline -> if (state.pendingCount > 0) catalogPluralStringResource(R.plurals.offline_queued, state.pendingCount, state.pendingCount) else stringResource(R.string.offline_local)
        SyncStatus.Conflict -> if (state.pendingCount > 0) catalogPluralStringResource(R.plurals.conflict_queued, state.pendingCount, state.pendingCount) else stringResource(R.string.conflict)
        SyncStatus.Syncing -> stringResource(R.string.syncing)
        SyncStatus.Retrying -> if (state.pendingCount > 0) catalogPluralStringResource(R.plurals.retrying_queued, state.pendingCount, state.pendingCount) else stringResource(R.string.retrying_sync)
        SyncStatus.Queued -> catalogPluralStringResource(R.plurals.waiting_to_sync, state.pendingCount, state.pendingCount)
        SyncStatus.Checking -> stringResource(R.string.checking_sync)
        SyncStatus.Synced -> syncedLabel(state.lastSyncAtMs)
    }
}

@Composable
private fun syncedLabel(lastSyncAtMs: Long?): String {
    if (lastSyncAtMs == null) return stringResource(R.string.in_sync)
    val remaining = remember(lastSyncAtMs) { 60_000L - (System.currentTimeMillis() - lastSyncAtMs) }
    var recent by remember(lastSyncAtMs) { mutableStateOf(remaining in 1..60_000L) }
    LaunchedEffect(lastSyncAtMs) {
        if (recent) {
            delay(remaining)
            recent = false
        }
    }
    return stringResource(if (recent) R.string.synced_just_now else R.string.in_sync)
}

internal fun displayPhase(timer: CanonicalTimer?, settings: TimerSettings): String =
    if (timer?.status == TimerStatus.Completed) {
        settings.selectedPhase
    } else {
        timer?.phase ?: settings.selectedPhase
    }

internal fun displayPlannedDurationMs(timer: CanonicalTimer?, settings: TimerSettings): Long {
    val phase = displayPhase(timer, settings)
    return if (timer == null || timer.status == TimerStatus.Completed) {
        settings.durationMsFor(phase)
    } else {
        timer.plannedDurationMs
    }
}

/** One tick per ceiling minute of the displayed timer, matching history display. */
internal fun displayedTickCount(durationMs: Long): Int =
    maxOf(1, ceil(durationMs / 60_000.0).toInt())

@Composable
internal fun confirmationLabel(strategy: BootstrapStrategy): String = when (strategy) {
    BootstrapStrategy.ReplaceRemote -> stringResource(R.string.confirm_device_history)
    BootstrapStrategy.KeepRemote -> stringResource(R.string.confirm_keep_remote)
    BootstrapStrategy.Merge -> stringResource(R.string.confirm_merge)
}

@Composable
internal fun resolutionWarning(strategy: BootstrapStrategy): String = when (strategy) {
    BootstrapStrategy.ReplaceRemote ->
        stringResource(R.string.account_timer_history_tasks_settings_and_queued_changes)
    BootstrapStrategy.KeepRemote ->
        stringResource(R.string.this_device_s_timer_history_tasks_settings_and)
    BootstrapStrategy.Merge ->
        stringResource(R.string.queued_local_changes_will_be_merged_into_account)
}

// AND-31: secondary text on phase cards. Ink at 80% on Lavender is 4.99:1 and Cloud at 80% on
// Violet is 8.07:1; the old 72% left Ink on Lavender at 4.21:1, under the 4.5:1 text minimum.
internal const val SecondaryTextAlpha = 0.8f

// R55-AV08: outlines of the outlined controls on a phase card, the task selector among them.
// Ink at 70% on Lavender is 4.03:1, Cloud at 70% on Violet 6.54:1 and White at 70% on Violet
// 7.42:1. The old 35% selector outline was 1.90:1 on Lavender and 2.74:1 on Violet, and the
// 55% action outline 2.90:1 on Lavender, under the 3:1 a control boundary needs.
internal const val ControlOutlineAlpha = 0.7f

// R55-AV07, R55-AV08: a disabled outlined label keeps the content colour of its surface. The
// Material default, onSurface at 38%, is Ink on the Ink landscape surface (1.00:1) and Ink on
// the Violet focus card (1.12:1). At 60% Ink on Lavender is 3.23:1, Cloud on Violet 5.21:1
// and Cloud on Ink 6.18:1.
internal const val DisabledControlAlpha = 0.6f

// AND-04: the chip colour follows the same route and account branches as syncLabel, so a
// calm label such as "On device" never sits on the attention colour of a stale sync status.
@Composable
internal fun syncColor(state: AppState): Color =
    if (syncNeedsAttention(state)) MaterialTheme.colorScheme.tertiaryContainer else Lavender

internal fun syncNeedsAttention(state: AppState): Boolean = when (state.network.mode) {
    ReplicationMode.OFFLINE -> false
    ReplicationMode.IROH -> roomNeedsAttention(state.network.status)
    ReplicationMode.CENTRALIZED -> cloudNeedsAttention(state)
}

private fun roomNeedsAttention(status: IrohConnectionStatus): Boolean =
    status != IrohConnectionStatus.LISTENING && status != IrohConnectionStatus.WAITING_FOR_PEERS

// Signed out, the Cloud route stays on this device and the chip reads "On device".
private fun cloudNeedsAttention(state: AppState): Boolean = when {
    state.historyResolution != null || state.completionSyncError -> true
    state.authStatus == AuthStatus.SignedIn -> state.syncStatus != SyncStatus.Synced && state.syncStatus != SyncStatus.Offline
    else -> state.authStatus == AuthStatus.Loading || state.authStatus == AuthStatus.SigningIn
}

internal fun timerOutcomeMessage(status: String?): Int? = when (status) {
    TimerStatus.Completed -> R.string.session_complete
    TimerStatus.Cancelled -> R.string.start_again_when_ready
    TimerStatus.Superseded -> R.string.synced_with_your_other_device
    else -> null
}

@Composable
internal fun TimerOutcome(status: String?, color: Color) {
    val message = timerOutcomeMessage(status) ?: return
    Text(
        stringResource(message),
        Modifier.fillMaxWidth(),
        color = color.copy(alpha = SecondaryTextAlpha),
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
    )
}

@Composable
internal fun timerTimeText(minutes: Long, seconds: Long, paused: Boolean, color: Color): AnnotatedString {
    val blinkingAlpha = if (paused && ValueAnimator.areAnimatorsEnabled()) {
        val transition = rememberInfiniteTransition(label = "Paused timer separator")
        val alpha by transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.8f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 450, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "Paused timer separator alpha",
        )
        alpha
    } else {
        1f
    }
    // R55-AV29: the readout digits match the catalog language of the text around them.
    val locale = CatalogLocale.of(LocalContext.current)
    return buildAnnotatedString {
        append(String.format(locale, "%02d", minutes))
        withStyle(SpanStyle(color = color.copy(alpha = blinkingAlpha))) {
            append(":")
        }
        append(String.format(locale, "%02d", seconds))
    }
}

@Composable
internal fun phaseLabel(phase: String): String = when (phase) {
    TimerPhase.ShortBreak -> stringResource(R.string.short_break)
    TimerPhase.LongBreak -> stringResource(R.string.long_break)
    else -> stringResource(R.string.focus)
}

@Composable
internal fun statusLabel(status: String): String = when (status) {
    TimerStatus.Running -> stringResource(R.string.running)
    TimerStatus.Paused -> stringResource(R.string.paused)
    TimerStatus.Completed -> stringResource(R.string.completed)
    TimerStatus.Cancelled -> stringResource(R.string.cancelled)
    TimerStatus.Superseded -> stringResource(R.string.superseded)
    else -> stringResource(R.string.idle)
}

internal fun phaseStamp(phase: String): String = when (phase) {
    TimerPhase.ShortBreak -> "SB"
    TimerPhase.LongBreak -> "LB"
    else -> "F"
}

internal fun historyEpoch(item: HistoryItem): Long {
    val value = item.completedAt ?: item.endedAt ?: return 0
    return runCatching { Instant.parse(value).toEpochMilli() }.getOrDefault(0)
}

@Composable
internal fun formatTaskDuration(milliseconds: Long): String {
    val minutes = milliseconds / 60_000
    if (minutes == 0L) return catalogPluralStringResource(R.plurals.minutes_short, 0, 0)
    val hours = minutes / 60
    val remainingMinutes = minutes % 60
    return when {
        hours == 0L -> catalogPluralStringResource(R.plurals.minutes_short, minutes.toInt(), minutes)
        remainingMinutes == 0L -> catalogPluralStringResource(R.plurals.hours_short, hours.toInt(), hours)
        else -> catalogStringResource(R.string.hours_minutes_short, hours, remainingMinutes)
    }
}

// AND-21: the dial description is spoken, so each count takes its plural
// form, and a zero part is left out ("1 minute", not "1 minutes 0 seconds").
@Composable
internal fun spokenRemainingTime(minutes: Long, seconds: Long): String {
    val minutesText = catalogPluralStringResource(R.plurals.minutes_long, minutes.toInt(), minutes.toInt())
    val secondsText = catalogPluralStringResource(R.plurals.seconds_long, seconds.toInt(), seconds.toInt())
    return when {
        minutes == 0L -> secondsText
        seconds == 0L -> minutesText
        else -> stringResource(R.string.minutes_and_seconds, minutesText, secondsText)
    }
}

@Composable
internal fun taskSummaryDescription(summary: TaskDailySummary): String {
    return catalogPluralStringResource(
        R.plurals.task_summary_accessibility,
        summary.finishedPomodoros,
        summary.task.title,
        summary.finishedPomodoros,
        formatTaskDuration(summary.timeSpentMs),
    )
}

@Composable
internal fun historyDescription(
    item: HistoryItem,
    taskTitle: String?,
    showPending: Boolean,
    formattedDate: String = formatHistoryDate(item),
): String {
    val pending = if (item.pending && showPending) stringResource(R.string.queued_2) else ""
    val task = when {
        taskTitle != null -> stringResource(R.string.history_task, taskTitle)
        item.taskId != null -> stringResource(R.string.deleted_task_2)
        else -> stringResource(R.string.unassigned_2)
    }
    val elapsedMinutes = item.elapsedMinutes()
    val duration = formatTaskDuration(elapsedMinutes?.let { it * 60_000L } ?: item.plannedDurationMs)
    return stringResource(
        R.string.history_accessibility,
        phaseLabel(item.phase),
        historyStatusLabel(item),
        pending,
        formattedDate,
        task,
        if (elapsedMinutes == null && showsPlannedDuration(item.status)) {
            stringResource(R.string.history_planned_duration, duration)
        } else {
            duration
        },
    )
}

// A completed session that Core recorded as shorter than its plan says so.
@Composable
internal fun historyStatusLabel(item: HistoryItem): String =
    if (item.finishedEarly()) stringResource(R.string.finished_early) else statusLabel(item.status)

// UX round 2, B5 (AND-23) and C: a row written by Core 0.55.0 or later carries
// `elapsedMs` and shows the minutes the session ran. A row stored before then
// has only its planned length; a session that did not complete did not run
// that length, so such a row says the minutes were planned.
internal fun showsPlannedDuration(status: String): Boolean = status != TimerStatus.Completed

@Composable
internal fun formatHistoryDate(item: HistoryItem): String {
    val value = item.completedAt ?: item.endedAt ?: return stringResource(R.string.time_not_recorded)
    // expected-silent: malformed timestamp falls back to the not-recorded
    // label; display formatting must never crash the history list.
    val epochMs = runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()
        ?: return stringResource(R.string.time_not_recorded)
    // R55-AV29: the catalog language, not the system locale, with the system 12/24-hour choice.
    // Reading LocalConfiguration recomposes the date when the locale changes.
    LocalConfiguration.current
    return CatalogClock.dateTime(LocalContext.current, epochMs)
}
