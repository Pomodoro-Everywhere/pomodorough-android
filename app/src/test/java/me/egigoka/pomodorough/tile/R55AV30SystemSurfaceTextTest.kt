package me.egigoka.pomodorough.tile

import android.app.Application
import android.net.Uri
import android.text.TextDirectionHeuristics
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.timer.CompletionNextPhases
import me.egigoka.pomodorough.timer.SystemTimerCompletionNotifier
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV30: system UI lays out the tile and the completion notification in the system direction;
 * the app only supplies text. Their text views pick the paragraph direction from the first strong
 * character, so each English string must start its paragraph with a left-to-right letter. Then
 * "12:34 left" cannot draw as "left 12:34" even in a right-to-left view.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "ar-rEG")
class R55AV30SystemSurfaceTextTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun arabicEgyptSurfacesReadLeftToRight() = assertLeftToRight(surfaceTexts())

    @Test
    @Config(qualifiers = "fa-rIR")
    fun persianIranSurfacesReadLeftToRight() = assertLeftToRight(surfaceTexts())

    private fun surfaceTexts(): List<String> {
        val tile = listOf(
            TileText.label(context, TileLabel.Phase(TimerPhase.Focus)),
            TileText.label(context, TileLabel.AppName),
            TileText.subtitle(context, TileSubtitle.TimeLeft(remainingMs = 754_000)),
            TileText.subtitle(context, TileSubtitle.Paused(remainingMs = 754_000)),
            TileText.subtitle(context, TileSubtitle.Ready),
        )
        val next = CompletionNextPhases(start = TimerPhase.ShortBreak, skipTo = TimerPhase.Focus)
        val notification = SystemTimerCompletionNotifier.completionNotification(context, "t1", Uri.EMPTY, next)
        val notificationTexts = listOf(
            notification.extras.getCharSequence(NotificationCompat.EXTRA_TITLE).toString(),
            notification.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString(),
        ) + notification.actions.map { it.title.toString() }
        return tile + notificationTexts
    }

    private fun assertLeftToRight(texts: List<String>) {
        assertTrue(texts.toString(), texts.contains("12:34 left"))
        // FIRSTSTRONG_RTL falls back to right to left, so only a leading English letter passes.
        texts.forEach { text ->
            assertFalse(text, TextDirectionHeuristics.FIRSTSTRONG_RTL.isRtl(text, 0, text.length))
        }
    }
}
