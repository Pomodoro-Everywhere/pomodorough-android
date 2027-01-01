package me.egigoka.pomodorough.data

import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import me.egigoka.pomodorough.data.local.LocalStateEntity

@Serializable
internal data class EventLogReduceProjection(
    val canonicalTimer: CanonicalTimer? = null,
    val history: List<HistoryItem> = emptyList(),
    val tasks: List<FocusTask> = emptyList(),
    val taskCompletions: List<TaskCompletion> = emptyList(),
    val taskPlans: List<TaskPlanRecord> = emptyList(),
    val durationsMs: Map<String, Long> = emptyMap(),
    val autoStartBreaks: Boolean = false,
    val selectedTaskId: String? = null,
)

internal data class EventLogSyncAttempt(
    val identity: SyncAttemptIdentity,
    val request: SyncV2Request,
    val sentPhysicalMs: Long = 0L,
    val sentElapsedRealtimeMs: Long = 0L,
    val selectedPhaseGeneration: Long = 0L,
    val heldSegments: HeldSegments = HeldSegments(),
)

internal data class EventLogSyncOutcome(
    val hasMore: Boolean,
    val pendingCount: Int,
    val activated: Boolean,
    val logEpoch: Long,
    val lastSeq: Long,
    val rejected: List<SyncV2Ack>,
    val projection: EventLogReduceProjection,
    val restampedCount: Int = 0,
    val retrySuggested: Boolean = false,
    val divergence: EventLogFingerprintMismatch? = null,
    val healTriggered: Boolean = false,
) {
    val more: Boolean get() = hasMore || pendingCount > 0 || retrySuggested || healTriggered
}

internal object EventLogRuntime {
    private val wireJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun parseState(local: LocalStateEntity): PersistedEventLogState? =
        local.eventLogStateJson?.let { wireJson.decodeFromString<PersistedEventLogState>(it) }

    fun encodeState(state: PersistedEventLogState): String = wireJson.encodeToString(state)

    fun beginAdoption(
        local: LocalStateEntity,
        queuesEmpty: Boolean,
        hasPendingBoardEdits: Boolean,
    ): LocalStateEntity {
        val existing = parseState(local)
        if (existing?.active == true) return local
        if (!queuesEmpty || hasPendingBoardEdits) {
            throw SyncProtocolException("Drain pending changes before cutover.")
        }
        val initial = PersistedEventLogState(
            ownerId = local.ownerUserId,
            active = false,
            cutoverRevision = local.revision,
            deviceId = local.deviceId,
        )
        return local.copy(eventLogStateJson = encodeState(initial))
    }

    fun buildSyncRequest(
        persisted: PersistedEventLogState,
        coreCall: CoreJsonCaller,
        includeFingerprint: Boolean = persisted.active && persisted.pendingEventCount == 0,
    ): SyncV2Request {
        val source = persistedForSyncRequest(persisted)
        val engine = EventLogSyncEngine.fromPersisted(source, coreCall, wireJson)
        val cutover = if (persisted.active) null else {
            persisted.cutoverRevision ?: throw SyncProtocolException("Missing cutover revision.")
        }
        return engine.buildSyncRequest(
            cutoverRevision = cutover,
            includeFingerprint = includeFingerprint,
        )
    }

    fun persistedForSyncRequest(persisted: PersistedEventLogState): PersistedEventLogState {
        val staging = persisted.healingStaging ?: return persisted
        return persisted.copy(
            lastSeq = staging.lastSeq,
            snapshot = staging.snapshot,
            syncedEvents = staging.syncedEvents,
        )
    }

