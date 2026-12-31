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
import me.egigoka.pomodorough.data.DurationOperation
import me.egigoka.pomodorough.data.EventLogReduceProjection
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.SelectedTaskOperation
import me.egigoka.pomodorough.data.TaskCompletion
import me.egigoka.pomodorough.data.TaskOperation
import me.egigoka.pomodorough.data.TaskPlanRecord
import me.egigoka.pomodorough.data.TimerCommand
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.local.IrohOperationEntity
import me.egigoka.pomodorough.data.local.IrohRecordsDao
import me.egigoka.pomodorough.data.local.IrohRoomCheckpointsDao
import me.egigoka.pomodorough.data.local.IrohRoomEntity
import me.egigoka.pomodorough.data.local.IrohRoomMetadataDao
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot
import me.egigoka.pomodorough.data.local.PendingCommandEntity
import me.egigoka.pomodorough.data.local.WorkspaceLoadBounds
import me.egigoka.pomodorough.data.local.loadOperationsBounded

internal class IrohRoomProjectionPersistence(
    private val rooms: IrohRoomMetadataDao,
    private val records: IrohRecordsDao,
    sharedCoreDispatch: (String, String) -> JsonElement,
    private val currentTimeMillis: () -> Long,
    private val checkpoints: IrohRoomCheckpointsDao? = null,
) {
    private val coreProjection = CoreProjectionDispatcher(sharedCoreDispatch)
    private val coreSkipDestination = CoreSkipDestinationDispatcher(sharedCoreDispatch)
    private val checkpointFolder = checkpoints?.let { IrohRoomCheckpointFolder(records, it, coreProjection) }

    suspend fun project(
        roomId: String,
        records: List<IrohOperationEntity>? = null,
        baseSnapshot: LocalWorkspaceSnapshot? = null,
    ): IrohRoomProjection {
        if (records == null && checkpoints != null) {
            return projectWithPending(roomId, emptyList(), baseSnapshot)
        }
        val input = loadProjectionInput(roomId, records, baseSnapshot)
        val selectedTaskId = effectiveSelectedTaskId(input.room, input.genesis, input.base, baseSnapshot)
        val timerOperations = timerOperations(input.operations)
        val projection = projectOperations(input, selectedTaskId, timerOperations)
        val retainedCommands = retainedCommands(input.base, input.operations, projection)
        val local = projectedLocalState(
            base = input.base,
            projection = projection,
            maximumClock = maximumClock(input),
            maximumDeviceSequence = maximumDeviceSequence(input),
            knownTasks = knownTasks(input),
        )
        return IrohRoomProjection(buildProjectedSnapshot(input.base, local, retainedCommands), input.storedRecords.size)
    }

    suspend fun projectWithPending(
        roomId: String,
        pendingEntities: List<IrohOperationEntity>,
        baseSnapshot: LocalWorkspaceSnapshot? = null,
    ): IrohRoomProjection {
        val cpDao = checkpoints
        if (cpDao == null || pendingEntities.any { it.domain == IrohDomain.genesis.name }) {
            return project(
                roomId, records.loadOperationsBounded(roomId) + pendingEntities, baseSnapshot,
            )
        }
        val folder = checkNotNull(checkpointFolder)
        val room = checkNotNull(rooms.irohRoom(roomId)) { "Iroh room is missing" }
        val (genesisRecord, genesis) = loadGenesis(roomId)
        val pendingRecords = validatePendingEntities(roomId, pendingEntities, cpDao)
            .filter { it.domain != IrohDomain.taskPlan }
        val base = baseSnapshot ?: WorkspaceCodec.decode(room.roomStateJson)
        val selected = effectiveSelectedTaskId(room, genesis, base, baseSnapshot)
        val now = Instant.ofEpochMilli(currentTimeMillis())
        val outcome = tryProjectFromCheckpoint(folder, roomId, selected, pendingRecords, now)
            ?: folder.rebuildAndProject(
                roomId = roomId,
                genesisRecord = genesisRecord,
                genesis = genesis,
                effectiveSourceSelectedTaskId = selected,
                pendingRecords = pendingRecords,
                now = now,
                persistCheckpoint = pendingEntities.isEmpty(),
            )
        val retained = retainedCommandsBounded(roomId, base, pendingRecords, outcome.projection)
        val local = projectedLocalState(
            base = base,
            projection = outcome.projection,
            maximumClock = maximumClockBounded(roomId, genesis, base, pendingEntities, cpDao),
            maximumDeviceSequence = maximumDeviceSequenceBounded(roomId, base, pendingEntities, cpDao),
            knownTasks = outcome.knownTasks,
        )
        val totalCount = records.irohOperationCount(roomId) + pendingEntities.size
        return IrohRoomProjection(buildProjectedSnapshot(base, local, retained), totalCount)
    }

    // Another device skipped the break after the timer in [before] and cleared it. Shared Core
    // decides whether this device follows; a break that the person chose here stays. The caller
    // saves the phase together with the cleared timer, so neither is ever stored alone.
    fun followingPeerClear(before: LocalStateEntity, projected: IrohRoomProjection): IrohRoomProjection {
        val local = projected.snapshot.local
        val timerBefore = before.canonicalTimerJson ?: return projected
        val settings = IrohJson.strict.decodeFromString<TimerSettings>(local.settingsJson)
        if (settings.selectedPhase == TimerPhase.Focus) return projected
        val phase = coreSkipDestination.phaseAfterPeerClear(
            settings = settings,
            beforeTimer = IrohJson.strict.decodeFromString(timerBefore),
            afterTimer = local.canonicalTimerJson?.let(IrohJson.strict::decodeFromString),
            history = IrohJson.strict.decodeFromString(local.historyJson),
        )
        if (phase == settings.selectedPhase) return projected
        val following = local.copy(settingsJson = IrohJson.strict.encodeToString(settings.advancingPhase(phase)))
        return projected.copy(snapshot = projected.snapshot.copy(local = following))
    }

    suspend fun maybeFoldCheckpoint(
        roomId: String,
        baseSnapshot: LocalWorkspaceSnapshot? = null,
    ) {
        val folder = checkpointFolder ?: return
        val room = rooms.irohRoom(roomId) ?: return
        if (records.hasIrohGenesis(roomId) != 1) return
        val (genesisRecord, genesis) = loadGenesis(roomId)
        val base = baseSnapshot ?: WorkspaceCodec.decode(room.roomStateJson)
        val selected = effectiveSelectedTaskId(room, genesis, base, baseSnapshot)
        folder.maybeFoldTail(roomId, genesisRecord, genesis, selected, Instant.ofEpochMilli(currentTimeMillis()))
    }

    private suspend fun loadGenesis(roomId: String): Pair<IrohOperationRecord, IrohGenesis> {
        require(records.hasIrohGenesis(roomId) == 1) { "Iroh room genesis is missing or conflicting" }
        val entity = checkNotNull(records.irohOperation(roomId, IrohDomain.genesis.name, "genesis")) {
            "Iroh room genesis is missing or conflicting"
        }
        val record = entity.toIrohRecord().also(IrohOperationRecord::validate)
        return record to record.decodeOperation()
    }

    private suspend fun validatePendingEntities(
        roomId: String,
        pendingEntities: List<IrohOperationEntity>,
        cpDao: IrohRoomCheckpointsDao,
    ): List<IrohOperationRecord> {
        if (pendingEntities.isEmpty()) return emptyList()
        require(pendingEntities.none { it.domain == IrohDomain.genesis.name }) {
            "Iroh room genesis is missing or conflicting"
        }
        val keys = pendingEntities.map { it.domain to it.operationId }
        require(keys.toSet().size == pendingEntities.size) { "Duplicate pending Iroh operation key" }
        val timerSeqs = HashSet<Pair<String, Long>>()
        val parsed = ArrayList<IrohOperationRecord>(pendingEntities.size)
        for (entity in pendingEntities) {
            require(records.irohOperation(roomId, entity.domain, entity.operationId) == null) {
                "Duplicate Iroh operation key"
            }
            val record = entity.toIrohRecord().also(IrohOperationRecord::validate)
            if (entity.domain == IrohDomain.timer.name) {
                val seq = entity.deviceSequence
                if (seq != null) {
                    require(timerSeqs.add(entity.originDeviceId to seq) &&
                        cpDao.hasIrohDeviceSequence(roomId, entity.originDeviceId, seq) == 0
                    ) { "Iroh device sequence is reused" }
                }
            }
            parsed.add(record)
        }
        return parsed.sortedWith(IrohOperationRecord.canonicalComparator)
    }

    private suspend fun tryProjectFromCheckpoint(
        folder: IrohRoomCheckpointFolder,
        roomId: String,
        effectiveSelectedTaskId: String?,
        pendingRecords: List<IrohOperationRecord>,
        now: Instant,
    ): RoomProjectionOutcome? {
        val checkpoint = folder.loadVerifiedCheckpoint(roomId) ?: return null
        if (pendingRecords.any { checkpoint.frontier.compareRecord(it) <= 0 }) return null
        val kept = folder.loadKeptRecords(roomId, checkpoint.keptKeys) ?: return null
        val persistedTail = folder.loadTailRecordsBounded(roomId, checkpoint.frontier) ?: return null
        val combinedTail = (persistedTail + pendingRecords).sortedWith(IrohOperationRecord.canonicalComparator)
        if (!folder.canApplyTail(checkpoint, kept, combinedTail, effectiveSelectedTaskId)) return null
        val operations = (kept + combinedTail).sortedWith(IrohOperationRecord.canonicalComparator)
        val pending = IrohRoomCheckpointCodec.pendingFromRecords(operations)
        val raw = coreProjection.apply(checkpoint.base, pending, now)
        val provenanced = raw.copy(
            canonicalTimer = IrohRoomCheckpointCodec.applyTimerProvenance(
                timer = raw.canonicalTimer,
                previousTimer = checkpoint.base.canonicalTimer,
                genesisDeviceId = null,
                genesisHistory = emptyList(),
                commands = pending.commands,
            ),
        )
        val knownTasks = IrohRoomCheckpointCodec.updateKnownTasks(checkpoint.knownTasks, operations)
        return RoomProjectionOutcome(provenanced, knownTasks)
    }

    private fun effectiveSelectedTaskId(
        room: IrohRoomEntity,
        genesis: IrohGenesis,
        base: LocalWorkspaceSnapshot,
        baseSnapshot: LocalWorkspaceSnapshot?,
    ): String? {
        val raw = if (baseSnapshot != null || room.activated) base.local.selectedTaskId else genesis.selectedTaskId
        return raw?.takeIf { id -> genesis.tasks.any { it.id == id } }
    }

    private fun buildProjectedSnapshot(
        base: LocalWorkspaceSnapshot,
        local: LocalStateEntity,
        retainedCommands: List<PendingCommandEntity>,
    ) = base.copy(
        local = local,
        commands = retainedCommands,
        taskOperations = emptyList(),
        durationOperations = emptyList(),
        autoStartOperations = emptyList(),
        selectedTaskOperations = emptyList(),
        bootstrapResolution = null,
    )

    private suspend fun retainedCommandsBounded(
        roomId: String,
        base: LocalWorkspaceSnapshot,
        pendingRecords: List<IrohOperationRecord>,
        projection: CoreProjectionResult,
    ): List<PendingCommandEntity> {
        if (base.commands.isEmpty()) return emptyList()
        val pendingTimerIds = pendingRecords.asSequence()
            .filter { it.domain == IrohDomain.timer }.map { it.id }.toSet()
        val completedCommandIds = projection.history.asSequence()
            .filter {
                it.status == me.egigoka.pomodorough.data.TimerStatus.Completed &&
                    it.phase == me.egigoka.pomodorough.data.TimerPhase.Focus
            }
            .mapNotNull { it.commandId }.toSet()
        val retained = ArrayList<PendingCommandEntity>(base.commands.size)
        for (command in base.commands) {
            val dependency = command.generatedByFinishCommandId
            val exists = dependency != null && (dependency in pendingTimerIds ||
                records.irohOperation(roomId, IrohDomain.timer.name, dependency) != null)
            if (dependency == null || !exists || dependency in completedCommandIds) {
                retained.add(command)
            }
        }
        return retained
    }

    private suspend fun maximumClockBounded(
        roomId: String,
        genesis: IrohGenesis,
        base: LocalWorkspaceSnapshot,
        pendingEntities: List<IrohOperationEntity>,
        cpDao: IrohRoomCheckpointsDao,
    ): Pair<Long, Long> {
        val candidates = ArrayList<Pair<Long, Long>>(pendingEntities.size + 3)
        candidates += genesis.hlcWallMs to genesis.hlcCounter
        candidates += base.local.hlcWallMs to base.local.hlcCounter
        cpDao.irohMaxClock(roomId)?.let { candidates += it.hlcWallMs to it.hlcCounter }
        pendingEntities.filter { it.domain != IrohDomain.taskPlan.name }
            .forEach { candidates += it.hlcWallMs to it.hlcCounter }
        return candidates.maxWith(compareBy<Pair<Long, Long>>({ it.first }, { it.second }))
    }

    private suspend fun maximumDeviceSequenceBounded(
        roomId: String,
        base: LocalWorkspaceSnapshot,
        pendingEntities: List<IrohOperationEntity>,
        cpDao: IrohRoomCheckpointsDao,
    ): Long {
        val dbMax = cpDao.irohMaxDeviceSequence(roomId, base.local.deviceId) ?: 0L
        val pendingMax = pendingEntities
            .filter { it.originDeviceId == base.local.deviceId }
            .mapNotNull { it.deviceSequence }
            .maxOrNull() ?: 0L
        return maxOf(base.local.deviceSequence, dbMax, pendingMax)
    }

    private data class RoomProjectionInput(
        val room: IrohRoomEntity,
        val storedRecords: List<IrohOperationEntity>,
        val genesisRecord: IrohOperationRecord,
        val genesis: IrohGenesis,
        val base: LocalWorkspaceSnapshot,
        val operations: List<IrohOperationRecord>,
    )

    private suspend fun loadProjectionInput(
        roomId: String,
        records: List<IrohOperationEntity>?,
        baseSnapshot: LocalWorkspaceSnapshot?,
    ): RoomProjectionInput {
        val storedRecords = records?.let {
            WorkspaceLoadBounds.requireBounded(it, WorkspaceLoadBounds.MaxIrohOperations, "iroh_operations")
        } ?: this.records.loadOperationsBounded(roomId)
        validateRecordSet(storedRecords)
        val room = checkNotNull(rooms.irohRoom(roomId)) { "Iroh room is missing" }
        val parsed = storedRecords.map(IrohOperationEntity::toIrohRecord)
        val genesisRecord = parsed.single { it.domain == IrohDomain.genesis }
        return RoomProjectionInput(
            room = room,
            storedRecords = storedRecords,
            genesisRecord = genesisRecord,
            genesis = genesisRecord.decodeOperation(),
            base = baseSnapshot ?: WorkspaceCodec.decode(room.roomStateJson),
            operations = parsed.filter { it.domain != IrohDomain.genesis && it.domain != IrohDomain.taskPlan }
                .sortedWith(IrohOperationRecord.canonicalComparator),
        )
    }

    private fun timerOperations(operations: List<IrohOperationRecord>) = operations
        .filter { it.domain == IrohDomain.timer }
        .map { record -> DeviceOperation(record.deviceId, record.decodeOperation<TimerCommand>()) }

    private fun projectOperations(
        input: RoomProjectionInput,
        selectedTaskId: String?,
        timerOperations: List<DeviceOperation<TimerCommand>>,
    ): CoreProjectionResult = coreProjection.apply(
        base = CoreProjectionBase(
            canonicalTimer = input.genesis.canonicalTimer,
            history = input.genesis.history,
            tasks = input.genesis.tasks,
            durationsMs = input.genesis.durationsMs,
            autoStartBreaks = input.genesis.autoStartBreaks,
            selectedTaskId = selectedTaskId?.takeIf { id -> input.genesis.tasks.any { it.id == id } },
        ),
        pending = pendingOperations(input.operations, timerOperations),
        now = Instant.ofEpochMilli(currentTimeMillis()),
    ).withTimerProvenance(
        starterByTimerId = timerStarters(input, timerOperations),
        deviceByCommandId = timerOperations.associate { it.value.id to it.deviceId },
    )

    private fun pendingOperations(
        operations: List<IrohOperationRecord>,
        timerOperations: List<DeviceOperation<TimerCommand>>,
    ) = CoreProjectionPending(
        commands = timerOperations,
        taskOperations = operationsFor<TaskOperation>(operations, IrohDomain.task),
        durationOperations = operationsFor<DurationOperation>(operations, IrohDomain.duration),
        autoStartOperations = operations.filter { it.domain == IrohDomain.autoStart }.map { record ->
            DeviceOperation(record.deviceId, record.decodeAutoStart())
        },
        selectedTaskOperations = operationsFor<SelectedTaskOperation>(operations, IrohDomain.selectedTask),
    )

    private inline fun <reified T> operationsFor(
        operations: List<IrohOperationRecord>,
        domain: IrohDomain,
    ): List<DeviceOperation<T>> = operations.filter { it.domain == domain }.map { record ->
        DeviceOperation(record.deviceId, record.decodeOperation<T>())
    }

    private fun timerStarters(
        input: RoomProjectionInput,
        timerOperations: List<DeviceOperation<TimerCommand>>,
    ) = buildMap {
        input.genesis.history.forEach { item -> put(item.timerId, input.genesisRecord.deviceId) }
        input.genesis.canonicalTimer?.let { timer ->
            put(timer.id, timer.startedByDeviceId ?: input.genesisRecord.deviceId)
        }
        timerOperations.filter { it.value.type == me.egigoka.pomodorough.data.CommandType.Start }
            .forEach { operation -> put(operation.value.timerId, operation.deviceId) }
    }

    private fun retainedCommands(
        base: LocalWorkspaceSnapshot,
        operations: List<IrohOperationRecord>,
        projection: CoreProjectionResult,
    ): List<me.egigoka.pomodorough.data.local.PendingCommandEntity> {
        val timerRecordIds = operations.asSequence()
            .filter { it.domain == IrohDomain.timer }.map { it.id }.toSet()
        val completedCommandIds = projection.history.asSequence()
            .filter {
                it.status == me.egigoka.pomodorough.data.TimerStatus.Completed &&
                    it.phase == me.egigoka.pomodorough.data.TimerPhase.Focus
            }
            .mapNotNull { it.commandId }.toSet()
        return base.commands.filter { command ->
            val dependency = command.generatedByFinishCommandId
            dependency == null || dependency !in timerRecordIds || dependency in completedCommandIds
        }
    }

    private fun projectedLocalState(
        base: LocalWorkspaceSnapshot,
        projection: CoreProjectionResult,
        maximumClock: Pair<Long, Long>,
        maximumDeviceSequence: Long,
        knownTasks: List<FocusTask>,
    ): LocalStateEntity {
        val settings = IrohJson.strict.decodeFromString<TimerSettings>(base.local.settingsJson)
            .withDurations(projection.durationsMs).copy(autoStartBreaks = projection.autoStartBreaks)
        return base.local.copy(
            deviceSequence = maximumDeviceSequence,
            hlcWallMs = maximumClock.first,
            hlcCounter = maximumClock.second,
            revision = 0,
            canonicalTimerJson = projection.canonicalTimer?.let(IrohJson.strict::encodeToString),
            historyJson = IrohJson.strict.encodeToString(canonicalRoomHistory(projection.history)),
            settingsJson = IrohJson.strict.encodeToString(settings),
            tasksJson = IrohJson.strict.encodeToString(projection.tasks),
            knownTasksJson = IrohJson.strict.encodeToString(knownTasks),
            selectedTaskId = projection.selectedTaskId,
            canonicalAutoStartBreaks = projection.autoStartBreaks,
            serverClockOffsetMs = null,
            serverClockUncertaintyMs = null,
            serverClockSamplePhysicalMs = null,
            serverClockSampleElapsedRealtimeMs = null,
            serverClockBootId = null,
            // R52-A02: room workspaces own canonical settings metadata.
            // Centralized safe-base inputs stay on the centralized route.
            safeBaseDurationsJson = null,
            safeBaseSelectedTaskId = null,
            safeCanonicalHeadWallMs = null,
            safeCanonicalHeadCounter = null,
        )
    }

    private fun maximumClock(input: RoomProjectionInput): Pair<Long, Long> =
        (input.operations.map { it.hlcWallMs to it.hlcCounter } + listOf(
            input.genesis.hlcWallMs to input.genesis.hlcCounter,
            input.base.local.hlcWallMs to input.base.local.hlcCounter,
        )).maxWith(compareBy<Pair<Long, Long>>({ it.first }, { it.second }))

    private fun maximumDeviceSequence(input: RoomProjectionInput): Long = maxOf(
        input.base.local.deviceSequence,
        input.operations.filter { it.deviceId == input.base.local.deviceId }
            .mapNotNull { it.deviceSequence }.maxOrNull() ?: 0L,
    )

    private fun knownTasks(input: RoomProjectionInput): List<FocusTask> {
        val tasks = input.genesis.tasks.associateByTo(linkedMapOf(), FocusTask::id)
        input.operations.filter { it.domain == IrohDomain.task }.forEach { record ->
            val operation = record.decodeOperation<TaskOperation>()
            if (operation.type == me.egigoka.pomodorough.data.TaskOperationType.Upsert) {
                tasks[operation.taskId] = FocusTask(operation.taskId, checkNotNull(operation.title))
            }
        }
        return tasks.values.toList()
    }

    fun genesis(snapshot: LocalWorkspaceSnapshot): IrohGenesis {
        val local = snapshot.local
        val projection = projectSnapshot(snapshot)
        return IrohGenesis(
            canonicalTimer = projection.canonicalTimer,
            history = canonicalRoomHistory(projection.history),
            tasks = projection.tasks,
            durationsMs = projection.durationsMs,
            autoStartBreaks = projection.autoStartBreaks,
            selectedTaskId = projection.selectedTaskId,
            hlcWallMs = local.hlcWallMs,
            hlcCounter = local.hlcCounter,
        )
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

    fun makeGenesisState(
        source: LocalWorkspaceSnapshot,
        genesis: IrohGenesis,
    ): LocalWorkspaceSnapshot {
        val base = clearedRoomDeviceState(source)
        val settings = IrohJson.strict.decodeFromString<TimerSettings>(source.local.settingsJson)
            .withDurations(genesis.durationsMs)
            .copy(autoStartBreaks = genesis.autoStartBreaks)
        return base.copy(
            local = base.local.copy(
                canonicalTimerJson = genesis.canonicalTimer?.let(IrohJson.strict::encodeToString),
                historyJson = IrohJson.strict.encodeToString(canonicalRoomHistory(genesis.history)),
                tasksJson = IrohJson.strict.encodeToString(genesis.tasks),
                knownTasksJson = IrohJson.strict.encodeToString(genesis.tasks),
                settingsJson = IrohJson.strict.encodeToString(settings),
                canonicalAutoStartBreaks = genesis.autoStartBreaks,
                selectedTaskId = genesis.selectedTaskId,
                hlcWallMs = genesis.hlcWallMs,
                hlcCounter = genesis.hlcCounter,
            ),
        )
    }

    private fun canonicalRoomHistory(history: List<me.egigoka.pomodorough.data.HistoryItem>) =
        history.distinctBy { it.timerId }
            .map { item -> item.copy(pending = false) }
            .sortedWith(
                compareByDescending<me.egigoka.pomodorough.data.HistoryItem> {
                    (it.endedAt ?: it.completedAt)?.let(Instant::parse) ?: Instant.EPOCH
                }
                    .thenBy { it.timerId },
            )

    fun eligibleRoomCommands(
        snapshot: LocalWorkspaceSnapshot,
    ): List<me.egigoka.pomodorough.data.local.PendingCommandEntity> {
        val commands = snapshot.commands
        val stored = commands.associateBy { it.id }
        val history = IrohJson.strict.decodeFromString<List<me.egigoka.pomodorough.data.HistoryItem>>(
            snapshot.local.historyJson,
        )
        val acceptedDependencies = history.asSequence()
            .filter {
                it.status == me.egigoka.pomodorough.data.TimerStatus.Completed &&
                    it.phase == me.egigoka.pomodorough.data.TimerPhase.Focus
            }
            .mapNotNull { it.commandId }
            .toSet()
        return commands.filter { command ->
            val dependency = command.generatedByFinishCommandId ?: return@filter true
            dependency !in stored && dependency in acceptedDependencies
        }
    }

    private fun validateRecordSet(records: List<IrohOperationEntity>) {
        require(records.count { it.domain == IrohDomain.genesis.name && it.operationId == "genesis" } == 1) {
            "Iroh room genesis is missing or conflicting"
        }
        require(records.map { it.domain to it.operationId }.toSet().size == records.size)
        records.map(IrohOperationEntity::toIrohRecord).forEach(IrohOperationRecord::validate)
        val sequences = records.filter { it.domain == IrohDomain.timer.name }.mapNotNull { operation ->
            operation.deviceSequence?.let { Triple(operation.originDeviceId, it, operation.operationId) }
        }
        require(sequences.map { it.first to it.second }.toSet().size == sequences.size) {
            "Iroh device sequence is reused"
        }
    }
}
