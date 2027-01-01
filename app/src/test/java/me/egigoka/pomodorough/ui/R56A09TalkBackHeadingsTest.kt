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
    fun todayTopBarMarksOnlyTodayAsHeading() {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                TodayTopBar(LocalDayKey.current(), onOpenSettings = {})
            }
        }
        compose.onNodeWithText("Today").assert(isHeading())
        compose.onNodeWithContentDescription("Settings").assert(isHeading().not())
        assertEquals(listOf("Today"), headingTexts())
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
