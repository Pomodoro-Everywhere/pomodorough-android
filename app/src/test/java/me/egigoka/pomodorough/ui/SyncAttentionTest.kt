package me.egigoka.pomodorough.ui

import me.egigoka.pomodorough.data.AccountSwitchState
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.HistoryResolutionState
import me.egigoka.pomodorough.data.NoticeAction
import me.egigoka.pomodorough.data.SyncStatus
import me.egigoka.pomodorough.data.iroh.IrohConnectionStatus
import me.egigoka.pomodorough.data.iroh.IrohNetworkState
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** DESIGN §4: the main screen speaks only about sync problems the user must act on. */
class SyncAttentionTest {
    private val now = 10L * ChangesWaitingLimitMs
    private val signedIn = AppState(authStatus = AuthStatus.SignedIn)

    @Test
    fun calmStatesSayNothing() {
        SyncStatus.entries.filter { it != SyncStatus.Conflict }.forEach { status ->
            assertNull("$status", syncAttention(signedIn.copy(syncStatus = status, pendingCount = 4), now))
        }
        IrohConnectionStatus.entries.filter { it != IrohConnectionStatus.CONFLICT }.forEach { status ->
            val room = AppState(network = IrohNetworkState(mode = ReplicationMode.IROH, status = status))
            assertNull("room $status", syncAttention(room, now))
        }
        assertNull(syncAttention(AppState(notice = "Saved", noticeAction = null), now))
    }

    @Test
    fun changesWaitOnlyPastOneDay() {
        assertFalse(changesWaiting(null, now))
        assertFalse(changesWaiting(now - ChangesWaitingLimitMs, now))
        assertTrue(changesWaiting(now - ChangesWaitingLimitMs - 1, now))
        val waiting = signedIn.copy(oldestPendingAtMs = now - ChangesWaitingLimitMs - 1)
        assertEquals(SyncAttention.ChangesWaiting, syncAttention(waiting, now))
        assertEquals(SyncMessage.ChangesWaiting, syncMessage(waiting, SyncAttention.ChangesWaiting))
    }

    @Test
    fun eachProblemMapsToItsAttention() {
        val expired = AppState(authStatus = AuthStatus.SignedOut, notice = "x", noticeAction = NoticeAction.RetrySignIn)
        assertEquals(SyncAttention.SignInExpired, syncAttention(expired, now))
        assertNull(syncAttention(expired.copy(authStatus = AuthStatus.SignedIn), now))
        assertEquals(SyncAttention.ChoiceNeeded, syncAttention(AppState(historyResolution = HistoryResolutionState(1, 2)), now))
        assertEquals(SyncAttention.ChoiceNeeded, syncAttention(AppState(accountSwitch = AccountSwitchState("a", "b")), now))
        assertEquals(SyncAttention.ChangeRefused, syncAttention(AppState(conflict = "c"), now))
        assertEquals(SyncAttention.ChangeRefused, syncAttention(AppState(completionSyncError = true), now))
        assertEquals(SyncAttention.ChangeRefused, syncAttention(signedIn.copy(syncStatus = SyncStatus.Conflict), now))
        val roomConflict = IrohNetworkState(mode = ReplicationMode.IROH, status = IrohConnectionStatus.CONFLICT)
        assertEquals(SyncAttention.ChangeRefused, syncAttention(AppState(network = roomConflict), now))
        assertEquals(SyncAttention.StorageFailed, syncAttention(AppState(localStorageReadFailed = true), now))
        assertEquals(SyncAttention.StorageFailed, syncAttention(AppState(localAccountResetRequired = true), now))
    }

    // Highest first: one problem at a time, the one that blocks the most.
    @Test
    fun theHighestProblemWins() {
        val all = AppState(
            authStatus = AuthStatus.SignedOut, notice = "x", noticeAction = NoticeAction.RetrySignIn,
            historyResolution = HistoryResolutionState(1, 2), conflict = "c", localStorageReadFailed = true,
            oldestPendingAtMs = 0,
        )
        assertEquals(SyncAttention.SignInExpired, syncAttention(all, now))
        assertEquals(SyncAttention.ChoiceNeeded, syncAttention(all.copy(noticeAction = null), now))
        assertEquals(SyncAttention.ChangeRefused, syncAttention(all.copy(noticeAction = null, historyResolution = null), now))
        val storage = all.copy(noticeAction = null, historyResolution = null, conflict = null)
        assertEquals(SyncAttention.StorageFailed, syncAttention(storage, now))
        assertEquals(
            SyncAttention.ChangesWaiting,
            syncAttention(storage.copy(authStatus = AuthStatus.SignedIn, localStorageReadFailed = false), now),
        )
    }

    @Test
    fun localOnlyUsersNeverSeeWaitingOrExpiredBanners() {
        val signedOutOld = AppState(authStatus = AuthStatus.SignedOut, oldestPendingAtMs = 0)
        assertNull(syncAttention(signedOutOld, now))
        val offlineOld = AppState(
            authStatus = AuthStatus.SignedOut,
            network = IrohNetworkState(mode = ReplicationMode.OFFLINE),
            notice = "x",
            noticeAction = NoticeAction.RetrySignIn,
            oldestPendingAtMs = 0,
        )
        assertNull(syncAttention(offlineOld, now))
        val irohOld = AppState(
            network = IrohNetworkState(mode = ReplicationMode.IROH),
            oldestPendingAtMs = 0,
        )
        assertEquals(SyncAttention.ChangesWaiting, syncAttention(irohOld, now))
    }

    @Test
    fun refusedChangesPickTheirCard() {
        assertEquals(SyncMessage.Conflict, syncMessage(AppState(conflict = "c", completionSyncError = true), SyncAttention.ChangeRefused))
        assertEquals(SyncMessage.CompletionRefused, syncMessage(AppState(completionSyncError = true), SyncAttention.ChangeRefused))
        assertNull(syncMessage(AppState(), SyncAttention.ChoiceNeeded))
        assertNull(syncMessage(AppState(), SyncAttention.SignInExpired))
        assertNull(syncMessage(AppState(), null))
    }

    @Test
    fun offlineModeSuppressesSyncQueueSummary() {
        assertFalse(
            showsSyncQueueSummary(
                AppState(
                    network = IrohNetworkState(mode = ReplicationMode.OFFLINE),
                    pendingCount = 6,
                ),
            ),
        )
        assertTrue(
            showsSyncQueueSummary(
                AppState(
                    network = IrohNetworkState(mode = ReplicationMode.IROH),
                    pendingCount = 6,
                ),
            ),
        )
        assertTrue(
            showsSyncQueueSummary(
                AppState(
                    network = IrohNetworkState(mode = ReplicationMode.CENTRALIZED),
                    pendingCount = 6,
                ),
            ),
        )
    }
}
