package me.egigoka.pomodorough.data

import android.content.SharedPreferences
import me.egigoka.pomodorough.timer.TimerAlarmScheduler

internal sealed interface AlarmCoordinatorEvent {
    data class CompletionAlertChanged(val timerId: String?) : AlarmCoordinatorEvent
    data class CompletionAlertPersistenceFailed(
        val failure: CompletionAlertPersistenceFailure,
    ) : AlarmCoordinatorEvent
}

internal enum class CompletionAlertPersistenceFailure {
    Save,
    Clear,
}

internal fun interface AlarmCoordinatorEventSink {
    fun emit(event: AlarmCoordinatorEvent)
}

internal interface AlarmSchedulerPort {
    fun update(timer: CanonicalTimer?)
    fun cancel()
}

internal interface CompletionAlertStore {
    fun load(): String?
    fun save(timerId: String?): Boolean
}

internal fun interface CompletionNotificationCanceller {
    fun cancel()
}

internal fun interface CompletionAlertPolicy {
    fun shouldStop(alertTimerId: String?, timer: CanonicalTimer?): Boolean
}

internal sealed interface AlarmTransition {
    data class Scheduled(val timer: CanonicalTimer?) : AlarmTransition
    data object Cancelled : AlarmTransition
    data class CompletionAlert(val timerId: String?, val changed: Boolean) : AlarmTransition
}

