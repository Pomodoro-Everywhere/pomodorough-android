package me.egigoka.pomodorough.data

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.descriptors.element
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

object TimerPhase {
    const val Focus = "focus"
    const val ShortBreak = "short_break"
    const val LongBreak = "long_break"

    val all = listOf(Focus, ShortBreak, LongBreak)
}

object TimerStatus {
    const val Running = "running"
    const val Paused = "paused"
    const val Completed = "completed"
    const val Cancelled = "cancelled"
    const val Superseded = "superseded"
}

object CommandType {
    const val Start = "start"
    const val Pause = "pause"
    const val Resume = "resume"
    const val Finish = "finish"
    const val Cancel = "cancel"
    const val Clear = "clear"
    const val Retarget = "retarget"
}

@Serializable
data class NativeChallenge(
    val challenge: String,
    val nonce: String,
    val expiresAt: String,
)

@Serializable
data class NativeExchangeRequest(
    val idToken: String,
    val challenge: String,
    val deviceId: String,
    val platform: String,
)

@Serializable
data class RefreshRequest(val refreshToken: String)

@Serializable
data class DeleteAccountRequest(val confirmation: String)

@Serializable
data class TokenPair(
    val accessToken: String,
    val accessTokenExpiresAt: String,
    val refreshToken: String,
    val refreshTokenExpiresAt: String,
)

@Serializable
data class User(
    val id: String,
    val email: String,
    val name: String,
    val avatarUrl: String,
)

@Serializable
data class MeResponse(
    val user: User,
    val csrfToken: String,
)

@Serializable
data class TimerIntent(
    val type: String,
    val commandId: String,
    val occurredAt: String,
    val deviceId: String? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class CanonicalTimer(
    val id: String,
    val phase: String,
    val status: String,
    val plannedDurationMs: Long,
    val elapsedAtAnchorMs: Long,
    val anchorAt: String,
    val taskId: String? = null,
    val startedByDeviceId: String? = null,
    val lastIntent: TimerIntent? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val startedAt: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val openEnded: Boolean? = null,
) {
    val isOpenEndedFocus: Boolean
        get() = openEnded == true && phase == TimerPhase.Focus

    val elapsedLimitMs: Long
        get() = if (isOpenEndedFocus) DurationLimits.OpenEndedMaxMs else plannedDurationMs
}

@Serializable(with = TimerCommandSerializer::class)
data class TimerCommand(
    val id: String,
    val deviceSequence: Long,
    val timerId: String,
    val type: String,
    val phase: String,
    val plannedDurationMs: Long,
    val occurredAt: String,
    val hlcWallMs: Long,
    val hlcCounter: Long,
    val observedElapsedMs: Long,
    val taskId: String? = null,
    @Transient val physicalOccurredAt: String? = null,
    val openEnded: Boolean? = null,
)

object TimerCommandSerializer : KSerializer<TimerCommand> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("TimerCommand") {
        element<String>("id")
        element<Long>("deviceSequence")
        element<String>("timerId")
        element<String>("type")
        element<String>("phase")
        element<Long>("plannedDurationMs")
        element<String>("occurredAt")
        element<Long>("hlcWallMs")
        element<Long>("hlcCounter")
        element<Long>("observedElapsedMs")
        element<String?>("taskId")
        element<Boolean?>("openEnded", isOptional = true)
    }

    override fun serialize(encoder: Encoder, value: TimerCommand) {
        require(encoder is JsonEncoder)
        // Retarget requires explicit taskId (string or null); other types omit null.
        val includeTaskId = value.type == CommandType.Retarget || value.taskId != null
        val fields = linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
            "id" to JsonPrimitive(value.id),
            "deviceSequence" to JsonPrimitive(value.deviceSequence),
            "timerId" to JsonPrimitive(value.timerId),
            "type" to JsonPrimitive(value.type),
            "phase" to JsonPrimitive(value.phase),
            "plannedDurationMs" to JsonPrimitive(value.plannedDurationMs),
            "occurredAt" to JsonPrimitive(value.occurredAt),
            "hlcWallMs" to JsonPrimitive(value.hlcWallMs),
            "hlcCounter" to JsonPrimitive(value.hlcCounter),
            "observedElapsedMs" to JsonPrimitive(value.observedElapsedMs),
        )
        if (includeTaskId) fields["taskId"] = value.taskId?.let(::JsonPrimitive) ?: JsonNull
        // OPEN_ENDED_FOCUS.md: written only as true, never false or null.
        if (value.openEnded == true) fields["openEnded"] = JsonPrimitive(true)
        encoder.encodeJsonElement(JsonObject(fields))
    }

    override fun deserialize(decoder: Decoder): TimerCommand {
        require(decoder is JsonDecoder)
        val value = decoder.decodeJsonElement().jsonObject
        val openEnded = decodeOpenEnded(value["openEnded"])
        return TimerCommand(
            id = requireString(value, "id"),
            deviceSequence = requireLong(value, "deviceSequence"),
            timerId = requireString(value, "timerId"),
            type = requireString(value, "type"),
            phase = requireString(value, "phase"),
            plannedDurationMs = requireLong(value, "plannedDurationMs"),
            occurredAt = requireString(value, "occurredAt"),
            hlcWallMs = requireLong(value, "hlcWallMs"),
            hlcCounter = requireLong(value, "hlcCounter"),
            observedElapsedMs = requireLong(value, "observedElapsedMs"),
            taskId = value["taskId"]?.takeUnless { it is JsonNull }?.let {
                require(it.jsonPrimitive.isString)
                it.jsonPrimitive.content
            },
            openEnded = openEnded,
        )
    }

    private fun requireString(obj: JsonObject, name: String): String =
        obj.getValue(name).jsonPrimitive.let { require(it.isString); it.content }

    private fun requireLong(obj: JsonObject, name: String): Long =
        obj.getValue(name).jsonPrimitive.let { require(!it.isString); it.long }

    private fun decodeOpenEnded(element: kotlinx.serialization.json.JsonElement?): Boolean? {
        if (element == null) return null
        val primitive = element as? JsonPrimitive ?: throw IllegalArgumentException("openEnded must be true")
        require(!primitive.isString && primitive.booleanOrNull == true) { "openEnded must be true when present" }
        return true
    }
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class HistoryItem(
    val id: String,
    val timerId: String,
    val commandId: String? = null,
    val phase: String,
    val status: String,
    val plannedDurationMs: Long,
    val completedAt: String? = null,
    val endedAt: String? = null,
    val pending: Boolean = false,
    val taskId: String? = null,
    // The time the session really ran, pauses excluded, in 0..elapsedLimitMs.
    // Core 0.55.0 records it on every row it writes. A row stored before then
    // has no value; it stays null and is never written back with a default.
    val elapsedMs: Long? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val startedAt: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val openEnded: Boolean? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val startEstimated: Boolean? = null,
) {
    val elapsedLimitMs: Long
        get() = if (openEnded == true && phase == TimerPhase.Focus) {
            DurationLimits.OpenEndedMaxMs
        } else {
            plannedDurationMs
        }

    fun forCoreHistory(): HistoryItem = copy(
        pending = false,
        startedAt = if (startEstimated == true) null else startedAt,
        startEstimated = null,
    )
}

