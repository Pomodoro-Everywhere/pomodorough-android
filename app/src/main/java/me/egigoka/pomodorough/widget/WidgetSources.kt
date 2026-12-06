package me.egigoka.pomodorough.widget

import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import me.egigoka.pomodorough.PomodoroughApplication
import me.egigoka.pomodorough.data.AppState

/**
 * What a widget session reads from the app: the published timer state and the inputs its text is
 * measured with. Tests pass their own sources, because the real ones need the app process
 * (native Iroh, the key store, the Room database).
 */
internal class WidgetSources(
    val initialize: suspend () -> Unit,
    val timerState: StateFlow<AppState>,
    val measurement: StateFlow<TextMeasurementInputs>,
) {
    companion object {
        fun of(context: Context): WidgetSources {
            val application = context.applicationContext as PomodoroughApplication
            val repository = application.timerRepository
            return WidgetSources(
                initialize = repository::initialize,
                timerState = repository.state,
                measurement = application.widgetRefresh.measurementInputs,
            )
        }
    }
}
