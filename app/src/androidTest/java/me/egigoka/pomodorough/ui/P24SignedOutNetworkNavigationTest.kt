package me.egigoka.pomodorough.ui

import android.content.res.Configuration
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.iroh.IrohNetworkState
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class P24SignedOutNetworkNavigationTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var state by mutableStateOf(
        AppState(
            ready = true,
            authStatus = AuthStatus.SignedOut,
            network = IrohNetworkState(mode = ReplicationMode.OFFLINE),
        ),
    )
    private var joinInviteDraft by mutableStateOf("")
    private val createdRooms = mutableListOf<String>()
    private val joinedInvites = mutableListOf<String>()
    private val accountCalls = mutableListOf<String>()
    private var signInCalls = 0
    private var hostView: View? = null
    private var keyboard: SoftwareKeyboardController? = null

    @Test
    fun signedOutCreatesRoomAtNormalFont() {
        assertSignedOutCreateRoom(1f)
    }

    @Test
    fun signedOutCreatesRoomAtDoubleFont() {
        assertSignedOutCreateRoom(2f)
    }

    @Test
    fun signedOutJoinsRoomAtNormalFont() {
        assertSignedOutJoinRoom(1f)
    }

    @Test
    fun signedOutJoinsRoomAtDoubleFont() {
        assertSignedOutJoinRoom(2f)
    }

    @Test
    fun networkPreservesTabsAndAccountRestrictionsAtNormalFont() {
        assertTabsAndAccountRestrictions(1f)
    }

    @Test
    fun networkPreservesTabsAndAccountRestrictionsAtDoubleFont() {
        assertTabsAndAccountRestrictions(2f)
    }

    private fun assertSignedOutCreateRoom(fontScale: Float) {
        openSignedOutNetwork(fontScale)
        val roomName = "Independent focus room"
        scrollSettingsTo(hasContentDescription(label(R.string.room_name_optional)))
            .assertIsDisplayed().performTextInput(roomName)
        closeIme()
        scrollSettingsTo(actionMatcher(R.string.create_iroh_room))
            .assertIsDisplayed().assertIsEnabled().performClick()
        assertSignedOutAccountRestrictions()
        composeRule.runOnIdle {
            assertEquals(listOf(roomName), createdRooms)
            assertEquals(emptyList<String>(), joinedInvites)
            assertEquals(emptyList<String>(), accountCalls)
            assertEquals(0, signInCalls)
        }
    }

    private fun assertSignedOutJoinRoom(fontScale: Float) {
        openSignedOutNetwork(fontScale)
        scrollSettingsTo(actionMatcher(R.string.join_room)).assertIsNotEnabled().performClick()
        val inviteMatcher = hasContentDescription(label(R.string.room_invite))
        scrollSettingsTo(inviteMatcher).assertIsDisplayed().performTextInput("   ")
        closeIme()
        scrollSettingsTo(actionMatcher(R.string.join_room)).assertIsNotEnabled().performClick()
        composeRule.runOnIdle { assertEquals(emptyList<String>(), joinedInvites) }
        val invite = "pomodorough1:p24-signed-out-callback-witness"
        scrollSettingsTo(inviteMatcher).performTextReplacement(invite)
        closeIme()
        scrollSettingsTo(actionMatcher(R.string.join_room))
            .assertIsDisplayed().assertIsEnabled().performClick()
        assertSignedOutAccountRestrictions()
        composeRule.runOnIdle {
            assertEquals(listOf(invite), joinedInvites)
            assertEquals(emptyList<String>(), createdRooms)
            assertEquals(emptyList<String>(), accountCalls)
            assertEquals(0, signInCalls)
        }
    }

    private fun assertTabsAndAccountRestrictions(fontScale: Float) {
        openSignedOutNetwork(fontScale)
        composeRule.runOnIdle { state = state.copy(pendingCount = 2) }
        composeRule.onNodeWithTag(SettingsScreenTag).performScrollToIndex(0)
        assertSignedOutAccountRestrictions()
        composeRule.runOnIdle { state = state.copy(authStatus = AuthStatus.SignedIn) }
        scrollSettingsTo(actionMatcher(R.string.sign_out)).assertIsEnabled()
        scrollSettingsTo(actionMatcher(R.string.delete_account)).assertIsEnabled()
        composeRule.runOnIdle { state = state.copy(authStatus = AuthStatus.SignedOut) }
        assertSignedOutAccountRestrictions()
        val accountSignIn = actionMatcher(R.string.sign_in) and !hasText(label(R.string.cloud))
        scrollSettingsTo(accountSignIn).assertIsDisplayed().performClick()
        composeRule.runOnIdle {
            assertEquals(1, signInCalls)
            assertEquals(emptyList<String>(), accountCalls)
            assertEquals(emptyList<String>(), createdRooms)
            assertEquals(emptyList<String>(), joinedInvites)
        }
    }

    private fun closeIme() {
        composeRule.waitForIdle()
        runCatching { composeRule.waitUntil(timeoutMillis = 300) { imeVisible() } }
        composeRule.runOnUiThread { checkNotNull(keyboard).hide() }
        composeRule.waitUntil(timeoutMillis = 5_000) { !imeVisible() }
        composeRule.waitForIdle()
    }

    private fun imeVisible(): Boolean = composeRule.runOnUiThread {
        val insets = checkNotNull(hostView).let(ViewCompat::getRootWindowInsets)
        insets?.isVisible(WindowInsetsCompat.Type.ime()) == true
    }

    private fun openSignedOutNetwork(fontScale: Float) {
        setScreen(fontScale)
        assertSignedOutAccountRestrictions()
        composeRule.onNodeWithTag(SettingsButtonTag).performClick()
        scrollSettingsTo(hasText(label(R.string.choose_where_time_travels))).assertIsDisplayed()
    }

    private fun scrollSettingsTo(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        composeRule.onNodeWithTag(SettingsScreenTag).performScrollToNode(matcher)
        return composeRule.onNode(matcher)
    }

    private fun assertSignedOutAccountRestrictions() {
        listOf(
            R.string.sign_out,
            R.string.delete_account,
            R.string.reset_local_account,
            R.string.open_network_routes,
        ).forEach { labelRes ->
            composeRule.onNode(hasText(label(labelRes)) or hasContentDescription(label(labelRes)))
                .assertDoesNotExist()
        }
    }

    private fun actionMatcher(labelRes: Int): SemanticsMatcher =
        (hasText(label(labelRes)) or hasContentDescription(label(labelRes))) and hasClickAction()

    private fun label(labelRes: Int): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(labelRes)

    private fun setScreen(fontScale: Float) {
        composeRule.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply { this.fontScale = fontScale }
            val density = Density(LocalDensity.current.density, fontScale)
            val view = LocalView.current
            val keyboardController = LocalSoftwareKeyboardController.current
            SideEffect {
                hostView = view
                keyboard = keyboardController
            }
            CompositionLocalProvider(LocalConfiguration provides configuration, LocalDensity provides density) {
                PomodoroughTheme {
                    PomodoroughScreen(
                        state = state,
                        onSignIn = { signInCalls += 1 },
                        onLogout = { accountCalls += "logout" },
                        onResetLocalAccount = { accountCalls += "reset" },
                        onRefresh = {}, onToggleTimer = {}, onFinishTimer = {}, onCancelTimer = {},
                        onSelectPhase = {}, onChangeDuration = { _, _ -> },
                        onSetAutoStart = {}, onSelectTask = {},
                        onAddTask = { _, result -> result(true) }, onDeleteTask = {},
                        onResolveHistory = {}, onRecoverHistoryResolution = {},
                        onConfirmAccountSwitch = {}, onCancelAccountSwitch = {},
                        onDismissConflict = {}, onDismissNotice = {}, onSetReplicationMode = {},
                        onCreateIrohRoom = { createdRooms += it }, onJoinIrohRoom = { joinedInvites += it },
                        onLeaveIrohRoom = {}, onRefreshIrohInvite = {}, onSyncIrohNow = {},
                        onShareIrohInvite = {},
                        onRetryStartup = {},
                        onDeleteAccount = { accountCalls += "delete" },
                        onOpenPrivacy = { accountCalls += "privacy" },
                        joinInviteDraft = joinInviteDraft,
                        onJoinInviteChange = { joinInviteDraft = it },
                    )
                }
            }
        }
    }
}