    fun validatePage(response: SyncV2Response, request: SyncV2Request) {
        if (response.logEpoch < 1L || response.baseSeq < 0L ||
            response.headSeq < response.baseSeq || response.serverTimeMs < 1L ||
            response.reset != (response.logEpoch != request.expectedLogEpoch)
        ) {
            throw SyncProtocolException("Invalid event log page envelope.")
        }
        if (response.reset && response.originHead < 0L) {
            throw SyncProtocolException("Invalid event log originHead.")
        }
        val hasSnap = response.snapshot != null
        if (response.reset && response.baseSeq > 0L && !hasSnap) {
            throw SyncProtocolException("Missing reset snapshot.")
        }
        if (!response.reset && (response.baseSeq < request.afterSeq ||
                (response.baseSeq > request.afterSeq && !hasSnap))
        ) {
            throw SyncProtocolException("Invalid event log page cursor.")
        }
        validateEventsAndAcks(response, request, hasSnap)
    }

    fun applySyncResponse(
        persisted: PersistedEventLogState,
        response: SyncV2Response,
        request: SyncV2Request,
        coreCall: CoreJsonCaller,
    ): Pair<PersistedEventLogState, EventLogSyncOutcome> {
        validatePage(response, request)
        if (persisted.healingStaging != null) {
            return applyHealingSyncResponse(persisted, response, coreCall)
        }
        return applyNormalSyncResponse(persisted, response, coreCall)
    }

    private fun applyNormalSyncResponse(
        persisted: PersistedEventLogState,
        response: SyncV2Response,
        coreCall: CoreJsonCaller,
    ): Pair<PersistedEventLogState, EventLogSyncOutcome> {
        val engine = EventLogSyncEngine.fromPersisted(persisted, coreCall, wireJson)
        val apply = engine.applySyncResponse(response)
        val projection = decodeProjection(engine.reduce(response.serverTimeMs))
        val divergence = apply.fingerprintMismatch
        val healTriggered = divergence != null && !persisted.divergenceHealing
        var nextStaging: HealingStagingState? = null
        if (healTriggered) {
            // Keep live confirmed snapshot/events intact while replacement catch-up stages.
            engine.startDivergenceHealing()
            nextStaging = HealingStagingState()
        } else if (divergence == null && !apply.hasMore && response.fingerprint != null) {
            engine.clearDivergenceHealing()
        }
        val nowActive = persisted.active || !apply.hasMore
        val nextPersisted = engine.toPersisted(
            ownerId = persisted.ownerId,
            active = nowActive,
            cutoverRevision = persisted.cutoverRevision,
            healingStaging = nextStaging,
        )
        return nextPersisted to buildOutcome(persisted, engine, apply, nowActive, projection, healTriggered)
    }

    private fun applyHealingSyncResponse(
        persisted: PersistedEventLogState,
        response: SyncV2Response,
        coreCall: CoreJsonCaller,
    ): Pair<PersistedEventLogState, EventLogSyncOutcome> {
        val stagingEngine = EventLogSyncEngine.fromPersisted(persistedForSyncRequest(persisted), coreCall, wireJson)
        val apply = stagingEngine.applySyncResponse(response)
        val nowActive = persisted.active || !apply.hasMore
        if (!apply.hasMore) {
            val projection = decodeProjection(stagingEngine.reduce(response.serverTimeMs))
            if (apply.fingerprintMismatch == null && response.fingerprint != null) {
                stagingEngine.clearDivergenceHealing()
            } else {
                stagingEngine.startDivergenceHealing()
            }
            val nextPersisted = stagingEngine.toPersisted(
                ownerId = persisted.ownerId,
                active = nowActive,
                cutoverRevision = persisted.cutoverRevision,
                healingStaging = null,
            )
            return nextPersisted to buildOutcome(persisted, stagingEngine, apply, nowActive, projection, false)
        }
        val stagingPersisted = stagingEngine.toPersisted(persisted.ownerId, nowActive, persisted.cutoverRevision)
        val nextStaging = HealingStagingState(
            lastSeq = stagingPersisted.lastSeq,
            snapshot = stagingPersisted.snapshot,
            syncedEvents = stagingPersisted.syncedEvents,
        )
        val mergedSynced = LinkedHashMap(persisted.syncedEvents)
        for (id in persisted.pendingEvents.keys) {
            stagingPersisted.syncedEvents[id]?.let { mergedSynced[id] = it }
        }
        val preserved = stagingPersisted.copy(
            lastSeq = persisted.lastSeq,
            snapshot = persisted.snapshot,
            syncedEvents = mergedSynced,
            divergenceHealing = true,
            healingStaging = nextStaging,
        )
        val liveEngine = EventLogSyncEngine.fromPersisted(preserved, coreCall, wireJson)
        val projection = decodeProjection(liveEngine.reduce(response.serverTimeMs))
        return preserved to buildOutcome(persisted, liveEngine, apply, nowActive, projection, true)
    }