@Serializable
data class Acknowledgement(
    val commandId: String,
    val outcome: String,
    val reason: String = "",
)

object DurationLimits {
    const val MinuteMs = 60_000L
    const val MinMs = 60_000L
    const val MaxMs = 10_800_000L
    const val OpenEndedMaxMs = 14_400_000L

    fun isValid(durationMs: Long): Boolean =
        durationMs in MinMs..MaxMs && durationMs % MinuteMs == 0L
}

@Serializable
data class DurationsMs(
    val focus: Long = 1_500_000L,
    @SerialName("short_break") val shortBreak: Long = 300_000L,
    @SerialName("long_break") val longBreak: Long = 900_000L,
) {
    fun forPhase(phase: String): Long = when (phase) {
        TimerPhase.ShortBreak -> shortBreak
        TimerPhase.LongBreak -> longBreak
        else -> focus
    }

    fun withDuration(phase: String, durationMs: Long): DurationsMs = when (phase) {
        TimerPhase.ShortBreak -> copy(shortBreak = durationMs)
        TimerPhase.LongBreak -> copy(longBreak = durationMs)
        else -> copy(focus = durationMs)
    }

    fun isValid(): Boolean = listOf(focus, shortBreak, longBreak).all {
        DurationLimits.isValid(it)
    }
}

@Serializable
data class DurationOperation(
    val id: String,
    val phase: String,
    val durationMs: Long,
    val occurredAt: String,
    val hlcWallMs: Long,
    val hlcCounter: Long,
)

@Serializable
data class DurationAcknowledgement(
    val operationId: String,
    val outcome: String,
    val reason: String = "",
)

@Serializable
data class AutoStartOperation(
    val id: String,
    val deviceId: String,
    val enabled: Boolean,
    val occurredAt: String,
    val hlcWallMs: Long,
    val hlcCounter: Long,
)

@Serializable
data class AutoStartAcknowledgement(
    val operationId: String,
    val outcome: String,
    val reason: String = "",
)

