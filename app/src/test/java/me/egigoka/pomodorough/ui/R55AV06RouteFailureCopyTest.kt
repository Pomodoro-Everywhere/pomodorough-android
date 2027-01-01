package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.iroh.IrohConnectionStatus
import me.egigoka.pomodorough.data.iroh.IrohNetworkState
import me.egigoka.pomodorough.data.iroh.IrohRouteFailure
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** R55-AV06: the route card names each typed failure from the string catalog. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en")
class R55AV06RouteFailureCopyTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun eachFailureHasItsOwnCatalogSentence() {
        val expected = mapOf(
            IrohRouteFailure.ROUTE_CHANGE to "The route could not be changed. Try again.",
            IrohRouteFailure.ROOM_CREATE to "The room could not be created. Try again.",
            IrohRouteFailure.ROOM_JOIN to "The room could not be joined. Try again.",
            IrohRouteFailure.OUTDATED_INVITE to "This invite came from an older version of Pomodorough. Update the other device and create a new invite.",
            IrohRouteFailure.ROOM_LEAVE to "The room could not be left. Try again.",
            IrohRouteFailure.INVITE_REFRESH to "The room invite could not be refreshed. Try again.",
            IrohRouteFailure.SAVED_OPERATIONS_RECOVERY to "Saved room changes could not be recovered.",
            IrohRouteFailure.ENDPOINT_START to "The peer route could not start. Try again.",
            IrohRouteFailure.ENDPOINT_TICKET to "The peer route address could not be created. Try again.",
            IrohRouteFailure.PEER_SYNC to "Sync with peers could not be completed. Try again.",
            IrohRouteFailure.SAVED_PEERS_READ to "Saved peers could not be read.",
            IrohRouteFailure.PEER_ACCEPT_STOPPED to "This device stopped accepting peers.",
        )
        assertEquals(IrohRouteFailure.entries.toSet(), expected.keys)
        IrohRouteFailure.entries.forEach { failure ->
            val text = string(routeFailureDescription(failure))
            assertEquals(failure.name, expected.getValue(failure), text)
            assertFalse(failure.name, text.contains("iroh", ignoreCase = true))
        }
    }

    @Test
    fun cardShowsTheFailureUntilTheRouteRecovers() {
        val network = mutableStateOf(
            IrohNetworkState(
                mode = ReplicationMode.CENTRALIZED,
                status = IrohConnectionStatus.UNAVAILABLE,
                failure = IrohRouteFailure.ROUTE_CHANGE,
            ),
        )
        render { network.value }
        val failureText = string(R.string.route_failure_route_change)
        compose.onNodeWithText(failureText, useUnmergedTree = true).assertExists()

        network.value = IrohNetworkState(mode = ReplicationMode.CENTRALIZED)
        compose.waitForIdle()
        compose.onNodeWithText(failureText, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(string(R.string.no_peer_endpoint_is_running), useUnmergedTree = true)
            .assertExists()
    }

    private fun render(network: () -> IrohNetworkState) {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                NetworkSection(
                    AppState(authStatus = AuthStatus.SignedOut, network = network()), true,
                    NetworkActions({}, {}, {}, {}, {}, {}, {}, {}),
                    RoomNameDraftState(), "", {},
                    joinInviteFailed = false,
                )
            }
        }
    }

    private fun string(id: Int): String =
        ApplicationProvider.getApplicationContext<Application>().getString(id)
}
