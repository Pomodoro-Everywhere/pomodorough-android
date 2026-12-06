package me.egigoka.pomodorough.widget

import android.app.AlarmManager
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * R55-AV11 LV1/LV4 and R55-AV25: the planned-end alarm and the system language and clock
 * broadcasts reach one receiver that only this app and the system can start, and it redraws.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WidgetRedrawReceiverTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val redraws = AtomicInteger()

    @Test
    fun firedPlannedEndAlarmRedrawsInTheBackgroundAndFinishes() {
        val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
        renderedWidgetSnapshot(context, running(), nowMs = AnchorMs + 10_000)

        val receiver = registered(WidgetRedrawReceiver { redraws.incrementAndGet() })
        try {
            alarms.fireAlarm(alarms.scheduledAlarms.single())
            awaitFinished(receiver)
        } finally {
            context.unregisterReceiver(receiver)
        }

        assertEquals(1, redraws.get())
    }

    @Test
    fun failedRedrawStillFinishesTheBroadcast() {
        val receiver = WidgetRedrawReceiver {
            redraws.incrementAndGet()
            error("widget host unavailable")
        }

        deliver(receiver, Intent.ACTION_TIMEZONE_CHANGED)

        assertEquals(1, redraws.get())
    }

    @Test
    fun everyLanguageAndClockChangeRedraws() {
        for (action in SystemChanges) {
            deliver(WidgetRedrawReceiver { redraws.incrementAndGet() }, action)
        }

        assertEquals(SystemChanges.size, redraws.get())
    }

    @Test
    fun otherActionsDoNotRedraw() {
        val receiver = WidgetRedrawReceiver { redraws.incrementAndGet() }

        receiver.onReceive(context, Intent(Intent.ACTION_SCREEN_ON))

        assertFalse(shadowOf(receiver).wentAsync())
        assertEquals(0, redraws.get())
    }

    /** The system delivers these to a stopped or cached app, so the widget follows them unattended. */
    @Test
    fun manifestRoutesLanguageAndClockChangesToTheRedrawReceiverOnly() {
        for (action in SystemChanges) {
            val receivers = context.packageManager.queryBroadcastReceivers(
                Intent(action).setPackage(context.packageName),
                0,
            )

            assertEquals(action, listOf(WidgetRedrawReceiver::class.java.name), receivers.map { it.activityInfo.name })
        }
    }

    @Test
    fun redrawReceiverIsNotExported() {
        val info = context.packageManager.getReceiverInfo(ComponentName(context, WidgetRedrawReceiver::class.java), 0)

        assertFalse("another app must not start the process through the redraw", info.exported)
    }

    private fun registered(receiver: WidgetRedrawReceiver): WidgetRedrawReceiver {
        // Robolectric does not deliver to manifest receivers here, so the test registers the
        // receiver; the alarm's explicit component still decides that this receiver gets it.
        context.registerReceiver(receiver, IntentFilter(WidgetEndRedraw.RedrawAction), Context.RECEIVER_NOT_EXPORTED)
        return receiver
    }

    private fun deliver(receiver: WidgetRedrawReceiver, action: String) {
        context.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
        try {
            context.sendBroadcast(Intent(action).setPackage(context.packageName))
            awaitFinished(receiver)
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    private fun awaitFinished(receiver: WidgetRedrawReceiver) {
        shadowOf(Looper.getMainLooper()).idle()
        // Robolectric hands every receiver a pending result; only goAsync marks it async.
        assertTrue("the redraw must run on a background job", shadowOf(receiver).wentAsync())
        val pendingResult = requireNotNull(shadowOf(receiver).originalPendingResult)
        shadowOf(pendingResult).future.get(10, TimeUnit.SECONDS)
    }

    private fun running() = AppState(
        timer = CanonicalTimer(
            id = "t1",
            phase = TimerPhase.ShortBreak,
            status = TimerStatus.Running,
            plannedDurationMs = 300_000,
            elapsedAtAnchorMs = 0,
            anchorAt = "2026-01-01T00:00:00Z",
        ),
    )

    private companion object {
        const val AnchorMs = 1_767_225_600_000L // 2026-01-01T00:00:00Z
        val SystemChanges = listOf(
            Intent.ACTION_LOCALE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
        )
    }
}
