package me.egigoka.pomodorough.data.local

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Serializes every action on the local workspace, including each Shared Core dispatch made
 * inside one.
 *
 * R55-AV13: the action runs on [dispatcher], never on the caller's thread. Core runs in the
 * WASM interpreter, so a tap that ran its action on the main thread blocked input for the
 * whole reduction and rapid taps raised an ANR. The mutex is taken in the caller's context
 * before the switch, so actions enter in call order (the mutex is fair) and one at a time.
 *
 * The mutex is released in the caller's context too, once the caller resumes after the action.
 * The caller's code right after the lock therefore still runs before the next action starts, as
 * it did when actions ran on the caller's thread; the cost is that a busy caller thread delays
 * the next action until it resumes.
 *
 * Every call now suspends, so another caller can take the lock between two locked steps of one
 * action. A decision that depends on workspace state must be made inside the same lock as the
 * change it decides, not from state read before taking it.
 */
class LocalWorkspaceCoordinator(
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutex = Mutex()

    suspend fun <T> withLock(action: suspend () -> T): T {
        if (coroutineContext[WorkspaceLockContext]?.coordinator === this) return action()
        return mutex.withLock {
            withContext(dispatcher + WorkspaceLockContext(this)) { action() }
        }
    }

    private class WorkspaceLockContext(
        val coordinator: LocalWorkspaceCoordinator,
    ) : AbstractCoroutineContextElement(WorkspaceLockContext) {
        companion object : CoroutineContext.Key<WorkspaceLockContext>
    }
}

data class LocalWorkspaceSnapshot(
    val local: LocalStateEntity,
    val commands: List<PendingCommandEntity> = emptyList(),
    val taskOperations: List<PendingTaskOperationEntity> = emptyList(),
    val durationOperations: List<PendingDurationOperationEntity> = emptyList(),
    val autoStartOperations: List<PendingAutoStartOperationEntity> = emptyList(),
    val selectedTaskOperations: List<PendingSelectedTaskOperationEntity> = emptyList(),
    val bootstrapResolution: PendingBootstrapResolutionEntity? = null,
)
