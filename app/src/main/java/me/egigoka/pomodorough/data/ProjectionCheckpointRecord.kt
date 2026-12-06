package me.egigoka.pomodorough.data

import java.security.MessageDigest
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import me.egigoka.pomodorough.data.local.ProjectionCheckpointEntity

/**
 * R55-AV18: the stored form of a [ProjectionCheckpoint].
 *
 * The row names folded and kept rows by ID only; the pending tables still
 * hold the rows. A SHA-256 over their content proves at load time that the
 * named rows are the ones Core folded.
 */
internal object ProjectionCheckpointRecord {
    @Serializable
    private data class Ids(
        val commands: List<String>,
        val taskOperations: List<String>,
        val autoStartOperations: List<String>,
        val selectedTaskOperations: List<String>,
    )

    @Serializable
    private data class StoredIds(val folded: Ids, val kept: Ids)

    private val json = Json { encodeDefaults = true; explicitNulls = true }

    fun encode(checkpoint: ProjectionCheckpoint) = ProjectionCheckpointEntity(
        sourceBaseJson = json.encodeToString(CoreProjectionBase.serializer(), checkpoint.source),
        checkpointBaseJson = json.encodeToString(CoreProjectionBase.serializer(), checkpoint.base),
        itemIdsJson = json.encodeToString(
            StoredIds.serializer(),
            StoredIds(ids(checkpoint.folded), ids(checkpoint.kept)),
        ),
        itemsSha256 = digest(checkpoint.folded, checkpoint.kept),
    )

    /**
     * The checkpoint a row describes over the loaded [pending] rows, or null
     * when a named row is missing or its content changed. A row that does not
     * decode throws, so the caller can report it.
     */
    fun decode(entity: ProjectionCheckpointEntity, pending: CoreProjectionPending): ProjectionCheckpoint? {
        val ids = json.decodeFromString(StoredIds.serializer(), entity.itemIdsJson)
        val folded = pick(pending, ids.folded) ?: return null
        val kept = pick(pending, ids.kept) ?: return null
        if (digest(folded, kept) != entity.itemsSha256) return null
        return ProjectionCheckpoint(
            source = decodeBase(entity.sourceBaseJson),
            base = decodeBase(entity.checkpointBaseJson),
            folded = folded,
            kept = kept,
        )
    }

    // encode writes every field, so a stored base that lacks one is malformed,
    // not a base with defaults. Unknown fields fail in the strict decoder.
    private fun decodeBase(text: String): CoreProjectionBase {
        val element = json.parseToJsonElement(text)
        require(element is JsonObject && element.keys.containsAll(baseFields)) {
            "stored projection checkpoint base is malformed"
        }
        return json.decodeFromJsonElement(CoreProjectionBase.serializer(), element)
    }

    private val baseFields = CoreProjectionBase.serializer().descriptor.let { descriptor ->
        (0 until descriptor.elementsCount).mapTo(HashSet()) { descriptor.getElementName(it) }
    }

    private fun ids(items: CoreProjectionPending) = Ids(
        commands = items.commands.map { it.value.id },
        taskOperations = items.taskOperations.map { it.value.id },
        autoStartOperations = items.autoStartOperations.map { it.value.id },
        selectedTaskOperations = items.selectedTaskOperations.map { it.value.id },
    )

    private fun pick(pending: CoreProjectionPending, ids: Ids): CoreProjectionPending? {
        return CoreProjectionPending(
            commands = pickAll(pending.commands, ids.commands) { it.id } ?: return null,
            taskOperations = pickAll(pending.taskOperations, ids.taskOperations) { it.id } ?: return null,
            autoStartOperations = pickAll(pending.autoStartOperations, ids.autoStartOperations) { it.id }
                ?: return null,
            selectedTaskOperations = pickAll(pending.selectedTaskOperations, ids.selectedTaskOperations) { it.id }
                ?: return null,
        )
    }

    private fun <T> pickAll(
        pending: List<DeviceOperation<T>>,
        ids: List<String>,
        id: (T) -> String,
    ): List<DeviceOperation<T>>? {
        val byId = pending.associateBy { id(it.value) }
        return ids.map { byId[it] ?: return null }
    }

    private fun digest(folded: CoreProjectionPending, kept: CoreProjectionPending): String {
        val text = StringBuilder()
        for ((name, items) in listOf("folded" to folded, "kept" to kept)) {
            text.append(name).append('\n')
            append(text, items.commands, TimerCommand.serializer())
            append(text, items.taskOperations, TaskOperation.serializer())
            append(text, items.autoStartOperations, AutoStartOperation.serializer())
            append(text, items.selectedTaskOperations, SelectedTaskOperation.serializer())
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(text.toString().toByteArray(Charsets.UTF_8))
        return hash.joinToString("") { "%02x".format(it) }
    }

    private fun <T> append(text: StringBuilder, items: List<DeviceOperation<T>>, serializer: KSerializer<T>) {
        text.append(items.size).append('\n')
        items.forEach { text.append(it.deviceId).append('\n').append(json.encodeToString(serializer, it.value)).append('\n') }
    }
}