@Serializable(with = SelectedTaskOperationSerializer::class)
data class SelectedTaskOperation(
    val id: String,
    val taskId: String?,
    val occurredAt: String,
    val hlcWallMs: Long,
    val hlcCounter: Long,
)

object SelectedTaskOperationSerializer : KSerializer<SelectedTaskOperation> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("SelectedTaskOperation") {
        element<String>("id")
        element<String?>("taskId")
        element<String>("occurredAt")
        element<Long>("hlcWallMs")
        element<Long>("hlcCounter")
    }

    override fun serialize(encoder: Encoder, value: SelectedTaskOperation) {
        require(encoder is JsonEncoder)
        encoder.encodeJsonElement(JsonObject(linkedMapOf(
            "id" to JsonPrimitive(value.id),
            "taskId" to (value.taskId?.let(::JsonPrimitive) ?: JsonNull),
            "occurredAt" to JsonPrimitive(value.occurredAt),
            "hlcWallMs" to JsonPrimitive(value.hlcWallMs),
            "hlcCounter" to JsonPrimitive(value.hlcCounter),
        )))
    }

    override fun deserialize(decoder: Decoder): SelectedTaskOperation {
        require(decoder is JsonDecoder)
        val value = decoder.decodeJsonElement().jsonObject
        require(value.keys == setOf("id", "taskId", "occurredAt", "hlcWallMs", "hlcCounter"))
        fun string(name: String): String = value.getValue(name).jsonPrimitive.let { primitive ->
            require(primitive.isString)
            primitive.content
        }
        fun long(name: String): Long = value.getValue(name).jsonPrimitive.let { primitive ->
            require(!primitive.isString)
            primitive.long
        }
        return SelectedTaskOperation(
            id = string("id"),
            taskId = value.getValue("taskId").takeUnless { it is JsonNull }?.let {
                require(it.jsonPrimitive.isString)
                it.jsonPrimitive.content
            },
            occurredAt = string("occurredAt"),
            hlcWallMs = long("hlcWallMs"),
            hlcCounter = long("hlcCounter"),
        )
    }
}

@Serializable
data class SelectedTaskAcknowledgement(
    val operationId: String,
    val outcome: String,
    val reason: String = "",
)

object TaskOperationType {
    const val Upsert = "upsert"
    const val Delete = "delete"

    // Core 0.56.0: removes the old identity like delete, carries the title it
    // was renamed to, and moves finished history to that task.
    const val Rename = "rename"

    val all = setOf(Upsert, Delete, Rename)

    // A winning delete or rename leaves no task under its ID, so either one
    // clears a selection that still points there.
    fun removesTask(type: String): Boolean = type == Delete || type == Rename
}

@Serializable
data class FocusTask(
    val id: String,
    val title: String,
)

@Serializable
data class TaskOperation(
    val id: String,
    val taskId: String,
    val type: String,
    val title: String? = null,
    val occurredAt: String,
    val hlcWallMs: Long,
    val hlcCounter: Long,
)

@Serializable
data class TaskAcknowledgement(
    val operationId: String,
    val outcome: String,
    val reason: String = "",
)

data class TaskDailySummary(
    val task: FocusTask,
    val finishedPomodoros: Int,
    val timeSpentMs: Long,
)

@Serializable
data class SyncRequest(
    val deviceId: String,
    val lastRevision: Long,
    val commands: List<TimerCommand>,
    val durationOperations: List<DurationOperation>,
    val taskOperations: List<TaskOperation> = emptyList(),
    val autoStartOperations: List<AutoStartOperation> = emptyList(),
    val selectedTaskOperations: List<SelectedTaskOperation> = emptyList(),
)

@Serializable
enum class BootstrapStrategy {
    @SerialName("keep_remote")
    KeepRemote,

    @SerialName("replace_remote")
    ReplaceRemote,

    @SerialName("merge")
    Merge,
}

enum class ResolutionRecovery { KeepRemote, Repreview }

@Serializable
data class BootstrapResolutionRequest(
    val requestId: String,
    val deviceId: String,
    val expectedRevision: Long,
    val strategy: BootstrapStrategy,
    val commands: List<TimerCommand>,
    val taskOperations: List<TaskOperation>,
    val durationOperations: List<DurationOperation>,
    val autoStartOperations: List<AutoStartOperation>? = null,
    val selectedTaskOperations: List<SelectedTaskOperation>? = null,
)

data class WorkspacePreview(
    val taskCount: Int,
    val durations: DurationsMs,
    val autoStartBreaks: Boolean,
)

