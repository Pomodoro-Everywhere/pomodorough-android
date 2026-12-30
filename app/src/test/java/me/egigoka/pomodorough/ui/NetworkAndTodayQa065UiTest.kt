package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.unit.dp
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.LaterPlannedTask
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.TodayPlannedTask
import me.egigoka.pomodorough.data.iroh.IrohConnectionStatus
import me.egigoka.pomodorough.data.iroh.IrohNetworkState
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w390dp-h844dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NetworkAndTodayQa065UiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun syncSummarySuppressesChangesWaitingInOfflineMode() {
        val offlineState = AppState(
            ready = true,
            authStatus = AuthStatus.SignedOut,
            pendingCount = 6,
            lastSyncAtMs = 1_800_000_000_000L,
            network = IrohNetworkState(mode = ReplicationMode.OFFLINE, status = IrohConnectionStatus.STOPPED),
        )
        compose.setContent {
            PomodoroughTheme { SyncSummary(offlineState) }
        }
        compose.onNodeWithText("Saved on this device").assertIsDisplayed()
        compose.onNodeWithText("6 changes waiting").assertDoesNotExist()
        compose.onNodeWithText("Nothing waiting to sync").assertDoesNotExist()
    }

    @Test
    fun networkStatusCardSpansFullWidthMatchingRoomPassCard() {
        val state = AppState(
            ready = true,
            authStatus = AuthStatus.SignedOut,
            network = IrohNetworkState(
                mode = ReplicationMode.IROH,
                status = IrohConnectionStatus.WAITING_FOR_PEERS,
                roomId = "room-1234567890abcdef",
                roomName = "QA Room",
                invite = "pomodorough1.test-invite-token-payload",
                peerCount = 1,
                operationCount = 12,
            ),
        )
        compose.setContent {
            PomodoroughTheme {
                Column(Modifier.fillMaxSize().padding(16.dp)) {
                    NetworkSection(
                        state = state,
                        enabled = true,
                        actions = NetworkActions({}, {}, {}, {}, {}, {}, {}, {}, {}),
                        roomNameDraft = RoomNameDraftState(),
                        joinCode = "",
                        onJoinCodeChange = {},
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        compose.waitForIdle()
        val statusBounds = compose.onNodeWithTag(NetworkStatusCardTag).fetchSemanticsNode().boundsInRoot
        val inviteBounds = compose.onNodeWithTag(RoomPassCardTag).fetchSemanticsNode().boundsInRoot
        assertEquals(
            "NetworkStatusCard width must match RoomPassCard width",
            inviteBounds.width,
            statusBounds.width,
            1f,
        )
    }

    @Test
    fun selectedRowRevealDeltaComputesBottomAndTopScrollNeeded() {
        assertEquals(
            60f,
            selectedRowRevealDeltaPx(itemOffset = 620, itemSize = 140, viewportEndOffset = 800, afterContentPadding = 100),
            0.01f,
        )
        assertEquals(
            0f,
            selectedRowRevealDeltaPx(itemOffset = 400, itemSize = 140, viewportEndOffset = 800, afterContentPadding = 100),
            0.01f,
        )
        assertEquals(
            -30f,
            selectedRowRevealDeltaPx(itemOffset = -30, itemSize = 100, viewportEndOffset = 800, afterContentPadding = 100),
            0.01f,
        )
    }

    @Test
    fun expandingBottomLaterTaskScrollsActionRowIntoView() {
        val todayTasks = (1..5).map { FocusTask("today-$it", "Today task $it") }
        val laterTasks = (1..4).map { FocusTask("later-$it", "Later task $it") }
        val state = AppState(
            ready = true,
            authStatus = AuthStatus.SignedOut,
            tasks = todayTasks + laterTasks,
            todayPlan = todayTasks.map { TodayPlannedTask(it.id) },
            laterPlan = laterTasks.map { LaterPlannedTask(it.id) },
        )
        compose.setContent {
            PomodoroughTheme { StaticPomodoroughScreen(state) }
        }
        val targetTag = LaterRowTagPrefix + "later-4"
        compose.onNodeWithTag(TodayPhoneLayoutTag).performScrollToNode(hasTestTag(targetTag))
        compose.onNodeWithTag(targetTag).performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Start").assertIsDisplayed()
        compose.onNodeWithText("Do today").assertIsDisplayed()
        compose.onNodeWithText("Done").assertIsDisplayed()
    }

    @Test
    fun todayScreenPreservesUnsubmittedTypedStartDraftWhenAnotherTimerStarts() {
        var currentState by mutableStateOf(
            AppState(ready = true, authStatus = AuthStatus.SignedOut),
        )
        compose.setContent {
            PomodoroughTheme { StaticPomodoroughScreen(currentState) }
        }
        compose.onNodeWithTag(TypedStartTriggerTag).performClick()
        compose.onNodeWithTag(TypedStartFieldTag).assertIsDisplayed()
        compose.onNodeWithTag(TypedStartFieldTag).performTextInput("Draft task")
        compose.onNodeWithTag(TypedStartFieldTag).assertTextContains("Draft task")

        currentState = currentState.copy(
            timer = CanonicalTimer(
                id = "timer-new-1",
                phase = TimerPhase.Focus,
                status = TimerStatus.Running,
                plannedDurationMs = 60_000L,
                elapsedAtAnchorMs = 0L,
                anchorAt = "2026-12-30T10:00:00Z",
            ),
        )
        compose.waitForIdle()
        compose.onNodeWithTag(TypedStartFieldTag).assertIsDisplayed()
        compose.onNodeWithTag(TypedStartFieldTag).assertTextContains("Draft task")
    }
}
