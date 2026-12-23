package me.egigoka.pomodorough.ui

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
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LocalContentColor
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
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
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
internal fun TimerHero(
    state: TimerHeroState,
    actions: TimerHeroActions,
    landscape: Boolean = false,
    orbitMaxSize: Dp = 318.dp,
    modifier: Modifier = Modifier,
) {
    if (landscape) {
        LandscapeTimerSurface(modifier) { LandscapeTimerHero(state, actions) }
        return
    }
    val card = timerHeroCardStyle(state)
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = card.containerColor,
        contentColor = card.textColor,
        shape = card.shape,
    ) {
        PortraitTimerHero(
            state, actions, card.palette, card.textColor, orbitMaxSize,
        )
    }
}

// Keep timer controls on their matching backplate in landscape and fold layouts.
@Composable
internal fun LandscapeTimerSurface(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = panelSurface(),
        contentColor = panelInk(),
        shape = RoundedCornerShape(24.dp),
        content = content,
    )
}

// The phase-coloured card of the dial heroes. The top-start and bottom-end
// corners follow the timer status.
internal class TimerHeroCardStyle(
    val palette: PhasePalette,
    val textColor: Color,
    val containerColor: Color,
    val topStartCorner: Dp,
) {
    val shape get() = RoundedCornerShape(
        topStart = topStartCorner,
        topEnd = 22.dp,
        bottomStart = 22.dp,
        bottomEnd = topStartCorner,
    )
}

@Composable
internal fun timerHeroCardStyle(state: TimerHeroState): TimerHeroCardStyle {
    val status = state.timer?.status ?: "idle"
    val palette = phasePalette(displayPhase(state.timer, state.settings))
    val containerColor by animateColorAsState(palette.container, label = "timer container")
    val corner by animateDpAsState(
        targetValue = when (status) {
            TimerStatus.Running -> 68.dp
            TimerStatus.Paused -> 46.dp
            else -> 56.dp
        },
        label = "timer shape",
    )
    return TimerHeroCardStyle(palette, contentColorForContainer(palette.container), containerColor, corner)
}

internal data class TimerHeroState(
    val timer: CanonicalTimer?,
    val activeCompletionAlertTimerId: String?,
    val settings: TimerSettings,
    val longBreakProgress: Int,
    val ready: Boolean,
    val tasks: List<FocusTask>,
    val selectedTaskId: String?,
    val mutationsEnabled: Boolean,
    val skipDestinationPhase: String? = null,
    val firework: State<Float>? = null,
) {
    val taskSelectorState get() = TaskSelectorState(tasks, selectedTaskId, mutationsEnabled)
}

internal data class TimerHeroActions(
    val onToggleTimer: () -> Unit,
    val onFinishTimer: () -> Unit,
    val onCancelTimer: () -> Unit,
    val onStopSound: () -> Unit,
    val onSelectTask: (String?) -> Unit,
    val onSelectPhase: (String) -> Unit = {},
    val onAddTask: AddTimerTask? = null,
)

internal data class TimerControlState(
    val status: String,
    val active: Boolean,
    val hasActiveCompletionAlert: Boolean,
)

internal fun timerControlState(state: TimerHeroState): TimerControlState {
    val status = state.timer?.status ?: "idle"
    val active = status == TimerStatus.Running || status == TimerStatus.Paused
    return TimerControlState(
        status = status,
        active = active,
        hasActiveCompletionAlert = state.activeCompletionAlertTimerId != null &&
            state.timer?.id == state.activeCompletionAlertTimerId,
    )
}

@Composable
private fun PortraitTimerHero(
    state: TimerHeroState,
    actions: TimerHeroActions,
    palette: PhasePalette,
    textColor: Color,
    orbitMaxSize: Dp,
) {
    // PortraitTimerScreen owns scrolling for the header, messages, and hero together.
    Column(Modifier.animateResize().padding(PortraitHeroPadding)) {
        TimerOrbit(state, palette, orbitMaxSize)
        TimerEndHint(state, textColor)
        if (LocalTimerImmersive.current) {
            RunningTaskTitle(state.taskSelectorState, textColor)
        }
        Spacer(Modifier.height(6.dp))
        // The controls come straight after the countdown, so Start, Pause or
        // Resume is on screen together with it before any scrolling. Progress,
        // the task selector and session outcome scroll below them.
        PrimaryTimerButton(state, actions.onToggleTimer)
        Spacer(Modifier.height(6.dp))
        PortraitTimerActions(state, actions, palette)
        Spacer(Modifier.height(6.dp))
        LongBreakProgress(state.longBreakProgress, textColor, state.firework)
        Spacer(Modifier.height(6.dp))
        if (!LocalTimerImmersive.current) TaskSelector(state.taskSelectorState, actions.onSelectTask, actions.onAddTask)
        if (timerOutcomeMessage(state.timer?.status) != null) {
            Spacer(Modifier.height(8.dp))
            TimerOutcome(state.timer?.status, textColor)
        }
    }
}

internal val PortraitHeroPadding = 14.dp

@Composable
internal fun PrimaryTimerButton(state: TimerHeroState, onClick: () -> Unit) {
    // R51-A04: minimum touch target only. The outer portrait column
    // scrolls, so the button grows with wrapped labels instead of
    // clipping them inside a fixed height.
    Button(
        onClick = onClick,
        enabled = state.ready,
        modifier = Modifier.marksPrimaryTimerControlBottom().fillMaxWidth().heightIn(min = 48.dp),
        colors = primaryTimerButtonColors(),
    ) {
        val label = timerToggleLabel(state.timer?.status ?: "idle", state.settings.selectedPhase)
        Text(label, Modifier.fadeOnChange(label))
    }
}

