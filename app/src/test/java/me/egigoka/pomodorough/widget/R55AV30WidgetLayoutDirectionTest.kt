package me.egigoka.pomodorough.widget

import android.app.Application
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import me.egigoka.pomodorough.BuildConfig
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.timer.TimerSurfaceTiming
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R55-AV30: a launcher lays the widget out in the system direction. Under ar-EG and fa-IR the
 * widget shows the English catalog, so it must still put the phase name and the status at the
 * left and the button at the right. A right-to-left catalog (ar-XB) reads right to left.
 * Measured on the applied RemoteViews, as a launcher shows them.
 */
@OptIn(ExperimentalGlanceRemoteViewsApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "ar-rEG")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R55AV30WidgetLayoutDirectionTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun arabicEgyptWidgetReadsLeftToRight() = assertWidgetReads(leftToRight = true)

    @Test
    @Config(qualifiers = "fa-rIR")
    fun persianIranWidgetReadsLeftToRight() = assertWidgetReads(leftToRight = true)

    @Test
    @Config(qualifiers = "en-rUS")
    fun englishWidgetReadsLeftToRight() = assertWidgetReads(leftToRight = true)

    @Test
    @Config(qualifiers = "ar-rXB")
    fun rightToLeftPseudoCatalogWidgetStaysRightToLeft() =
        // Release builds ship without pseudo-locales, so ar-XB falls back to the English LTR catalog.
        assertWidgetReads(leftToRight = !BuildConfig.DEBUG)

    private fun assertWidgetReads(leftToRight: Boolean) {
        val snapshot = WidgetSnapshot(TimerPhase.Focus, taskTitle = null, timing = TimerSurfaceTiming.Idle)
        val host = launcherHost()
        val result = runBlocking {
            GlanceRemoteViews().compose(context, DpSize(250.dp, 110.dp)) {
                GlanceTheme { WidgetContent(snapshot) }
            }
        }
        host.addView(result.remoteViews.apply(context, host))
        shadowOf(Looper.getMainLooper()).idle()

        val phase = leftInWindow(textView(host, WidgetText.phaseLabel(context, snapshot.phase)))
        val status = textView(host, WidgetText.status(context, snapshot.timing))
        val button = leftInWindow(textView(host, WidgetText.toggleLabel(context, snapshot.timing)))
        val statusLeft = leftInWindow(status)
        val message = "phase=$phase status=$statusLeft button=$button width=${host.width}"
        assertEquals(message, leftToRight, phase < host.width / 2)
        assertEquals(message, leftToRight, statusLeft < button)
        val statusAlign = Gravity.getAbsoluteGravity(status.gravity, status.layoutDirection) and
            Gravity.HORIZONTAL_GRAVITY_MASK
        assertEquals(message, if (leftToRight) Gravity.LEFT else Gravity.RIGHT, statusAlign)
    }

    // The launcher hosts the widget in a view laid out in the system direction.
    private fun launcherHost(): FrameLayout {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val host = FrameLayout(activity)
        activity.setContentView(host, ViewGroup.LayoutParams(dp(250), dp(110)))
        shadowOf(Looper.getMainLooper()).idle()
        val systemRtl = activity.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        assertEquals(systemRtl, host.layoutDirection == View.LAYOUT_DIRECTION_RTL)
        return host
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private fun leftInWindow(view: View): Int = IntArray(2).also(view::getLocationInWindow)[0]

    private fun textView(root: View, text: String): TextView {
        val matches = mutableListOf<TextView>()
        fun visit(view: View) {
            if (view is TextView && view.text.toString() == text) matches += view
            if (view is ViewGroup) (0 until view.childCount).forEach { visit(view.getChildAt(it)) }
        }
        visit(root)
        return matches.single()
    }
}
