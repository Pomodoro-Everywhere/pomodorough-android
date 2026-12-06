package me.egigoka.pomodorough.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import me.egigoka.pomodorough.crash.CrashReporter

/**
 * Redraws placed widgets when what they show goes out of date without a timer change: the
 * planned end of the running timer they show (R55-AV11), and the language, 12/24-hour setting,
 * time zone, or clock the end time is written with. The system delivers these broadcasts to a
 * stopped or cached app too, so the widget follows them without the app running.
 *
 * The receiver is not exported: only this app (the planned-end alarm) and the system reach it,
 * so another app cannot start the process or initialize the repository through it.
 */
class WidgetRedrawReceiver internal constructor(
    private val redraw: suspend (Context) -> Unit,
) : BroadcastReceiver() {
    constructor() : this({ PomodoroughWidget().updateAll(it) })

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in RedrawActions) return
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                redraw(context)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // The widget keeps its last render; the next state change or host update redraws it.
                Log.w(Tag, "Widget redraw for ${intent.action} failed", error)
                CrashReporter.report(error)
            } finally {
                pendingResult.finish()
            }
        }
    }

    internal companion object {
        private const val Tag = "PomodoroughWidget"

        /** The actions the manifest filters for, plus the alarm's explicit planned-end action. */
        val RedrawActions = setOf(
            WidgetEndRedraw.RedrawAction,
            Intent.ACTION_LOCALE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
        )
    }
}