// A ticket-gold button on the navy focus card in both themes: the one
// bright control on the screen. Ink on Butter reads at 11.7:1.
@Composable
internal fun primaryTimerButtonColors(): ButtonColors = ButtonDefaults.buttonColors(
    containerColor = Butter,
    contentColor = Ink,
    disabledContainerColor = disabledFilledContainerColor(),
    disabledContentColor = disabledFilledContentColor(),
)

@Composable
private fun timerToggleLabel(status: String, selectedPhase: String): String = when (status) {
    TimerStatus.Running -> stringResource(R.string.pause)
    TimerStatus.Paused -> stringResource(R.string.resume)
    else -> stringResource(R.string.start_phase, phaseLabel(selectedPhase).lowercase())
}

@Composable
internal fun PortraitTimerActions(state: TimerHeroState, actions: TimerHeroActions, palette: PhasePalette) {
    val controls = timerControlState(state)
    // R51-A04: portrait actions derive from content like the R50
    // landscape repair. FlowRow keeps actions side by side when the
    // pane measures wide and wraps them when narrow. Minimum touch
    // targets let buttons grow with wrapped text. The outer portrait
    // column in PortraitTimerScreen already scrolls, so growth
    // scrolls instead of clipping.
    // Finished terminal timers show the primary action only: the next
    // Start replaces them, so no Dismiss control is needed.
    if (controls.active && LocalTimerImmersive.current) {
        RevealControls(palette.onContainer)
    } else if (controls.active) {
        if (state.timer?.phase == TimerPhase.Focus) FinishExplanation(palette.onContainer)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val gap = maxWidth * PortraitActionsGapShare
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                PortraitFinishAction(actions.onFinishTimer, state.ready)
                PortraitCancelAction(actions.onCancelTimer, state.ready, palette)
            }
        }
    } else if (controls.hasActiveCompletionAlert) {
        PortraitStopSoundAction(actions.onStopSound, state.ready, palette)
    } else {
        PortraitSkipAction(state, actions.onSelectPhase, palette)
    }
}

// Idle heroes offer the phase Shared Core says a skip lands on. The
// repository leaves it null when the core cannot answer, and the selected
// phase is never offered as its own destination.
internal fun skipDestinationPhase(state: TimerHeroState): String? =
    state.skipDestinationPhase?.takeIf { !timerControlState(state).active && it != state.settings.selectedPhase }

@Composable
private fun PortraitSkipAction(state: TimerHeroState, onSelectPhase: (String) -> Unit, palette: PhasePalette) {
    val destination = skipDestinationPhase(state) ?: return
    OutlinedButton(
        onClick = { onSelectPhase(destination) },
        enabled = state.ready,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = outlinedHeroButtonColors(),
        border = BorderStroke(1.5.dp, palette.onContainer.copy(alpha = ControlOutlineAlpha)),
    ) { Text(stringResource(R.string.skip_to_phase, phaseLabel(destination).lowercase())) }
}

// Outlined controls default to the theme primary, which is the navy of the
// light focus card itself. The hero surface already provides the legible
// content color for its container, so outlined text follows it.
@Composable
internal fun outlinedHeroButtonColors(): ButtonColors {
    val content = LocalContentColor.current
    return ButtonDefaults.outlinedButtonColors(
        contentColor = content,
        disabledContentColor = content.copy(alpha = DisabledControlAlpha),
    )
}

@Composable
internal fun finishTimerButtonColors(): ButtonColors = ButtonDefaults.filledTonalButtonColors(
    disabledContainerColor = disabledFilledContainerColor(),
    disabledContentColor = disabledFilledContentColor(),
)

@Composable
private fun PortraitFinishAction(onClick: () -> Unit, enabled: Boolean) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp),
        colors = finishTimerButtonColors(),
    ) { Text(stringResource(R.string.finish)) }
}

@Composable
private fun PortraitCancelAction(onClick: () -> Unit, enabled: Boolean, palette: PhasePalette) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp),
        colors = outlinedHeroButtonColors(),
        border = BorderStroke(1.5.dp, palette.onContainer.copy(alpha = ControlOutlineAlpha)),
    ) { Text(stringResource(R.string.cancel)) }
}

@Composable
private fun PortraitStopSoundAction(onClick: () -> Unit, enabled: Boolean, palette: PhasePalette) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = outlinedHeroButtonColors(),
        border = BorderStroke(1.5.dp, palette.onContainer.copy(alpha = ControlOutlineAlpha)),
    ) { Text(stringResource(R.string.stop_sound)) }
}

@Composable
internal fun LandscapeTimerHero(
    state: TimerHeroState,
    actions: TimerHeroActions,
) {
    // B1: the scrolling column reports no height, so the viewport is measured outside it.
    // R55-AV15: the surface is measured whole, and its inset and spacing derive from it.
    BoxWithConstraints {
        val spacing = landscapeHeroSpacing(maxWidth, maxHeight)
        val inset = spacing.heroSurfaceInset
        val viewportHeight = maxHeight - inset * 2
        val readoutFontSize = landscapeReadoutFontSize(viewportHeight, maxWidth - inset * 2)
        Column(
            modifier = Modifier.padding(inset).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(spacing.gap),
        ) {
            // Same order as portrait: the controls follow the countdown, so the
            // primary control shows with it before this column scrolls.
            LandscapeFirstViewport(
                viewportHeight = viewportHeight,
                spacing = spacing.gap,
                label = {},
                readout = { LandscapeReadoutCard(state, readoutFontSize, spacing) },
                controls = { LandscapeTimerActions(state, actions, spacing) },
            )
            TimerEndHint(state, panelInk(Cloud))
            LandscapeLongBreakProgress(state)
            LandscapeTaskSelector(state.taskSelectorState, spacing, actions.onSelectTask, actions.onAddTask)
        }
    }
}

