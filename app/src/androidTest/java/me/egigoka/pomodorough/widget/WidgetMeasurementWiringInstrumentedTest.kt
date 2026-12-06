package me.egigoka.pomodorough.widget

import android.content.res.Configuration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.egigoka.pomodorough.PomodoroughApplication
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * R55-AV02 rework 2: the real application must register the widget measurement watch, so the
 * inputs an open widget session collects follow a configuration change. Robolectric cannot start
 * `PomodoroughApplication` (native Iroh and the platform key store), so this runs on a device.
 */
@RunWith(AndroidJUnit4::class)
class WidgetMeasurementWiringInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val application = instrumentation.targetContext.applicationContext as PomodoroughApplication

    @Test
    fun applicationPublishesAFontScaleChangeToTheWidget() {
        val start = Configuration(application.resources.configuration)
        val inputs = application.widgetRefresh.measurementInputs
        assertEquals(TextMeasurementInputs.from(application, start), inputs.value)
        val larger = Configuration(start).apply { fontScale = start.fontScale + 0.5f }
        try {
            instrumentation.runOnMainSync { application.onConfigurationChanged(larger) }

            assertEquals(start.fontScale + 0.5f, inputs.value.fontScale)
        } finally {
            instrumentation.runOnMainSync { application.onConfigurationChanged(start) }
        }
        assertEquals(TextMeasurementInputs.from(application, start), inputs.value)
    }
}
