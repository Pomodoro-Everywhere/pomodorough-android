package me.egigoka.pomodorough.widget

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.appwidget.runComposition
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A session opened on the real [PomodoroughWidget]: Glance does not run provideGlance again for
 * an update that reaches an open session, so the session itself must follow the timer state and
 * the measurement inputs (R55-AV10, R55-AV02 LV1).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PomodoroughWidgetSessionTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val published = MutableStateFlow(timerState(TimerStatus.Paused))
    private var initializations = 0

    @After
    fun resetFontScale() = RuntimeEnvironment.setFontScale(1f)

    /**
     * R55-AV10: a tap toggles the timer and asks for an update while a session is open (for
     * example the one a measurement-change redraw opened). The update does not reach
     * provideGlance, so a session that kept its first state ended with the old label.
     */
    @Test
    fun openSessionShowsTheToggledTimerWithoutAnotherUpdate() {
        val (before, after) = renderOneSessionAround { published.value = timerState(TimerStatus.Running) }

        assertEquals("repository initializations", 1, initializations)
        assertTrue("paused render shows $before", "Resume" in before)
        assertTrue("toggled render shows ${texts(after)}", "Pause" in texts(after))
    }

    /** R55-AV02 LV1: the real widget re-chooses its lines after a font change in an open session. */
    @Test
    fun openSessionRechoosesItsLinesAfterAFontChange() {
        val (before, after) = renderOneSessionAround {
            RuntimeEnvironment.setFontScale(2f)
            (context as Application).onConfigurationChanged(context.resources.configuration)
        }

        assertEquals(listOf("Short break", "Paused · 12:34 left", "Resume"), before)
        assertTrue("font 2.0 kept $before as ${texts(after)}", texts(after).size < before.size)
        assertTrue("font 2.0 dropped the toggle: ${texts(after)}", "Resume" in texts(after))
    }

    /**
     * Opens one session on the real widget at the default cell, applies [change] after the first
     * render, and returns the first render's lines and the second render laid out.
     */
    @OptIn(ExperimentalGlanceApi::class)
    private fun renderOneSessionAround(change: () -> Unit): Pair<List<String>, View> = runBlocking {
        val refresh = WidgetRefresh(context, update = {}, hasPlacedWidgets = { false })
        refresh.redrawOnMeasurementChange(this)
        val sources = WidgetSources(
            initialize = { initializations++ },
            timerState = published,
            measurement = refresh.measurementInputs,
        )
        val sessionStart = context.createConfigurationContext(Configuration(context.resources.configuration))
        val renders = Channel<RemoteViews>(Channel.UNLIMITED)
        val session = launch {
            PomodoroughWidget { sources }.runComposition(sessionStart, sizes = listOf(DefaultCell))
                .collect { renders.send(it) }
        }
        try {
            val before = texts(layOut(context, withTimeout(RenderTimeoutMs) { renders.receive() }, DefaultCell))
            change()
            before to layOut(context, withTimeout(RenderTimeoutMs) { renders.receive() }, DefaultCell)
        } finally {
            session.cancel()
        }
    }

    /** 12:34 left when paused; a running timer started now with the same planned duration. */
    private fun timerState(status: String) = AppState(
        timer = CanonicalTimer(
            id = "t1",
            phase = TimerPhase.ShortBreak,
            status = status,
            plannedDurationMs = 754_000,
            elapsedAtAnchorMs = 0,
            anchorAt = Instant.now().toString(),
            taskId = "task-1",
        ),
        tasks = listOf(FocusTask("task-1", TaskTitle)),
    )

    private companion object {
        /** Glance paces recomposition with a frame clock; a render normally follows within 100 ms. */
        const val RenderTimeoutMs = 10_000L
        const val TaskTitle = "Pneumonoultramicroscopic review"

        /** 2x1 cells on a Pixel launcher, as measured by the audit. */
        val DefaultCell = DpSize(172.dp, 104.dp)
    }
}
