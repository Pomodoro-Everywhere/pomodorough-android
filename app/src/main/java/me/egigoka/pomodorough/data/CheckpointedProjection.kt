package me.egigoka.pomodorough.data

import me.egigoka.pomodorough.core.SharedCoreException

/**
 * R55-AV18: a stored projection checkpoint no longer applies, so the full
 * queue replays. It is only reported, never thrown to callers. Decode
 * failures omit [cause] so raw user JSON never reaches crash reports; Core
 * rejections chain only a cause stripped of serialization payloads.
 */
internal class StaleProjectionCheckpoint(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * R55-AV18: the active checkpoint as one projection sees it.
 *
 * [project] replays the reduced request when the checkpoint covers it and the
 * full request otherwise. When Core rejects the reduced request, the full
 * request replays in the same call; only once that succeeds is the checkpoint
 * reported through [onRejected], which drops it. An error from the full replay
 * reaches the caller and reports nothing, because the checkpoint did not cause
 * it.
 */
internal class CheckpointedProjection(
    private val checkpoint: ProjectionCheckpoint,
    private val onRejected: (ProjectionCheckpoint, Exception) -> Unit,
) {
    // One mutation projects several times; after a rejection the rest replay
    // the full request without asking Core about the reduced one again.
    @Volatile
    private var rejected = false

    fun project(
        base: CoreProjectionBase,
        pending: CoreProjectionPending,
        scope: ProjectionCheckpoint.Scope = ProjectionCheckpoint.Scope.Projection,
        apply: (CoreProjectionBase, CoreProjectionPending) -> CoreProjectionResult,
    ): CoreProjectionResult {
        val reduced = if (rejected) null else checkpoint.reduce(base, pending, scope)
        if (reduced == null) return apply(base, pending)
        val rejection = try {
            return apply(reduced.base, reduced.pending)
            // expected-silent: the rejection is reported through onRejected below,
            // after the full replay succeeds, so a failed replay reports nothing.
        } catch (error: SharedCoreException) {
            error
        } catch (error: CoreProjectionException) {
            error
        }
        val full = apply(base, pending)
        rejected = true
        onRejected(checkpoint, rejection)
        return full
    }
}
