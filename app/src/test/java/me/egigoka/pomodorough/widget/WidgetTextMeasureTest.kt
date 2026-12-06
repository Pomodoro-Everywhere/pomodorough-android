package me.egigoka.pomodorough.widget

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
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
 * R55-AV02 rework (R1): every measured extent is at least what a single-line `TextView` with the
 * same size and weight needs, including text drawn from fallback fonts, whose line spacing the
 * primary font's metrics do not cover.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetTextMeasureTest {
    private val application: Context = ApplicationProvider.getApplicationContext()

    @After
    fun resetFontScale() = RuntimeEnvironment.setFontScale(1f)

    @Test
    fun everyScriptMeasuresAtLeastWhatTheHostTextViewNeeds() {
        for (fontScale in FontScales) {
            RuntimeEnvironment.setFontScale(fontScale)
            for (text in Scripts) assertCovers(application, WidgetCopy(text, text, text, text), "font $fontScale")
        }
    }

    @Test
    fun boldTextSettingWidensEveryLine() {
        val bold = Configuration(application.resources.configuration).apply { fontWeightAdjustment = 300 }
        val context = application.createConfigurationContext(bold)
        val copy = WidgetCopy("Short break", "Pneumonoultramicroscopic review", "Paused · 12:34 left", "Resume")

        assertCovers(context, copy, "bold text")
        val plain = WidgetTextMeasure.lines(application, copy)
        val adjusted = WidgetTextMeasure.lines(context, copy)
        assertTrue("bold text did not widen the status", adjusted.status.width > plain.status.width)
    }

    @Test
    fun arabicIndicDigitsNeedATallerLineThanLatinDigits() {
        val latin = WidgetTextMeasure.lines(application, WidgetCopy("a", "a", "Ends 10:26 PM", "a"))
        val arabic = WidgetTextMeasure.lines(application, WidgetCopy("a", "a", "Ends ١٠:٢٦ م", "a"))

        assertTrue("${arabic.status} vs ${latin.status}", arabic.status.height > latin.status.height)
    }

    private fun assertCovers(context: Context, copy: WidgetCopy, case: String) {
        val lines = WidgetTextMeasure.lines(context, copy)
        assertCovers(lines.phase, hostLine(context, copy.phase, WidgetType.PhaseSp, Typeface.DEFAULT_BOLD), "$case phase")
        assertCovers(lines.task, hostLine(context, copy.task, WidgetType.TaskSp, Typeface.DEFAULT), "$case task")
        assertCovers(lines.status, hostLine(context, copy.status, WidgetType.StatusSp, Typeface.DEFAULT), "$case status")
        assertCovers(lines.toggleLabel, hostLine(context, copy.toggle, WidgetType.ToggleSp, MediumButton), "$case toggle")
    }

    private fun assertCovers(measured: TextExtent, host: TextView, case: String) {
        val density = host.resources.displayMetrics.density
        val label = "$case '${host.text}': measured $measured, view ${host.measuredWidth}x${host.measuredHeight} px"
        assertTrue("$label is too short", measured.height * density >= host.measuredHeight)
        assertTrue("$label is too narrow", measured.width * density >= host.measuredWidth)
        assertEquals("$label wraps", 1, host.layout.lineCount)
    }

    private fun hostLine(context: Context, text: String, sp: Float, typeface: Typeface) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        this.typeface = typeface
        maxLines = 1
        this.text = text
        measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
    }

    private companion object {
        /** The AOSP Material button label, as Robolectric's host theme draws it. */
        val MediumButton: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val FontScales = listOf(0.85f, 1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f)

        /** Latin, Arabic-Indic digits, Persian digits, CJK, Thai, Devanagari, Bengali and emoji. */
        val Scripts = listOf(
            "Ends 10:26 PM",
            "Ends ١٠:٢٦ م",
            "پایان ۱۰:۲۶",
            "会议 review",
            "ทบทวนงาน",
            "समीक्षा",
            "পর্যালোচনা",
            "Review 🍅",
        )
    }
}