    private fun buildOutcome(
        persisted: PersistedEventLogState,
        engine: EventLogSyncEngine,
        apply: SyncV2ApplyOutcome,
        nowActive: Boolean,
        projection: EventLogReduceProjection,
        healTriggered: Boolean,
    ): EventLogSyncOutcome = EventLogSyncOutcome(
        hasMore = apply.hasMore,
        pendingCount = engine.pendingEventCount(),
        activated = !persisted.active && nowActive,
        logEpoch = engine.logEpoch,
        lastSeq = engine.lastSeq,
        rejected = apply.rejected,
        projection = projection,
        restampedCount = apply.restampedCount,
        retrySuggested = apply.retrySuggested,
        divergence = apply.fingerprintMismatch,
        healTriggered = healTriggered,
    )

    fun restoreRejectedEdit(
        persisted: PersistedEventLogState,
        eventId: String,
        wallNowMs: Long,
        coreCall: CoreJsonCaller,
    ): Pair<PersistedEventLogState, EventLogReduceProjection> {
        val engine = EventLogSyncEngine.fromPersisted(persisted, coreCall, wireJson)
        val restored = engine.restoreRejectedEdit(eventId, wallNowMs)
        val projection = decodeProjection(engine.reduce(restored.atMs))
        return engine.toPersisted(
            persisted.ownerId, persisted.active, persisted.cutoverRevision, persisted.healingStaging,
        ) to projection
    }

    fun dismissRejectedEdit(
        persisted: PersistedEventLogState,
        eventId: String,
        coreCall: CoreJsonCaller,
    ): PersistedEventLogState {
        val engine = EventLogSyncEngine.fromPersisted(persisted, coreCall, wireJson)
        engine.dismissRejectedEdit(eventId)
        return engine.toPersisted(
            persisted.ownerId, persisted.active, persisted.cutoverRevision, persisted.healingStaging,
        )
    }

    fun rotateDeviceId(
        persisted: PersistedEventLogState,
        newDeviceId: String,
        coreCall: CoreJsonCaller,
    ): Pair<PersistedEventLogState, Int> {
        val engine = EventLogSyncEngine.fromPersisted(persisted, coreCall, wireJson)
        val rewritten = engine.rotateDeviceId(newDeviceId)
        return engine.toPersisted(
            persisted.ownerId, persisted.active, persisted.cutoverRevision, persisted.healingStaging,
        ) to rewritten
    }

