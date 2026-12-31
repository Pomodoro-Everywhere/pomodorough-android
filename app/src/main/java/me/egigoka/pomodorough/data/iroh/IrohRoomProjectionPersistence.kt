package me.egigoka.pomodorough.data.iroh

import java.time.Instant
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import me.egigoka.pomodorough.data.CoreProjectionBase
import me.egigoka.pomodorough.data.CoreProjectionDispatcher
import me.egigoka.pomodorough.data.CoreProjectionPending
import me.egigoka.pomodorough.data.CoreProjectionResult
import me.egigoka.pomodorough.data.CoreSkipDestinationDispatcher
import me.egigoka.pomodorough.data.DeviceOperation
import me.egigoka.pomodorough.data.EventLogReduceProjection
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.TaskCompletion
import me.egigoka.pomodorough.data.TaskPlanRecord
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot

internal class IrohRoomProjectionPersistence(
    sharedCoreDispatch: (String, String) -> JsonElement,
    private val currentTimeMillis: () -> Long,
) {
    private val coreProjection = CoreProjectionDispatcher(sharedCoreDispatch)
    private val coreSkipDestination = CoreSkipDestinationDispatcher(sharedCoreDispatch)

    // Another device skipped the break after the timer in [before] and cleared it. Shared Core
    // decides whether this device follows; a break that the person chose here stays. The caller
    // saves the phase together with the cleared timer, so neither is ever stored alone.
    fun followingPeerClear(before: LocalStateEntity, local: LocalStateEntity): LocalStateEntity {
        val timerBefore = before.canonicalTimerJson ?: return local
        val settings = IrohJson.strict.decodeFromString<TimerSettings>(local.settingsJson)
        if (settings.selectedPhase == TimerPhase.Focus) return local
        val phase = coreSkipDestination.phaseAfterPeerClear(
            settings = settings,
            beforeTimer = IrohJson.strict.decodeFromString(timerBefore),
            afterTimer = local.canonicalTimerJson?.let(IrohJson.strict::decodeFromString),
            history = IrohJson.strict.decodeFromString(local.historyJson),
        )
        if (phase == settings.selectedPhase) return local
        return local.copy(settingsJson = IrohJson.strict.encodeToString(settings.advancingPhase(phase)))
    }

    /**
     * The state that starts the event log of a room which still has its records. A session of this
     * device that ran out while the app was closed has to stay open: only its owner may record the
     * end, start the break and announce it.
     */
    fun eventLogSeed(
        snapshot: LocalWorkspaceSnapshot,
        completions: List<TaskCompletion>,
        plans: List<TaskPlanRecord>,
    ): EventLogReduceProjection {
        val shown = beforeOwnedSessionRanOut(snapshot) ?: projectSnapshot(snapshot)
        return EventLogReduceProjection(
            canonicalTimer = shown.canonicalTimer,
            history = canonicalRoomHistory(shown.history),
            tasks = shown.tasks,
            taskCompletions = completions,
            taskPlans = plans,
            durationsMs = shown.durationsMs.run {
                mapOf("focus" to focus, "short_break" to shortBreak, "long_break" to longBreak)
            },
            autoStartBreaks = shown.autoStartBreaks,
            selectedTaskId = shown.selectedTaskId,
        )
    }

    private fun beforeOwnedSessionRanOut(snapshot: LocalWorkspaceSnapshot): CoreProjectionResult? {
        val ownedTimerId = snapshot.local.ownedTimerId ?: return null
        val endedAt = projectSnapshot(snapshot).history
            .firstOrNull { it.timerId == ownedTimerId }?.completedAt ?: return null
        val earlier = projectSnapshot(snapshot, Instant.parse(endedAt).minusMillis(1))
        // A recorded end completes the session at any time, so it does not reopen.
        return earlier.takeIf {
            it.canonicalTimer?.id == ownedTimerId && it.canonicalTimer.status == TimerStatus.Running
        }
    }

    private fun projectSnapshot(
        snapshot: LocalWorkspaceSnapshot,
        now: Instant = Instant.ofEpochMilli(currentTimeMillis()),
    ): CoreProjectionResult {
        val local = snapshot.local
        val settings = IrohJson.strict.decodeFromString<TimerSettings>(local.settingsJson)
        val baseTimer = local.canonicalTimerJson?.let {
            IrohJson.strict.decodeFromString<me.egigoka.pomodorough.data.CanonicalTimer>(it)
        }
        val baseTasks = IrohJson.strict.decodeFromString<List<FocusTask>>(local.tasksJson)
        val timerOperations = snapshot.commands.map { DeviceOperation(local.deviceId, it.toModel()) }
        return coreProjection.apply(
            base = CoreProjectionBase(
                canonicalTimer = baseTimer,
                history = IrohJson.strict.decodeFromString(local.historyJson),
                tasks = baseTasks,
                durationsMs = settings.effectiveDurationsMs(),
                autoStartBreaks = settings.autoStartBreaks,
                selectedTaskId = local.selectedTaskId?.takeIf { id -> baseTasks.any { it.id == id } },
            ),
            pending = CoreProjectionPending(
                commands = timerOperations,
                taskOperations = snapshot.taskOperations.map { DeviceOperation(local.deviceId, it.toModel()) },
                durationOperations = snapshot.durationOperations.map { DeviceOperation(local.deviceId, it.toModel()) },
                autoStartOperations = snapshot.autoStartOperations.map { DeviceOperation(it.deviceId, it.toModel()) },
                selectedTaskOperations = snapshot.selectedTaskOperations.map {
                    DeviceOperation(local.deviceId, it.toModel())
                },
            ),
            now = now,
        ).withTimerProvenance(
            starterByTimerId = buildMap {
                baseTimer?.let { timer ->
                    val origin = timer.startedByDeviceId ?: local.deviceId.takeIf { local.ownedTimerId == timer.id }
                    origin?.let { put(timer.id, it) }
                }
                timerOperations.forEach { operation ->
                    if (operation.value.type == me.egigoka.pomodorough.data.CommandType.Start) {
                        put(operation.value.timerId, operation.deviceId)
                    }
                }
            },
            deviceByCommandId = timerOperations.associate { it.value.id to it.deviceId },
        )
    }

    private fun CoreProjectionResult.withTimerProvenance(
        starterByTimerId: Map<String, String>,
        deviceByCommandId: Map<String, String>,
    ): CoreProjectionResult = copy(
        canonicalTimer = canonicalTimer?.let { timer ->
            timer.copy(
                startedByDeviceId = timer.startedByDeviceId ?: starterByTimerId[timer.id],
                lastIntent = timer.lastIntent?.let { intent ->
                    intent.copy(deviceId = intent.deviceId ?: deviceByCommandId[intent.commandId])
                },
            )
        },
    )

    fun makeRoomDeviceState(source: LocalWorkspaceSnapshot): LocalWorkspaceSnapshot {
        val projection = projectSnapshot(source)
        val base = clearedRoomDeviceState(source)
        val settings = IrohJson.strict.decodeFromString<TimerSettings>(source.local.settingsJson)
            .withDurations(projection.durationsMs)
            .copy(autoStartBreaks = projection.autoStartBreaks)
        val knownTasks = IrohJson.strict.decodeFromString<List<FocusTask>>(source.local.knownTasksJson)
            .associateByTo(linkedMapOf(), FocusTask::id)
        source.taskOperations.forEach { operation ->
            if (operation.type == me.egigoka.pomodorough.data.TaskOperationType.Upsert) {
                knownTasks[operation.taskId] = FocusTask(operation.taskId, checkNotNull(operation.title))
            }
        }
        return base.copy(local = base.local.copy(
            canonicalTimerJson = projection.canonicalTimer?.let(IrohJson.strict::encodeToString),
            historyJson = IrohJson.strict.encodeToString(canonicalRoomHistory(projection.history)),
            settingsJson = IrohJson.strict.encodeToString(settings),
            tasksJson = IrohJson.strict.encodeToString(projection.tasks),
            knownTasksJson = IrohJson.strict.encodeToString(knownTasks.values.toList()),
            selectedTaskId = projection.selectedTaskId,
            canonicalAutoStartBreaks = projection.autoStartBreaks,
        ))
    }

    private fun clearedRoomDeviceState(source: LocalWorkspaceSnapshot): LocalWorkspaceSnapshot = source.copy(
        local = source.local.copy(
            revision = 0,
            serverClockOffsetMs = null,
            serverClockUncertaintyMs = null,
            serverClockSamplePhysicalMs = null,
            serverClockSampleElapsedRealtimeMs = null,
            serverClockBootId = null,
            // R52-A02: room device state owns canonical settings metadata.
            // Centralized safe-base inputs stay on the centralized route.
            safeBaseDurationsJson = null,
            safeBaseSelectedTaskId = null,
            safeCanonicalHeadWallMs = null,
            safeCanonicalHeadCounter = null,
            // The account's event log stays with the account.
            eventLogStateJson = null,
        ),
        commands = emptyList(),
        taskOperations = emptyList(),
        durationOperations = emptyList(),
        autoStartOperations = emptyList(),
        selectedTaskOperations = emptyList(),
        bootstrapResolution = null,
    )

    private fun canonicalRoomHistory(history: List<me.egigoka.pomodorough.data.HistoryItem>) =
        history.distinctBy { it.timerId }
            .map { item -> item.copy(pending = false) }
            .sortedWith(
                compareByDescending<me.egigoka.pomodorough.data.HistoryItem> {
                    (it.endedAt ?: it.completedAt)?.let(Instant::parse) ?: Instant.EPOCH
                }
                    .thenBy { it.timerId },
            )
}
