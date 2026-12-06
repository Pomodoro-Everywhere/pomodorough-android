package me.egigoka.pomodorough.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver

class PomodoroughWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PomodoroughWidget()

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetEndRedraw(context).cancel()
    }
}
