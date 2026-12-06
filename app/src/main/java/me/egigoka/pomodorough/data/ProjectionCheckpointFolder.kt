package me.egigoka.pomodorough.data

import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.data.local.LocalWorkspaceCoordinator
import me.egigoka.pomodorough.data.local.ProjectionCheckpointEntity
import me.egigoka.pomodorough.data.local.TimerWorkspaceDao

/** The full projection request a fold starts from, read under the workspace lock. */
internal data class CheckpointFoldRequest(
    val base: CoreProjectionBase,
    val pending: CoreProjectionPending,
    val now: Instant,
)

/**
 * R55-AV18: owns the signed-out projection checkpoint.
 *
 * A signed-out queue keeps every row for a later bootstrap upload, so this
 * class never deletes or rewrites a pending row. It asks Shared Core to fold
 * the oldest rows into a checkpoint base, stores which rows it folded, and
 * hands the checkpoint to projections that [ProjectionCheckpoint.reduce]
 * accepts.
 *
 * The Core call runs outside the workspace lock. Each commit reads the
 * request again under the lock and installs the new checkpoint only when it
 * still covers that request.
 *
 * Core folds only up to a boundary it accepts, so a fold window with no such
 * boundary folds nothing. The window doubles after such a call until it holds
 * every retained row; only then does folding back off. One drain makes at
 * most [FoldsPerDrain] Core calls, and the next mutation continues it.
 *
 * A stored row that does not decode, or whose base Core rejects in a
 * projection, is reported once as [StaleProjectionCheckpoint], ignored, and
 * replaced by the next fold, while the full queue replays.
 */