internal class AlarmCoordinator(
    private val scheduler: AlarmSchedulerPort,
    private val alertStore: CompletionAlertStore,
    private val notificationCanceller: CompletionNotificationCanceller,
    private val completionAlertPolicy: CompletionAlertPolicy,
    private val eventSink: AlarmCoordinatorEventSink,
    private val endAnnouncementStore: CompletionAlertStore,
    private val flowZeroAnnouncementStore: CompletionAlertStore = NoOpCompletionAlertStore,
) {
    private val completionAlertLock = Any()
    @Volatile private var currentCompletionAlertTimerId = alertStore.load()

    // R55-A02: the timer whose planned end was announced while trusted time
    // was missing. The announcement shares the completion notification id.
    // It is persisted, so a process restart in the same boot does not chime
    // again for the same end, and it is withdrawn when that timer leaves the
    // projection, so it never outlives a sign-out or a remote stop.
    @Volatile private var currentEndAnnouncementTimerId = endAnnouncementStore.load()
    @Volatile private var currentFlowZeroTimerId = flowZeroAnnouncementStore.load()

    val completionAlertTimerId: String? get() = currentCompletionAlertTimerId

    fun schedule(timer: CanonicalTimer?, ownedTimerId: String?): AlarmTransition.Scheduled {
        val eligibleTimer = timer?.takeIf { it.id == ownedTimerId }
        scheduler.update(eligibleTimer)
        return AlarmTransition.Scheduled(eligibleTimer)
    }

    fun cancelAlarm(): AlarmTransition.Cancelled {
        scheduler.cancel()
        return AlarmTransition.Cancelled
    }

    fun cancelForAccountClear() {
        cancelAlarm()
        stopCompletionAlert(currentCompletionAlertTimerId)
        withdrawEndAnnouncement(cancelNotification = true)
        clearFlowZeroAnnouncement()
    }

    /** DESIGN §7: marks the one-shot soft alert at zero for an open-ended focus. */
    fun markFlowZeroAnnouncement(timerId: String): Boolean = synchronized(completionAlertLock) {
        if (currentFlowZeroTimerId == timerId) return@synchronized false
        if (!flowZeroAnnouncementStore.save(timerId)) {
            emitPersistenceFailure(CompletionAlertPersistenceFailure.Save)
            return@synchronized false
        }
        currentFlowZeroTimerId = timerId
        true
    }

    fun reconcileFlowZeroAnnouncement(timer: CanonicalTimer?) {
        val timerId = currentFlowZeroTimerId ?: return
        if (timer?.id == timerId && timer.isOpenEndedFocus && timer.status in ActiveFlowStatuses) return
        clearFlowZeroAnnouncement()
    }

    private fun clearFlowZeroAnnouncement() {
        synchronized(completionAlertLock) {
            if (currentFlowZeroTimerId == null) return
            if (flowZeroAnnouncementStore.save(null)) {
                currentFlowZeroTimerId = null
            } else {
                emitPersistenceFailure(CompletionAlertPersistenceFailure.Clear)
            }
        }
    }

    fun markCompletionAlert(timerId: String): AlarmTransition.CompletionAlert {
        val saved = synchronized(completionAlertLock) {
            if (!alertStore.save(timerId)) {
                emitPersistenceFailure(CompletionAlertPersistenceFailure.Save)
                false
            } else {
                currentCompletionAlertTimerId = timerId
                emitCompletionAlert(timerId)
                // The completion notification replaces the announcement in place.
                withdrawEndAnnouncement(cancelNotification = false)
                true
            }
        }
        return if (saved) {
            AlarmTransition.CompletionAlert(timerId, changed = true)
        } else {
            AlarmTransition.CompletionAlert(completionAlertTimerId, changed = false)
        }
    }

    fun stopCompletionAlert(timerId: String?): AlarmTransition.CompletionAlert {
        if (timerId == null) return AlarmTransition.CompletionAlert(null, changed = false)
        val cleared = synchronized(completionAlertLock) {
            if (currentCompletionAlertTimerId != timerId) return@synchronized false
            if (!alertStore.save(null)) {
                emitPersistenceFailure(CompletionAlertPersistenceFailure.Clear)
                false
            } else {
                currentCompletionAlertTimerId = null
                emitCompletionAlert(null)
                true
            }
        }
        if (!cleared) return AlarmTransition.CompletionAlert(timerId, changed = false)
        notificationCanceller.cancel()
        return AlarmTransition.CompletionAlert(null, changed = true)
    }

    fun reconcileCompletionAlert(timer: CanonicalTimer?): AlarmTransition.CompletionAlert {
        val timerId = currentCompletionAlertTimerId
        if (!completionAlertPolicy.shouldStop(timerId, timer)) {
            return AlarmTransition.CompletionAlert(timerId, changed = false)
        }
        return stopCompletionAlert(timerId)
    }

    /** Returns true when this end was not announced before and the mark persisted. */
    fun markEndAnnouncement(timerId: String): Boolean = synchronized(completionAlertLock) {
        if (currentEndAnnouncementTimerId == timerId) return@synchronized false
        if (!endAnnouncementStore.save(timerId)) {
            emitPersistenceFailure(CompletionAlertPersistenceFailure.Save)
            return@synchronized false
        }
        currentEndAnnouncementTimerId = timerId
        true
    }

    // The announced end stays current while its timer is running, and while
    // it is completed but no completion alert has replaced the announcement.
    fun reconcileEndAnnouncement(timer: CanonicalTimer?) {
        val timerId = currentEndAnnouncementTimerId ?: return
        if (timer?.id == timerId && timer.status in AnnouncedEndStatuses) return
        withdrawEndAnnouncement(cancelNotification = true)
    }

    // A failed clear keeps the mark, so no second chime follows, but the
    // stale notification is still withdrawn. A tracked completion alert owns
    // the shared notification id, so it is never cancelled here.
    private fun withdrawEndAnnouncement(cancelNotification: Boolean) {
        synchronized(completionAlertLock) {
            if (currentEndAnnouncementTimerId == null) return
            if (endAnnouncementStore.save(null)) {
                currentEndAnnouncementTimerId = null
            } else {
                emitPersistenceFailure(CompletionAlertPersistenceFailure.Clear)
            }
        }
        if (cancelNotification && currentCompletionAlertTimerId == null) notificationCanceller.cancel()
    }

    private fun emitCompletionAlert(timerId: String?) {
        eventSink.emit(AlarmCoordinatorEvent.CompletionAlertChanged(timerId))
    }

    private fun emitPersistenceFailure(failure: CompletionAlertPersistenceFailure) {
        eventSink.emit(AlarmCoordinatorEvent.CompletionAlertPersistenceFailed(failure))
    }
}

private val AnnouncedEndStatuses = setOf(TimerStatus.Running, TimerStatus.Completed)
private val ActiveFlowStatuses = setOf(TimerStatus.Running, TimerStatus.Paused)

private object NoOpCompletionAlertStore : CompletionAlertStore {
    override fun load(): String? = null
    override fun save(timerId: String?): Boolean = true
}

internal class TimerAlarmSchedulerPort(
    private val scheduler: TimerAlarmScheduler,
) : AlarmSchedulerPort {
    override fun update(timer: CanonicalTimer?) = scheduler.update(timer)
    override fun cancel() = scheduler.cancel()
}

internal class SharedPreferencesCompletionAlertStore(
    private val preferences: SharedPreferences,
    private val key: String,
) : CompletionAlertStore {
    override fun load(): String? = preferences.getString(key, null)

    override fun save(timerId: String?): Boolean {
        val editor = preferences.edit()
        if (timerId == null) editor.remove(key) else editor.putString(key, timerId)
        return editor.commit()
    }
}
