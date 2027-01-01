package me.egigoka.pomodorough.data

import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.domain.TimerPresentation

internal data class TimerMutationReservation(
    val stamps: List<SyncWireBounds.MutationStamp>,
    val uuids: List<UUID>,
    val lastUuidV7: String,
)

internal data class TimerMutationState(
    val local: LocalStateEntity,
    val settings: TimerSettings,
    val projection: TimerProjection,
    val projectionBase: CoreProjectionBase,
    val queues: PendingSyncQueues,
    val neverSentProof: CoreNeverSentProof = CoreNeverSentProof(),
    val dependencies: Map<String, String>,
    val knownTasks: Map<String, FocusTask>,
    val visibleTasks: List<FocusTask>,
    val selectedTaskId: String?,
    // R55-AV18: a signed-out queue's projection checkpoint, or null.
    val checkpoint: CheckpointedProjection? = null,
)

internal sealed interface TimerMutationTransition<out T> {
    data object Ignored : TimerMutationTransition<Nothing>
    data class Planned<T>(val plan: T) : TimerMutationTransition<T>
}

internal data class TimerCommandMutationInput(
    val state: TimerMutationState,
    val type: String,
    val startingPhase: String?,
    val reservation: TimerMutationReservation,
    val physicalNowMs: Long,
    val plannedDurationMsOverride: Long? = null,
    val openEnded: Boolean = false,
)

internal data class TimerSkipMutationInput(
    val state: TimerMutationState,
    val endedTimer: CanonicalTimer,
    val phase: String,
    val reservation: TimerMutationReservation,
    val physicalNowMs: Long,
)

internal data class TimerRetargetMutationInput(
    val state: TimerMutationState,
    val timerId: String,
    val taskId: String?,
    val reservation: TimerMutationReservation,
    val physicalNowMs: Long,
)

internal data class TimerCancelMutationInput(
    val state: TimerMutationState,
    val current: CanonicalTimer,
    val types: List<String>,
    val reservation: TimerMutationReservation,
    val physicalNowMs: Long,
)

internal data class TimerFinishMutationInput(
    val state: TimerMutationState,
    val current: CanonicalTimer,
    val completionRequest: CoreCommandRequestDecision,
    val reservation: TimerMutationReservation,
    val physicalNowMs: Long,
)

internal data class DurationMutationInput(
    val state: TimerMutationState,
    val phase: String,
    val delta: Int,
    val reservation: TimerMutationReservation,
)

internal data class AutoStartMutationInput(
    val state: TimerMutationState,
    val enabled: Boolean,
    val reservation: TimerMutationReservation,
)

internal data class SelectedTaskMutationInput(
    val state: TimerMutationState,
    val taskId: String?,
    val reservation: TimerMutationReservation,
)

internal data class TaskMutationInput(
    val state: TimerMutationState,
    val type: String,
    val task: FocusTask,
    val select: Boolean,
    val reservation: TimerMutationReservation,
    // The title a rename moves the task to; only a rename carries it.
    val renamedTitle: String? = null,
)

internal data class TimerCommandMutationPlan(
    val commands: List<TimerCommand>,
    val dependencies: Map<String, String>,
    val local: LocalStateEntity,
    val settings: TimerSettings,
    val projection: CoreProjectionResult,
)

internal data class DurationMutationPlan(
    val operation: DurationOperation,
    val local: LocalStateEntity,
    val settings: TimerSettings,
    val operations: List<DurationOperation>,
    val projection: CoreProjectionResult,
)

internal data class AutoStartMutationPlan(
    val operation: AutoStartOperation,
    val local: LocalStateEntity,
    val settings: TimerSettings,
    val operations: List<AutoStartOperation>,
    val projection: CoreProjectionResult,
)

internal data class SelectedTaskMutationPlan(
    val operation: SelectedTaskOperation,
    val local: LocalStateEntity,
    val operations: List<SelectedTaskOperation>,
    val projection: CoreProjectionResult,
)

// R49-A02: combined selection plus retarget. Both operation identities,
// Core projections, and dependencies are preserved; persistence commits
// them in one Room transaction with one projection install.
internal data class SelectedTaskRetargetMutationPlan(
    val selectionOperation: SelectedTaskOperation,
    val selectedTaskOperations: List<SelectedTaskOperation>,
    val commands: List<TimerCommand>,
    val dependencies: Map<String, String>,
    val local: LocalStateEntity,
    val projection: CoreProjectionResult,
)

internal data class TaskMutationPlan(
    val operation: TaskOperation,
    val selectedOperation: SelectedTaskOperation?,
    val local: LocalStateEntity,
    val knownTasks: Map<String, FocusTask>,
    val taskOperations: List<TaskOperation>,
    val selectedTaskOperations: List<SelectedTaskOperation>,
    val projection: CoreProjectionResult,
)

private data class TimerCommandTarget(
    val timerId: String,
    val phase: String,
    val durationMs: Long,
    val starting: Boolean,
    val taskId: String? = null,
    val openEnded: Boolean = false,
)