internal class ProjectionCheckpointFolder(
    private val dao: TimerWorkspaceDao,
    private val core: () -> CoreProjectionDispatcher,
    private val workspaceLock: LocalWorkspaceCoordinator,
) {
    @Volatile
    private var active: ProjectionCheckpoint? = null

    // The stored row [active] came from, and the last row reported stale.
    // A reload that reads the reported row again ignores it without a
    // second report until a fold replaces it.
    @Volatile
    private var activeRow: ProjectionCheckpointEntity? = null

    @Volatile
    private var reportedRow: ProjectionCheckpointEntity? = null

    // A stored row that no longer describes the loaded queue. A later fold
    // replaces it; a fold that finds nothing to do deletes it.
    @Volatile
    private var staleRow = false
    private val foldMutex = Mutex()
    // Retained row count below which a fold is not tried again after Core
    // folded nothing. A successful fold resets it.
    @Volatile
    private var nextFoldAt = 0
    // Rows in the next fold window. It doubles after a call that folds
    // nothing and resets after a fold or a back-off.
    @Volatile
    private var window = FoldChunk

    /** Adopts the stored row for freshly loaded queues. */
    fun install(row: ProjectionCheckpointEntity?, pending: CoreProjectionPending) {
        active = row?.takeIf { it != reportedRow }?.let { decodeOrNull(it, pending) }
        activeRow = row.takeIf { active != null }
        staleRow = row != null && active == null
        nextFoldAt = 0
        window = FoldChunk
    }

    /** The active checkpoint for one projection, or null when there is none. */
    fun activeProjection(): CheckpointedProjection? = active?.let { CheckpointedProjection(it, ::reject) }

    /**
     * Folds until the retained queue is short. [request] runs under the
     * workspace lock and returns null when the workspace may not fold. A
     * drain already running makes this call return at once.
     */
    suspend fun drain(request: () -> CheckpointFoldRequest?) {
        if (!foldMutex.tryLock()) return
        try {
            foldBounded(request)
        } finally {
            foldMutex.unlock()
        }
    }

    /** Like [drain], but waits for a running drain and then drains again. */
    suspend fun awaitDrain(request: () -> CheckpointFoldRequest?) {
        foldMutex.withLock { foldBounded(request) }
    }

    // Each call folds rows or grows the window up to the whole retained
    // queue, so the loop ends on its own; the bound caps one drain's time in
    // Shared Core.
    private suspend fun foldBounded(request: () -> CheckpointFoldRequest?) {
        repeat(FoldsPerDrain) { if (!foldOnce(request)) return }
    }

    /** One Core call. True when the caller should call again. */
    private suspend fun foldOnce(request: () -> CheckpointFoldRequest?): Boolean {
        val plan = workspaceLock.withLock { request()?.let { plan(it) } } ?: return false
        val result = try {
            withContext(Dispatchers.Default) { core().checkpoint(plan.base, plan.chunk, plan.now) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            CrashReporter.report(sanitizeFoldError(error))
            // The stored base may be what Core refused, so the next fold
            // starts again from the source base.
            if (plan.previous != null) workspaceLock.withLock { if (active === plan.previous) discard() }
            window = FoldChunk
            nextFoldAt = plan.retained + FoldThreshold
            return false
        }
        return workspaceLock.withLock { commit(plan, result, request()) }
    }

    private suspend fun plan(request: CheckpointFoldRequest): FoldPlan? {
        val previous = active
        val reduced = previous?.reduce(request.base, request.pending)
        if ((previous != null && reduced == null) || (previous == null && staleRow)) {
            if (!discard()) return null
        }
        val parts = reduced ?: CoreProjectionRequestParts(request.base, request.pending)
        val retained = parts.pending.size() - parts.pending.durationOperations.size
        if (retained <= FoldThreshold || retained < nextFoldAt) return null
        val chunk = oldestChunk(parts.pending, active?.kept ?: CoreProjectionPending(), window)
        return FoldPlan(
            previous = active,
            source = active?.source ?: request.base,
            base = parts.base,
            chunk = chunk,
            now = request.now,
            retained = retained,
            whole = chunk.size() >= retained,
        )
    }

    private suspend fun commit(plan: FoldPlan, result: CoreCheckpointResult, request: CheckpointFoldRequest?): Boolean {
        if (request == null || active !== plan.previous) return false
        val folded = plan.chunk.pick(result.folded)
        val candidate = ProjectionCheckpoint(
            source = plan.source,
            base = result.checkpoint,
            folded = (plan.previous?.folded ?: CoreProjectionPending()).plus(folded),
            kept = plan.chunk.minus(folded),
        )
        // A checkpoint that does not cover the request counts as no fold.
        if (folded.size() == 0 || candidate.reduce(request.base, request.pending) == null) {
            return afterEmptyFold(plan)
        }
        val stored = ProjectionCheckpointRecord.encode(candidate)
        try {
            dao.upsertProjectionCheckpoint(stored)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            CrashReporter.report(error)
            nextFoldAt = plan.retained + FoldThreshold
            return false
        }
        synchronized(this) {
            // A projection rejected the previous checkpoint while the row was
            // written; the candidate grew from that base, so the next fold
            // replaces the row instead.
            if (active !== plan.previous) {
                staleRow = true
                return false
            }
            active = candidate
            activeRow = stored
            reportedRow = null
            staleRow = false
        }
        nextFoldAt = 0
        window = FoldChunk
        return true
    }

    /**
     * Grows the window and returns true to call again. Once a window that
     * held every retained row folds nothing, backs off, starts small again
     * and returns false.
     */
    private fun afterEmptyFold(plan: FoldPlan): Boolean {
        if (plan.whole) {
            window = FoldChunk
            nextFoldAt = plan.retained + FoldThreshold
            return false
        }
        window *= 2
        return true
    }

    // A projection found that Core rejects the checkpoint's base. Reports it
    // once and drops it; the next fold replaces the stored row.
    private fun reject(checkpoint: ProjectionCheckpoint, error: Exception) {
        synchronized(this) {
            if (active !== checkpoint) return
            active = null
            reportedRow = activeRow
            activeRow = null
            staleRow = true
        }
        CrashReporter.report(
            StaleProjectionCheckpoint(
                "Shared Core rejected the stored projection checkpoint",
                sanitizeRejectionCause(error),
            ),
        )
    }

    // Returns false when the row could not be deleted; the in-memory
    // checkpoint is dropped either way.
    private suspend fun discard(): Boolean {
        synchronized(this) {
            active = null
            activeRow = null
        }
        return try {
            dao.deleteProjectionCheckpoint()
            staleRow = false
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            CrashReporter.report(error)
            staleRow = true
            false
        }
    }

    private fun decodeOrNull(row: ProjectionCheckpointEntity, pending: CoreProjectionPending): ProjectionCheckpoint? =
        try {
            ProjectionCheckpointRecord.decode(row, pending)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            reportedRow = row
            // Fixed message without chaining the decode exception: JsonDecodingException
            // embeds raw JSON input containing user task titles (R55-AV18 F1).
            CrashReporter.report(StaleProjectionCheckpoint("stored projection checkpoint does not decode"))
            null
        }

    // Strips any SerializationException cause chain so raw JSON input (which can
    // contain user task titles) never reaches crash reports (R55-AV18 F1).
    private fun sanitizeRejectionCause(error: Exception): Throwable? = when {
        !hasSerializationCause(error) -> error
        error is CoreProjectionException.InvalidOutput ->
            CoreProjectionException.InvalidOutput(error.message ?: "Shared Core projection output invalid")
        error is CoreProjectionException.InvalidInput ->
            CoreProjectionException.InvalidInput(error.message ?: "Shared Core projection input invalid")
        else -> null
    }

    private fun sanitizeFoldError(error: Exception): Throwable =
        sanitizeRejectionCause(error)
            ?: StaleProjectionCheckpoint("projection checkpoint fold failed serialization")

    private fun hasSerializationCause(error: Throwable): Boolean =
        generateSequence<Throwable>(error) { it.cause }.any { it is SerializationException }

    private class FoldPlan(
        val previous: ProjectionCheckpoint?,
        val source: CoreProjectionBase,
        val base: CoreProjectionBase,
        val chunk: CoreProjectionPending,
        val now: Instant,
        val retained: Int,
        // Whether the chunk holds every retained row.
        val whole: Boolean,
    )

    companion object {
        /** A fold starts only when more retained rows than this remain. */
        const val FoldThreshold = 8

        /** Rows in the first fold window of a drain. */
        const val FoldChunk = 32

        /** Core calls per drain. */
        const val FoldsPerDrain = 64
    }
}

/**
 * The rows to pass to one checkpoint call: every [kept] row, then the oldest
 * other rows in Core order up to [window] rows in all. Duration operations
 * are never folded. Each domain keeps its list order.
 */
internal fun oldestChunk(
    pending: CoreProjectionPending,
    kept: CoreProjectionPending,
    window: Int,
): CoreProjectionPending {
    val keptIds = kept.ids()
    val clocks = pending.commands.map(::commandClock) + pending.taskOperations.map(::taskClock) +
        pending.autoStartOperations.map(::autoStartClock) + pending.selectedTaskOperations.map(::selectedClock)
    val room = (window - keptIds.size).coerceAtLeast(0)
    val chosen = keptIds + clocks.filter { it.id !in keptIds }.sortedWith(ItemClock.Order).take(room).map { it.id }
    return CoreProjectionPending(
        commands = pending.commands.filter { it.value.id in chosen },
        taskOperations = pending.taskOperations.filter { it.value.id in chosen },
        autoStartOperations = pending.autoStartOperations.filter { it.value.id in chosen },
        selectedTaskOperations = pending.selectedTaskOperations.filter { it.value.id in chosen },
    )
}

private fun CoreProjectionPending.ids(): Set<String> = buildSet {
    commands.forEach { add(it.value.id) }
    taskOperations.forEach { add(it.value.id) }
    autoStartOperations.forEach { add(it.value.id) }
    selectedTaskOperations.forEach { add(it.value.id) }
}

private fun CoreProjectionPending.pick(ids: CoreCheckpointFoldedIds) = CoreProjectionPending(
    commands = commands.filter { it.value.id in ids.commands },
    taskOperations = taskOperations.filter { it.value.id in ids.taskOperations },
    autoStartOperations = autoStartOperations.filter { it.value.id in ids.autoStartOperations },
    selectedTaskOperations = selectedTaskOperations.filter { it.value.id in ids.selectedTaskOperations },
)

private fun CoreProjectionPending.plus(other: CoreProjectionPending) = CoreProjectionPending(
    commands = commands + other.commands,
    taskOperations = taskOperations + other.taskOperations,
    autoStartOperations = autoStartOperations + other.autoStartOperations,
    selectedTaskOperations = selectedTaskOperations + other.selectedTaskOperations,
)

private fun CoreProjectionPending.minus(other: CoreProjectionPending): CoreProjectionPending {
    val removed = other.ids()
    return CoreProjectionPending(
        commands = commands.filter { it.value.id !in removed },
        taskOperations = taskOperations.filter { it.value.id !in removed },
        autoStartOperations = autoStartOperations.filter { it.value.id !in removed },
        selectedTaskOperations = selectedTaskOperations.filter { it.value.id !in removed },
    )
}
