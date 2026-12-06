package me.egigoka.pomodorough.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.egigoka.pomodorough.data.local.LocalWorkspaceCoordinator

/**
 * The workspace lock as local mutations (taps on the timer, the tasks and the settings) take it.
 *
 * R55-AV20: Room can commit a mutation's transaction and still throw CancellationException when
 * the transaction returns to its caller, and memory then stays a revision behind storage until
 * something reloads. [commitAndInstall] commits nothing for a caller that is cancelled before the
 * commit starts. Once it starts, the commit and the in-memory install finish together; a failed
 * transaction still rolls back and throws as before.
 *
 * R55-AV23: the caller can also be cancelled after the locked action installed a commit, when the
 * lock returns to the caller's context, so the caller's follow-up for the committed change (the
 * sync request or the Iroh capture) never runs. [withLock] then hands that follow-up to
 * [followUpAfterCancellation], once. Without a cancellation the caller runs it, as before.
 */
internal class LocalMutationLock(
    private val workspace: LocalWorkspaceCoordinator,
    private val followUpAfterCancellation: () -> Unit,
) {
    // Both change only while the workspace lock is held.
    private var installedCommits = 0L
    private var depth = 0

    suspend fun <T> withLock(action: suspend () -> T): T {
        var committed = false
        try {
            return workspace.withLock {
                val before = installedCommits
                depth += 1
                try {
                    action()
                } finally {
                    depth -= 1
                    // A nested entry leaves the follow-up to the outermost one.
                    committed = depth == 0 && installedCommits != before
                }
            }
        } catch (cancellation: CancellationException) {
            if (committed) followUpAfterCancellation()
            throw cancellation
        }
    }

    // The caller holds the workspace lock. [commit] persists one transition and installs it.
    suspend fun <T> commitAndInstall(commit: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) { commit().also { installedCommits += 1 } }
    }
}
