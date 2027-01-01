package me.egigoka.pomodorough.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.egigoka.pomodorough.data.iroh.protocol.IrohNetworkState
import me.egigoka.pomodorough.domain.TaskReducer

/** Immutable input for one complete AppState publication. */
internal data class RepositoryPublication(
    val ready: Boolean,
    val localStorageReadFailed: Boolean = false,
    val authStatus: AuthStatus,
    val localAccountResetRequired: Boolean,
    val user: User?,
    val projection: TimerProjection,
    val completionAlertTimerId: String?,
    val tasks: List<FocusTask>,
    val knownTasks: Collection<FocusTask>,
    val selectedTaskId: String?,
    val settings: TimerSettings,
    val pendingCounts: List<Int>,
    val online: Boolean,
    val syncing: Boolean,
    val retrying: Boolean,
    val historyResolution: HistoryResolutionState?,
    val accountSwitch: AccountSwitchState?,
    val conflict: String?,
    val notice: String?,
    val deviceId: String,
    val network: IrohNetworkState,
    val skipDestinationPhase: String? = null,
    val noticeAction: NoticeAction? = null,
    val completedTaskIds: Set<String> = emptySet(),
    val taskWorkspace: String = "",
    val lastSyncAtMs: Long? = null,
    val completionSyncError: Boolean = false,
    val oldestPendingAtMs: Long? = null,
    val nextBreakDurationMs: Long? = null,
    val todayPlan: List<TodayPlannedTask> = emptyList(),
    val laterPlan: List<LaterPlannedTask> = emptyList(),
    val planSyncError: Boolean = false,
    val skipTimerId: String? = null,
)

internal class AccountPublicationLinearizer {
    private val monitor = Any()
    @Volatile private var currentQuarantine = false

    val quarantined: Boolean
        get() = currentQuarantine

    fun publish(commit: (quarantined: Boolean) -> Unit) {
        synchronized(monitor) {
            commit(currentQuarantine)
        }
    }

    fun transition(
        quarantined: Boolean,
        repairPublication: ((quarantined: Boolean) -> Unit)? = null,
    ) {
        synchronized(monitor) {
            currentQuarantine = quarantined
            repairPublication?.invoke(currentQuarantine)
        }
    }
}

internal class RepositoryStatePublisher {
    private val mutableState = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = mutableState.asStateFlow()
    private val cacheLock = Any()
    private var cachedKnownTasksInput: Collection<FocusTask>? = null
    private var cachedKnownTasks: List<FocusTask> = emptyList()
    private var cachedSummaryTasks: List<FocusTask>? = null
    private var cachedSummaryHistory: List<HistoryItem>? = null
    private var cachedSummaryDay: LocalDate? = null
    private var cachedSummaryZone: ZoneId? = null
    private var cachedTaskSummaries: List<TaskDailySummary> = emptyList()

    fun publish(value: RepositoryPublication) {
        val (knownTasks, taskSummaries) = synchronized(cacheLock) {
            resolveKnownTasks(value.knownTasks) to resolveTaskSummaries(value.tasks, value.projection.history)
        }
        mutableState.value = AppState(
            ready = value.ready,
            localStorageReadFailed = value.localStorageReadFailed,
            authStatus = value.authStatus,
            localAccountResetRequired = value.localAccountResetRequired,
            user = value.user,
            timer = value.projection.timer,
            completionAlertTimerId = value.completionAlertTimerId,
            history = value.projection.history,
            tasks = value.tasks,
            knownTasks = knownTasks,
            taskSummaries = taskSummaries,
            selectedTaskId = value.selectedTaskId,
            settings = value.settings,
            pendingCount = value.pendingCounts.sum(),
            syncStatus = syncStatus(value),
            historyResolution = value.historyResolution,
            accountSwitch = value.accountSwitch,
            conflict = value.conflict,
            notice = value.notice,
            deviceId = value.deviceId,
            network = value.network,
            skipDestinationPhase = value.skipDestinationPhase,
            noticeAction = value.noticeAction,
            completedTaskIds = value.completedTaskIds,
            taskWorkspace = value.taskWorkspace,
            lastSyncAtMs = value.lastSyncAtMs,
            completionSyncError = value.completionSyncError,
            oldestPendingAtMs = value.oldestPendingAtMs,
            nextBreakDurationMs = value.nextBreakDurationMs,
            todayPlan = value.todayPlan,
            laterPlan = value.laterPlan,
            planSyncError = value.planSyncError,
            skipTimerId = value.skipTimerId,
        )
    }

    private fun resolveKnownTasks(input: Collection<FocusTask>): List<FocusTask> {
        if (input === cachedKnownTasksInput) return cachedKnownTasks
        val sorted = if (input.isEmpty()) emptyList() else input.sortedWith(taskComparator)
        cachedKnownTasksInput = input
        cachedKnownTasks = sorted
        return sorted
    }

    private fun resolveTaskSummaries(
        tasks: List<FocusTask>,
        history: List<HistoryItem>,
    ): List<TaskDailySummary> {
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val day = now.atZone(zone).toLocalDate()
        if (tasks === cachedSummaryTasks && history === cachedSummaryHistory &&
            day == cachedSummaryDay && zone == cachedSummaryZone
        ) {
            return cachedTaskSummaries
        }
        val summaries = TaskReducer.summariesToday(tasks, history, now, zone)
        cachedSummaryTasks = tasks
        cachedSummaryHistory = history
        cachedSummaryDay = day
        cachedSummaryZone = zone
        cachedTaskSummaries = summaries
        return summaries
    }

    fun accept(event: AlarmCoordinatorEvent) {
        when (event) {
            is AlarmCoordinatorEvent.CompletionAlertChanged -> {
                mutableState.value = mutableState.value.copy(
                    completionAlertTimerId = event.timerId,
                )
            }
            is AlarmCoordinatorEvent.CompletionAlertPersistenceFailed -> {
                // In-memory alert already matches what persisted; keep it.
                Unit
            }
        }
    }

    private fun syncStatus(value: RepositoryPublication): SyncStatus = when {
        value.accountSwitch != null || value.historyResolution != null -> SyncStatus.Conflict
        !value.online -> SyncStatus.Offline
        value.conflict != null -> SyncStatus.Conflict
        value.syncing -> SyncStatus.Syncing
        value.retrying -> SyncStatus.Retrying
        value.pendingCounts.any { it > 0 } -> SyncStatus.Queued
        !value.ready -> SyncStatus.Checking
        else -> SyncStatus.Synced
    }

    private companion object {
        val taskComparator = compareBy<FocusTask> { it.title }.thenBy { it.id }
    }
}
