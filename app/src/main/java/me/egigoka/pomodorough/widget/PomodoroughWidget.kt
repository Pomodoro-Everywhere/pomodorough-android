package me.egigoka.pomodorough.widget

import android.content.Context
import android.util.Log
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.Button
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.components.CircleIconButton
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.ColumnScope
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.material3.ColorProviders
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import me.egigoka.pomodorough.MainActivity
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.PomodoroughApplication
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.data.TimerRepository
import me.egigoka.pomodorough.timer.TimerSurfaceTiming
import me.egigoka.pomodorough.ui.Butter
import me.egigoka.pomodorough.ui.Cloud
import me.egigoka.pomodorough.ui.Ink
import me.egigoka.pomodorough.ui.Lavender
import me.egigoka.pomodorough.ui.Violet

/**
 * Home-screen widget: phase, task, timer status, and a Start/Pause button.
 *
 * Which lines fit is decided from text measured in the app process. While the process lives,
 * [WidgetRefresh.redrawOnMeasurementChange] redraws after a font, display-size, bold-text,
 * locale, 12/24-hour, or time zone change: an open session recomposes from [WidgetRefresh.measurementInputs], and the
 * update starts a session when none is open. If the process is not running when such a change
 * happens, the launcher keeps the last render or shows its "can't load widget" placeholder until
 * the app runs again and redraws. A cached process that the system has frozen gets the change
 * only when it thaws (for example when the app opens or a scheduled job runs), so the old render
 * stays until then. That is a platform limit: the launcher does not start or thaw the app for a
 * configuration change. A locale or clock change does reach the stopped or cached app:
 * [WidgetRedrawReceiver] gets the system broadcast and updates the widget. A font change reaches
 * nothing, so the launcher draws the last render at the new font; [WidgetContent] lets the text
 * give way so the toggle stays whole.
 */
class PomodoroughWidget internal constructor(
    private val sources: (Context) -> WidgetSources,
) : GlanceAppWidget() {
    constructor() : this(WidgetSources::of)

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val sources = sources(context)
        initialize(sources)
        provideContent {
            // An update that reaches an open session does not run provideGlance again, so the
            // content follows the published state and the planned end instead of one snapshot.
            val state by sources.timerState.collectAsState()
            val snapshot = rememberWidgetSnapshot(context, state)
            GlanceTheme(colors = WidgetColors) {
                MeasuredWidgetContent(snapshot, sources.measurement)
            }
        }
    }

    private suspend fun initialize(sources: WidgetSources) {
        try {
            sources.initialize()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(Tag, "Widget renders the last published state; initialize failed", error)
            CrashReporter.report(error)
        }
    }

    companion object {
        private const val Tag = "PomodoroughWidget"

        internal fun timerRepository(context: Context): TimerRepository =
            (context.applicationContext as PomodoroughApplication).timerRepository
    }
}

/** Start, pause, or resume from the widget button; the core decides which command applies. */
class ToggleTimerAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        PomodoroughWidget.timerRepository(context).toggleTimer(
            openEndedFocus = me.egigoka.pomodorough.ui.TimerPreferences.isFlowModeEnabled(context),
        )
        PomodoroughWidget().update(context, glanceId)
    }
}

private val WidgetTaskId = ActionParameters.Key<String>("nextTaskId")

/** Queue the task shown on the button. Never transfer a running session from a widget tap. */
class SelectWidgetTaskAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val repository = PomodoroughWidget.timerRepository(context)
        repository.initialize()
        val task = nextWidgetTask(repository.state.value)
        if (task != null && task.id == parameters[WidgetTaskId]) repository.selectNextTask(task.id)
        PomodoroughWidget().update(context, glanceId)
    }
}

private val WidgetColors = ColorProviders(
    light = lightColorScheme(
        primary = Violet,
        onPrimary = Cloud,
        secondary = Butter,
        background = Cloud,
        onBackground = Ink,
        surface = Cloud,
        onSurface = Ink,
        onSurfaceVariant = Violet,
    ),
    dark = darkColorScheme(
        primary = Lavender,
        onPrimary = Ink,
        secondary = Butter,
        background = Ink,
        onBackground = Cloud,
        surface = Ink,
        onSurface = Cloud,
        onSurfaceVariant = Lavender,
    ),
)

