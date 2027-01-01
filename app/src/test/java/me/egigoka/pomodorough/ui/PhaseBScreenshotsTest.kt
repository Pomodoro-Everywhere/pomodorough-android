package me.egigoka.pomodorough.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.AuthStatus
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.CoreLandscapeDispatcher
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.LandscapeRange
import me.egigoka.pomodorough.data.LaterPlannedTask
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.TodayPlannedTask
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private object PhaseBShotFixture {
    private val sharedCore by lazy {
        SharedCore.load(
            requireNotNull(PhaseBShotFixture::class.java.classLoader?.getResourceAsStream("pomodorough_core.wasm")) {
                "pomodorough_core.wasm must be available to JVM tests"
            },
        )
    }

    val landscape by lazy {
        CoreLandscapeDispatcher { op, payload -> sharedCore.dispatch(op, payload) }
    }

    fun outputDir(): File? {
        val raw = System.getenv("PHASE_B_SHOTS_DIR") ?: System.getProperty("phaseBScreenshotsDir")
        if (raw.isNullOrBlank()) return null
        return File(raw).also { it.mkdirs() }
    }

    fun capturePng(compose: ComposeContentTestRule, dir: File, fileName: String) {
        compose.waitForIdle()
        val node = compose.onRoot().fetchSemanticsNode()
        val view = (node.root as ViewRootForTest).view
        val bitmap = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        FileOutputStream(File(dir, fileName)).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
    }

    fun sampleTasks(): List<FocusTask> = listOf(
        FocusTask("t1", "Finish taxes"),
        FocusTask("t2", "Draft release notes"),
        FocusTask("t3", "Reply to landlord"),
        FocusTask("t4", "Plan hiking trip"),
        FocusTask("t5", "Clean desk"),
    )

    fun dayHistory(zone: ZoneId = ZoneId.systemDefault(), day: LocalDate = LocalDate.now(zone)): List<HistoryItem> {
        val base = day.atTime(8, 30).atZone(zone)
        return listOf(
            session("h1", "t1", base, 25, TimerPhase.Focus),
            session("b1", null, base.plusMinutes(25), 5, TimerPhase.ShortBreak),
            session("h2", "t1", base.plusMinutes(30), 40, TimerPhase.Focus, openEnded = true, plannedMinutes = 25),
            session("b2", null, base.plusMinutes(70), 8, TimerPhase.ShortBreak),
            session("h3", "t2", base.plusMinutes(120), 25, TimerPhase.Focus),
        )
    }

    fun weekHistory(zone: ZoneId = ZoneId.systemDefault(), anchor: LocalDate = LocalDate.now(zone)): List<HistoryItem> {
        val items = mutableListOf<HistoryItem>()
        val dayOffsets = listOf(0L, 1L, 2L, 4L, 5L)
        val counts = listOf(4, 3, 5, 2, 4)
        dayOffsets.forEachIndexed { i, offset ->
            val dayStart = anchor.minusDays(offset).atTime(9, 0).atZone(zone)
            for (s in 0 until counts[i]) {
                val mins = if (s % 2 == 0) 40 else 25
                items += session("w${i}_$s", if (s % 2 == 0) "t1" else "t2", dayStart.plusMinutes(s * 50L), mins, TimerPhase.Focus)
            }
        }
        return items
    }

    fun yearHistory(zone: ZoneId = ZoneId.systemDefault(), anchor: LocalDate = LocalDate.now(zone)): List<HistoryItem> {
        val items = mutableListOf<HistoryItem>()
        val monthDays = mapOf(1 to 10, 2 to 14, 3 to 18, 4 to 8, 5 to 20, 6 to 15, 7 to 12, 8 to 22, 9 to 16, 10 to 24, 11 to 14, 12 to 18)
        for ((month, activeDays) in monthDays) {
            if (month > anchor.monthValue) continue
            val first = LocalDate.of(anchor.year, month, 1)
            for (d in 0 until activeDays) {
                val base = first.plusDays(d.toLong()).atTime(9, 0).atZone(zone)
                items += session("y${month}_${d}a", "t1", base, 50, TimerPhase.Focus)
                items += session("y${month}_${d}b", "t2", base.plusMinutes(60), 45, TimerPhase.Focus)
                if (d % 2 == 0) items += session("y${month}_${d}c", "t3", base.plusMinutes(120), 40, TimerPhase.Focus)
            }
        }
        return items
    }

    private fun session(
        id: String,
        taskId: String?,
        start: ZonedDateTime,
        minutes: Int,
        phase: String,
        openEnded: Boolean? = null,
        plannedMinutes: Int = minutes,
    ): HistoryItem {
        val end = start.plusMinutes(minutes.toLong())
        return HistoryItem(
            id = id,
            timerId = "tm-$id",
            phase = phase,
            status = TimerStatus.Completed,
            plannedDurationMs = plannedMinutes * 60_000L,
            elapsedMs = minutes * 60_000L,
            taskId = taskId,
            startedAt = start.toInstant().toString(),
            endedAt = end.toInstant().toString(),
            completedAt = end.toInstant().toString(),
            openEnded = openEnded,
        )
    }

    fun plannedState(timer: CanonicalTimer? = null, withHistory: Boolean = true): AppState {
        val tasks = sampleTasks()
        return AppState(
            ready = true,
            authStatus = AuthStatus.SignedOut,
            timer = timer,
            tasks = tasks,
            knownTasks = tasks,
            completedTaskIds = setOf("t5"),
            selectedTaskId = "t1",
            history = if (withHistory) dayHistory() else emptyList(),
            todayPlan = listOf(
                TodayPlannedTask("t1", estimate = 3, carried = true),
                TodayPlannedTask("t2", estimate = 2),
            ),
            laterPlan = listOf(
                LaterPlannedTask("t3", estimate = 1),
                LaterPlannedTask("t4", day = LocalDate.now().plusDays(3).toString()),
            ),
        )
    }

    @Composable
    fun RenderToday(state: AppState, darkTheme: Boolean, fontScale: Float = 1f) {
        val body: @Composable () -> Unit = {
            PomodoroughTheme(darkTheme = darkTheme, breakTimer = state.timer) {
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
                    onComputeLandscape = landscape::landscape,
                )
            }
        }
        if (fontScale != 1f) AtFontScale(fontScale, body) else body()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w390dp-h844dp-port-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhaseBPhoneScreenshotsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun captureEmptyToday() {
        val dir = PhaseBShotFixture.outputDir() ?: return
        val state = AppState(ready = true, authStatus = AuthStatus.SignedOut)
        compose.setContent { PhaseBShotFixture.RenderToday(state, darkTheme = false) }
        PhaseBShotFixture.capturePng(compose, dir, "01-today-empty.png")
    }

    @Test
    fun capturePlannedToday() {
        val dir = PhaseBShotFixture.outputDir() ?: return
        compose.setContent { PhaseBShotFixture.RenderToday(PhaseBShotFixture.plannedState(), darkTheme = false) }
        PhaseBShotFixture.capturePng(compose, dir, "02-today-planned.png")
    }

    @Test
    fun captureAboveTheFoldProof() {
        val dir = PhaseBShotFixture.outputDir() ?: return
        val state = PhaseBShotFixture.plannedState(withHistory = false)
        compose.setContent { PhaseBShotFixture.RenderToday(state, darkTheme = false) }
        compose.waitForIdle()
        val viewportBottomPx = with(compose.density) { 844.dp.toPx() }
        val dial = compose.onNodeWithTag(TimerDialTag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val task = compose.onNodeWithTag(TodayPlannedRowTagPrefix + "t1").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Dial must fit in viewport: $dial", dial.top >= 0f && dial.bottom <= viewportBottomPx)
        assertTrue("First task must sit above the fold: $task (bottom=$viewportBottomPx)", task.bottom <= viewportBottomPx)
        PhaseBShotFixture.capturePng(compose, dir, "03-today-above-the-fold.png")
    }

    @Test
    fun captureRunningFocus() {
        val dir = PhaseBShotFixture.outputDir() ?: return
        val timer = CanonicalTimer(
            id = "focus-run", phase = TimerPhase.Focus, status = TimerStatus.Running,
            plannedDurationMs = 25 * 60_000L, elapsedAtAnchorMs = 0L,
            anchorAt = Instant.now().minusSeconds(10 * 60 + 20).toString(), taskId = "t1",
        )
        compose.setContent { PhaseBShotFixture.RenderToday(PhaseBShotFixture.plannedState(timer), darkTheme = false) }
        PhaseBShotFixture.capturePng(compose, dir, "04-today-focus-running.png")
    }

    @Test
    fun captureFlowPastZero() {
        val dir = PhaseBShotFixture.outputDir() ?: return
        val timer = CanonicalTimer(
            id = "focus-flow", phase = TimerPhase.Focus, status = TimerStatus.Running,
            plannedDurationMs = 25 * 60_000L, elapsedAtAnchorMs = 0L,
            anchorAt = Instant.now().minusSeconds(32 * 60 + 20).toString(),
            taskId = "t1", openEnded = true,
        )
        compose.setContent { PhaseBShotFixture.RenderToday(PhaseBShotFixture.plannedState(timer), darkTheme = false) }
        PhaseBShotFixture.capturePng(compose, dir, "05-today-flow-past-zero.png")
    }

    @Test
    fun captureBreakNight() {
        val dir = PhaseBShotFixture.outputDir() ?: return
        val timer = CanonicalTimer(
            id = "break-night", phase = TimerPhase.ShortBreak, status = TimerStatus.Running,
            plannedDurationMs = 5 * 60_000L, elapsedAtAnchorMs = 0L,
            anchorAt = Instant.now().minusSeconds(90).toString(), taskId = "t1",
        )
        compose.setContent { PhaseBShotFixture.RenderToday(PhaseBShotFixture.plannedState(timer), darkTheme = false) }
        PhaseBShotFixture.capturePng(compose, dir, "06-today-break-night.png")
    }

    @Test
    fun captureLargeTextToday() {
        val dir = PhaseBShotFixture.outputDir() ?: return
        val state = PhaseBShotFixture.plannedState(withHistory = false)
        compose.setContent { PhaseBShotFixture.RenderToday(state, darkTheme = false, fontScale = 2.0f) }
        PhaseBShotFixture.capturePng(compose, dir, "08-today-large-text.png")
    }

    @Test
    fun captureDarkToday() {
        val dir = PhaseBShotFixture.outputDir() ?: return
        compose.setContent { PhaseBShotFixture.RenderToday(PhaseBShotFixture.plannedState(), darkTheme = true) }
        PhaseBShotFixture.capturePng(compose, dir, "09-today-dark.png")
    }

    @Test
    fun captureMountainsDay() {
        val dir = PhaseBShotFixture.outputDir() ?: return
        renderMountains(LandscapeRange.Day, PhaseBShotFixture.dayHistory(), selectFirstRow = true)
        PhaseBShotFixture.capturePng(compose, dir, "10-mountains-day.png")
    }

    @Test
    fun captureMountainsWeek() {
        val dir = PhaseBShotFixture.outputDir() ?: return
        renderMountains(LandscapeRange.Week, PhaseBShotFixture.weekHistory(), selectFirstRow = true)
        PhaseBShotFixture.capturePng(compose, dir, "11-mountains-week.png")
    }

    @Test
    fun captureMountainsYear() {
        val dir = PhaseBShotFixture.outputDir() ?: return
        renderMountains(LandscapeRange.Year, PhaseBShotFixture.yearHistory(), selectFirstRow = true)
        PhaseBShotFixture.capturePng(compose, dir, "12-mountains-year.png")
    }

    private fun renderMountains(range: LandscapeRange, history: List<HistoryItem>, selectFirstRow: Boolean) {
        val tasks = PhaseBShotFixture.sampleTasks()
        val state = AppState(ready = true, tasks = tasks, knownTasks = tasks, history = history)
        compose.setContent {
            PomodoroughTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    MountainsScreen(
                        state = state,
                        computeLandscape = PhaseBShotFixture.landscape::landscape,
                        padding = PaddingValues(),
                        onBack = {},
                        onOpenSettings = {},
                        initialRange = range,
                        initialDate = LocalDate.now(),
                    )
                }
            }
        }
        compose.waitForIdle()
        if (selectFirstRow) {
            compose.onNodeWithTag(MountainsListRowTagPrefix + "0").performClick()
            compose.waitForIdle()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w960dp-h720dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhaseBWideScreenshotsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun captureWideTwoPaneToday() {
        val dir = PhaseBShotFixture.outputDir() ?: return
        compose.setContent { PhaseBShotFixture.RenderToday(PhaseBShotFixture.plannedState(), darkTheme = false) }
        PhaseBShotFixture.capturePng(compose, dir, "07-today-wide.png")
    }
}
