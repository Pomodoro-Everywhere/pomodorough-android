package me.egigoka.pomodorough.widget

import android.app.Application
import android.content.Intent
import android.content.res.Configuration
import android.os.LocaleList
import android.os.Looper
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * R55-AV02 rework (R2): the layout is chosen from text measured in this process, so a change of
 * font scale, display size, locale or bold text must redraw placed widgets while the process lives.
 * The change goes through the real `Application.onConfigurationChanged` dispatch.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-rUS")
class WidgetMeasurementRedrawTest {
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private var redraws = 0
    private var placedWidgets = true

    private val startZone = TimeZone.getDefault()

    @After
    fun cancelScope() {
        scope.cancel()
        TimeZone.setDefault(startZone)
    }

    @Test
    fun fontScaleChangeRedrawsPlacedWidgets() {
        watch()

        change { fontScale = 1.3f }

        assertEquals(1, redraws)
    }

    @Test
    fun displaySizeChangeRedrawsPlacedWidgets() {
        watch()

        change { densityDpi += 40 }

        assertEquals(1, redraws)
    }

    @Test
    fun localeChangeRedrawsPlacedWidgets() {
        watch()

        change { setLocales(LocaleList(Locale.forLanguageTag("ar-EG"))) }

        assertEquals(1, redraws)
    }

    @Test
    fun boldTextChangeRedrawsPlacedWidgets() {
        watch()

        change { fontWeightAdjustment = 300 }

        assertEquals(1, redraws)
    }

    @Test
    fun changeThatKeepsTextExtentsDoesNotRedraw() {
        watch()

        change { orientation = Configuration.ORIENTATION_LANDSCAPE }
        change { uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL }

        assertEquals(0, redraws)
    }

    @Test
    fun eachChangeIsComparedWithTheLastOneNotTheFirst() {
        watch()

        change { fontScale = 2f }
        change { fontScale = 2f }
        change { fontScale = 1.3f }

        assertEquals(2, redraws)
    }

    @Test
    fun noPlacedWidgetMeansNoRedraw() {
        placedWidgets = false
        watch()

        change { fontScale = 1.3f }

        assertEquals(0, redraws)
    }

    /** R55-AV25: the 12/24-hour setting changes the end time without any configuration change. */
    @Test
    fun hourFormatChangeRedrawsPlacedWidgets() {
        val refresh = watch()
        val twentyFourHour = !refresh.measurementInputs.value.wallClock.is24Hour
        val setting = if (twentyFourHour) "24" else "12"
        Settings.System.putString(application.contentResolver, Settings.System.TIME_12_24, setting)

        clockBroadcast(Intent.ACTION_TIME_CHANGED)

        assertEquals(twentyFourHour, refresh.measurementInputs.value.wallClock.is24Hour)
        assertEquals(1, redraws)
    }

    @Test
    fun timeZoneChangeRedrawsPlacedWidgets() {
        val refresh = watch()
        TimeZone.setDefault(TimeZone.getTimeZone(if (startZone.id == "Asia/Tokyo") "Europe/Lisbon" else "Asia/Tokyo"))

        clockBroadcast(Intent.ACTION_TIMEZONE_CHANGED)

        assertEquals(TimeZone.getDefault().id, refresh.measurementInputs.value.wallClock.timeZoneId)
        assertEquals(1, redraws)
    }

    @Test
    fun clockBroadcastThatKeepsTheStyleDoesNotRedraw() {
        watch()

        clockBroadcast(Intent.ACTION_TIME_CHANGED)

        assertEquals(0, redraws)
    }

    /** Rework 2: an open session recomposes from the published inputs, so they follow every change. */
    @Test
    fun publishedInputsFollowTheLastMeasurementChange() {
        placedWidgets = false
        val refresh = watch()
        val start = refresh.measurementInputs.value

        change { fontScale = 2f }
        change { orientation = Configuration.ORIENTATION_LANDSCAPE }
        change { densityDpi += 40 }

        assertEquals(start.copy(fontScale = 2f, densityDpi = start.densityDpi + 40), refresh.measurementInputs.value)
    }

    /** A session context created before the change must not decide the measurement. */
    @Test
    fun measuringContextTakesTheInputsOverItsBaseConfiguration() {
        val sessionStart = application.createConfigurationContext(Configuration(application.resources.configuration))
        val inputs = TextMeasurementInputs.from(sessionStart).copy(
            fontScale = 2f,
            densityDpi = sessionStart.resources.configuration.densityDpi * 2,
            locales = LocaleList(Locale.forLanguageTag("ar-EG")),
            fontWeightAdjustment = 300,
        )

        val measuring = inputs.measuringContext(sessionStart)

        assertEquals(inputs, TextMeasurementInputs.from(measuring))
        val sessionDensity = sessionStart.resources.displayMetrics.density
        assertEquals(sessionDensity * 2, measuring.resources.displayMetrics.density, 0.01f)
    }

    private fun watch(): WidgetRefresh = WidgetRefresh(
        context = application,
        update = { redraws++ },
        hasPlacedWidgets = { placedWidgets },
    ).also { it.redrawOnMeasurementChange(scope) }

    private fun clockBroadcast(action: String) {
        application.sendBroadcast(Intent(action))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun change(edit: Configuration.() -> Unit) {
        val next = Configuration(application.resources.configuration).apply(edit)
        @Suppress("DEPRECATION")
        application.resources.updateConfiguration(next, application.resources.displayMetrics)
        application.onConfigurationChanged(next)
    }
}
