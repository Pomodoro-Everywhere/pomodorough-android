package me.egigoka.pomodorough.ui

import android.app.Application
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.CoreThreadWorkspace
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R55-AV16: while startup projects the workspace off the main thread, the screen shows the
 * loading state and no timer control, so a tap cannot reach a workspace that is not loaded yet.
 * The first projection replaces the loading state with the timer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R55AV16StartupLoadingScreenTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val workspace = CoreThreadWorkspace()

    @After
    fun tearDown() = workspace.close()

    @Test
    fun theScreenShowsLoadingUntilTheFirstProjectionAndThenTheTimer() {
        val repository = workspace.newProcess()
        workspace.blockNext("projection.apply.v2")
        PomodoroughViewModel(repository)
        compose.setContent {
            // createComposeRule() defaults to UnconfinedTestDispatcher; collect on Dispatchers.Main
            // so StateFlow emissions from Dispatchers.IO never drive ViewRootImpl off the main thread.
            val state by repository.state.collectAsState(context = Dispatchers.Main)
            Screen(state)
        }

        assertTrue("startup must reach Core off the main thread", workspace.awaitBlocked())
        compose.onNodeWithText(context.getString(R.string.loading_your_timer)).assertIsDisplayed()
        assertFalse("no timer control while loading", startControlShown())

        workspace.releaseBlocked()
        compose.waitUntil(TimeoutMs) { repository.state.value.ready }
        compose.waitUntil(TimeoutMs) { startControlShown() }
        compose.onNodeWithText(context.getString(R.string.loading_your_timer)).assertDoesNotExist()
        assertEquals(emptyList<String>(), workspace.mainThreadOperations.toList())
    }

    private fun startControlShown() = compose
        .onAllNodesWithText(context.getString(R.string.start_phase, "focus"))
        .fetchSemanticsNodes().isNotEmpty()

    @Composable
    private fun Screen(state: AppState) = PomodoroughTheme {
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

    private companion object {
        const val TimeoutMs = 30_000L
    }
}
