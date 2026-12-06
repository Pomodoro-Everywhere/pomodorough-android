package me.egigoka.pomodorough.widget

import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.data.AppState

/**
 * Re-renders placed widgets when the published timer, phase, or task changes, and when a
 * configuration change alters how widget text measures.
 */
internal class WidgetRefresh(
    private val context: Context,
    private val update: suspend () -> Unit = { PomodoroughWidget().updateAll(context) },
    private val hasPlacedWidgets: suspend () -> Boolean = {
        GlanceAppWidgetManager(context).getGlanceIds(PomodoroughWidget::class.java).isNotEmpty()
    },
) {
    private val measurement = MutableStateFlow(TextMeasurementInputs.from(context))

    /**
     * The values widget text is written and measured with, kept current by
     * [redrawOnMeasurementChange]. An open widget session collects them, because an update does
     * not recompose a session that is already open.
     */
    val measurementInputs: StateFlow<TextMeasurementInputs> = measurement.asStateFlow()

    @OptIn(FlowPreview::class)
    fun start(scope: CoroutineScope, state: Flow<AppState>): Job = scope.launch {
        state
            .map { WidgetSnapshot.from(it, System.currentTimeMillis()) }
            .distinctUntilChanged()
            .debounce(DebounceMs)
            .collect { refresh() }
    }

    /**
     * The widget layout is chosen from text measured in this process, but the launcher redraws
     * the last render at the new font scale, display size, or locale. Without a redraw the old
     * choice stays until the timer changes, so a larger font cuts lines the rule had kept.
     * A 12/24-hour or time zone change rewrites the end time without any configuration change.
     * Publishing the new inputs recomposes an open session; the update starts one when none is open.
     */
    fun redrawOnMeasurementChange(scope: CoroutineScope) {
        context.registerComponentCallbacks(MeasurementWatch(scope))
        val clockChanges = IntentFilter(Intent.ACTION_TIME_CHANGED)
        clockChanges.addAction(Intent.ACTION_TIMEZONE_CHANGED)
        val watch = WallClockWatch(scope)
        ContextCompat.registerReceiver(context, watch, clockChanges, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun publish(next: TextMeasurementInputs, scope: CoroutineScope) {
        if (next == measurement.value) return
        measurement.value = next
        scope.launch { refresh() }
    }

    private inner class MeasurementWatch(private val scope: CoroutineScope) : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) =
            publish(TextMeasurementInputs.from(context, newConfig), scope)

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    // System broadcasts reach a receiver that is not exported.
    private inner class WallClockWatch(private val scope: CoroutineScope) : BroadcastReceiver() {
        override fun onReceive(receiverContext: Context, intent: Intent) =
            publish(TextMeasurementInputs.from(context), scope)
    }

    private suspend fun refresh() {
        try {
            if (hasPlacedWidgets()) update()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(Tag, "Widget refresh failed", error)
            CrashReporter.report(error)
        }
    }

    private companion object {
        const val Tag = "PomodoroughWidget"
        const val DebounceMs = 300L
    }
}
