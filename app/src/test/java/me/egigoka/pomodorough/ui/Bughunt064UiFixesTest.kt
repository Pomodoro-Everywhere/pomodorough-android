package me.egigoka.pomodorough.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.roundToInt
import me.egigoka.pomodorough.BuildConfig
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.CoreLandscapeDispatcher
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.domain.shownRunMinutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class Bughunt064UiFixesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val core by lazy {
        SharedCore.load(requireNotNull(javaClass.classLoader?.getResourceAsStream("pomodorough_core.wasm")))
    }
    private val landscape by lazy { CoreLandscapeDispatcher(core::dispatch) }

    @Test
    fun breakNightModeSwitchesSystemBarIconsLightAndRestoresOnExit() {
        val controller = WindowCompat.getInsetsController(compose.activity.window, compose.activity.window.decorView)
        compose.runOnUiThread {
            controller.isAppearanceLightStatusBars = true
            controller.isAppearanceLightNavigationBars = true
        }
        val runningBreak = CanonicalTimer(
            id = "break-night-bars",
            phase = TimerPhase.ShortBreak,
            status = TimerStatus.Running,
            plannedDurationMs = 300_000L,
            elapsedAtAnchorMs = 0L,
            anchorAt = "2026-12-26T10:00:00Z",
        )
        var activeTimer by mutableStateOf<CanonicalTimer?>(runningBreak)
        compose.setContent {
            PomodoroughTheme(darkTheme = false, breakTimer = activeTimer) {
                StaticPomodoroughScreen(AppState(ready = true, timer = activeTimer))
            }
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertFalse("Status bar icons must be light on Break Night navy", controller.isAppearanceLightStatusBars)
            assertFalse("Nav bar icons must be light on Break Night navy", controller.isAppearanceLightNavigationBars)
        }
        activeTimer = null
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue("Status bar icons must restore when leaving Break Night", controller.isAppearanceLightStatusBars)
            assertTrue("Nav bar icons must restore when leaving Break Night", controller.isAppearanceLightNavigationBars)
        }
    }

    @Test
    fun todayAndMountainsBothFormatSubMinuteSessionAsOneMin() {
        assertEquals(0L, shownRunMinutes(0L))
        assertEquals(1L, shownRunMinutes(20_000L))
        assertEquals(1L, shownRunMinutes(89_999L))
        assertEquals(2L, shownRunMinutes(90_000L))

        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val start = ZonedDateTime.of(today.atTime(9, 0), zone).toInstant()
        val end = start.plusSeconds(20)
        val task = FocusTask("167a0fe5-9ab6-86f6-9c82-7b695782770d", "Quick check")
        val shortSession = HistoryItem(
            id = "h-short-20s",
            timerId = "tm-short-20s",
            phase = TimerPhase.Focus,
            status = TimerStatus.Completed,
            plannedDurationMs = 1_500_000L,
            elapsedMs = 20_000L,
            taskId = task.id,
            startedAt = start.toString(),
            endedAt = end.toString(),
            completedAt = end.toString(),
        )
        val state = AppState(
            ready = true,
            tasks = listOf(task),
            knownTasks = listOf(task),
            history = listOf(shortSession),
        )
        var showMountains by mutableStateOf(false)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                if (!showMountains) {
                    StaticPomodoroughScreen(state)
                } else {
                    MountainsScreen(
                        state = state,
                        computeLandscape = landscape::landscape,
                        padding = PaddingValues(0.dp),
                        onBack = {},
                        onOpenSettings = {},
                        initialDate = today,
                    )
                }
            }
        }
        compose.onNodeWithText("1 min").assertExists()
        compose.onNodeWithText("0 min").assertDoesNotExist()

        showMountains = true
        compose.waitForIdle()
        compose.onNode(hasText("1 min", substring = true)).assertExists()
        compose.onNode(hasText("0 min", substring = true)).assertDoesNotExist()
    }

    @Test
    fun alpineDialClipsInsideRingAndRendersFourPomodoroProgressDots() {
        val discBounds = dialDisc(200f).getBounds()
        val expectedInset = (DialDiscRadius - DialSpec.ringRadius) * 2f
        assertEquals(expectedInset, discBounds.left, 0.1f)
        assertEquals(200f - expectedInset, discBounds.right, 0.1f)

        val heroState = TimerHeroState(
            timer = null,
            activeCompletionAlertTimerId = null,
            settings = TimerSettings(),
            longBreakProgress = 2,
            ready = true,
            tasks = emptyList(),
            selectedTaskId = null,
            mutationsEnabled = true,
        )
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                TimerOrbitDial(heroState, phasePalette(TimerPhase.Focus), orbitSize = 300.dp)
            }
        }
        compose.waitForIdle()
        val node = compose.onNodeWithTag(TimerDialTag, useUnmergedTree = true).fetchSemanticsNode()
        val view = (node.root as ViewRootForTest).view
        val bitmap = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        val dial = node.boundsInRoot
        val unit = dial.width / DialUnits
        val dotY = (dial.top + DialSessionDotYUnits * unit).roundToInt()
        val firstDotX = (dial.left + (50f - 1.5f * 4.8f) * unit).roundToInt()
        val fourthDotX = (dial.left + (50f + 1.5f * 4.8f) * unit).roundToInt()
        val filledCenter = Color(bitmap.getPixel(firstDotX, dotY))
        val hollowCenter = Color(bitmap.getPixel(fourthDotX, dotY))
        assertTrue("First Pomodoro dot center must be bright filled porcelain: $filledCenter", filledCenter.red > 0.85f && filledCenter.green > 0.85f)
        assertTrue("Fourth Pomodoro dot center must remain dark hollow foothills: $hollowCenter", hollowCenter.red < 0.35f)
        val stateDesc = node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.StateDescription) { "" }
        assertTrue("Dial semantics must expose Pomodoro progress count: $stateDesc", stateDesc.contains("2"))
    }

    @Test
    fun settingsPlacesVersionAtBottomBelowAccountAndSync() {
        val state = AppState(ready = true, authStatus = AuthStatus.SignedOut)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                StaticPomodoroughScreen(state)
            }
        }
        compose.onNodeWithTag(SettingsButtonTag).performClick()
        val list = compose.onNodeWithTag(SettingsScreenTag)
        val versionText = "Version ${BuildConfig.VERSION_NAME}"
        // Scrolling to Account & sync must not reveal Version above it.
        list.performScrollToNode(hasText("Account & sync"))
        val accountTop = compose.onNodeWithText("Account & sync").fetchSemanticsNode().boundsInRoot.top
        val earlyVersion = compose.onAllNodes(hasText(versionText)).fetchSemanticsNodes()
        if (earlyVersion.isNotEmpty()) {
            assertTrue("Version must not appear above Account & sync", earlyVersion.single().boundsInRoot.top > accountTop)
        }
        // Scrolling to the end reveals Version below Account & sync / Network section.
        list.performScrollToNode(hasText(versionText))
        compose.onNodeWithText(versionText).assertExists()
    }
}
