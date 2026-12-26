package me.egigoka.pomodorough.timer

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import me.egigoka.pomodorough.MainActivity
import me.egigoka.pomodorough.PomodoroughApplication
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerRepository
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.ui.handleEndAnnouncementFailure

internal fun interface ExpiredTimerCompleting {
    suspend fun finishExpiredTimer(): Boolean
}

internal fun interface TimerCompletionNotifying {
    suspend fun show(): Boolean

    /**
     * R55-A02: announces a planned end that Core could not judge yet because
     * trusted time is missing. The timer is not completed, so there are no
     * next-phase actions. Returns whether a notification was posted.
     */
    suspend fun showEndAwaitingTrustedTime(): Boolean = false

    /** DESIGN §7: one soft alert at zero for an open-ended focus; timer keeps running. */
    suspend fun showFlowPlannedEndReached(): Boolean = false
}

internal enum class TimerAlarmDeliveryResult {
    NotExpired,
    FlowPlannedEndReached,
    EndedAwaitingTrustedTime,
    CompletedAndNotified,
    CompletedWithActiveReplacement,
    CompletedWithoutNotification,
}

internal class TimerAlarmDeliveryPolicy(
    private val completion: ExpiredTimerCompleting,
    private val notification: TimerCompletionNotifying,
    private val shouldNotify: () -> Boolean = { true },
    private val endAwaitingTrustedTime: TimerCompletionNotifying = TimerCompletionNotifying { false },
    private val flowPlannedEnd: TimerCompletionNotifying = TimerCompletionNotifying { false },
) {
    suspend fun deliver(): TimerAlarmDeliveryResult {
        if (!completion.finishExpiredTimer()) {
            if (announceFlowPlannedEnd()) return TimerAlarmDeliveryResult.FlowPlannedEndReached
            return announceEndAwaitingTrustedTime()
        }
        return try {
            if (!shouldNotify()) {
                TimerAlarmDeliveryResult.CompletedWithActiveReplacement
            } else if (notification.show()) {
                TimerAlarmDeliveryResult.CompletedAndNotified
            } else {
                TimerAlarmDeliveryResult.CompletedWithoutNotification
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            CrashReporter.report(error)
            TimerAlarmDeliveryResult.CompletedWithoutNotification
        }
    }

    private suspend fun announceFlowPlannedEnd(): Boolean = try {
        flowPlannedEnd.show()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        // CrashReporter via CompletionAlertReporter (bounded, no payload).
        handleEndAnnouncementFailure(error)
        false
    }

    // R55-A02: the timer stays running; only the person is told about its end.
    // A failed post is classified and reported with a fixed message only
    // (R55-L02 rules); the exception and its text never leave the device.
    private suspend fun announceEndAwaitingTrustedTime(): TimerAlarmDeliveryResult = try {
        if (endAwaitingTrustedTime.show()) {
            TimerAlarmDeliveryResult.EndedAwaitingTrustedTime
        } else {
            TimerAlarmDeliveryResult.NotExpired
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        // CrashReporter via CompletionAlertReporter (bounded, no payload).
        handleEndAnnouncementFailure(error)
        TimerAlarmDeliveryResult.NotExpired
    }
}

internal fun shouldStopCompletionAlert(
    alertTimerID: String?,
    nextTimer: CanonicalTimer?,
): Boolean {
    return alertTimerID != null &&
        (nextTimer == null || nextTimer.id != alertTimerID || nextTimer.status != TimerStatus.Completed)
}

internal fun shouldPostCompletionAlert(timer: CanonicalTimer?): Boolean {
    return timer?.status != TimerStatus.Running && timer?.status != TimerStatus.Paused
}

/**
 * Posts the completion notification. [nextPhases] is read when the notification
 * is posted, after the core has completed the timer and selected the next phase.
 */
internal class SystemTimerCompletionNotifier(
    context: Context,
    private val timerId: String,
    private val nextPhases: () -> CompletionNextPhases,
) : TimerCompletionNotifying {
    private val appContext = context.applicationContext

    override suspend fun show(): Boolean = post { chime ->
        completionNotification(appContext, timerId, chime, nextPhases())
    }

    // R55-A02: same id, so the completion notification replaces this one
    // once trusted time arrives and Core completes the timer.
    override suspend fun showEndAwaitingTrustedTime(): Boolean = post { chime ->
        endAwaitingTrustedTimeNotification(appContext, chime)
    }

    override suspend fun showFlowPlannedEndReached(): Boolean = post { chime ->
        flowPlannedEndNotification(appContext, chime)
    }

    private fun post(notification: (chime: Uri) -> Notification): Boolean {
        PhaseEndHaptics(appContext).play()
        if (!canPostNotification(
                sdkInt = Build.VERSION.SDK_INT,
                permissionGranted = ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED,
            )
        ) return false

        val manager = appContext.getSystemService(NotificationManager::class.java)
        val chime = completionChimeUri(appContext)
        ensureCompletionChannel(manager, appContext, chime)
        manager.notify(NotificationId, notification(chime))
        return true
    }

    private fun completionChimeUri(context: Context): Uri = Uri.parse(
        "${ContentResolver.SCHEME_ANDROID_RESOURCE}://${context.packageName}/${R.raw.completion_chime}",
    )

    private fun ensureCompletionChannel(
        manager: NotificationManager,
        context: Context,
        chime: Uri,
    ) {
        val chimeAttributes = AudioAttributes.Builder()
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .build()
        manager.deleteNotificationChannel(LegacyChannelId)
        manager.createNotificationChannel(
            NotificationChannel(
                ChannelId,
                context.getString(R.string.timer_complete_channel),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { setSound(chime, chimeAttributes) },
        )
    }

    companion object {
        internal const val ChannelId = "timer-arrivals-v2"
        internal const val NotificationId = 25
        private const val LegacyChannelId = "timer-arrivals"

        internal fun cancel(context: Context) {
            context.applicationContext
                .getSystemService(NotificationManager::class.java)
                .cancel(NotificationId)
        }

        internal fun canPostNotification(sdkInt: Int, permissionGranted: Boolean): Boolean {
            return sdkInt < 33 || permissionGranted
        }

        /**
         * R55-A02: the end of a timer that Core has not completed yet. It
         * chimes once and opens the app; Stop sound and next-phase buttons
         * wait for the completion notification.
         */
        internal fun endAwaitingTrustedTimeNotification(context: Context, chime: Uri): Notification =
            NotificationCompat.Builder(context, ChannelId)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(context.getString(R.string.timer_complete_title))
                .setContentText(context.getString(R.string.timer_end_awaiting_trusted_time))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setSound(chime)
                .setAutoCancel(true)
                .setContentIntent(openAppIntent(context))
                .build()

        internal fun flowPlannedEndNotification(context: Context, chime: Uri): Notification =
            NotificationCompat.Builder(context, ChannelId)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(context.getString(R.string.phase_flow))
                .setContentText(context.getString(R.string.flow_zero_alert))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setSound(chime)
                .setAutoCancel(true)
                .setContentIntent(openAppIntent(context))
                .build()

        /**
         * AND-24: the notification uses the timer screen's words. Its buttons name the
         * phase they start or skip to, and each carries that phase so a tap on a stale
         * notification cannot act on a phase it did not name. Every button broadcasts
         * to [TimerAlarmReceiver]; Skip is left out when the core offers no skip.
         */
        internal fun completionNotification(
            context: Context,
            timerId: String,
            chime: Uri,
            next: CompletionNextPhases,
        ): Notification {
            val builder = NotificationCompat.Builder(context, ChannelId)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(context.getString(R.string.timer_complete_title))
                .setContentText(context.getString(R.string.timer_complete_next, phaseName(context, next.start)))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setSound(chime)
                .setContentIntent(openAppIntent(context))
                .addAction(
                    0,
                    context.getString(R.string.stop_sound),
                    receiverIntent(context, 1, TimerAlarmReceiver.StopSoundAction, timerId, phase = null),
                )
                .addAction(
                    0,
                    context.getString(R.string.start_phase, phaseName(context, next.start).lowercase()),
                    receiverIntent(context, 2, TimerAlarmReceiver.StartNextAction, timerId, next.start),
                )
            next.skipTo?.let { destination ->
                builder.addAction(
                    0,
                    context.getString(R.string.skip_to_phase, phaseName(context, destination).lowercase()),
                    receiverIntent(context, 3, TimerAlarmReceiver.SkipNextAction, timerId, destination),
                )
            }
            return builder.build().apply { flags = flags or Notification.FLAG_INSISTENT }
        }

        private fun openAppIntent(context: Context): PendingIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        private fun receiverIntent(
            context: Context,
            requestCode: Int,
            action: String,
            timerId: String,
            phase: String?,
        ): PendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, TimerAlarmReceiver::class.java)
                .setAction(action)
                .putExtra(TimerAlarmReceiver.TimerIdExtra, timerId)
                .putExtra(TimerAlarmReceiver.OfferedPhaseExtra, phase),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

internal suspend fun completeMatchingExpiredTimer(
    expectedTimerId: String,
    initialize: suspend () -> Unit,
    currentTimerId: () -> String?,
    finish: suspend () -> Boolean,
): Boolean {
    initialize()
    return if (currentTimerId() == expectedTimerId) finish() else false
}

internal suspend fun deliverTimerAlarm(
    repository: TimerRepository,
    timerId: String,
    notifier: TimerCompletionNotifying,
): TimerAlarmDeliveryResult = TimerAlarmDeliveryPolicy(
    completion = ExpiredTimerCompleting { repository.finishExpiredTimer(timerId) },
    notification = TimerCompletionNotifying {
        repository.showCompletionAlert(timerId) { notifier.show() }
    },
    shouldNotify = { shouldPostCompletionAlert(repository.state.value.timer) },
    endAwaitingTrustedTime = TimerCompletionNotifying {
        repository.showEndAwaitingTrustedTimeAlert(timerId) { notifier.showEndAwaitingTrustedTime() }
    },
    flowPlannedEnd = TimerCompletionNotifying {
        repository.consumeFlowZeroAlert(timerId) { notifier.showFlowPlannedEndReached() }
    },
).deliver()

class TimerAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val application = context.applicationContext as PomodoroughApplication
        if (isStopSoundAction(intent.action)) {
            application.timerRepository.stopCompletionAlert(timerId(intent))
            return
        }
        val completionAction = CompletionNotificationAction.fromIntentAction(intent.action)
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                if (completionAction != null) {
                    completionActionHandler(context, application)
                        .handle(completionAction, timerId(intent), offeredPhase(intent))
                } else {
                    deliverExpiredTimer(context, application, timerId(intent))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(Tag, "Could not finish expired timer", error)
                CrashReporter.report(error)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun deliverExpiredTimer(
        context: Context,
        application: PomodoroughApplication,
        requestedTimerId: String?,
    ) {
        val timerId = requestedTimerId ?: application.timerRepository.state.value.timer?.id ?: return
        val result = deliverTimerAlarm(
            repository = application.timerRepository,
            timerId = timerId,
            notifier = SystemTimerCompletionNotifier(context, timerId) {
                CompletionNextPhases.from(application.timerRepository.state.value)
            },
        )
        when (result) {
            TimerAlarmDeliveryResult.CompletedWithoutNotification ->
                Log.w(Tag, "Timer completed without posting a notification")
            TimerAlarmDeliveryResult.EndedAwaitingTrustedTime ->
                Log.i(Tag, "Timer end announced; completion waits for trusted time")
            else -> Unit
        }
    }

    private fun completionActionHandler(
        context: Context,
        application: PomodoroughApplication,
    ) = CompletionNotificationActionHandler(
        repository = application.timerRepository,
        stopAlert = { application.timerRepository.stopCompletionAlert(it) },
        cancelNotification = { SystemTimerCompletionNotifier.cancel(context) },
    )

    companion object {
        internal const val StopSoundAction = "me.egigoka.pomodorough.STOP_TIMER_SOUND"
        internal const val StartNextAction = "me.egigoka.pomodorough.START_NEXT_TIMER"
        internal const val SkipNextAction = "me.egigoka.pomodorough.SKIP_NEXT_TIMER"
        internal const val TimerIdExtra = "me.egigoka.pomodorough.TIMER_ID"
        internal const val OfferedPhaseExtra = "me.egigoka.pomodorough.OFFERED_PHASE"
        private const val Tag = "PomodoroughAlarm"

        internal fun isStopSoundAction(action: String?): Boolean = action == StopSoundAction
        internal fun timerId(intent: Intent): String? = intent.getStringExtra(TimerIdExtra)
        internal fun offeredPhase(intent: Intent): String? = intent.getStringExtra(OfferedPhaseExtra)
    }
}