@Composable
internal fun LandscapeLongBreakProgress(state: TimerHeroState) {
    LongBreakProgress(state.longBreakProgress, panelInk(), state.firework)
}

// A75: landscape readout derives from constraints (portrait-orbit
// pattern). Proportions of the available box, capped to a readable
// band so small-landscape phones shrink instead of clipping.
internal fun landscapeReadoutFontSize(availableHeight: Dp, availableWidth: Dp): androidx.compose.ui.unit.TextUnit {
    val byHeight = availableHeight.value * 0.28f
    val byWidth = availableWidth.value * 0.11f
    return min(byHeight, byWidth).coerceIn(40f, 84f).sp
}

// Orbit readout scales down its base size at large fontScale so the
// monospace time text fits 320dp widths without clipping. sp already
// scales with the system, so the base shrinks to compensate.
internal fun orbitTimeFontSize(orbitSize: Dp, fontScale: Float): androidx.compose.ui.unit.TextUnit {
    // AND-29: a dial larger than the phone maximum scales its digits with the ring.
    // Compact dials below 280 dp scale down at the same ratio so the digits keep
    // their corners clear of the inscribed ticks instead of forcing stacked mode.
    val proportional = PhoneOrbitBaseFontSize * (orbitSize / PhoneOrbitMaxSize)
    val base = if (orbitSize < CompactOrbitFontThreshold) {
        proportional.coerceIn(MinOrbitBaseFontSize, CompactOrbitMaxFontSize)
    } else {
        maxOf(PhoneOrbitBaseFontSize, proportional)
    }
    val compensation = when {
        fontScale >= 2f -> 0.6f
        fontScale >= 1.3f -> 0.75f
        fontScale >= 1.15f -> 0.85f
        else -> 1f
    }
    return (base * compensation).sp
}

internal fun orbitTimeLetterSpacing(fontScale: Float): androidx.compose.ui.unit.TextUnit = when {
    fontScale >= 1.3f -> (-1).sp
    fontScale >= 1.15f -> (-2).sp
    else -> (-3).sp
}

internal fun landscapeReadoutLetterSpacing(fontScale: Float): androidx.compose.ui.unit.TextUnit = when {
    fontScale >= 1.3f -> (-2).sp
    fontScale >= 1.15f -> (-4).sp
    else -> (-6).sp
}

@Composable
internal fun LandscapeTimerActions(state: TimerHeroState, actions: TimerHeroActions, spacing: LandscapeTimerSpacing) {
    val controls = timerControlState(state)
    // R50-A05: intrinsic wrap keeps full translated glyphs at large
    // font scale. FlowRow places actions side by side when the pane
    // measures wide and wraps to the next line when narrow. Minimum
    // touch targets let buttons grow with wrapped text. The outer
    // landscape column already scrolls, so growth never clips.
    FlowRow(
        modifier = Modifier.fillMaxWidth().animateResize(),
        horizontalArrangement = Arrangement.spacedBy(spacing.gap),
        verticalArrangement = Arrangement.spacedBy(spacing.gap),
    ) {
        LandscapePrimaryTimerAction(state, actions.onToggleTimer, controls.status)
        if (controls.active && LocalTimerImmersive.current) {
            RevealControls(panelInk(Cloud))
        } else if (controls.active) {
            LandscapeFinishAction(actions.onFinishTimer, state.ready)
            LandscapeCancelAction(actions.onCancelTimer, state.ready)
            if (state.timer?.phase == TimerPhase.Focus) FinishExplanation(panelInk(Cloud))
        } else if (controls.hasActiveCompletionAlert) {
            LandscapeStopSoundAction(actions.onStopSound, state.ready)
        } else {
            LandscapeSkipAction(state, actions.onSelectPhase)
        }
    }
}

@Composable
private fun LandscapeSkipAction(state: TimerHeroState, onSelectPhase: (String) -> Unit) {
    val destination = skipDestinationPhase(state) ?: return
    InkSurfaceOutlinedButton(
        onClick = { onSelectPhase(destination) },
        enabled = state.ready,
        border = BorderStroke(1.5.dp, panelInk(Cloud).copy(alpha = 0.55f)),
        modifier = Modifier.heightIn(min = 48.dp),
    ) { Text(stringResource(R.string.skip_to_phase, phaseLabel(destination).lowercase())) }
}

@Composable
internal fun landscapePrimaryTimerButtonColors(): ButtonColors = ButtonDefaults.buttonColors(
    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
    contentColor = darkModeTextColor(Ink),
    disabledContainerColor = disabledFilledContainerColor(),
    disabledContentColor = disabledFilledContentColor(),
)