/** Collecting the inputs makes a measurement change inside an open session recompose it. */
@Composable
internal fun MeasuredWidgetContent(snapshot: WidgetSnapshot, measurement: StateFlow<TextMeasurementInputs>) {
    val inputs by measurement.collectAsState()
    WidgetContent(snapshot, inputs)
}

@Composable
internal fun WidgetContent(
    snapshot: WidgetSnapshot,
    inputs: TextMeasurementInputs = TextMeasurementInputs.from(LocalContext.current),
) {
    val sessionContext = LocalContext.current
    val context = remember(sessionContext, inputs) { inputs.measuringContext(sessionContext) }
    val direction = WidgetDirection.of(context)
    val size = LocalSize.current
    val copy = WidgetCopy.from(context, snapshot)
    // Glance has no measuring layout: choose what fits from the host-reported size.
    val layout = WidgetLayoutRule.choose(
        width = size.width.value,
        height = size.height.value,
        lines = WidgetTextMeasure.lines(context, copy),
        canSwitchTask = snapshot.nextTask != null,
    )
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(GlanceTheme.colors.background)
            .appWidgetBackground()
            .cornerRadius(16.dp)
            .clickable(actionStartActivity<MainActivity>())
            .padding(horizontal = layout.horizontalPadding.dp, vertical = layout.verticalPadding.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = direction.catalogStart,
    ) {
        WidgetTextColumn(copy, layout, direction)
        WidgetToggleRow(copy, layout, snapshot, direction)
    }
}

/**
 * The lines take the height the toggle row leaves. They fit at the font they were measured
 * with, but a launcher lays the last render out again at a new font when the app process is
 * cached or stopped. The toggle row is then measured first, and the top line takes only the
 * height the lines below it leave, so the lines give way from the top and the toggle and the
 * lines next to it stay whole.
 */
@Composable
private fun ColumnScope.WidgetTextColumn(
    copy: WidgetCopy,
    layout: WidgetLayout,
    direction: WidgetDirection,
) {
    val lines = buildList {
        if (layout.showPhase) add(copy.phase to WidgetLineRole.Phase)
        if (layout.showTask) add(copy.task to WidgetLineRole.Task)
        if (layout.status == StatusPlacement.AboveToggle) add(copy.status to WidgetLineRole.Status)
    }
    Column(
        modifier = GlanceModifier.fillMaxWidth().defaultWeight(),
        horizontalAlignment = direction.catalogStart,
    ) {
        lines.forEachIndexed { index, (text, role) ->
            WidgetLine(
                text = text,
                role = role,
                direction = direction,
                modifier = if (index == 0) GlanceModifier.defaultWeight() else GlanceModifier,
            )
        }
    }
}

private enum class WidgetLineRole { Phase, Task, Status }

@Composable
private fun WidgetLine(
    text: String,
    role: WidgetLineRole,
    direction: WidgetDirection,
    modifier: GlanceModifier = GlanceModifier,
) {
    val style = when (role) {
        WidgetLineRole.Phase -> TextStyle(
            color = GlanceTheme.colors.onBackground,
            fontWeight = FontWeight.Bold,
            fontSize = WidgetType.PhaseSp.sp,
            textAlign = direction.textAlign,
        )
        WidgetLineRole.Task -> TextStyle(
            color = GlanceTheme.colors.onSurfaceVariant,
            fontSize = WidgetType.TaskSp.sp,
            textAlign = direction.textAlign,
        )
        WidgetLineRole.Status -> TextStyle(
            color = GlanceTheme.colors.onBackground,
            fontSize = WidgetType.StatusSp.sp,
            textAlign = direction.textAlign,
        )
    }
    Text(text = text, style = style, maxLines = 1, modifier = modifier)
}

