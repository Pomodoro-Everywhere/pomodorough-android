package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.iroh.IrohNetworkState
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** AND-16: a join that opened no room says so under the invite field. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en")
class JoinInviteFailureUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun preparedRoomKeepsInviteThroughRollbackUntilSuccessfulRetry() {
        val offline = IrohNetworkState(mode = ReplicationMode.OFFLINE)
        val prepared = offline.copy(roomId = "room-test0001", transitioning = true)
        val network = androidx.compose.runtime.mutableStateOf(offline)
        val edits = mutableListOf<String>()
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                NetworkSection(
                    AppState(authStatus = AuthStatus.SignedOut, network = network.value), true,
                    NetworkActions({}, {}, {}, {}, {}, {}, {}, {}),
                    RoomNameDraftState(), "pomodorough1.retry", { edits.add(it) },
                    joinInviteFailed = false,
                )
            }
        }
        compose.runOnIdle { network.value = prepared }
        compose.runOnIdle { network.value = offline }
        compose.runOnIdle { assertEquals(emptyList<String>(), edits) }
        compose.runOnIdle { network.value = prepared.copy(mode = ReplicationMode.IROH, transitioning = false) }
        compose.runOnIdle { assertEquals(listOf(""), edits) }
    }

    @Test
    fun failedJoinShowsTheFailureUnderTheInvite() {
        render(joinInviteFailed = true)
        compose.onNodeWithText(string(R.string.room_invite_join_failed), useUnmergedTree = true).assertExists()
    }

    @Test
    fun failureCopyCoversAValidInviteThatCouldNotConnect() = assertFailureCopyNamesBothCauses()

    // The app ships no French catalog, so French resolves to the default `values` catalog.
    @Test
    @Config(qualifiers = "fr")
    fun defaultCatalogFailureCopyCoversAValidInviteThatCouldNotConnect() = assertFailureCopyNamesBothCauses()

    private fun assertFailureCopyNamesBothCauses() {
        // R55-AV28AV29 VL2: a complete invite can fail at bind time, so the copy names both causes.
        assertEquals(
            "This invite did not open a room. Check the invite and your connection, then try again.",
            string(R.string.room_invite_join_failed),
        )
    }

    @Test
    fun untriedInviteShowsNoFailure() {
        render(joinInviteFailed = false)
        compose.onNodeWithText(string(R.string.room_invite_join_failed), useUnmergedTree = true).assertDoesNotExist()
    }

    private fun render(joinInviteFailed: Boolean) {
        val state = AppState(
            authStatus = AuthStatus.SignedOut,
            network = IrohNetworkState(mode = ReplicationMode.OFFLINE),
        )
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                NetworkSection(
                    state, true,
                    NetworkActions({}, {}, {}, {}, {}, {}, {}, {}),
                    RoomNameDraftState(), "pomodorough1:broken", {},
                    joinInviteFailed = joinInviteFailed,
                )
            }
        }
    }

    private fun string(id: Int): String =
        ApplicationProvider.getApplicationContext<Application>().getString(id)
}
