package me.egigoka.pomodorough.ui

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.disableAccessibilityChecks
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AccountSwitchState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.BootstrapStrategy
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.DurationsMs
import me.egigoka.pomodorough.data.HistoryResolutionState
import me.egigoka.pomodorough.data.WorkspacePreview
import me.egigoka.pomodorough.data.ResolutionRecovery
import me.egigoka.pomodorough.data.SyncStatus
import me.egigoka.pomodorough.data.TaskDailySummary
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.iroh.IrohNetworkState
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import me.egigoka.pomodorough.integration.testHistory
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class PomodoroughScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var originalLocale: Locale

    @Before
    fun useDeterministicEnglishLocale() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
    }

    @After
    fun restoreLocale() {
        Locale.setDefault(originalLocale)
    }

    @Test
    fun resolutionConfirmationsWarnAndCancelHasNoSideEffect() {
        var resolved: BootstrapStrategy? = null
        setScreen(
            AppState(
                ready = true,
                authStatus = AuthStatus.SignedIn,
                syncStatus = SyncStatus.Conflict,
                historyResolution = HistoryResolutionState(
                    2, 3,
                    localPreview = WorkspacePreview(1, DurationsMs(), false),
                    remotePreview = WorkspacePreview(2, DurationsMs(), true),
                ),
            ),
            onResolve = { resolved = it },
        )

        composeRule.onNodeWithText("This device · Tasks 1 · Sessions 2").assertExists()
        composeRule.onNodeWithText("Account · Tasks 2 · Sessions 3").assertExists()
        composeRule.onNodeWithText("Use this device").performClick()
        composeRule.onNodeWithText(
            "Account timer, history, tasks, settings, and queued changes will be replaced by this device's data. This cannot be undone.",
        ).assertExists()
        composeRule.onNodeWithContentDescription("Cancel history choice").performClick()

        assertNull(resolved)
        composeRule.onNodeWithText("Choose synchronized state").assertExists()

        composeRule.onNodeWithText("Keep both").performClick()
        composeRule.onNodeWithText(
            "Queued local changes will be merged into account data. Conflicts or rejected changes are possible.",
        ).assertExists()
        composeRule.onNode(hasText("Confirm merge") and hasClickAction()).performClick()

        assertEquals(BootstrapStrategy.Merge, resolved)
    }

    @Test
    fun signedOutStateStillShowsLocalTimerHistoryAndSignIn() {
        setScreen(
            AppState(
                ready = true,
                authStatus = AuthStatus.SignedOut,
                history = listOf(testHistory("local-history", TimerPhase.Focus).copy(pending = true)),
                syncStatus = SyncStatus.Queued,
                pendingCount = 2,
                deviceId = "device-local",
            ),
        )

        composeRule.onNodeWithText("Start focus").assertExists()
        // DESIGN §4: a calm local queue says nothing on the main screen.
        composeRule.onNodeWithText("Saved on this device").assertDoesNotExist()
        composeRule.onNodeWithText("Local clock · sign in to sync").assertDoesNotExist()
        composeRule.onNodeWithTag(TodayMountainsStripTag).performClick()
        composeRule.onNodeWithTag(MountainsScreenTag).assertExists()
        composeRule.onNodeWithTag(RouteBackButtonTag).performClick()
        composeRule.onNodeWithTag(SettingsButtonTag).performClick()
        val signInMatcher = hasText("Sign in") and hasClickAction() and !hasText("Cloud")
        composeRule.onNodeWithTag(SettingsScreenTag).performScrollToNode(signInMatcher)
        composeRule.onNode(signInMatcher).assertExists()
    }

    @Test
    fun corruptLocalAccountOffersOnlyConfirmedResetAction() {
        var resetCalls = 0
        setScreen(
            AppState(
                ready = true,
                authStatus = AuthStatus.SignedOut,
                localAccountResetRequired = true,
                syncStatus = SyncStatus.Conflict,
                historyResolution = HistoryResolutionState(
                    localHistoryCount = 0,
                    remoteHistoryCount = 0,
                    corrupted = true,
                ),
                conflict = "Persisted timer state is corrupted.",
            ),
            onResetLocalAccount = { resetCalls += 1 },
        )

        composeRule.onNodeWithText("Sign in").assertDoesNotExist()
        composeRule.onNodeWithText("Start focus").assertIsNotEnabled()
        composeRule.onNodeWithTag(SyncAttentionBadgeTag, useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag(SettingsButtonTag).performClick()
        val resetMatcher = hasText("Reset local account") and hasClickAction()
        composeRule.onNodeWithTag(SettingsScreenTag).performScrollToNode(resetMatcher)
        composeRule.onNodeWithText("Sign in").assertDoesNotExist()
        composeRule.onNode(resetMatcher).performClick()
        composeRule.onNodeWithText("Reset local account data?").assertExists()
        composeRule.onNodeWithText(
            "Local credentials and this device’s corrupt synchronized timer data, history, tasks, settings, and queued changes will be permanently removed. Remote account data stays unchanged.",
        ).assertExists()
        assertEquals(0, resetCalls)

        composeRule.onNodeWithText("Cancel").performClick()
        assertEquals(0, resetCalls)
        composeRule.onNode(resetMatcher).performClick()
        composeRule.onNodeWithText("Reset and sign out").performClick()

        assertEquals(1, resetCalls)
    }

    @Test
    fun pullToRefreshIsUnavailableWhileSignedOut() {
        var refreshCalls = 0
        setScreen(
            AppState(ready = true, authStatus = AuthStatus.SignedOut),
            onRefresh = { refreshCalls += 1 },
        )

        composeRule.onRoot().performTouchInput { swipeDown() }
        assertEquals(0, refreshCalls)
    }

    @Test
    fun pullToRefreshIsAvailableWhileSignedIn() {
        var refreshCalls = 0
        setScreen(
            AppState(ready = true, authStatus = AuthStatus.SignedIn),
            onRefresh = { refreshCalls += 1 },
        )
        composeRule.onNodeWithTag("timer_pull_to_refresh").performTouchInput { swipeDown() }

        composeRule.waitUntil(timeoutMillis = 5_000) { refreshCalls == 1 }
    }

    @Test
    fun loadingDisablesTimerAndDurationMutations() {
        setScreen(AppState(ready = true, authStatus = AuthStatus.Loading))

        composeRule.onNodeWithText("Start focus").assertIsNotEnabled()
        composeRule.onNode(hasText("Settings") or hasContentDescription("Settings")).performClick()
        composeRule.onNodeWithContentDescription("Increase Focus duration").assertIsNotEnabled()
    }

    @Test
    fun completedTimerShowsPrimaryActionOnly() {
        var toggleCalls = 0
        setScreen(
            AppState(
                ready = true,
                authStatus = AuthStatus.SignedIn,
                timer = CanonicalTimer(
                    id = "timer-1",
                    phase = TimerPhase.Focus,
                    status = TimerStatus.Completed,
                    plannedDurationMs = 25 * 60_000L,
                    elapsedAtAnchorMs = 25 * 60_000L,
                    anchorAt = "2026-08-04T09:00:00Z",
                ),
            ),
            onToggleTimer = { toggleCalls += 1 },
        )

        composeRule.onNodeWithText("Start focus").performClick()

        assertEquals(1, toggleCalls)
        composeRule.onNodeWithText("Dismiss").assertDoesNotExist()
        composeRule.onNodeWithText("Stop sound").assertDoesNotExist()
        composeRule.onNodeWithText("Cancel").assertDoesNotExist()
        composeRule.onNodeWithText("Finish").assertDoesNotExist()
    }

    @Test
    fun completedTimerWithActiveAlertStopsSound() {
        var stopSoundCalls = 0
        setScreen(
            AppState(
                ready = true,
                authStatus = AuthStatus.SignedIn,
                timer = CanonicalTimer(
                    id = "timer-alert",
                    phase = TimerPhase.Focus,
                    status = TimerStatus.Completed,
                    plannedDurationMs = 25 * 60_000L,
                    elapsedAtAnchorMs = 25 * 60_000L,
                    anchorAt = "2026-08-04T09:00:00Z",
                ),
                completionAlertTimerId = "timer-alert",
            ),
            onStopSound = { stopSoundCalls += 1 },
        )

        composeRule.onNodeWithText("Stop sound").performClick()

        assertEquals(1, stopSoundCalls)
        composeRule.onNodeWithText("Dismiss").assertDoesNotExist()
    }

    @Test
    fun taskRowHasOneSpokenSummaryAndSeparateDeleteAction() {
        val task = FocusTask(id = "task-1", title = "Accessibility audit")
        setScreen(
            AppState(
                ready = true,
                authStatus = AuthStatus.SignedIn,
                tasks = listOf(task),
                knownTasks = listOf(task),
                history = listOf(
                    testHistory("hist-1", TimerPhase.Focus).copy(taskId = task.id),
                    testHistory("hist-2", TimerPhase.Focus).copy(taskId = task.id),
                ),
                taskSummaries = listOf(
                    TaskDailySummary(
                        task = task,
                        finishedPomodoros = 2,
                        timeSpentMs = 25 * 60_000L,
                    ),
                ),
            ),
        )

        val taskRow = hasTestTag(LaterRowTagPrefix + task.id)
        val moreActions = hasContentDescription("More actions for Accessibility audit")
        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(taskRow)
        composeRule.onNodeWithText("Accessibility audit").assertExists()
        composeRule.onNodeWithContentDescription("2 finished").assertExists()
        composeRule.onNodeWithText("Accessibility audit").performClick()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(moreActions)
        composeRule.onNode(moreActions).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Delete").assertExists()
    }

    @Test
    fun noticeIsOnePoliteDismissibleElement() {
        var dismissCalls = 0
        setScreen(
            AppState(
                ready = true,
                authStatus = AuthStatus.SignedOut,
                notice = "Network unavailable",
            ),
            onDismissNotice = { dismissCalls += 1 },
        )

        composeRule.onNodeWithContentDescription("Heads up. Network unavailable")
            .performSemanticsAction(SemanticsActions.OnClick)

        assertEquals(1, dismissCalls)
        composeRule.onNodeWithText("Heads up").assertDoesNotExist()
    }

    @Test
    fun readyScreenPassesPlatformAccessibilityChecks() {
        val task = FocusTask(id = "task-1", title = "Accessibility audit")
        setScreen(
            AppState(
                ready = true,
                authStatus = AuthStatus.SignedIn,
                tasks = listOf(task),
                knownTasks = listOf(task),
                taskSummaries = listOf(TaskDailySummary(task, 2, 25 * 60_000L)),
            ),
        )

        composeRule.enableAccessibilityChecks()
        try {
            composeRule.onRoot().tryPerformAccessibilityChecks()
        } finally {
            composeRule.disableAccessibilityChecks()
        }
    }

    @Test
    fun primaryControlsMeetMinimumTouchTargetSize() {
        val task = FocusTask(id = "task-1", title = "Accessibility audit")
        setScreen(
            AppState(
                ready = true,
                authStatus = AuthStatus.SignedIn,
                tasks = listOf(task),
                knownTasks = listOf(task),
                taskSummaries = listOf(TaskDailySummary(task, 0, 0)),
            ),
        )

        composeRule.onNode(hasText("Start focus") and hasClickAction())
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithTag(TodayMountainsStripTag)
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithTag(SettingsButtonTag)
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)

        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag(LaterRowTagPrefix + task.id))
        composeRule.onNodeWithText("Accessibility audit").performClick()
        composeRule.onNodeWithContentDescription("More actions for Accessibility audit")
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithText("Delete")
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithText("Delete").performClick()

        composeRule.onNodeWithTag(SettingsButtonTag).performClick()
        composeRule.onNodeWithTag(RouteBackButtonTag)
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Decrease Focus duration")
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Increase Focus duration")
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
    }

    @Test
    fun navigationDestinationsHaveOneSemanticTargetEach() {
        setScreen(AppState(ready = true, authStatus = AuthStatus.SignedIn))

        listOf("Settings", "Open mountains").forEach { label ->
            composeRule.onAllNodes(hasText(label) or hasContentDescription(label))
                .assertCountEquals(1)
        }
        composeRule.onNodeWithTag(TodayMountainsStripTag).performClick()
        composeRule.onNodeWithTag(MountainsScreenTag).assertExists()
        composeRule.onAllNodes(hasContentDescription("Back")).assertCountEquals(1)
        composeRule.onNodeWithTag(RouteBackButtonTag).performClick()

        composeRule.onNodeWithTag(SettingsButtonTag).performClick()
        composeRule.onNodeWithTag(SettingsScreenTag).assertExists()
        composeRule.onAllNodes(hasContentDescription("Back")).assertCountEquals(1)
    }

    @Test
    fun networkNavigationShowsModesPrivacyAndJoinAction() {
        var selectedMode: ReplicationMode? = null
        var joined: String? = null
        var network by mutableStateOf(
            IrohNetworkState(
                mode = ReplicationMode.OFFLINE,
                roomId = "saved-room-id",
            ),
        )
        composeRule.setContent {
            PomodoroughTheme {
                PomodoroughScreen(
                    state = AppState(
                        ready = true,
                        authStatus = AuthStatus.SignedIn,
                        network = network,
                    ),
                    onSignIn = {},
                    onLogout = {},
                    onResetLocalAccount = {},
                    onRefresh = {},
                    onToggleTimer = {},
                    onFinishTimer = {},
                    onCancelTimer = {},
                    onSelectPhase = {},
                    onChangeDuration = { _, _ -> },
                    onSetAutoStart = {},
                    onSelectTask = {},
                    onAddTask = { _, result -> result(true) },
                    onDeleteTask = {},
                    onResolveHistory = {},
                    onRecoverHistoryResolution = {},
                    onConfirmAccountSwitch = {},
                    onCancelAccountSwitch = {},
                    onDismissConflict = {},
                    onDismissNotice = {},
                    onSetReplicationMode = { selectedMode = it },
                    onCreateIrohRoom = {},
                    onJoinIrohRoom = { joined = it },
                    onLeaveIrohRoom = {},
                    onRefreshIrohInvite = {},
                    onSyncIrohNow = {},
                    onShareIrohInvite = {},
                    onRetryStartup = {},
                )
            }
        }

        composeRule.onNodeWithTag(SettingsButtonTag).performClick()
        composeRule.onNodeWithTag(SettingsScreenTag).performScrollToNode(hasText("Room"))
        composeRule.onNodeWithText("Room").performClick()
        assertEquals(ReplicationMode.IROH, selectedMode)
        composeRule.runOnIdle {
            network = IrohNetworkState(mode = ReplicationMode.OFFLINE)
        }
        val privacyMatcher = hasText("Room invites grant full read and write access.", substring = true)
        composeRule.onNodeWithTag(SettingsScreenTag).performScrollToNode(privacyMatcher)
        composeRule.onNode(privacyMatcher).assertExists()
        val inviteMatcher = hasContentDescription("Room invite")
        composeRule.onNodeWithTag(SettingsScreenTag).performScrollToNode(inviteMatcher)
        composeRule.onNode(inviteMatcher).performClick()
        val joinMatcher = hasText("Join room")
        composeRule.onNodeWithTag(SettingsScreenTag).performScrollToNode(joinMatcher)
        composeRule.onNode(joinMatcher).assertIsNotEnabled()
        assertNull(joined)
    }

    @Test
    fun signingInDisablesMutationsAndSavedChoiceSignInButton() {
        setScreen(
            AppState(
                ready = true,
                authStatus = AuthStatus.SigningIn,
                historyResolution = HistoryResolutionState(
                    localHistoryCount = 1,
                    remoteHistoryCount = 0,
                    pendingStrategy = BootstrapStrategy.ReplaceRemote,
                    requestId = "request-1",
                ),
            ),
        )

        composeRule.onNodeWithText("Start focus").assertIsNotEnabled()
        composeRule.onNode(hasText("Signing in to retry...") and hasClickAction()).assertIsNotEnabled()
    }

    @Test
    fun savedChoiceSignInActionIsEnabledOnlyWhenSignedOut() {
        var signInCalls = 0
        setScreen(
            AppState(
                ready = true,
                authStatus = AuthStatus.SignedOut,
                historyResolution = HistoryResolutionState(
                    localHistoryCount = 1,
                    remoteHistoryCount = 0,
                    pendingStrategy = BootstrapStrategy.ReplaceRemote,
                    requestId = "request-1",
                ),
            ),
            onSignIn = { signInCalls += 1 },
        )

        composeRule.onNodeWithText("Sign in to retry").performClick()

        assertEquals(1, signInCalls)
    }

    @Test
    fun corruptedResolutionOffersMetadataOnlyRepreview() {
        var recoverCalls = 0
        setScreen(
            AppState(
                ready = true,
                authStatus = AuthStatus.SignedIn,
                historyResolution = HistoryResolutionState(
                    localHistoryCount = 1,
                    remoteHistoryCount = 1,
                    corrupted = true,
                    recovery = ResolutionRecovery.Repreview,
                ),
            ),
            onRecover = { recoverCalls += 1 },
        )

        composeRule.onNodeWithText("Discard request and re-check").performClick()

        assertEquals(1, recoverCalls)
    }

    @Test
    fun oversizedResolutionRequiresKeepRemoteConfirmation() {
        var resolved: BootstrapStrategy? = null
        setScreen(
            AppState(
                ready = true,
                authStatus = AuthStatus.SignedIn,
                historyResolution = HistoryResolutionState(
                    localHistoryCount = 1,
                    remoteHistoryCount = 1,
                    corrupted = true,
                    recovery = ResolutionRecovery.KeepRemote,
                ),
            ),
            onResolve = { resolved = it },
        )

        composeRule.onNodeWithText("Review account history").performClick()
        composeRule.onNodeWithText(
            "This device's timer, history, tasks, settings, and queued changes will be replaced by account data. This cannot be undone.",
        ).assertExists()
        composeRule.onNode(hasText("Confirm account history") and hasClickAction()).performClick()

        assertEquals(BootstrapStrategy.KeepRemote, resolved)
    }

    @Test
    fun differentAccountDialogRequiresExplicitSafeChoice() {
        var confirmCalls = 0
        var cancelCalls = 0
        setScreen(
            AppState(
                ready = true,
                authStatus = AuthStatus.SignedIn,
                accountSwitch = AccountSwitchState(
                    localAccount = "old@example.com",
                    incomingAccount = "new@example.com",
                ),
            ),
            onConfirmAccountSwitch = { confirmCalls += 1 },
            onCancelAccountSwitch = { cancelCalls += 1 },
        )

        composeRule.onNodeWithText("Different account detected").assertExists()
        composeRule.onNodeWithText(
            "Local data belongs to old@example.com, but new@example.com is signed in. Switching accounts permanently removes this device's timer, history, tasks, and unsynced operations.",
        ).assertExists()
        composeRule.onNodeWithText("Keep local data").performClick()
        composeRule.onNodeWithText("Switch and remove local data").performClick()

        assertEquals(1, cancelCalls)
        assertEquals(1, confirmCalls)
    }

    private fun setScreen(
        state: AppState,
        onSignIn: () -> Unit = {},
        onRefresh: () -> Unit = {},
        onToggleTimer: () -> Unit = {},
        onStopSound: () -> Unit = {},
        onResolve: (BootstrapStrategy) -> Unit = {},
        onRecover: () -> Unit = {},
        onResetLocalAccount: () -> Unit = {},
        onConfirmAccountSwitch: () -> Unit = {},
        onCancelAccountSwitch: () -> Unit = {},
        onDismissNotice: () -> Unit = {},
    ) {
        composeRule.setContent {
            PomodoroughTheme {
                PomodoroughScreen(
                    state = state,
                    onSignIn = onSignIn,
                    onLogout = {},
                    onResetLocalAccount = onResetLocalAccount,
                    onRefresh = onRefresh,
                    onToggleTimer = onToggleTimer,
                    onFinishTimer = {},
                    onCancelTimer = {},
                    onStopSound = onStopSound,
                    onSelectPhase = {},
                    onChangeDuration = { _, _ -> },
                    onSetAutoStart = {},
                    onSelectTask = {},
                    onAddTask = { _, result -> result(true) },
                    onDeleteTask = {},
                    onResolveHistory = onResolve,
                    onRecoverHistoryResolution = onRecover,
                    onConfirmAccountSwitch = onConfirmAccountSwitch,
                    onCancelAccountSwitch = onCancelAccountSwitch,
                    onDismissConflict = {},
                    onDismissNotice = onDismissNotice,
                    onSetReplicationMode = {},
                    onCreateIrohRoom = {},
                    onJoinIrohRoom = {},
                    onLeaveIrohRoom = {},
                    onRefreshIrohInvite = {},
                    onSyncIrohNow = {},
                    onShareIrohInvite = {},
                    onRetryStartup = {},
                )
            }
        }
    }
}
