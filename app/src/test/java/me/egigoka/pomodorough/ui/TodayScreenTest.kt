package me.egigoka.pomodorough.ui

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTextExactly
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import me.egigoka.pomodorough.AppDestinationRoute
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.LaterPlannedTask
import me.egigoka.pomodorough.data.NoticeAction
import me.egigoka.pomodorough.domain.elapsedMinutes
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.TodayPlannedTask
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
class TodayScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun settingsRevealsSignInFailureEvenAfterScrollingBackToRetry() {
        val state = mutableStateOf(AppState(ready = true, authStatus = AuthStatus.SignedOut))
        compose.setContent {
            PomodoroughTheme(darkTheme = false) { StaticPomodoroughScreen(state.value) }
        }
        compose.onNodeWithTag(SettingsButtonTag).performClick()
        repeat(2) {
            val signIn = hasTextExactly("Sign in") and hasClickAction()
            compose.onNodeWithTag(SettingsScreenTag).performScrollToNode(signIn)
            compose.onNode(signIn).performClick()
            compose.runOnIdle {
                state.value = state.value.copy(notice = "No Google account", noticeAction = NoticeAction.RetrySignIn)
            }
            compose.onNodeWithContentDescription("Heads up. No Google account").assertIsDisplayed()
        }
    }

    @Test
    fun settingsRevealsSignInFailureWithoutRetryAction() {
        val state = mutableStateOf(AppState(ready = true, authStatus = AuthStatus.SignedOut))
        compose.setContent {
            PomodoroughTheme(darkTheme = false) { StaticPomodoroughScreen(state.value) }
        }
        compose.onNodeWithTag(SettingsButtonTag).performClick()
        repeat(2) {
            val cloud = hasText("Cloud") and hasClickAction()
            compose.onNodeWithTag(SettingsScreenTag).performScrollToNode(cloud)
            compose.onNode(cloud).performClick()
            compose.runOnIdle {
                state.value = state.value.copy(notice = "Workspace not restored", noticeAction = null)
            }
            compose.onNodeWithContentDescription("Heads up. Workspace not restored").assertIsDisplayed()
        }
    }

    @Test
    fun mountainMinutesUseTheHistoryMinimumAndHalfUpRounding() {
        assertEquals(listOf(0L, 1L, 1L, 2L), listOf(0L, 29_000L, 89_999L, 90_000L).map(::elapsedMinutes))
    }

    @Test
    fun aboveTheFoldShowsBothDialAndFirstPlannedTaskWithoutScrollingAt390x844() {
        val tasks = listOf(FocusTask("t1", "Finish taxes"), FocusTask("t2", "Write outline"))
        val state = AppState(
            ready = true,
            authStatus = AuthStatus.SignedOut,
            tasks = tasks,
            todayPlan = listOf(
                TodayPlannedTask(taskId = "t1", estimate = 3, carried = true),
                TodayPlannedTask(taskId = "t2", estimate = 2),
            ),
        )
        compose.setContent {
            PomodoroughTheme(darkTheme = false) { StaticPomodoroughScreen(state) }
        }
        compose.waitForIdle()
        val viewportBottomPx = with(compose.density) { 844.dp.toPx() }
        val dialBounds = compose.onNodeWithTag(TimerDialTag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val paddedWidth = with(compose.density) { (390.dp - 16.dp * 2).toPx() }
        assertTrue("Dial must fill padded width: $dialBounds", kotlin.math.abs(dialBounds.width - paddedWidth) <= 1f)
        val firstTaskBounds = compose.onNodeWithTag(TodayPlannedRowTagPrefix + "t1")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Dial must sit inside the first 844dp viewport: $dialBounds", dialBounds.top >= 0f && dialBounds.bottom <= viewportBottomPx)
        assertTrue("First planned task must sit above the fold without scrolling: $firstTaskBounds (viewport=$viewportBottomPx)", firstTaskBounds.top >= dialBounds.bottom && firstTaskBounds.bottom <= viewportBottomPx)
    }

    @Test
    fun finishedSessionsShowLastTwoByDefaultAndExpandWithShowEarlier() {
        val zone = ZoneId.systemDefault()
        val base = ZonedDateTime.now(zone).withHour(8).withMinute(0).withSecond(0).withNano(0)
        val tasks = listOf(FocusTask("t1", "Morning notes"))
        val history = (1..4).map { i ->
            val start = base.plusMinutes((i - 1) * 35L).toInstant()
            val end = start.plusSeconds(25 * 60L)
            HistoryItem(
                id = "h$i",
                timerId = "tm$i",
                phase = TimerPhase.Focus,
                status = TimerStatus.Completed,
                plannedDurationMs = 1_500_000L,
                elapsedMs = 1_500_000L,
                taskId = "t1",
                startedAt = start.toString(),
                endedAt = end.toString(),
                completedAt = end.toString(),
            )
        }
        val state = AppState(ready = true, tasks = tasks, knownTasks = tasks, history = history)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) { StaticPomodoroughScreen(state) }
        }
        compose.onNodeWithTag(FinishedRowTagPrefix + "h1").assertDoesNotExist()
        compose.onNodeWithTag(FinishedRowTagPrefix + "h2").assertDoesNotExist()
        compose.onNodeWithTag(FinishedRowTagPrefix + "h3").assertExists()
        compose.onNodeWithTag(FinishedRowTagPrefix + "h4").assertExists()
        compose.onNodeWithTag(TodayShowEarlierTag).assertExists().performClick()
        compose.onNodeWithTag(FinishedRowTagPrefix + "h1").assertExists()
        compose.onNodeWithTag(FinishedRowTagPrefix + "h2").assertExists()
        compose.onNodeWithText("Hide earlier").performClick()
        compose.onNodeWithTag(FinishedRowTagPrefix + "h1").assertDoesNotExist()
    }

    @Test
    fun finishedSessionRespectsStartEstimatedAndNeverShowsEstimatedStart() {
        val zone = ZoneId.of("UTC")
        val item = HistoryItem(
            id = "h-est",
            timerId = "tm-est",
            phase = TimerPhase.Focus,
            status = TimerStatus.Completed,
            plannedDurationMs = 1_500_000L,
            elapsedMs = 1_500_000L,
            startedAt = "2026-04-23T09:00:00Z",
            startEstimated = true,
            endedAt = "2026-04-23T09:25:00Z",
            completedAt = "2026-04-23T09:25:00Z",
        )
        val exactItem = item.copy(startEstimated = false)
        assertTrue(finishedSessionClockText(item, zone).contains("25"))
        assertTrue(finishedSessionClockText(exactItem, zone).contains("00"))
    }

    @Test
    fun todayRowHidesActionsAtRestRevealsOnTapAndExposesAccessibilityActions() {
        val unplanned = mutableListOf<String>()
        val planned = mutableListOf<Triple<String, String, String?>>()
        val doneCalls = mutableListOf<Pair<String, Boolean>>()
        val tasks = listOf(
            FocusTask("t1", "Carried report"),
            FocusTask("t2", "Review PR"),
            FocusTask("t3", "Someday backlog"),
            FocusTask("t4", "Done task"),
        )
        val state = AppState(
            ready = true,
            authStatus = AuthStatus.SignedOut,
            tasks = tasks,
            completedTaskIds = setOf("t4"),
            todayPlan = listOf(
                TodayPlannedTask("t1", estimate = 3, carried = true),
                TodayPlannedTask("t2", estimate = 2),
            ),
            laterPlan = listOf(LaterPlannedTask("t3", day = "2026-05-01")),
        )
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
                    taskEditing = TaskEditingActions(onSetTaskDone = { id, done -> doneCalls += id to done }),
                    onPlanTaskForToday = { id, pos, anchor -> planned += Triple(id, pos, anchor) },
                    onUnplanTask = { unplanned += it },
                )
            }
        }
        compose.onNodeWithText("Overdue").assertDoesNotExist()
        compose.onNodeWithText("Start").assertDoesNotExist()

        val row1 = compose.onNodeWithTag(TodayPlannedRowTagPrefix + "t1")
        val a11yLabels = row1.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)
            ?.map { it.label }.orEmpty()
        assertTrue("Must expose Move down custom action: $a11yLabels", "Move down" in a11yLabels)
        assertTrue("Must expose Later custom action: $a11yLabels", "Later" in a11yLabels)

        compose.onNodeWithText("Carried report").performClick()
        compose.onNode(hasText("Later") and hasClickAction()).performClick()
        assertEquals(listOf("t1"), unplanned)

        compose.onNodeWithTag(TodayPhoneLayoutTag).performScrollToNode(hasTestTag(LaterRowTagPrefix + "t3"))
        compose.onNodeWithText("Someday backlog").performClick()
        compose.onNodeWithText("Do today").performClick()
        assertEquals(listOf(Triple("t3", "last", null)), planned)

        compose.onNodeWithTag(TodayPhoneLayoutTag).performScrollToNode(hasTestTag(TodayDoneToggleTag))
        compose.onNodeWithTag(TodayDoneToggleTag).performClick()
        compose.onNodeWithTag(TodayPhoneLayoutTag).performScrollToNode(hasText("Done task"))
        compose.onNodeWithText("Done task").assertExists()
        compose.onNodeWithText("Reopen").performClick()
        assertEquals(listOf("t4" to false), doneCalls)
    }

    @Test
    fun navigationDeepLinksAndSettingsAttentionDotWork() {
        val state = AppState(ready = true, authStatus = AuthStatus.SignedOut, planSyncError = true)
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
                    launchDestination = AppDestinationRoute.Mountains,
                )
            }
        }
        compose.onNodeWithTag(MountainsScreenTag).assertExists()
        compose.onNodeWithTag(SyncAttentionBadgeTag, useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(SettingsButtonTag).performClick()
        compose.onNodeWithTag(SettingsScreenTag).assertExists()
        compose.onNodeWithText("Keep counting after zero").assertExists()
        compose.onNodeWithTag(RouteBackButtonTag).performClick()
        compose.onNodeWithTag(TodayPhoneLayoutTag).assertExists()
    }

    @Test
    fun activeBreakUsesBreakNightAndKeepsTasksReachable() {
        val task = FocusTask("t1", "After break work")
        val breakTimer = CanonicalTimer(
            id = "b1",
            phase = TimerPhase.ShortBreak,
            status = TimerStatus.Running,
            plannedDurationMs = 300_000L,
            elapsedAtAnchorMs = 0L,
            anchorAt = Instant.now().toString(),
        )
        val state = AppState(
            ready = true,
            timer = breakTimer,
            tasks = listOf(task),
            todayPlan = listOf(TodayPlannedTask("t1")),
        )
        compose.setContent {
            PomodoroughTheme(darkTheme = false, breakTimer = breakTimer) {
                StaticPomodoroughScreen(state)
            }
        }
        compose.onNodeWithTag(BreakSuggestionTag).assertExists()
        compose.onNodeWithText("After break work").assertExists()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w960dp-h720dp-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodayWideScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun wideScreenShowsTwoPanesWithDialLeftAndNowDividerPlusDayRight() {
        val tasks = listOf(FocusTask("t1", "Design review"), FocusTask("t2", "Cleanup"))
        val state = AppState(
            ready = true,
            tasks = tasks,
            todayPlan = listOf(TodayPlannedTask("t1", estimate = 2)),
            laterPlan = listOf(LaterPlannedTask("t2")),
        )
        compose.setContent {
            PomodoroughTheme(darkTheme = false) { StaticPomodoroughScreen(state) }
        }
        compose.onNodeWithTag(TodayWideLayoutTag).assertExists()
        compose.onNodeWithTag(TimerDialTag).assertIsDisplayed()
        compose.onNodeWithTag(TypedStartFieldTag).assertIsDisplayed()
        compose.onNodeWithTag(TodayNowLineTag).assertIsDisplayed()
        compose.onNodeWithTag(TodayPlannedRowTagPrefix + "t1").assertIsDisplayed()
        compose.onNodeWithTag(LaterRowTagPrefix + "t2").assertIsDisplayed()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w923dp-h411dp-land-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodayCompactLandscapeScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun compactLandscapeExposesSettingsMountainsTypedStartAndTodayLaterTasks() {
        val tasks = listOf(FocusTask("t1", "Draft summary"), FocusTask("t2", "Someday backlog"))
        val state = AppState(
            ready = true,
            tasks = tasks,
            todayPlan = listOf(TodayPlannedTask("t1", estimate = 2)),
            laterPlan = listOf(LaterPlannedTask("t2")),
        )
        compose.setContent {
            PomodoroughTheme(darkTheme = false) { StaticPomodoroughScreen(state) }
        }
        compose.onNodeWithTag(TodayCompactLandscapeLayoutTag).assertExists()
        compose.onNodeWithTag(SettingsButtonTag).assertIsDisplayed()
        compose.onNodeWithTag(TodayMountainsStripTag).assertIsDisplayed()
        compose.onNodeWithTag(TypedStartFieldTag).assertIsDisplayed()
        compose.onNodeWithTag(TodayPlannedRowTagPrefix + "t1").assertExists()

        compose.onNodeWithTag(TodayLaterToggleTag).performClick()
        compose.onNodeWithTag(LaterRowTagPrefix + "t2").assertExists()

        compose.onNodeWithTag(TodayMountainsStripTag).performClick()
        compose.onNodeWithTag(MountainsScreenTag).assertExists()
        compose.onNodeWithTag(RouteBackButtonTag).performClick()
        compose.onNodeWithTag(TodayCompactLandscapeLayoutTag).assertExists()

        compose.onNodeWithTag(SettingsButtonTag).performClick()
        compose.onNodeWithTag(SettingsScreenTag).assertExists()
        compose.onNodeWithTag(RouteBackButtonTag).performClick()
        compose.onNodeWithTag(TodayCompactLandscapeLayoutTag).assertExists()
    }
}
