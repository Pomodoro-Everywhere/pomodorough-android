package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.TaskDailySummary
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.iroh.IrohConnectionStatus
import me.egigoka.pomodorough.data.iroh.IrohIdentityRecoveryKind
import me.egigoka.pomodorough.data.iroh.IrohNetworkState
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R56-A09: genuine screen and section headers expose TalkBack heading()
 * semantics, while interactive buttons, rows, switches, and eyebrows do not.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w420dp-h2400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R56A09TalkBackHeadingsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun appHeaderMarksOnlyBrandMarkAsHeading() {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                AppHeader(
                    state = AppState(ready = true, authStatus = AuthStatus.SignedOut),
                    actions = AppHeaderActions(onSignIn = {}, onLogout = {}, onResetLocalAccount = {}),
                )
            }
        }
        compose.onNodeWithText("pomodorough").assert(isHeading())
        compose.onNodeWithText("Sign in").assert(isHeading().not())
        // DESIGN §4: the header no longer shows the sync status at all.
        compose.onNodeWithText("Saved on this device").assertDoesNotExist()
        assertEquals(listOf("pomodorough"), headingTexts())
    }

    @Test
    fun taskViewsMarkOnlyTaskBoardTitleAsHeading() {
        val summary = TaskDailySummary(FocusTask("task-1", "Write release notes"), 1, 25 * 60_000L)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                Column {
                    TaskBoardHeader(
                        summaries = listOf(summary),
                        mutationsEnabled = true,
                        onAddTask = { _, done -> done(true) },
                        draftState = TaskDraftUiState(),
                    )
                    TaskSummaryRow(
                        summary = summary,
                        mutationsEnabled = true,
                        actions = TaskRowActions(onDelete = {}),
                        isFocusTask = true,
                    )
                }
            }
        }
        compose.onNodeWithText("Task board").assert(isHeading())
        compose.onNodeWithText("TASK BOARD").assertDoesNotExist()
        compose.onNodeWithText("Add task").assert(isHeading().not())
        compose.onNodeWithContentDescription("Focus task, Write release notes").assert(isHeading().not())
        compose.onNodeWithContentDescription("More actions for Write release notes").assert(isHeading().not())
        assertEquals(listOf("Task board"), headingTexts())
    }

    @Test
    fun patternSectionMarksOnlyServicePatternTitleAsHeading() {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                PatternSection(
                    settings = TimerSettings(),
                    timer = null,
                    mutationsEnabled = true,
                    onSelectPhase = {},
                    onChangeDuration = { _, _ -> },
                    onSetAutoStart = {},
                    versionName = "1.0.0",
                )
            }
        }
        compose.onNodeWithText("Timer settings").assert(isHeading())
        compose.onNodeWithText("ROUTE").assertDoesNotExist()
        compose.onNodeWithText("Focus").assert(isHeading().not())
        compose.onNodeWithContentDescription("Auto-start breaks").assert(isHeading().not())
        assertEquals(listOf("Timer settings"), headingTexts())
    }

    @Test
    fun arrivalsViewsMarkTitleAndCompletedFocusAsHeadings() {
        val task = FocusTask("task-1", "Write release notes")
        val item = HistoryItem(
            id = "h-1",
            timerId = "t-1",
            phase = TimerPhase.Focus,
            status = TimerStatus.Completed,
            plannedDurationMs = 25 * 60_000L,
            elapsedMs = 25 * 60_000L,
            taskId = task.id,
            completedAt = "2026-01-01T12:00:00Z",
        )
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                Column {
                    HistoryTitle(count = 1, runLogLabel = R.string.run_log_this_device)
                    CompletedFocusBreakdown(history = listOf(item), tasks = listOf(task))
                    HistoryRow(item = item, taskTitle = task.title, showPending = false)
                }
            }
        }
        compose.onNodeWithText("Sessions").assert(isHeading())
        compose.onNodeWithText("Completed focus").assert(isHeading())
        compose.onNodeWithContentDescription("Completed focus summary.", substring = true)
            .assert(isHeading().not())
        assertEquals(listOf("Sessions", "Completed focus"), headingTexts())
    }

    @Test
    fun emptyCompletedFocusKeepsHeadingOutsideSummaryBody() {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                CompletedFocusBreakdown(history = emptyList(), tasks = emptyList())
            }
        }
        compose.onNodeWithText("Completed focus").assert(isHeading())
        compose.onNodeWithContentDescription("Completed focus summary. No completed focus sessions.")
            .assert(isHeading().not())
        assertEquals(listOf("Completed focus"), headingTexts())
    }

    @Test
    fun networkSectionWithoutRoomMarksSectionAndCardTitlesAsHeadings() {
        val state = AppState(
            ready = true,
            authStatus = AuthStatus.SignedOut,
            network = IrohNetworkState(mode = ReplicationMode.OFFLINE, status = IrohConnectionStatus.STOPPED),
        )
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                NetworkSection(
                    state = state,
                    enabled = true,
                    actions = noOpNetworkActions,
                    roomNameDraft = RoomNameDraftState(),
                    joinCode = "",
                    onJoinCodeChange = {},
                )
            }
        }
        compose.onNodeWithText("NETWORK ROUTE").assertDoesNotExist()
        compose.onNodeWithText("On device").assert(isHeading().not())
        compose.onNodeWithText("Create room").assert(isHeading().not())
        compose.onNodeWithText("Join room").assert(isHeading().not())
        compose.onNodeWithTag("crash_reporting_card").assert(isHeading().not())
        assertEquals(
            listOf(
                "Choose how to sync",
                "Route stopped",
                "Create a room",
                "Join a room",
                "PRIVACY & ACCESS",
            ),
            headingTexts(),
        )
    }

    @Test
    fun networkSectionWithRoomAndRecoveryMarksRecoveryStatusAndPassHeadings() {
        val state = AppState(
            ready = true,
            authStatus = AuthStatus.SignedOut,
            network = IrohNetworkState(
                mode = ReplicationMode.IROH,
                status = IrohConnectionStatus.LISTENING,
                roomId = "room-12345678-abcdef",
                roomName = "Platform nine",
                invite = "pomodorough1-test-invite",
                identityRecovery = IrohIdentityRecoveryKind.ENDPOINT_CORRUPTED,
            ),
        )
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                NetworkSection(
                    state = state,
                    enabled = true,
                    actions = noOpNetworkActions,
                    roomNameDraft = RoomNameDraftState(),
                    joinCode = "",
                    onJoinCodeChange = {},
                )
            }
        }
        compose.onNodeWithText("Sync now").assert(isHeading().not())
        compose.onNodeWithText("Leave room").assert(isHeading().not())
        compose.onNodeWithText("Share").assert(isHeading().not())
        compose.onNodeWithText("Refresh").assert(isHeading().not())
        assertEquals(
            listOf(
                "Choose how to sync",
                "Peer route identity needs repair",
                "Ready for peers",
                "Room pass",
                "PRIVACY & ACCESS",
            ),
            headingTexts(),
        )
    }

    private fun headingTexts(): List<String> = compose
        .onAllNodes(isHeading())
        .fetchSemanticsNodes()
        .map(SemanticsNode::spokenLabel)

    private companion object {
        val noOpNetworkActions = NetworkActions({}, {}, {}, {}, {}, {}, {}, {})
    }
}

private fun SemanticsNode.spokenLabel(): String =
    config.getOrNull(SemanticsProperties.Text)
        ?.joinToString("") { it.text }
        ?: config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(", ")
        ?: ""
