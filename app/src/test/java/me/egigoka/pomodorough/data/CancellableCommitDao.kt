package me.egigoka.pomodorough.data

import androidx.room.withTransaction
import kotlinx.coroutines.Job
import kotlinx.coroutines.yield
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.PendingAutoStartOperationEntity
import me.egigoka.pomodorough.data.local.PendingCommandEntity
import me.egigoka.pomodorough.data.local.PendingDurationOperationEntity
import me.egigoka.pomodorough.data.local.PendingSelectedTaskOperationEntity
import me.egigoka.pomodorough.data.local.PendingTaskOperationEntity
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import me.egigoka.pomodorough.data.local.TimerDao

/** Where [CancellableCommitDao] cancels the tap during its next local mutation commit. */
internal enum class CommitCancellation {
    // Every write is done inside the open transaction, then the tap is cancelled and the
    // transaction reaches a suspension point before it commits.
    InsideTransaction,

    // Every write is done and the tap is cancelled inside the transaction: Room commits, then
    // throws on its return, before the caller installs the change.
    BetweenCommitAndInstall,

    // The transaction returned normally; the tap is cancelled before the caller installs.
    AfterCommitReturned,
}

/**
 * R55-AV20/AV23 harness: the real DAO over the real in-memory Room. The next local mutation
 * commit (timer commands, task, duration, auto-start and selected-task operations, the selection
 * retarget, and the phase choice saved with the local state) cancels [tap] at [cancellation],
 * once. Every other call goes to Room unchanged.
 */
internal class CancellableCommitDao(
    private val room: TimerDao,
    private val database: PomodoroughDatabase,
) : TimerDao by room {
    @Volatile var tap: Job? = null
    @Volatile var cancellation: CommitCancellation? = null
    @Volatile var cancelledCommits = 0
        private set

    override suspend fun persistCommand(command: PendingCommandEntity, state: LocalStateEntity) =
        commit { room.persistCommand(command, state) }

    override suspend fun persistCommands(commands: List<PendingCommandEntity>, state: LocalStateEntity) =
        commit { room.persistCommands(commands, state) }

    override suspend fun persistTaskOperation(
        operation: PendingTaskOperationEntity,
        state: LocalStateEntity,
        selectedTaskOperation: PendingSelectedTaskOperationEntity?,
    ) = commit { room.persistTaskOperation(operation, state, selectedTaskOperation) }

    override suspend fun persistDurationOperation(operation: PendingDurationOperationEntity, state: LocalStateEntity) =
        commit { room.persistDurationOperation(operation, state) }

    override suspend fun persistAutoStartOperation(
        operation: PendingAutoStartOperationEntity,
        state: LocalStateEntity,
    ) =
        commit { room.persistAutoStartOperation(operation, state) }

    override suspend fun persistSelectedTaskOperation(
        operation: PendingSelectedTaskOperationEntity,
        state: LocalStateEntity,
    ) = commit { room.persistSelectedTaskOperation(operation, state) }

    override suspend fun persistSelectedTaskRetarget(
        selectedOperation: PendingSelectedTaskOperationEntity,
        command: PendingCommandEntity,
        state: LocalStateEntity,
    ) = commit { room.persistSelectedTaskRetarget(selectedOperation, command, state) }

    // The phase choice saves only the local state row.
    override suspend fun updateState(state: LocalStateEntity) = commit { room.updateState(state) }

    private suspend fun commit(writes: suspend () -> Unit) {
        val step = cancellation ?: return writes()
        cancellation = null
        when (step) {
            CommitCancellation.InsideTransaction -> database.withTransaction {
                writes()
                cancelTap()
                yield()
            }
            CommitCancellation.BetweenCommitAndInstall -> database.withTransaction {
                writes()
                cancelTap()
            }
            CommitCancellation.AfterCommitReturned -> {
                writes()
                cancelTap()
            }
        }
    }

    private fun cancelTap() {
        checkNotNull(tap) { "set the tap before its commit" }.cancel()
        cancelledCommits += 1
    }
}