@Composable
private fun LandscapePrimaryTimerAction(state: TimerHeroState, onClick: () -> Unit, status: String) {
    Button(
        onClick = onClick,
        enabled = state.ready,
        modifier = Modifier.marksPrimaryTimerControlBottom().heightIn(min = 48.dp),
        colors = landscapePrimaryTimerButtonColors(),
    ) {
        val label = timerToggleLabel(status, state.settings.selectedPhase)
        Text(label, Modifier.fadeOnChange(label))
    }
}

@Composable
private fun LandscapeFinishAction(onClick: () -> Unit, enabled: Boolean) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp),
        colors = finishTimerButtonColors(),
    ) { Text(stringResource(R.string.finish)) }
}

@Composable
private fun LandscapeCancelAction(onClick: () -> Unit, enabled: Boolean) {
    InkSurfaceOutlinedButton(
        onClick = onClick,
        enabled = enabled,
        border = BorderStroke(1.5.dp, panelInk(Cloud).copy(alpha = 0.65f)),
        modifier = Modifier.heightIn(min = 48.dp),
    ) { Text(stringResource(R.string.cancel)) }
}

@Composable
private fun LandscapeStopSoundAction(onClick: () -> Unit, enabled: Boolean) {
    InkSurfaceOutlinedButton(
        onClick = onClick,
        enabled = enabled,
        border = BorderStroke(1.5.dp, panelInk(Cloud).copy(alpha = 0.65f)),
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Text(stringResource(R.string.stop_sound))
    }
}

@Composable
private fun RevealControls(color: Color) {
    androidx.compose.material3.TextButton(onClick = LocalRevealTimerControls.current) {
        Text(stringResource(R.string.more_controls), color = color)
    }
}

@Composable
private fun FinishExplanation(color: Color) {
    Text(
        stringResource(R.string.focus_finish_cancel), Modifier.fillMaxWidth(), color = color,
        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
    )
}

@Composable
internal fun LongBreakProgress(progress: Int, color: Color, firework: State<Float>? = null) {
    val progressDescription = catalogStringResource(R.string.pomodoro_progress, progress)
    val remaining = 4 - progress
    val explanation = if (remaining == 0) stringResource(R.string.long_break_ready)
        else catalogPluralStringResource(R.plurals.focus_until_long_break, remaining, remaining)
    FocusDots(
        progress, color, firework,
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics {
                contentDescription = progressDescription
                stateDescription = explanation
            },
    )
}

// R55-AV03: fold panes scroll on their own, so their content has no height
// bound. The pane measures its viewport outside the scroll, and the readout
// sizes the countdown from that viewport, as LandscapeTimerHero does.
@Composable
internal fun LandscapeTimerReadout(
    state: TimerHeroState,
    viewportWidth: Dp,
    viewportHeight: Dp,
    spacing: LandscapeTimerSpacing,
) {
    LandscapeReadoutCard(state, landscapeReadoutFontSize(viewportHeight, viewportWidth), spacing)
}

@Composable
private fun LandscapeReadoutCard(
    state: TimerHeroState,
    fontSize: androidx.compose.ui.unit.TextUnit,
    spacing: LandscapeTimerSpacing,
) {
    val textColor = panelInk(Butter)
    val readout = timerReadout(state, "Landscape timer progress")
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(panelSurface(Midnight), LandscapeReadoutCardShape)
            .clearAndSetSemantics {
                progressBarRangeInfo = ProgressBarRangeInfo(readout.progressState.value, 0f..1f)
                contentDescription = readout.description
            }
            .padding(horizontal = spacing.readoutHorizontalPadding, vertical = spacing.readoutVerticalPadding),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(spacing.unit), verticalAlignment = Alignment.CenterVertically) {
            LandscapeReadoutHeader(readout.phase, textColor, Modifier.weight(1f, fill = false))
            TimerStatusSymbol(readout.status, textColor)
        }
        // Measured after the header and the bar, so it gets the height they leave.
        LandscapeReadoutTime(
            readout.minutes,
            readout.seconds,
            readout.paused,
            textColor,
            fontSize,
            Modifier.weight(1f, fill = false),
        )
        TimerProgressBar(readout.progressState, readout.animationLabel)
    }
}

private val LandscapeReadoutCardShape = RoundedCornerShape(20.dp)