    fun recordActions(
        persisted: PersistedEventLogState,
        actions: List<Pair<String?, JsonObject>>,
        wallNowMs: Long,
        coreCall: CoreJsonCaller,
    ): Pair<PersistedEventLogState, EventLogReduceProjection> {
        if (!persisted.active) {
            throw SyncProtocolException("Event log cutover incomplete.")
        }
        val engine = EventLogSyncEngine.fromPersisted(persisted, coreCall, wireJson)
        val recorded = actions.map { (eventId, action) ->
            engine.recordLocalAction(action, wallNowMs, eventId ?: UUID.randomUUID().toString())
        }
        // Core can date a late break back to the end of its focus.
        val nowMs = maxOf(wallNowMs, recorded.lastOrNull()?.atMs ?: 1L, 1L)
        val rawProjection = engine.reduce(nowMs)
        val outcomes = rawProjection["outcomes"]?.jsonObject ?: JsonObject(emptyMap())
        for (ev in recorded) {
            val outcome = outcomes[ev.id]?.jsonObject
            if (outcome?.get("status")?.jsonPrimitive?.content != "applied") {
                val reason = outcome?.get("reason")?.jsonPrimitive?.content ?: "Event was not applied."
                throw SyncProtocolException(reason)
            }
        }
        val projection = decodeProjection(rawProjection)
        val nextPersisted = engine.toPersisted(
            persisted.ownerId,
            active = true,
            cutoverRevision = null,
            healingStaging = persisted.healingStaging,
        )
        return nextPersisted to projection
    }

    fun applyProjectionToLocal(
        local: LocalStateEntity,
        persisted: PersistedEventLogState,
        projection: EventLogReduceProjection,
        currentSettings: TimerSettings,
        json: Json,
    ): Pair<LocalStateEntity, TimerSettings> {
        val durations = normalizeDurations(projection.durationsMs, currentSettings.effectiveDurationsMs())
        val nextSettings = currentSettings.withDurations(durations).copy(
            autoStartBreaks = projection.autoStartBreaks,
        )
        val nextHlcWallMs = if (persisted.restampAttempts.isNotEmpty()) {
            persisted.maxAtMs
        } else {
            maxOf(local.hlcWallMs, persisted.maxAtMs)
        }
        val nextLocal = local.copy(
            revision = 0L,
            canonicalTimerJson = projection.canonicalTimer?.let { json.encodeToString(it) },
            historyJson = json.encodeToString(projection.history),
            tasksJson = json.encodeToString(projection.tasks),
            knownTasksJson = json.encodeToString(projection.tasks),
            selectedTaskId = projection.selectedTaskId,
            canonicalAutoStartBreaks = projection.autoStartBreaks,
            settingsJson = json.encodeToString(nextSettings),
            safeBaseDurationsJson = json.encodeToString(durations),
            safeBaseSelectedTaskId = projection.selectedTaskId,
            hlcWallMs = nextHlcWallMs,
            hlcCounter = if (nextHlcWallMs > local.hlcWallMs) 0L else local.hlcCounter,
            eventLogStateJson = encodeState(persisted),
        )
        return nextLocal to nextSettings
    }

    fun commandActions(
        commands: List<TimerCommand>,
        dependencies: Map<String, String>,
    ): List<Pair<String?, JsonObject>> {
        val finishTimerByCmd = commands.filter { it.type == CommandType.Finish }
            .associate { it.id to it.timerId }
        return commands.map { cmd ->
            val afterTimerId = dependencies[cmd.id]?.let { finishTimerByCmd[it] }
            cmd.id to commandToAction(cmd, afterTimerId)
        }
    }

    fun taskOperationAction(op: TaskOperation, coreCall: CoreJsonCaller): Pair<String?, JsonObject> {
        val action = when (op.type) {
            "upsert" -> buildJsonObject {
                put("type", "task.upsert")
                put("taskId", op.taskId)
                put("title", op.title ?: throw SyncProtocolException("Missing task title."))
            }
            "delete" -> buildJsonObject {
                put("type", "task.delete")
                put("taskId", op.taskId)
            }
            "rename" -> {
                val title = op.title ?: throw SyncProtocolException("Missing rename title.")
                val identity = wireJson.parseToJsonElement(
                    coreCall("task.identity.v1", buildJsonObject { put("title", title) }.toString()),
                ).jsonObject
                val newTaskId = identity["id"]?.jsonPrimitive?.content
                    ?: throw SyncProtocolException("Missing renamed task id.")
                buildJsonObject {
                    put("type", "task.rename")
                    put("taskId", op.taskId)
                    put("newTaskId", newTaskId)
                    put("title", title)
                }
            }
            else -> throw SyncProtocolException("Unsupported task operation type: ${op.type}")
        }
        return op.id to action
    }

