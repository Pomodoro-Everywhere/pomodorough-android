package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.test.core.app.ApplicationProvider
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.SyncStatus
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R55-AV32: the expanded Timer keeps what the compact Timer offers. Signed in,
 * a pull anywhere in the timer pane refreshes the account, its margins
 * included. Signed out, the header keeps Sign in and the Arrivals run log
 * keeps the local history. The class size is an unfolded Pixel Fold.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w841dp-h701dp-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExpandedTimerPaneAccountTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun pullFromTheTopEdgeOfTheTimerPaneRefreshes() = assertPullRefreshes { swipeDown() }

    @Test
    fun pullFromTheSideMarginOfTheTimerPaneRefreshes() = assertPullRefreshes {
        swipe(Offset(left + 1f, top + 1f), Offset(left + 1f, bottom), durationMillis = 300)
    }

    @Test
    @Config(qualifiers = "en-w1280dp-h800dp-land")
    fun tabletLandscapePullFromTheTopEdgeRefreshes() = assertPullRefreshes { swipeDown() }

    @Test
    @Config(qualifiers = "en-w840dp-h1280dp-port")
    fun expandedPortraitPullFromTheTopEdgeRefreshes() = assertPullRefreshes { swipeDown() }

    @Test
    fun signedOutTimerPaneDoesNotRefresh() {
        var refreshCalls = 0
        render(AppState(ready = true, authStatus = AuthStatus.SignedOut)) { refreshCalls += 1 }
        assertTwoPanes()
        compose.onNode(hasTestTag(PullToRefreshTag)).assertDoesNotExist()
        compose.onRoot().performTouchInput { swipeDown() }
        compose.waitForIdle()
        assertEquals(0, refreshCalls)
    }

    @Test
    fun signedOutExpandedPanesKeepSignInAndLocalHistory() {
        render(signedOutWithQueuedHistory())
        assertTwoPanes()
        compose.onNode(hasText(string(R.string.sign_in))).assertExists()

        openArrivals()
        compose.onNode(hasText(string(R.string.recent_arrivals))).assertExists()
        compose.onNode(hasTestTag(TrailingPaneTag)).performScrollToNode(completedFocusRow)
        compose.onNode(completedFocusRow and hasAnyAncestor(hasTestTag(TrailingPaneTag))).assertExists()
        compose.onNode(hasText("Focus · queued")).assertDoesNotExist()
        compose.onNode(hasText(string(R.string.sign_in))).assertExists()
    }

    private fun assertPullRefreshes(gesture: TouchInjectionScope.() -> Unit) {
        var refreshCalls = 0
        render(AppState(ready = true, authStatus = AuthStatus.SignedIn)) { refreshCalls += 1 }
        assertTwoPanes()
        compose.onNode(hasTestTag(PullToRefreshTag) and hasAnyAncestor(hasTestTag(LeadingPaneTag)))
            .performTouchInput(gesture)
        compose.waitUntil(timeoutMillis = 5_000) { refreshCalls == 1 }
    }

    private fun assertTwoPanes() {
        assertEquals("leading panes", 1, count(hasTestTag(LeadingPaneTag)))
        assertEquals("trailing panes", 1, count(hasTestTag(TrailingPaneTag)))
    }

    private fun signedOutWithQueuedHistory() = AppState(
        ready = true,
        authStatus = AuthStatus.SignedOut,
        history = listOf(
            HistoryItem(
                id = "local-history",
                timerId = "timer-local-history",
                commandId = "command-local-history",
                phase = TimerPhase.Focus,
                status = TimerStatus.Completed,
                plannedDurationMs = 1_500_000,
                completedAt = "2026-01-01T00:25:00Z",
                endedAt = "2026-01-01T00:25:00Z",
                pending = true,
            ),
        ),
        syncStatus = SyncStatus.Queued,
        pendingCount = 2,
        deviceId = "device-local",
    )

    private fun render(state: AppState, onRefresh: () -> Unit = {}) {
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                PomodoroughScreen(
                    state = state, onSignIn = {}, onLogout = {}, onResetLocalAccount = {}, onRefresh = onRefresh,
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

    // A short rail scrolls its destinations; a tall rail does not.
    private fun openArrivals() {
        val target = hasText(string(MainTab.Arrivals.labelRes)) and isTab
        if (count(hasTestTag(RailListTag)) == 1) compose.onNode(hasTestTag(RailListTag)).performScrollToNode(target)
        compose.onNode(target).performClick()
        compose.waitForIdle()
    }

    private fun count(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().size

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private val completedFocusRow = hasContentDescription("Focus, Completed", substring = true)

    private fun string(id: Int): String = ApplicationProvider.getApplicationContext<Application>().getString(id)

    private companion object {
        const val PullToRefreshTag = "timer_pull_to_refresh"
    }
}