private data class ReservedTaskMutation(
    val operation: TaskOperation,
    val selectedOperation: SelectedTaskOperation?,
    val taskOperations: List<TaskOperation>,
    val selectedTaskOperations: List<SelectedTaskOperation>,
    val finalStamp: SyncWireBounds.MutationStamp,
)

internal class TimerMutationCoordinator(
    private val json: Json,
    private val projectionDispatcher: CoreProjectionDispatcher,
    private val completionDispatcher: CoreCompletionDispatcher,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val timerId: () -> String = { UUID.randomUUID().toString() },
    private val breakLengthDispatcher: CoreBreakLengthDispatcher? = null,
) {
    fun acceptsCommand(state: TimerMutationState, type: String): Boolean =
        validTransition(type, state.projection.timer)

    fun cancelAndClearTypes(current: CanonicalTimer): List<String> = when {
        validTransition(CommandType.Cancel, current) ->
            listOf(CommandType.Cancel, CommandType.Clear)
        validTransition(CommandType.Clear, current) -> listOf(CommandType.Clear)
        else -> emptyList()
    }

    fun acceptsDuration(state: TimerMutationState, phase: String, delta: Int): Boolean {
        return changedDurationMs(state.settings, phase, delta) != null
    }

    fun command(
        input: TimerCommandMutationInput,
    ): TimerMutationTransition<TimerCommandMutationPlan> {
        val state = input.state
        val target = commandTarget(input) ?: return TimerMutationTransition.Ignored
        val stamp = input.reservation.stamps.single()
        val command = reservedCommand(input, target, stamp)
        val dependency = if (target.starting) null else dependencyForTimer(state, command.timerId)
        val dependencies = dependency?.let { mapOf(command.id to it) }.orEmpty()
        val queues = state.queues.copy(commands = state.queues.commands + command)
        val projected = project(state, queues, Instant.parse(command.occurredAt)).requireApplied(command)
        val nextLocal = state.local.copy(
            deviceSequence = command.deviceSequence,
            hlcWallMs = stamp.wallMs,
            hlcCounter = stamp.counter,
            ownedTimerId = target.timerId.takeIf { target.starting } ?: state.local.ownedTimerId,
            lastUuidV7 = input.reservation.lastUuidV7,
        )
        return TimerMutationTransition.Planned(
            TimerCommandMutationPlan(
                listOf(command),
                dependencies,
                nextLocal,
                state.settings,
                projected,
            ),
        )
    }

    // One plan carries the clear and the new phase, so no device stores one without the other.
    fun skip(input: TimerSkipMutationInput): TimerMutationTransition<TimerCommandMutationPlan> {
        val state = input.state
        val clear = command(
            TimerCommandMutationInput(
                state = state.copy(projection = state.projection.copy(timer = input.endedTimer)),
                type = CommandType.Clear,
                startingPhase = null,
                reservation = input.reservation,
                physicalNowMs = input.physicalNowMs,
            ),
        )
        if (clear !is TimerMutationTransition.Planned) return clear
        val nextSettings = state.settings.choosingPhase(input.phase)
        val nextLocal = clear.plan.local.copy(settingsJson = json.encodeToString(nextSettings))
        return TimerMutationTransition.Planned(clear.plan.copy(local = nextLocal, settings = nextSettings))
    }

    fun retarget(
        input: TimerRetargetMutationInput,
        pinnedSelectedTaskOperations: List<SelectedTaskOperation> = emptyList(),
    ): TimerMutationTransition<TimerCommandMutationPlan> {
        val state = input.state
        val current = state.projection.timer ?: return TimerMutationTransition.Ignored
        if (current.id != input.timerId) return TimerMutationTransition.Ignored
        if (current.status !in ActiveStatuses) return TimerMutationTransition.Ignored
        if (current.phase != TimerPhase.Focus) return TimerMutationTransition.Ignored
        if (input.taskId == current.taskId) return TimerMutationTransition.Ignored
        val command = buildRetargetCommand(input, current) ?: return TimerMutationTransition.Ignored
        val dependency = dependencyForTimer(state, command.timerId)
        val dependencies = dependency?.let { mapOf(command.id to it) }.orEmpty()
        val queues = state.queues.copy(commands = state.queues.commands + command)
        val projected = project(
            state,
            queues,
            Instant.parse(command.occurredAt),
            pinnedSelectedTaskOperations,
        ).requireApplied(command)
        val stamp = input.reservation.stamps.single()
        val nextLocal = state.local.copy(
            deviceSequence = command.deviceSequence,
            hlcWallMs = stamp.wallMs,
            hlcCounter = stamp.counter,
            lastUuidV7 = input.reservation.lastUuidV7,
        )
        return TimerMutationTransition.Planned(
            TimerCommandMutationPlan(listOf(command), dependencies, nextLocal, state.settings, projected),
        )
    }

    // Single planner: TimerRetargetPolicy owns retarget construction and
    // validation. This adapter only supplies coordinator-derived elapsed time
    // and maps invalid input to Ignored.
    private fun buildRetargetCommand(
        input: TimerRetargetMutationInput,
        current: CanonicalTimer,
    ): TimerCommand? = try {
        TimerRetargetPolicy.plan(
            timerId = input.timerId,
            taskId = input.taskId,
            current = current,
            reservation = input.reservation,
            plannedDurationMs = current.plannedDurationMs,
            physicalNowMs = input.physicalNowMs,
            elapsedMs = TimerPresentation.elapsedAt(input.state.projection.timer, input.physicalNowMs),
        )
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        // expected-silent: invalid retarget input maps to Ignored (no mutation),
        // not a crash; the caller treats null as no-op.
        null
    }

    fun cancel(
        input: TimerCancelMutationInput,
    ): TimerMutationTransition<TimerCommandMutationPlan> {
        if (input.types.isEmpty() || input.types.size != input.reservation.stamps.size ||
            input.types.size != input.reservation.uuids.size
        ) return TimerMutationTransition.Ignored
        val commands = cancelCommands(input)
        val dependency = dependencyForTimer(input.state, input.current.id)
        val dependencies = dependency?.let { source ->
            commands.associate { it.id to source }
        }.orEmpty()
        val queues = input.state.queues.copy(
            commands = input.state.queues.commands + commands,
        )
        val projected = project(
            input.state,
            queues,
            Instant.ofEpochMilli(input.physicalNowMs),
        ).also { result -> commands.forEach(result::requireApplied) }
        val phase = phaseAfterCancellation(input.state, input.current, projected)
        val nextSettings = input.state.settings.followingPhase(phase)
        val finalStamp = input.reservation.stamps.last()
        val nextLocal = input.state.local.copy(
            deviceSequence = requireNotNull(finalStamp.deviceSequence),
            hlcWallMs = finalStamp.wallMs,
            hlcCounter = finalStamp.counter,
            settingsJson = json.encodeToString(nextSettings),
            lastUuidV7 = input.reservation.lastUuidV7,
        )
        return TimerMutationTransition.Planned(
            TimerCommandMutationPlan(commands, dependencies, nextLocal, nextSettings, projected),
        )
    }

    fun finish(
        input: TimerFinishMutationInput,
    ): TimerMutationTransition<TimerCommandMutationPlan> {
        val physicalOccurredAt = Instant.ofEpochMilli(input.physicalNowMs).toString()
        val finish = finishCommand(input, physicalOccurredAt)
        val finishQueues = input.state.queues.copy(
            commands = input.state.queues.commands + finish,
        )
        val finishProjection = project(
            input.state,
            finishQueues,
            Instant.ofEpochMilli(input.physicalNowMs),
        ).requireApplied(finish)
        val completion = completionDecision(input, finish, finishProjection)
        if (completion.queueAutoBreak != input.completionRequest.reserveGeneratedBreak) {
            throw CoreProjectionException.InvalidOutput("Shared Core completion plans contradict")
        }
        val commands = completionCommands(input, finish, completion, finishProjection.history, physicalOccurredAt)
        val dependencies = completionDependencies(input.state, finish, commands)
        val projected = completionProjection(input, commands, finishProjection)
        val nextSettings = input.state.settings.advancingPhase(completion.selectedPhase)
        val nextLocal = completedLocal(input, commands, nextSettings)
        return TimerMutationTransition.Planned(
            TimerCommandMutationPlan(commands, dependencies, nextLocal, nextSettings, projected),
        )
    }

    private fun completionCommands(
        input: TimerFinishMutationInput,
        finish: TimerCommand,
        completion: CoreFinishAppliedDecision,
        finishHistory: List<HistoryItem>,
        physicalOccurredAt: String,
    ): List<TimerCommand> = buildList {
        add(finish)
        if (completion.queueAutoBreak) {
            add(generatedBreakCommand(input, completion.selectedPhase, finishHistory, physicalOccurredAt))
        }
    }

    private fun completionDependencies(
        state: TimerMutationState,
        finish: TimerCommand,
        commands: List<TimerCommand>,
    ): Map<String, String> = buildMap {
        dependencyForTimer(state, finish.timerId)?.let { put(finish.id, it) }
        commands.lastOrNull()?.takeIf { it.type == CommandType.Start }?.let {
            put(it.id, finish.id)
        }
    }

    private fun completionProjection(
        input: TimerFinishMutationInput,
        commands: List<TimerCommand>,
        finishProjection: CoreProjectionResult,
    ): CoreProjectionResult {
        if (commands.size == 1) return finishProjection
        return project(
            input.state,
            input.state.queues.copy(commands = input.state.queues.commands + commands),
            Instant.ofEpochMilli(input.physicalNowMs),
        ).also { result -> commands.forEach(result::requireApplied) }
    }

    private fun completedLocal(
        input: TimerFinishMutationInput,
        commands: List<TimerCommand>,
        settings: TimerSettings,
    ): LocalStateEntity {
        val finalStamp = input.reservation.stamps.last()
        val provisionalBreak = commands.lastOrNull()?.takeIf { it.type == CommandType.Start }
        return input.state.local.copy(
            deviceSequence = commands.last().deviceSequence,
            hlcWallMs = finalStamp.wallMs,
            hlcCounter = finalStamp.counter,
            ownedTimerId = provisionalBreak?.timerId ?: input.state.local.ownedTimerId,
            settingsJson = json.encodeToString(settings),
            lastUuidV7 = input.reservation.lastUuidV7,
        )
    }

    fun duration(
        input: DurationMutationInput,
    ): TimerMutationTransition<DurationMutationPlan> {
        val nextDurationMs = changedDurationMs(input.state.settings, input.phase, input.delta)
            ?: return TimerMutationTransition.Ignored
        val stamp = input.reservation.stamps.single()
        val operation = DurationOperation(
            id = "duration-operation-${input.reservation.uuids.single()}",
            phase = input.phase,
            durationMs = nextDurationMs,
            occurredAt = stamp.occurredAt,
            hlcWallMs = stamp.wallMs,
            hlcCounter = stamp.counter,
        )
        val operations = input.state.queues.durationOperations
            .filterNot { it.phase == input.phase } + operation
        val projected = project(
            input.state,
            input.state.queues.copy(durationOperations = operations),
            Instant.parse(operation.occurredAt),
        ).requireWinner(operation)
        val nextSettings = input.state.settings.withDurations(projected.durationsMs).copy(
            autoStartBreaks = projected.autoStartBreaks,
        )
        val nextLocal = input.state.local.copy(
            hlcWallMs = stamp.wallMs,
            hlcCounter = stamp.counter,
            settingsJson = json.encodeToString(nextSettings),
            lastUuidV7 = input.reservation.lastUuidV7,
        )
        return TimerMutationTransition.Planned(
            DurationMutationPlan(operation, nextLocal, nextSettings, operations, projected),
        )
    }

    fun autoStart(
        input: AutoStartMutationInput,
    ): TimerMutationTransition<AutoStartMutationPlan> {
        if (input.state.settings.autoStartBreaks == input.enabled) {
            return TimerMutationTransition.Ignored
        }
        val stamp = input.reservation.stamps.single()
        val operation = AutoStartOperation(
            id = input.reservation.uuids.single().toString(),
            deviceId = input.state.local.deviceId,
            enabled = input.enabled,
            occurredAt = stamp.occurredAt,
            hlcWallMs = stamp.wallMs,
            hlcCounter = stamp.counter,
        )
        val operations = input.state.queues.autoStartOperations + operation
        val projected = project(
            input.state,
            input.state.queues.copy(autoStartOperations = operations),
            Instant.parse(operation.occurredAt),
        ).requireWinner(operation)
        val nextSettings = input.state.settings.withDurations(projected.durationsMs).copy(
            autoStartBreaks = projected.autoStartBreaks,
        )
        val nextLocal = input.state.local.copy(
            hlcWallMs = stamp.wallMs,
            hlcCounter = stamp.counter,
            settingsJson = json.encodeToString(nextSettings),
            lastUuidV7 = input.reservation.lastUuidV7,
        )
        return TimerMutationTransition.Planned(
            AutoStartMutationPlan(operation, nextLocal, nextSettings, operations, projected),
        )
    }

    fun selectedTask(
        input: SelectedTaskMutationInput,
    ): TimerMutationTransition<SelectedTaskMutationPlan> {
        if (input.taskId != null && input.state.visibleTasks.none { it.id == input.taskId }) {
            return TimerMutationTransition.Ignored
        }
        if (input.taskId == input.state.selectedTaskId) {
            return TimerMutationTransition.Ignored
        }
        val stamp = input.reservation.stamps.single()
        val operation = SelectedTaskOperation(
            id = input.reservation.uuids.single().toString(),
            taskId = input.taskId,
            occurredAt = stamp.occurredAt,
            hlcWallMs = stamp.wallMs,
            hlcCounter = stamp.counter,
        )
        val operations = input.state.queues.selectedTaskOperations + operation
        val projected = project(
            input.state,
            input.state.queues.copy(selectedTaskOperations = operations),
            Instant.parse(operation.occurredAt),
        ).requireWinner(operation)
        val nextLocal = input.state.local.copy(
            hlcWallMs = stamp.wallMs,
            hlcCounter = stamp.counter,
            selectedTaskId = projected.selectedTaskId,
            lastUuidV7 = input.reservation.lastUuidV7,
        )
        return TimerMutationTransition.Planned(
            SelectedTaskMutationPlan(operation, nextLocal, operations, projected),
        )
    }

    // R49-A02: reserve, plan, and persist selection plus retarget as one
    // unit. Both Core decisions run; the combined queues project once.
    // R51-A02: the second stage pins the newly planned selection. Issued
    // selections poison whole-domain safe filtering, so without pinning the
    // retarget projection drops the new winner and publishes null.
    fun selectedTaskWithRetarget(
        state: TimerMutationState,
        taskId: String?,
        timerId: String,
        reservation: TimerMutationReservation,
        physicalNowMs: Long,
    ): TimerMutationTransition<SelectedTaskRetargetMutationPlan> {
        if (reservation.stamps.size != 2 || reservation.uuids.size != 2) {
            return TimerMutationTransition.Ignored
        }
        val selectionReservation = reservation.copy(
            stamps = listOf(reservation.stamps[0]),
            uuids = listOf(reservation.uuids[0]),
            lastUuidV7 = reservation.uuids[0].toString(),
        )
        val selection = selectedTask(SelectedTaskMutationInput(state, taskId, selectionReservation))
        val selectionPlan = (selection as? TimerMutationTransition.Planned)?.plan
            ?: return TimerMutationTransition.Ignored
        val intermediate = state.copy(
            local = selectionPlan.local,
            queues = state.queues.copy(selectedTaskOperations = selectionPlan.operations),
            neverSentProof = state.neverSentProof.copy(
                selectedTaskOperations = state.neverSentProof.selectedTaskOperations +
                    selectionPlan.operation.id,
            ),
        )
        val retargetReservation = reservation.copy(
            stamps = listOf(reservation.stamps[1]),
            uuids = listOf(reservation.uuids[1]),
            lastUuidV7 = reservation.lastUuidV7,
        )
        val retarget = retarget(TimerRetargetMutationInput(intermediate, timerId, taskId, retargetReservation, physicalNowMs), listOf(selectionPlan.operation))
        val retargetPlan = (retarget as? TimerMutationTransition.Planned)?.plan
            ?: return TimerMutationTransition.Ignored
        return TimerMutationTransition.Planned(
            SelectedTaskRetargetMutationPlan(
                selectionPlan.operation,
                selectionPlan.operations,
                retargetPlan.commands,
                retargetPlan.dependencies,
                retargetPlan.local,
                retargetPlan.projection,
            ),
        )
    }

    fun task(
        input: TaskMutationInput,
    ): TimerMutationTransition<TaskMutationPlan> {
        val state = input.state
        val reserved = reservedTaskMutation(input) ?: return TimerMutationTransition.Ignored
        val projected = project(
            state,
            state.queues.copy(
                taskOperations = reserved.taskOperations,
                selectedTaskOperations = reserved.selectedTaskOperations,
            ),
            Instant.parse(reserved.finalStamp.occurredAt),
        ).requireWinner(reserved.operation).also { result ->
            reserved.selectedOperation?.let(result::requireWinner)
        }
        val nextKnownTasks = state.knownTasks + (input.task.id to input.task)
        val nextLocal = state.local.copy(
            hlcWallMs = reserved.finalStamp.wallMs,
            hlcCounter = reserved.finalStamp.counter,
            selectedTaskId = projected.selectedTaskId,
            knownTasksJson = json.encodeToString(nextKnownTasks.values.sortedBy(FocusTask::id)),
            lastUuidV7 = input.reservation.lastUuidV7,
        )
        return TimerMutationTransition.Planned(
            TaskMutationPlan(
                reserved.operation,
                reserved.selectedOperation,
                nextLocal,
                nextKnownTasks,
                reserved.taskOperations,
                reserved.selectedTaskOperations,
                projected,
            ),
        )
    }

    private fun commandTarget(input: TimerCommandMutationInput): TimerCommandTarget? {
        val current = input.state.projection.timer
        val starting = input.type == CommandType.Start
        val targetTimerId = if (starting) timerId() else current?.id
        if (targetTimerId == null || !validTransition(input.type, current)) return null
        if (starting) return startTarget(input, targetTimerId)
        val timer = current ?: return null
        return TimerCommandTarget(targetTimerId, timer.phase, timer.plannedDurationMs, starting = false)
    }

    // R54-A19: Start reads the retained local intent, not the delivery-safe
    // display. Core's androidCoordinator profile plans Start from every
    // retained Room queue (workspace.intent.v1 entrypoint, ReplayDomains::
    // Retained), so a duration, task, or selection that is sent but not yet
    // acknowledged still shapes the Start. The display projection stays safe.
    private fun startTarget(input: TimerCommandMutationInput, timerId: String): TimerCommandTarget {
        val state = input.state
        val phase = input.startingPhase ?: state.settings.selectedPhase
        val occurredAt = Instant.parse(input.reservation.stamps.single().occurredAt)
        val intent = retainedPreferenceIntent(state, occurredAt)
        val durationMs = input.plannedDurationMsOverride
            ?: resolveStartDurationMs(phase, intent.durationsMs, state.projection.history, state.settings)
        return TimerCommandTarget(
            timerId = timerId,
            phase = phase,
            durationMs = durationMs,
            starting = true,
            taskId = selectedTaskForStart(state, intent, phase),
            openEnded = input.openEnded && phase == TimerPhase.Focus,
        )
    }

    private fun resolveStartDurationMs(
        phase: String,
        durationsMs: DurationsMs,
        history: List<HistoryItem>,
        settings: TimerSettings,
    ): Long {
        if (phase != TimerPhase.Focus && breakLengthDispatcher != null) {
            return breakLengthDispatcher.durationMs(phase, durationsMs, history)
        }
        return settings.withDurations(durationsMs).durationMsFor(phase)
    }

    // Projects every retained preference queue over the canonical base.
    // Timer commands stay out: Start never reads the projected timer, and
    // retained Start+Finish pairs must not replay into planning (R51-A01).
    private fun retainedPreferenceIntent(state: TimerMutationState, now: Instant): CoreProjectionResult {
        val pending = corePending(state.local.deviceId, state.queues.copy(commands = emptyList()))
        val apply = { base: CoreProjectionBase, items: CoreProjectionPending ->
            projectionDispatcher.apply(base = base, pending = items, now = now)
        }
        return state.checkpoint?.project(state.projectionBase, pending, ProjectionCheckpoint.Scope.Preferences, apply)
            ?: apply(state.projectionBase, pending)
    }

    private fun reservedCommand(
        input: TimerCommandMutationInput,
        target: TimerCommandTarget,
        stamp: SyncWireBounds.MutationStamp,
    ) = TimerCommand(
        id = input.reservation.uuids.single().toString(),
        deviceSequence = requireNotNull(stamp.deviceSequence),
        timerId = target.timerId,
        type = input.type,
        phase = target.phase,
        plannedDurationMs = target.durationMs,
        occurredAt = stamp.occurredAt,
        hlcWallMs = stamp.wallMs,
        hlcCounter = stamp.counter,
        observedElapsedMs = if (target.starting) {
            0
        } else {
            TimerPresentation.elapsedAt(input.state.projection.timer, input.physicalNowMs)
        },
        taskId = target.taskId,
        physicalOccurredAt = Instant.ofEpochMilli(input.physicalNowMs).toString(),
        openEnded = if (target.starting && target.openEnded && target.phase == TimerPhase.Focus) true else null,
    )

    private fun reservedTaskMutation(input: TaskMutationInput): ReservedTaskMutation? {
        val state = input.state
        val clearsSelection = TaskOperationType.removesTask(input.type) &&
            state.selectedTaskId == input.task.id
        val changesSelection = input.select || clearsSelection
        val reservationSize = if (changesSelection) 2 else 1
        if (input.reservation.stamps.size != reservationSize ||
            input.reservation.uuids.size != reservationSize
        ) return null
        val title = operationTitle(input)
        if (input.type == TaskOperationType.Rename && title == null) return null
        val stamp = input.reservation.stamps.first()
        val operation = TaskOperation(
            id = "task-operation-${input.reservation.uuids.first()}",
            taskId = input.task.id,
            type = input.type,
            title = title,
            occurredAt = stamp.occurredAt,
            hlcWallMs = stamp.wallMs,
            hlcCounter = stamp.counter,
        )
        val selectedOperation = if (changesSelection) {
            val selectedStamp = input.reservation.stamps.last()
            SelectedTaskOperation(
                id = input.reservation.uuids.last().toString(),
                taskId = input.task.id.takeIf { input.select },
                occurredAt = selectedStamp.occurredAt,
                hlcWallMs = selectedStamp.wallMs,
                hlcCounter = selectedStamp.counter,
            )
        } else {
            null
        }
        return ReservedTaskMutation(
            operation = operation,
            selectedOperation = selectedOperation,
            taskOperations = state.queues.taskOperations + operation,
            selectedTaskOperations = selectedOperation?.let {
                state.queues.selectedTaskOperations + it
            } ?: state.queues.selectedTaskOperations,
            finalStamp = input.reservation.stamps.last(),
        )
    }

    private fun operationTitle(input: TaskMutationInput): String? = when (input.type) {
        TaskOperationType.Upsert -> input.task.title
        TaskOperationType.Rename -> input.renamedTitle
        else -> null
    }

    private fun cancelCommands(input: TimerCancelMutationInput): List<TimerCommand> {
        val elapsedMs = TimerPresentation.elapsedAt(input.current, input.physicalNowMs)
        val physicalOccurredAt = Instant.ofEpochMilli(input.physicalNowMs).toString()
        return input.types.mapIndexed { index, type ->
            val stamp = input.reservation.stamps[index]
            TimerCommand(
                id = input.reservation.uuids[index].toString(),
                deviceSequence = requireNotNull(stamp.deviceSequence),
                timerId = input.current.id,
                type = type,
                phase = input.current.phase,
                plannedDurationMs = input.current.plannedDurationMs,
                occurredAt = stamp.occurredAt,
                hlcWallMs = stamp.wallMs,
                hlcCounter = stamp.counter,
                observedElapsedMs = elapsedMs,
                physicalOccurredAt = physicalOccurredAt,
            )
        }
    }

    private fun phaseAfterCancellation(
        state: TimerMutationState,
        current: CanonicalTimer,
        projected: CoreProjectionResult,
    ): String {
        val completionApplied = projected.history.any {
            it.timerId == current.id && it.status == TimerStatus.Completed
        }
        if (!completionApplied) return state.settings.selectedPhase
        val source = projected.history.firstOrNull {
            it.timerId == current.id && it.status == TimerStatus.Completed
        }
        val occurredAt = source?.completedAt ?: source?.endedAt ?: current.anchorAt
        return completionDispatcher.finishApplied(
            CoreFinishAppliedInput(
                commandId = source?.commandId ?: "cancelled-completion-${current.id}",
                timerId = current.id,
                phase = current.phase,
                occurredAt = occurredAt,
                history = projected.history,
                autoStartBreaks = false,
                localDeviceId = state.local.deviceId,
                ownedTimerId = state.local.ownedTimerId,
                reference = Instant.parse(occurredAt),
                zoneId = zoneId,
            ),
        ).selectedPhase
    }

    private fun finishCommand(
        input: TimerFinishMutationInput,
        physicalOccurredAt: String,
    ): TimerCommand {
        val stamp = input.reservation.stamps.first()
        return TimerCommand(
            id = input.reservation.uuids.first().toString(),
            deviceSequence = requireNotNull(stamp.deviceSequence),
            timerId = input.current.id,
            type = CommandType.Finish,
            phase = input.current.phase,
            plannedDurationMs = input.current.plannedDurationMs,
            occurredAt = stamp.occurredAt,
            hlcWallMs = stamp.wallMs,
            hlcCounter = stamp.counter,
            observedElapsedMs = TimerPresentation.elapsedAt(input.current, input.physicalNowMs),
            physicalOccurredAt = physicalOccurredAt,
        )
    }

    private fun generatedBreakCommand(
        input: TimerFinishMutationInput,
        phase: String,
        finishHistory: List<HistoryItem>,
        physicalOccurredAt: String,
    ): TimerCommand {
        val stamp = input.reservation.stamps.last()
        val durationMs = breakLengthDispatcher?.durationMs(
            phase,
            input.state.settings.effectiveDurationsMs(),
            finishHistory,
        ) ?: input.state.settings.durationMsFor(phase)
        return TimerCommand(
            id = input.reservation.uuids.last().toString(),
            deviceSequence = requireNotNull(stamp.deviceSequence),
            timerId = timerId(),
            type = CommandType.Start,
            phase = phase,
            plannedDurationMs = durationMs,
            occurredAt = stamp.occurredAt,
            hlcWallMs = stamp.wallMs,
            hlcCounter = stamp.counter,
            observedElapsedMs = 0,
            physicalOccurredAt = physicalOccurredAt,
        )
    }

    private fun completionDecision(
        input: TimerFinishMutationInput,
        finish: TimerCommand,
        projection: CoreProjectionResult,
    ): CoreFinishAppliedDecision = completionDispatcher.finishApplied(
        CoreFinishAppliedInput(
            commandId = finish.id,
            timerId = finish.timerId,
            phase = finish.phase,
            occurredAt = finish.occurredAt,
            history = projection.history,
            autoStartBreaks = input.state.settings.autoStartBreaks,
            localDeviceId = input.state.local.deviceId,
            ownedTimerId = input.state.local.ownedTimerId,
            reference = Instant.ofEpochMilli(input.physicalNowMs),
            zoneId = zoneId,
        ),
    )

    private fun changedDurationMs(settings: TimerSettings, phase: String, delta: Int): Long? {
        val currentDurationMs = settings.durationMsFor(phase)
        val nextDurationMs = (
            currentDurationMs / DurationLimits.MinuteMs + delta.toLong()
        ).coerceIn(1L, DurationLimits.MaxMs / DurationLimits.MinuteMs) * DurationLimits.MinuteMs
        return nextDurationMs.takeIf { it != currentDurationMs }
    }

    private fun selectedTaskForStart(
        state: TimerMutationState,
        intent: CoreProjectionResult,
        phase: String,
    ): String? {
        if (phase != TimerPhase.Focus) return null
        return intendedSelectedTask(state, intent)?.takeIf { selected ->
            intent.tasks.any { it.id == selected }
        }
    }

    // R50-A02: covering head makes canonical null authoritative; Start
    // reads the Core projection over the canonical base, never the
    // optimistic local. R54-A19: that projection includes the retained
    // selection queue. Legacy rows without a head keep the optimistic
    // local for full-Core equality.
    private fun intendedSelectedTask(state: TimerMutationState, intent: CoreProjectionResult): String? =
        if (SafeProjectionPolicy.headOrNull(state.local) == null) {
            state.local.selectedTaskId
        } else {
            intent.selectedTaskId
        }

    private fun dependencyForTimer(state: TimerMutationState, timerId: String): String? =
        state.queues.commands.firstNotNullOfOrNull { command ->
            state.dependencies[command.id]?.takeIf { command.timerId == timerId }
        }

    private fun validTransition(type: String, timer: CanonicalTimer?): Boolean = when (type) {
        CommandType.Start -> true
        CommandType.Pause -> timer?.status == TimerStatus.Running
        CommandType.Resume -> timer?.status == TimerStatus.Paused || timer?.status == TimerStatus.Superseded
        CommandType.Finish, CommandType.Cancel -> timer?.status in ActiveStatuses
        CommandType.Clear -> timer?.status in setOf(TimerStatus.Completed, TimerStatus.Cancelled)
        else -> false
    }

    private fun project(
        state: TimerMutationState,
        queues: PendingSyncQueues,
        now: Instant,
        pinnedSelectedTaskOperations: List<SelectedTaskOperation> = emptyList(),
    ): CoreProjectionResult {
        val pending = projectionPending(state, queues, pinnedSelectedTaskOperations)
        // R55-AV18: the checkpoint replaces its folded rows only when it
        // covers this exact request; otherwise Core replays every row.
        val apply = { base: CoreProjectionBase, items: CoreProjectionPending ->
            projectionDispatcher.apply(base = base, pending = items, now = now)
        }
        return state.checkpoint?.project(state.projectionBase, pending, apply = apply)
            ?: apply(state.projectionBase, pending)
    }

    private fun projectionPending(
        state: TimerMutationState,
        queues: PendingSyncQueues,
        pinnedSelectedTaskOperations: List<SelectedTaskOperation> = emptyList(),
    ): CoreProjectionPending = corePending(
        state.local.deviceId,
        projectionQueuesFor(state, queues, pinnedSelectedTaskOperations),
    )

    private fun corePending(deviceId: String, queues: PendingSyncQueues) = CoreProjectionPending(
        commands = queues.commands.map { DeviceOperation(deviceId, it) },
        taskOperations = queues.taskOperations.map { DeviceOperation(deviceId, it) },
        durationOperations = queues.durationOperations.map { DeviceOperation(deviceId, it) },
        autoStartOperations = queues.autoStartOperations.map { DeviceOperation(it.deviceId, it) },
        selectedTaskOperations = queues.selectedTaskOperations.map { DeviceOperation(deviceId, it) },
    )

    // R51-A01: mutation planning projects safe retained queues plus the
    // new operations only. Issued operations stay persisted for exact retry
    // but cannot re-enter the display projection through another mutation.
    // Commands keep only the retained lineage required by the new commands:
    // same-timer retained commands plus transitive dependency parents.
    // Pause, Finish, and retarget depend on the issued Start with the same
    // timerId, so lineage preserves those in-flight toggles and generated
    // breaks. An unrelated new Start has a fresh timerId, so lineage is
    // empty and retired Start+Finish cannot restore completed history.
    private fun projectionQueuesFor(
        state: TimerMutationState,
        full: PendingSyncQueues,
        pinnedSelectedTaskOperations: List<SelectedTaskOperation> = emptyList(),
    ): PendingSyncQueues {
        val safe = SafeProjectionPolicy.safeQueues(
            state.queues,
            state.neverSentProof,
            SafeProjectionPolicy.headOrNull(state.local),
        )
        val newCommands = added(full.commands, state.queues.commands, TimerCommand::id)
        return PendingSyncQueues(
            commands = commandsFor(state, safe, full, newCommands),
            taskOperations = safe.taskOperations +
                added(full.taskOperations, state.queues.taskOperations, TaskOperation::id),
            durationOperations = safe.durationOperations +
                added(full.durationOperations, state.queues.durationOperations, DurationOperation::id),
            autoStartOperations = safe.autoStartOperations +
                added(full.autoStartOperations, state.queues.autoStartOperations, AutoStartOperation::id),
            selectedTaskOperations = selectedFor(state, safe, full, pinnedSelectedTaskOperations),
        )
    }

    private fun selectedFor(
        state: TimerMutationState,
        safe: PendingSyncQueues,
        full: PendingSyncQueues,
        pinned: List<SelectedTaskOperation>,
    ): List<SelectedTaskOperation> {
        val fresh = safe.selectedTaskOperations + added(
            full.selectedTaskOperations,
            state.queues.selectedTaskOperations,
            SelectedTaskOperation::id,
        )
        return (fresh + pinned).distinctBy(SelectedTaskOperation::id)
    }

    private fun commandsFor(
        state: TimerMutationState,
        safe: PendingSyncQueues,
        full: PendingSyncQueues,
        newCommands: List<TimerCommand>,
    ): List<TimerCommand> {
        if (newCommands.isEmpty()) return safe.commands
        val safeIds = safe.commands.map(TimerCommand::id).toSet()
        val lineageIds = lineageIdsFor(state, newCommands)
        val newIds = newCommands.map(TimerCommand::id).toSet()
        return full.commands.filter { it.id in safeIds || it.id in lineageIds || it.id in newIds }
    }

    private fun lineageIdsFor(
        state: TimerMutationState,
        newCommands: List<TimerCommand>,
    ): Set<String> {
        if (newCommands.isEmpty()) return emptySet()
        val newTimerIds = newCommands.map(TimerCommand::timerId).toSet()
        val retainedById = state.queues.commands.associateBy(TimerCommand::id)
        val lineage = mutableSetOf<String>()
        state.queues.commands
            .filter { it.timerId in newTimerIds }
            .forEach { lineage.add(it.id) }
        val pendingParents = ArrayDeque(lineage.toList())
        while (pendingParents.isNotEmpty()) {
            val parent = state.dependencies[pendingParents.removeFirst()]
            if (parent != null && parent in retainedById && lineage.add(parent)) {
                pendingParents.add(parent)
            }
        }
        return lineage
    }

    private fun <T> added(full: List<T>, retained: List<T>, id: (T) -> String): List<T> {
        val retainedIds = retained.map(id).toSet()
        return full.filter { id(it) !in retainedIds }
    }

    private companion object {
        val ActiveStatuses = setOf(TimerStatus.Running, TimerStatus.Paused)
    }
}