    fun durationAction(op: DurationOperation): Pair<String?, JsonObject> = op.id to buildJsonObject {
        put("type", "pref.duration")
        put("phase", op.phase)
        put("durationMs", op.durationMs)
    }

    fun autoStartAction(op: AutoStartOperation): Pair<String?, JsonObject> = op.id to buildJsonObject {
        put("type", "pref.autoStart")
        put("enabled", op.enabled)
    }

    fun selectedTaskAction(op: SelectedTaskOperation): Pair<String?, JsonObject> = op.id to buildJsonObject {
        put("type", "pref.selectedTask")
        put("taskId", op.taskId?.let(::JsonPrimitive) ?: JsonNull)
    }

    fun taskCompletionAction(taskId: String, done: Boolean): Pair<String?, JsonObject> = null to buildJsonObject {
        put("type", "task.complete")
        put("taskId", taskId)
        put("done", done)
    }

    fun taskPlanActions(edits: List<TaskPlanRecord>): List<Pair<String?, JsonObject>> = edits.map { edit ->
        edit.editId to buildJsonObject {
            put("type", "task.plan")
            put("taskId", edit.taskId)
            put("day", edit.day?.let(::JsonPrimitive) ?: JsonNull)
            put("rank", edit.rank)
            put("estimate", edit.estimate?.let(::JsonPrimitive) ?: JsonNull)
        }
    }

    private fun commandToAction(cmd: TimerCommand, afterTimerId: String?): JsonObject = when (cmd.type) {
        CommandType.Start -> buildJsonObject {
            put("type", "timer.start")
            put("timerId", cmd.timerId)
            put("phase", cmd.phase)
            put("plannedDurationMs", cmd.plannedDurationMs)
            cmd.taskId?.let { put("taskId", it) }
            if (cmd.openEnded == true) put("openEnded", true)
            afterTimerId?.let { put("afterTimerId", it) }
        }
        CommandType.Pause, CommandType.Resume, CommandType.Cancel -> buildJsonObject {
            put("type", "timer.${cmd.type}")
            put("timerId", cmd.timerId)
            put("observedElapsedMs", cmd.observedElapsedMs)
        }
        CommandType.Finish, CommandType.Clear -> buildJsonObject {
            put("type", "timer.${cmd.type}")
            put("timerId", cmd.timerId)
        }
        CommandType.Retarget -> buildJsonObject {
            put("type", "timer.retarget")
            put("timerId", cmd.timerId)
            put("taskId", cmd.taskId?.let(::JsonPrimitive) ?: JsonNull)
        }
        else -> throw SyncProtocolException("Unsupported timer command type: ${cmd.type}")
    }

    private fun validateEventsAndAcks(
        response: SyncV2Response,
        request: SyncV2Request,
        hasSnap: Boolean,
    ) {
        var cursor = response.baseSeq
        for (ev in response.events) {
            val seq = ev.seq ?: throw SyncProtocolException("Missing event seq.")
            if (seq < 1L || seq > response.headSeq ||
                (seq <= cursor && !(hasSnap && seq <= response.baseSeq))
            ) {
                throw SyncProtocolException("Out-of-order event seq $seq.")
            }
            if (seq > cursor) cursor = seq
        }
        val madeProgress = cursor > response.baseSeq ||
            (hasSnap && (response.reset || response.baseSeq > request.afterSeq))
        if (response.hasMore != (cursor < response.headSeq) ||
            (response.hasMore && !madeProgress)
        ) {
            throw SyncProtocolException("Inconsistent hasMore flag.")
        }
        val expectedIds = request.push.mapTo(mutableSetOf()) { it.id }
        val validStatuses = setOf("accepted", "duplicate", "rejected", "unverified_compacted")
        for (ack in response.acks) {
            if (ack.status !in validStatuses || !expectedIds.remove(ack.id)) {
                throw SyncProtocolException("Unexpected event log ack ${ack.id}.")
            }
        }
        if (expectedIds.isNotEmpty()) {
            throw SyncProtocolException("Missing event log acks: $expectedIds")
        }
    }