// B1: in a short viewport the countdown shrinks, but never below the size of its own caption.
@Composable
private fun LandscapeReadoutTime(
    minutes: Long,
    seconds: Long,
    paused: Boolean,
    textColor: Color,
    fontSize: androidx.compose.ui.unit.TextUnit,
    modifier: Modifier,
) {
    val captionSize = MaterialTheme.typography.labelMedium.fontSize
    Text(
        text = timerTimeText(minutes, seconds, paused, textColor),
        modifier = modifier.fillMaxWidth().digitTransition(seconds, paused)
            .shrinkIntoHeight(minScale = captionSize.value / fontSize.value),
        color = textColor,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Black,
        fontSize = fontSize,
        letterSpacing = landscapeReadoutLetterSpacing(LocalConfiguration.current.fontScale),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun Modifier.digitTransition(seconds: Long, paused: Boolean): Modifier {
    val opacity = remember { Animatable(1f) }
    LaunchedEffect(seconds) {
        if (!paused && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            opacity.snapTo(0.92f)
            opacity.animateTo(1f, tween(160))
        } else opacity.snapTo(1f)
    }
    return graphicsLayer { alpha = opacity.value }
}

private data class TimerReadoutState(
    val phase: String,
    val status: String,
    val duration: Long,
    val minutes: Long,
    val seconds: Long,
    val paused: Boolean,
    val progressState: State<Float>,
    val animationLabel: String,
    val description: String,
)

@Composable
private fun timerReadout(state: TimerHeroState, animationLabel: String): TimerReadoutState {
    val timer = state.timer
    val phase = displayPhase(timer, state.settings)
    val duration = displayPlannedDurationMs(timer, state.settings)
    val clock = rememberTimerClock(timer, duration)
    val totalSeconds = clock.totalSecondsState.value
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    val status = timer?.status ?: "idle"
    return TimerReadoutState(
        phase = phase,
        status = status,
        duration = duration,
        minutes = minutes,
        seconds = seconds,
        paused = status == TimerStatus.Paused,
        progressState = clock.progressState,
        animationLabel = animationLabel,
        // An ended timer has no time left; the readout shows the next session.
        description = timerReadoutDescription(status, phase, duration, minutes, seconds),
    )
}

internal class TimerClockState(
    val totalSecondsState: State<Long>,
    val progressState: State<Float>,
)

@Composable
internal fun rememberTimerClock(timer: CanonicalTimer?, duration: Long): TimerClockState {
    val nowState = remember(timer?.id, timer?.status) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(timer?.id, timer?.status, timer?.anchorAt) {
        while (timer?.status == TimerStatus.Running) {
            nowState.longValue = System.currentTimeMillis()
            delay(250)
        }
    }
    val anchorMs = remember(timer?.anchorAt) {
        timer?.let(::timerAnchor)?.toEpochMilli()
    }
    val totalSecondsState = remember(timer, duration, anchorMs) {
        derivedStateOf {
            val elapsed = elapsedAtAnchor(timer, anchorMs, nowState.longValue)
            ceil((duration - elapsed).coerceAtLeast(0) / 1000.0).toLong()
        }
    }
    val progressState = remember(timer, duration, anchorMs) {
        derivedStateOf {
            val elapsed = elapsedAtAnchor(timer, anchorMs, nowState.longValue)
            (if (duration > 0) elapsed.toFloat() / duration else 0f).coerceIn(0f, 1f)
        }
    }
    return remember(totalSecondsState, progressState) { TimerClockState(totalSecondsState, progressState) }
}

internal fun timerAnchor(timer: CanonicalTimer): Instant? =
    runCatching { Instant.parse(timer.anchorAt) }.getOrNull()

private fun elapsedAtAnchor(timer: CanonicalTimer?, anchorMs: Long?, nowMs: Long): Long {
    if (timer == null || timer.status == TimerStatus.Completed) return 0
    var elapsed = timer.elapsedAtAnchorMs.coerceIn(0, timer.plannedDurationMs)
    if (timer.status == TimerStatus.Running && anchorMs != null) {
        elapsed += (nowMs - anchorMs).coerceAtLeast(0)
    }
    return elapsed.coerceIn(0, timer.plannedDurationMs)
}

@Composable
private fun timerReadoutDescription(
    status: String,
    phase: String,
    duration: Long,
    minutes: Long,
    seconds: Long,
): String = if (status == TimerStatus.Completed) {
    stringResource(R.string.timer_next_session, phaseLabel(phase), formatTaskDuration(duration))
} else {
    stringResource(
        R.string.timer_remaining_description,
        spokenRemainingTime(minutes, seconds),
        phaseLabel(phase),
        statusLabel(status),
    )
}

// AND-24: the header names the phase only. A route word in front of it
// ("RESET SHORT BREAK") read as an action.
@Composable
internal fun LandscapeReadoutHeader(phase: String, textColor: Color, modifier: Modifier = Modifier) {
    Text(phaseLabel(phase).uppercase(), modifier = modifier, color = textColor, style = MaterialTheme.typography.labelMedium)
}

@Composable
private fun TimerProgressBar(progressState: State<Float>, animationLabel: String) {
    val animatedProgress = animateFloatAsState(
        targetValue = progressState.value,
        animationSpec = tween(durationMillis = 250, easing = LinearEasing),
        label = animationLabel,
    )
    HorizontalProgressTrack(
        progressState = animatedProgress,
        height = 9.dp,
        trackColor = panelInk(Cloud).copy(alpha = 0.15f),
        fillColor = Danger,
    )
}

@Composable
private fun HorizontalProgressTrack(
    progressState: State<Float>,
    height: Dp,
    trackColor: Color,
    fillColor: Color,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .drawBehind {
                drawRect(trackColor)
                val fillWidth = size.width * progressState.value
                if (fillWidth > 0f) {
                    val corner = size.height / 2f
                    drawRoundRect(
                        color = fillColor,
                        size = Size(fillWidth, size.height),
                        cornerRadius = CornerRadius(corner, corner),
                    )
                }
            },
    )
}

@Composable
internal fun LandscapeTaskSelector(
    state: TaskSelectorState,
    spacing: LandscapeTimerSpacing,
    onSelectTask: (String?) -> Unit,
    onAddTask: AddTimerTask? = null,
) {
    if (LocalTimerImmersive.current) {
        RunningTaskTitle(state, panelInk(Cloud))
        return
    }
    var expanded by remember { mutableStateOf(false) }
    val presentation = taskSelectorPresentation(state)
    Box {
        LandscapeTaskSelectorButton(presentation, spacing.selectorLabelGap) { expanded = true }
        TaskSelectionMenu(state, expanded, onSelectTask, onAddTask) { expanded = false }
    }
}

@Composable
private fun LandscapeTaskSelectorButton(state: TaskSelectorPresentation, labelGap: Dp, onClick: () -> Unit) {
    val outlineAlpha = if (LocalPomodoroughDarkTheme.current) 0.5f else 0.65f
    InkSurfaceOutlinedButton(
        onClick = onClick,
        enabled = state.enabled,
        border = BorderStroke(1.dp, panelInk(Cloud).copy(alpha = outlineAlpha)),
        // R52-A05: minimum touch target only, same as the portrait
        // selector. The button grows with enlarged text instead of
        // clipping it inside a fixed height.
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) { pressed ->
        LandscapeTaskSelectorLabels(labelGap, Modifier.weight(1f)) {
            Text(
                stringResource(R.string.focus_task),
                style = MaterialTheme.typography.labelMedium,
            )
            Text(
                state.title,
                modifier = Modifier.fadeOnChange(state.title),
                // A pressed selector inverts the panel colours.
                color = if (pressed) LocalContentColor.current else panelInk(),
                maxLines = LandscapeTaskTitleMaxLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// Below the label a long title wraps once, then ends in an ellipsis, so it
// cannot push the timer actions out of a short pane.
private const val LandscapeTaskTitleMaxLines = 2

// B2 (AND-25): TimerDialLayout shows these parts as the ring, or stacked
// when the ring cannot hold its labels.
@Composable
internal fun TimerOrbit(
    state: TimerHeroState,
    palette: PhasePalette,
    maxSize: Dp,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        TimerOrbitDial(state, palette, min(min(maxWidth.value, maxSize.value), PhoneOrbitMaxSize.value).dp)
    }
}

// The dial at a diameter its caller measured. TimerOrbit keeps the phone
// maximum; AND-29: the expanded Timer pane passes the diameter its space allows.
@Composable
internal fun TimerOrbitDial(state: TimerHeroState, palette: PhasePalette, orbitSize: Dp) {
    val safeOrbitSize = orbitSize.coerceAtLeast(0.dp)
    val readout = timerReadout(state, "Timer progress")
    val sky = rememberDialSky(
        SkyPosition(readout.phase, readout.status, readout.progressState, displayedTickCount(readout.duration)),
    )
    var stacked by remember { mutableStateOf(false) }
    val stackedInk = if (stacked) palette.onContainer else null
    TimerDialLayout(
        ringSize = safeOrbitSize,
        ringStroke = orbitRingClearInset(safeOrbitSize),
        content = TimerDialContent(
            backdrop = { TimerDialBackdrop(sky) },
            sky = { TimerDialSky(sky, state.activeCompletionAlertTimerId) },
            ring = { TimerOrbitCanvas(readout.progressState, readout.animationLabel, sky) },
            countdown = { DepartureBoard(readout, safeOrbitSize, sky, stackedInk) },
            phase = { TimerDialPhase(readout.phase, safeOrbitSize, sky, stackedInk, readout.status) },
            statusChip = { TimerDialStatusChip(readout.status, readout.duration, readout.phase, safeOrbitSize, sky, stackedInk) },
            progressBar = { StackedDialProgress(readout.progressState, readout.animationLabel, palette) },
        ),
        modifier = Modifier.testTag(TimerDialTag).clearAndSetSemantics {
            progressBarRangeInfo = ProgressBarRangeInfo(readout.progressState.value, 0f..1f)
            contentDescription = readout.description
        },
        onStackedChanged = { if (stacked != it) stacked = it },
    )
}

internal fun dialSkyProgress(
    status: String,
    progress: Float,
    animatorsEnabled: Boolean = android.animation.ValueAnimator.areAnimatorsEnabled(),
): Float {
    val active = status == TimerStatus.Running || status == TimerStatus.Paused
    return if (active && animatorsEnabled) progress else 0.5f
}

@Composable
private fun TimerDialBackdrop(sky: DialSkyTransition) {
    Box(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val day = sky.day?.let { AlpineDial(size.minDimension, it.phase) }
                val night = sky.night?.let { AlpineDial(size.minDimension, it.phase) }
                onDrawBehind {
                    val darkness = sky.darkness.value
                    drawCircle(sky.rimGlow(size.minDimension), radius = size.minDimension * 0.61f)
                    if (darkness < 1f) day?.paint(this)
                    if (darkness > 0f) night?.paint(this, opacity = darkness)
                }
            },
    )
}

@Composable
private fun TimerDialSky(sky: DialSkyTransition, completionAlertTimerId: String?) {
    val light = completionSunrise(completionAlertTimerId)
    Box(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val day = sky.day?.let { PhaseSky(size.minDimension, it.phase) }
                val night = sky.night?.let { PhaseSky(size.minDimension, it.phase) }
                onDrawBehind {
                    val darkness = sky.darkness.value
                    if (darkness < 1f && sky.day != null) {
                        day?.paint(this, sky.day.orbit(), 1f - darkness, setting = sky.settingSun)
                    }
                    if (darkness > 0f && sky.night != null) {
                        night?.paint(this, sky.night.orbit(), darkness, setting = !sky.settingSun)
                    }
                    if (light.value > 0f) {
                        drawRect(
                            Brush.radialGradient(
                                listOf(Butter.copy(alpha = light.value), Color.Transparent),
                                center = Offset(size.width / 2, size.height * 0.74f),
                                radius = size.height * 0.48f,
                            ),
                        )
                    }
                }
            },
    )
}

@Composable
private fun completionSunrise(alert: String?): Animatable<Float, androidx.compose.animation.core.AnimationVector1D> {
    val light = remember { Animatable(0f) }
    LaunchedEffect(alert) {
        light.snapTo(0f)
        if (alert != null && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            light.animateTo(0.42f, tween(450))
            light.animateTo(0f, tween(900))
        }
    }
    return light
}

internal const val TimerDialTag = "timer_dial"

// The largest dial a phone layout asks for. Phone layouts keep it; it is
// also the size at which the countdown digits have their base size.
private val PhoneOrbitMaxSize = 318.dp
private val CompactOrbitFontThreshold = 280.dp
private const val PhoneOrbitBaseFontSize = 62f
private const val CompactOrbitMaxFontSize = 48f
private const val MinOrbitBaseFontSize = 24f

private const val OrbitArcStrokeRatio = 0.023f
private const val OrbitTickStrokeRatio = 0.004f
private const val OrbitMajorTickRatio = 0.07f
private const val OrbitMinorTickRatio = 0.035f

private val StackedProgressHeight = 9.dp

internal val DialLabelShape = RoundedCornerShape(12.dp)

// Radial distance from the dial rim to the inner tips of the major ticks,
// derived proportionally from the dial diameter so arc and ticks stay clear.
internal fun orbitRingClearInset(ringDiameter: Float): Float {
    if (ringDiameter <= 0f) return 0f
    val arcStroke = ringDiameter * OrbitArcStrokeRatio
    val arcRadius = (ringDiameter - arcStroke) / 2f
    val tickOuterInset = arcStroke * 2f
    val majorTickLength = arcRadius * OrbitMajorTickRatio
    val tickCapHalf = ringDiameter * OrbitTickStrokeRatio / 2f
    return tickOuterInset + majorTickLength + tickCapHalf
}

internal fun orbitRingClearInset(ringDiameter: Dp): Dp = orbitRingClearInset(ringDiameter.value).dp

@Composable
private fun StackedDialProgress(
    progressState: State<Float>,
    animationLabel: String,
    palette: PhasePalette,
) {
    val animatedProgress = animateFloatAsState(
        targetValue = progressState.value,
        animationSpec = tween(durationMillis = 250, easing = LinearEasing),
        label = animationLabel,
    )
    val track by animateColorAsState(
        palette.onContainer, tween(SkyDurationMillis, easing = SkyEasing), label = "Stacked track",
    )
    val fill by animateColorAsState(
        palette.accent, tween(SkyDurationMillis, easing = SkyEasing), label = "Stacked progress",
    )
    HorizontalProgressTrack(
        progressState = animatedProgress,
        height = StackedProgressHeight,
        trackColor = track.copy(alpha = 0.12f),
        fillColor = fill,
    )
}

@Composable
private fun TimerOrbitCanvas(
    progressState: State<Float>,
    animationLabel: String,
    sky: DialSkyTransition,
) {
    val animatedProgress = animateFloatAsState(
        targetValue = progressState.value,
        animationSpec = tween(durationMillis = 250, easing = LinearEasing),
        label = animationLabel,
    )
    Box(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val strokeWidth = size.minDimension * OrbitArcStrokeRatio
                val inset = strokeWidth / 2
                val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
                val arcStroke = Stroke(strokeWidth, cap = StrokeCap.Round)
                val tickStroke = size.minDimension * OrbitTickStrokeRatio
                val dotRadius = strokeWidth * 0.45f
                val center = Offset(size.width / 2, size.height / 2)
                val radius = (size.minDimension - strokeWidth) / 2
                fun ticks(count: Int) = buildOrbitTicks(
                    count, size, strokeWidth * 2, radius * OrbitMajorTickRatio, radius * OrbitMinorTickRatio,
                )
                val day = sky.day?.let { ticks(it.tickCount) }.orEmpty()
                val night = sky.night?.let { ticks(it.tickCount) }.orEmpty()
                onDrawBehind {
                    val progress = animatedProgress.value
                    drawOrbitArc(sky.track(), 360f, inset, arcSize, arcStroke)
                    drawOrbitArc(sky.accent(), 360f * progress, inset, arcSize, arcStroke)
                    val time = sky.darkness.value
                    if (time < 1f) drawOrbitTicks(day, tickStroke, time, 1f - time)
                    if (time > 0f) drawOrbitTicks(night, tickStroke, time, time)
                    if (progress > 0f) {
                        val angle = (360f * progress - 90f) * (PI.toFloat() / 180f)
                        drawCircle(
                            color = lerp(Butter, SunIvory, time),
                            radius = dotRadius,
                            center = Offset(center.x + cos(angle) * radius, center.y + sin(angle) * radius),
                        )
                    }
                }
            },
    )
}

private class OrbitTickLine(
    val start: Offset,
    val end: Offset,
    val xFraction: Float,
    val yFraction: Float,
)

private fun buildOrbitTicks(
    tickCount: Int,
    size: Size,
    strokeWidth: Float,
    majorLength: Float,
    minorLength: Float,
): List<OrbitTickLine> {
    val total = maxOf(1, tickCount)
    val diameter = size.minDimension.coerceAtLeast(1f)
    val outer = size.minDimension / 2 - strokeWidth
    val center = Offset(size.width / 2, size.height / 2)
    return List(total) { index ->
        val angle = index * 2 * PI / total - PI / 2
        val inner = outer - if (index % 5 == 0) majorLength else minorLength
        val direction = Offset(cos(angle).toFloat(), sin(angle).toFloat())
        val start = center + direction * inner
        val end = center + direction * outer
        val mid = (start + end) * 0.5f
        OrbitTickLine(start, end, mid.x / diameter, mid.y / diameter)
    }
}

private fun DrawScope.drawOrbitArc(
    color: Color,
    sweepAngle: Float,
    inset: Float,
    arcSize: Size,
    stroke: Stroke,
) {
    drawArc(
        color = color,
        startAngle = -90f,
        sweepAngle = sweepAngle,
        useCenter = false,
        topLeft = Offset(inset, inset),
        size = arcSize,
        style = stroke,
    )
}

private fun DrawScope.drawOrbitTicks(
    ticks: List<OrbitTickLine>,
    strokeWidth: Float,
    darkness: Float,
    visibility: Float,
) {
    if (visibility == 0f) return
    val night = Cloud.copy(alpha = 0.90f)
    val outline = darkness * (1f - darkness) * 3.5f * visibility
    for (tick in ticks) {
        val day = dialTickColor(TimerPhase.Focus, tick.xFraction, tick.yFraction)
        if (outline > 0f) {
            drawLine(Midnight, tick.start, tick.end, strokeWidth * 2f, StrokeCap.Round, alpha = outline)
        }
        drawLine(
            color = lerp(day, night, darkness),
            start = tick.start,
            end = tick.end,
            strokeWidth = strokeWidth,
            cap = StrokeCap.Round,
            alpha = visibility,
        )
    }
}

// Padding follows the dial so the board never pushes the digits past
// the ring at large font scales.
@Composable
private fun DepartureBoard(
    readout: TimerReadoutState,
    orbitSize: Dp,
    sky: DialSkyTransition,
    stackedInk: Color? = null,
) {
    val phase = readout.phase
    val safeOrbitSize = orbitSize.coerceAtLeast(0.dp)
    val digits = stackedInk ?: if (phase == TimerPhase.Focus) Midnight else Butter
    val fontScale = LocalConfiguration.current.fontScale
    Text(
        text = timerTimeText(readout.minutes, readout.seconds, readout.paused, digits),
        modifier = Modifier
            .then(if (stackedInk == null) Modifier.dialHalo(phase, sky, safeOrbitSize, Butter) else Modifier)
            .digitTransition(readout.seconds, readout.paused)
            .padding(horizontal = safeOrbitSize * 0.035f, vertical = safeOrbitSize * 0.01f),
        color = digits,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Black,
        fontSize = orbitTimeFontSize(safeOrbitSize, fontScale) *
            if (LocalTimerImmersive.current && fontScale <= 1f) 1.08f else 1f,
        letterSpacing = orbitTimeLetterSpacing(fontScale),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
    )
}

@Composable
internal fun TimerDialPhase(
    phase: String,
    orbitSize: Dp,
    sky: DialSkyTransition? = null,
    stackedInk: Color? = null,
    status: String = "",
) {
    val safeOrbitSize = orbitSize.coerceAtLeast(0.dp)
    val ink = stackedInk ?: dialLabelColor(phase)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(safeOrbitSize * 0.015f),
        modifier = Modifier
            .then(if (stackedInk == null) Modifier.dialHalo(phase, sky, safeOrbitSize) else Modifier)
            .padding(horizontal = safeOrbitSize * 0.035f, vertical = safeOrbitSize * 0.01f),
    ) {
        Text(
            text = phaseLabel(phase),
            modifier = Modifier.weight(1f, fill = false),
            color = ink,
            style = MaterialTheme.typography.titleLarge,
        )
        TimerStatusSymbol(status, ink)
    }
}