data class HistoryResolutionState(
    val localHistoryCount: Int,
    val remoteHistoryCount: Int,
    val pendingStrategy: BootstrapStrategy? = null,
    val requestId: String? = null,
    val submitting: Boolean = false,
    val corrupted: Boolean = false,
    val recovery: ResolutionRecovery? = null,
    val error: String? = null,
    val localPreview: WorkspacePreview? = null,
    val remotePreview: WorkspacePreview? = null,
)

data class AccountSwitchState(
    val localAccount: String,
    val incomingAccount: String,
    val submitting: Boolean = false,
    val error: String? = null,
)

@Serializable
data class SyncResponse(
    val acknowledgements: List<Acknowledgement>,
    val revision: Long,
    val canonicalTimer: CanonicalTimer?,
    val history: List<HistoryItem>,
    val serverTime: String,
    val serverHlcWallMs: Long,
    val serverHlcCounter: Long,
    val durationAcknowledgements: List<DurationAcknowledgement>,
    val durationsMs: DurationsMs,
    val taskAcknowledgements: List<TaskAcknowledgement>,
    val tasks: List<FocusTask>,
    @Required val autoStartAcknowledgements: List<AutoStartAcknowledgement> = emptyList(),
    @Required val autoStartBreaks: Boolean = false,
    @Required val selectedTaskAcknowledgements: List<SelectedTaskAcknowledgement> = emptyList(),
    @Required val selectedTaskId: String? = null,
    // R55-A03: the canonical HLC head covers only operations the server has
    // ordered. Older servers omit the pair; see canonicalHead(). An explicit
    // null fails decoding (CanonicalHlcFieldSerializer).
    @Serializable(with = CanonicalHlcFieldSerializer::class) val canonicalHlcWallMs: Long? = null,
    @Serializable(with = CanonicalHlcFieldSerializer::class) val canonicalHlcCounter: Long? = null,
    @Transient val taskCompletionIncarnation: String? = null,
    @Transient val taskPlanIncarnation: String? = null,
    @Transient val serverSupportsOpenEnded: Boolean? = null,
) {
    /**
     * Receiver rule: the canonical pair when both fields are present, else the
     * server clock of an older server. Clock merge, skew checks and trusted
     * time stay on serverHlc*. TimerSyncValidation rejects a malformed pair.
     */
    fun canonicalHead(): Pair<Long, Long> {
        val wall = canonicalHlcWallMs ?: return serverHlcWallMs to serverHlcCounter
        val counter = canonicalHlcCounter ?: return serverHlcWallMs to serverHlcCounter
        return wall to counter
    }
}

@Serializable
data class HistoryResponse(val history: List<HistoryItem>)

@Serializable
data class ApiError(val error: String)

@Serializable
data class TimerSettings(
    val selectedPhase: String = TimerPhase.Focus,
    val focusMinutes: Int = 25,
    val shortBreakMinutes: Int = 5,
    val longBreakMinutes: Int = 15,
    val autoStartBreaks: Boolean = false,
    val durationsMs: DurationsMs? = null,
    // False after a session ended and moved the phase. Another device may then move it back.
    val phaseChosenByUser: Boolean = false,
) {
    fun choosingPhase(phase: String) = copy(selectedPhase = phase, phaseChosenByUser = true)

    fun advancingPhase(phase: String) = copy(selectedPhase = phase, phaseChosenByUser = false)

    fun followingPhase(phase: String) = if (phase == selectedPhase) this else advancingPhase(phase)

    fun effectiveDurationsMs() = durationsMs ?: DurationsMs(
        focus = focusMinutes * 60_000L,
        shortBreak = shortBreakMinutes * 60_000L,
        longBreak = longBreakMinutes * 60_000L,
    )

    fun durationMsFor(phase: String): Long = effectiveDurationsMs().forPhase(phase)

    fun minutesFor(phase: String): Int = (durationMsFor(phase) / 60_000L).toInt()

    fun withMinutes(phase: String, minutes: Int): TimerSettings {
        return withDuration(phase, minutes.coerceIn(1, 180) * 60_000L)
    }

    fun withDuration(phase: String, durationMs: Long): TimerSettings {
        val bounded = durationMs.coerceIn(DurationLimits.MinMs, DurationLimits.MaxMs)
        return withDurations(effectiveDurationsMs().withDuration(phase, bounded))
    }

    fun withDurations(next: DurationsMs): TimerSettings {
        return copy(
            focusMinutes = (next.focus / 60_000L).toInt(),
            shortBreakMinutes = (next.shortBreak / 60_000L).toInt(),
            longBreakMinutes = (next.longBreak / 60_000L).toInt(),
            durationsMs = next,
        )
    }
}

data class TimerProjection(
    val timer: CanonicalTimer?,
    val history: List<HistoryItem>,
)