    private fun decodeProjection(raw: JsonObject): EventLogReduceProjection {
        val decoded = wireJson.decodeFromJsonElement(EventLogReduceProjection.serializer(), raw)
        return decoded.copy(taskPlans = decoded.taskPlans.map(::normalizePlanEditId))
    }

    fun reduceProjection(
        persisted: PersistedEventLogState,
        coreCall: (String, String) -> String,
        nowMs: Long,
    ): EventLogReduceProjection {
        val engine = EventLogSyncEngine.fromPersisted(persisted, coreCall)
        val raw = engine.reduce(maxOf(nowMs, persisted.maxAtMs, 1L))
        return decodeProjection(raw)
    }

    /** Whether the last of [actions] started an automatic break that ran out before the app was opened. */
    fun startedAnEndedBreak(
        actions: List<Pair<String?, JsonObject>>,
        projection: EventLogReduceProjection,
    ): Boolean {
        val action = actions.last().second
        val timer = projection.canonicalTimer
        return "afterTimerId" in action && timer?.status == TimerStatus.Completed &&
            action["timerId"]?.jsonPrimitive?.content == timer.id
    }

    /**
     * Shows the session this device owns as running until it finishes it. The log completes a
     * session that ran out, but the owner still has to record its end, start its break and
     * announce it. Without the ownership nothing on this device would ever end it.
     */
    fun withOwnedSessionOpen(
        persisted: PersistedEventLogState,
        projection: EventLogReduceProjection,
        ownedTimerId: String?,
        coreCall: CoreJsonCaller,
    ): EventLogReduceProjection {
        val timer = projection.canonicalTimer ?: return projection
        val intent = timer.lastIntent ?: return projection
        if (timer.status != TimerStatus.Completed || timer.id != ownedTimerId ||
            intent.type !in setOf(CommandType.Start, CommandType.Resume)
        ) return projection
        val setGoingMs = Instant.parse(intent.occurredAt).toEpochMilli()
        val engine = EventLogSyncEngine.fromPersisted(persisted, coreCall, wireJson)
        return decodeProjection(engine.reduce(setGoingMs))
    }

    fun normalizePlanEditId(record: TaskPlanRecord): TaskPlanRecord {
        if (isCanonicalUuidV4(record.editId)) return record
        val digest = MessageDigest.getInstance("SHA-256").digest(record.editId.toByteArray(Charsets.UTF_8))
        val bytes = digest.copyOf(16)
        bytes[6] = ((bytes[6].toInt() and 0x0F) or 0x40).toByte()
        bytes[8] = ((bytes[8].toInt() and 0x3F) or 0x80).toByte()
        var msb = 0L
        var lsb = 0L
        for (i in 0 until 8) msb = (msb shl 8) or (bytes[i].toLong() and 0xFFL)
        for (i in 8 until 16) lsb = (lsb shl 8) or (bytes[i].toLong() and 0xFFL)
        return record.copy(editId = UUID(msb, lsb).toString())
    }

    private fun isCanonicalUuidV4(value: String): Boolean = UUID_V4_REGEX.matches(value)

    private val UUID_V4_REGEX = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")

    private fun normalizeDurations(raw: Map<String, Long>, fallback: DurationsMs): DurationsMs =
        DurationsMs(
            focus = raw[TimerPhase.Focus]?.takeIf { it > 0L } ?: fallback.focus,
            shortBreak = raw[TimerPhase.ShortBreak]?.takeIf { it > 0L } ?: fallback.shortBreak,
            longBreak = raw[TimerPhase.LongBreak]?.takeIf { it > 0L } ?: fallback.longBreak,
        )
}