@Composable
private fun WidgetToggleRow(
    copy: WidgetCopy,
    layout: WidgetLayout,
    snapshot: WidgetSnapshot,
    direction: WidgetDirection,
) {
    val besideToggle = layout.status == StatusPlacement.BesideToggle
    val alignment = when {
        besideToggle -> direction.catalogStart
        direction.mirrored -> Alignment.Start
        else -> Alignment.End
    }
    Row(
        modifier = GlanceModifier.fillMaxWidth(),
        horizontalAlignment = alignment,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The launcher orders the row in its own direction; R55-AV30 keeps the catalog's order.
        if (besideToggle && direction.mirrored) {
            WidgetToggle(copy.toggle, layout, snapshot.timing)
            if (layout.showTaskSwitch) snapshot.nextTask?.let { TaskSwitchButton(it) }
            WidgetLine(
                text = copy.status,
                role = WidgetLineRole.Status,
                direction = direction,
                modifier = GlanceModifier.defaultWeight().padding(start = layout.horizontalPadding.dp),
            )
        } else {
            if (besideToggle) {
                WidgetLine(
                    text = copy.status,
                    role = WidgetLineRole.Status,
                    direction = direction,
                    modifier = GlanceModifier.defaultWeight().padding(end = layout.horizontalPadding.dp),
                )
            }
            if (layout.showTaskSwitch) snapshot.nextTask?.let { TaskSwitchButton(it) }
            WidgetToggle(copy.toggle, layout, snapshot.timing)
        }
    }
}

@Composable
private fun TaskSwitchButton(task: FocusTask) {
    CircleIconButton(
        imageProvider = ImageProvider(android.R.drawable.ic_media_next),
        contentDescription = LocalContext.current.getString(R.string.widget_next_task, task.title),
        onClick = actionRunCallback<SelectWidgetTaskAction>(actionParametersOf(WidgetTaskId to task.id)),
        modifier = GlanceModifier.size(WidgetLayoutRule.MinTouchTarget.dp),
    )
}

@Composable
private fun WidgetToggle(label: String, layout: WidgetLayout, timing: TimerSurfaceTiming) {
    val onClick = widgetButtonAction(timing)
    when (val toggle = layout.toggle) {
        is ToggleStyle.Labeled -> Button(
            text = label,
            onClick = onClick,
            modifier = GlanceModifier
                .height(layout.toggleHeight.dp)
                .padding(horizontal = toggle.horizontalPadding.dp),
            style = TextStyle(fontSize = WidgetType.ToggleSp.sp),
            maxLines = 1,
        )
        ToggleStyle.Icon -> CircleIconButton(
            imageProvider = ImageProvider(toggleIcon(timing)),
            contentDescription = label,
            onClick = onClick,
            modifier = GlanceModifier.size(layout.toggleHeight.dp),
        )
    }
}

/**
 * Past the planned end the button opens the app, which asks the Core to complete the timer.
 * Toggling there would pause a timer whose time is up.
 */
internal fun widgetButtonAction(timing: TimerSurfaceTiming): Action = when (timing) {
    is TimerSurfaceTiming.PlannedEndPassed -> actionStartActivity<MainActivity>()
    is TimerSurfaceTiming.Running,
    is TimerSurfaceTiming.Flowing,
    is TimerSurfaceTiming.Paused,
    is TimerSurfaceTiming.PausedFlow,
    TimerSurfaceTiming.Idle,
    -> actionRunCallback<ToggleTimerAction>()
}

private fun toggleIcon(timing: TimerSurfaceTiming): Int = when (timing) {
    is TimerSurfaceTiming.Running, is TimerSurfaceTiming.Flowing -> android.R.drawable.ic_media_pause
    is TimerSurfaceTiming.PlannedEndPassed -> android.R.drawable.ic_menu_view
    is TimerSurfaceTiming.Paused, is TimerSurfaceTiming.PausedFlow, TimerSurfaceTiming.Idle ->
        android.R.drawable.ic_media_play
}
