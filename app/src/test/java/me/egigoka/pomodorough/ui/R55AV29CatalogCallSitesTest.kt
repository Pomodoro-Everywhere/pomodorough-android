package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.TaskDailySummary
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.User
import me.egigoka.pomodorough.data.iroh.IrohConnectionStatus
import me.egigoka.pomodorough.data.iroh.IrohNetworkState
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R55-AV29 follow-up: each count the app formats with the catalog language has one ar-EG
 * scenario here. The expected English text holds Latin digits, so a call site that goes back to
 * the system locale renders Arabic-Indic digits and fails its own assertion.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "ar-rEG-w411dp-h2400dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R55AV29CatalogCallSitesTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun longBreakProgressDescriptionUsesLatinDigits() {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) { LongBreakProgress(progress = 3, color = Color.Black) }
        }
        compose.onNodeWithContentDescription("Pomodoro progress: 3 of 4 today", useUnmergedTree = true)
            .assert(hasStateDescription("One session until long break"))
    }

    @Test
    fun completedFocusCountUsesLatinDigits() {
        val history = listOf(completedFocus("one"), completedFocus("two"))
        compose.setContent {
            PomodoroughTheme(darkTheme = false) { CompletedFocusBreakdown(history, tasks = emptyList()) }
        }
        compose.onNodeWithText("2 · 50 min", useUnmergedTree = true).assertExists()
    }

    @Test
    fun roomCountsUseLatinDigits() {
        val room = IrohNetworkState(
            mode = ReplicationMode.IROH,
            status = IrohConnectionStatus.SYNCING,
            roomId = "room-identifier-1",
            roomName = "Platform nine",
            peerCount = 3,
            operationCount = 12,
        )
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                NetworkSection(
                    AppState(authStatus = AuthStatus.SignedOut, network = room), true,
                    NetworkActions({}, {}, {}, {}, {}, {}, {}, {}),
                    RoomNameDraftState(), "", {},
                    joinInviteFailed = false,
                )
            }
        }
        compose.onNodeWithText("3 saved peers · 12 durable records", useUnmergedTree = true).assertExists()
    }

    @Test
    fun taskBoardTotalUsesLatinDigits() {
        val summary = TaskDailySummary(FocusTask("task-1", "Write report"), 3, 75 * 60_000L)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                TaskBoardHeader(
                    summaries = listOf(summary),
                    mutationsEnabled = true,
                    onAddTask = { _, done -> done(true) },
                    draftState = TaskDraftUiState(),
                )
            }
        }
        compose.onNodeWithText("3 pomodoros · 1 hr 15 min today", useUnmergedTree = true).assertExists()
    }

    @Test
    fun signOutWarningCountUsesLatinDigits() {
        renderSignedInScreen(AppState(ready = true, authStatus = AuthStatus.SignedIn, user = rider, pendingCount = 3))
        compose.onNodeWithText("Account").performClick()
        compose.onNodeWithText("Sign out").performClick()
        compose.onNodeWithText("3 actions are still waiting to sync. Signing out discards them.", useUnmergedTree = true)
            .assertExists()
    }

    private fun renderSignedInScreen(state: AppState) {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                PomodoroughScreen(
                    state = state, onSignIn = {}, onLogout = {}, onResetLocalAccount = {}, onRefresh = {},
                    onToggleTimer = {}, onFinishTimer = {}, onCancelTimer = {}, onSelectPhase = {},
                    onChangeDuration = { _, _ -> }, onSetAutoStart = {}, onSelectTask = {},
                    onAddTask = { _, _ -> }, onDeleteTask = {}, onResolveHistory = {},
                    onRecoverHistoryResolution = {}, onConfirmAccountSwitch = {}, onCancelAccountSwitch = {},
                    onDismissConflict = {}, onDismissNotice = {}, onSetReplicationMode = {},
                    onCreateIrohRoom = {}, onJoinIrohRoom = {}, onLeaveIrohRoom = {},
                    onRefreshIrohInvite = {}, onSyncIrohNow = {}, onShareIrohInvite = {},
                    onRetryStartup = {},
                )
            }
        }
    }

    private fun completedFocus(id: String) = HistoryItem(
        id = id,
        timerId = "timer-$id",
        phase = TimerPhase.Focus,
        status = TimerStatus.Completed,
        plannedDurationMs = 25 * 60_000L,
        elapsedMs = 25 * 60_000L,
        completedAt = "2026-01-01T22:26:00Z",
    )

    private companion object {
        val rider = User("user-1", "rider@example.test", "Rider", "")
    }
}