@Composable
private fun TimerDialStatusChip(
    status: String,
    duration: Long,
    phase: String,
    orbitSize: Dp,
    sky: DialSkyTransition,
    stackedInk: Color? = null,
) {
    if (status != TimerStatus.Paused && status != TimerStatus.Running) {
        // Keep the dial layout slot. Start already signals readiness.
        Box(Modifier)
        return
    }
    Surface(
        modifier = if (stackedInk == null) Modifier.dialHalo(phase, sky, orbitSize.coerceAtLeast(0.dp)) else Modifier,
        color = Color.Transparent,
        contentColor = stackedInk ?: dialLabelColor(phase),
    ) {
        ServiceStatusChip(duration)
    }
}

@Composable
private fun TimerStatusSymbol(status: String, color: Color) {
    val tag = when (status) {
        TimerStatus.Running -> "timer_play"
        TimerStatus.Paused -> "timer_pause"
        else -> return
    }
    val side = with(LocalDensity.current) { MaterialTheme.typography.labelMedium.fontSize.toDp() }
    Canvas(Modifier.size(side).testTag(tag)) {
        val edge = size.minDimension
        if (status == TimerStatus.Running) {
            drawPath(Path().apply {
                moveTo(edge * .2f, edge * .1f)
                lineTo(edge * .9f, edge * .5f)
                lineTo(edge * .2f, edge * .9f)
                close()
            }, color)
        } else {
            val bar = Size(edge * .22f, edge * .8f)
            drawRect(color, Offset(edge * .18f, edge * .1f), bar)
            drawRect(color, Offset(edge * .60f, edge * .1f), bar)
        }
    }
}

@Composable
private fun ServiceStatusChip(duration: Long) {
    Row(
        modifier = Modifier.padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            catalogPluralStringResource(
                R.plurals.minutes_short,
                (duration / 60_000).toInt(),
                duration / 60_000,
            ),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}
