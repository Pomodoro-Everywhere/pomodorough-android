package me.egigoka.pomodorough.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.TimerStatus

internal const val ClockScreenTag = "clock_screen"
internal const val ClockControlsTag = "clock_controls"

/** DESIGN §6: a tap shows the clock controls for this long. */
internal const val ClockControlsVisibleMillis = 5_000L

/** Share of the shorter side the dial takes, so the readout never touches an edge. */
private const val ClockDialShare = 0.86f

/** DESIGN §6 "A clock": full-screen dial and task name; a tap reveals controls. */
@Composable
internal fun ClockScreen(hero: TimerHeroState, actions: TimerHeroActions, onLeave: () -> Unit) {
    BackHandler(onBack = onLeave)
    KeepScreenOnWhile(hero.timer?.status == TimerStatus.Running)
    HideSystemBarsWhileShown()
    var reveals by rememberSaveable { mutableIntStateOf(0) }
    var revealed by remember { mutableStateOf(false) }
    LaunchedEffect(reveals) {
        if (reveals == 0) return@LaunchedEffect
        revealed = true
        delay(ClockControlsVisibleMillis)
        revealed = false
    }
    val revealLabel = stringResource(R.string.clock_controls_hint)
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).testTag(ClockScreenTag)
            // Not `clickable`: that would merge the dial and controls into one
            // accessibility node. Taps and the accessibility action both reveal.
            .pointerInput(Unit) { detectTapGestures { reveals++ } }
            .semantics { onClick(revealLabel) { reveals++; true } }
            .safeDrawingPadding(),
    ) {
        ClockPanes(
            dial = { size -> ClockDial(hero, size) },
            caption = { ClockCaption(hero, actions, revealed, onLeave) },
        )
    }
}

@Composable
private fun ClockDial(hero: TimerHeroState, size: Dp) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        TimerOrbitDial(hero, phasePalette(displayPhase(hero.timer, hero.settings)), size)
    }
}

@Composable
private fun ClockCaption(hero: TimerHeroState, actions: TimerHeroActions, revealed: Boolean, onLeave: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RunningTaskTitle(hero.taskSelectorState, MaterialTheme.colorScheme.onBackground)
        if (revealed) ClockControls(hero, actions, onLeave)
    }
}

@Composable
private fun ClockControls(hero: TimerHeroState, actions: TimerHeroActions, onLeave: () -> Unit) {
    val status = hero.timer?.status ?: "idle"
    Row(
        Modifier.testTag(ClockControlsTag),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Button(
            onClick = actions.onToggleTimer, enabled = hero.ready && hero.mutationsEnabled,
            modifier = Modifier.heightIn(min = 48.dp),
            colors = primaryTimerButtonColors(),
        ) { Text(timerToggleLabel(status, hero.settings.selectedPhase), textAlign = TextAlign.Center) }
        OutlinedButton(onClick = onLeave, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.device_role_full), textAlign = TextAlign.Center)
        }
    }
}

/**
 * Dial and caption share the screen by its shape: stacked when tall, side by
 * side when wide, and one per physical pane when a hinge splits the window.
 */
@Composable
private fun ClockPanes(dial: @Composable (Dp) -> Unit, caption: @Composable () -> Unit) {
    val fold = rememberFoldWindowState()
    if (shouldUseFoldSplit(fold.posture, fold.isSeparating)) {
        ClockFoldPanes(fold, dial, caption)
        return
    }
    StandardClockPanes(dial, caption)
}

@Composable
private fun StandardClockPanes(dial: @Composable (Dp) -> Unit, caption: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth
        val height = maxHeight
        if (width > height) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(3f)) { dial(min(width * 0.6f, height) * ClockDialShare) }
                Box(Modifier.weight(2f).wrapContentSize()) { caption() }
            }
        } else {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.weight(3f)) { dial(min(width, height * 0.6f) * ClockDialShare) }
                Box(Modifier.weight(1f)) { caption() }
            }
        }
    }
}

@Composable
private fun ClockFoldPanes(fold: FoldWindowState, dial: @Composable (Dp) -> Unit, caption: @Composable () -> Unit) {
    var bounds by remember { mutableStateOf<ContentBoundsInWindow?>(null) }
    val panes = bounds?.let { content ->
        windowHingeToContent(fold.hingeBounds, content)?.let { physicalFoldPanes(content, it, fold.hinge) }
    }
    val split = panes?.let(::foldContentLayout) as? FoldContentLayout.Split
    val density = androidx.compose.ui.platform.LocalDensity.current
    Box(
        modifier = Modifier.fillMaxSize().testTag("clock_fold").onGloballyPositioned { coordinates ->
            val origin = coordinates.positionInWindow()
            bounds = ContentBoundsInWindow(origin.x, origin.y, coordinates.size.width, coordinates.size.height)
        },
    ) {
        if (split == null) {
            StandardClockPanes(dial, caption)
        } else {
            val regions = listOf(split.panes.first, split.panes.second)
            val side = with(density) { kotlin.math.min(split.panes.first.width, split.panes.first.height).toDp() }
            Layout(
                modifier = Modifier.fillMaxSize(),
                content = {
                    Box { dial(side * ClockDialShare) }
                    Box(Modifier.wrapContentSize()) { caption() }
                },
            ) { measurables, constraints ->
                layout(constraints.maxWidth, constraints.maxHeight) {
                    measurables.zip(regions).forEach { (measurable, region) ->
                        // Absolute placement keeps physical panes in place under RTL.
                        measurable.measure(Constraints.fixed(region.width, region.height)).place(region.left, region.top)
                    }
                }
            }
        }
    }
}

/** DESIGN §6: the clock keeps the screen awake only while a timer runs. */
@Composable
internal fun KeepScreenOnWhile(running: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
private fun HideSystemBarsWhileShown() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = view.context.findActivity()?.window ?: return@DisposableEffect onDispose {}
        val controller = WindowCompat.getInsetsController(window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
