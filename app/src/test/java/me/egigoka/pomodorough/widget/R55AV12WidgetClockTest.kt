package me.egigoka.pomodorough.widget

import android.app.Application
import android.provider.Settings
import android.text.format.DateFormat
import androidx.test.core.app.ApplicationProvider
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import me.egigoka.pomodorough.locale.CatalogClock
import me.egigoka.pomodorough.timer.TimerSurfaceTiming
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV12: the widget end time is written in the language of the widget text. Without an
 * Arabic catalog the text is English, so the clock must not switch to Arabic-Indic digits or
 * Arabic day-period markers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV12WidgetClockTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val previousZone = TimeZone.getDefault()

    @Before
    fun fixZone() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After
    fun restoreZone() {
        TimeZone.setDefault(previousZone)
    }

    @Test
    @Config(qualifiers = "ar-rEG")
    fun egyptianArabicSystemGetsAnEnglishClockBesideEnglishText() {
        assertEndsInEnglish(statusAtTwentyTwoTwentySix())
    }

    @Test
    @Config(qualifiers = "en")
    fun englishSystemKeepsTheEnglishClock() {
        assertEndsInEnglish(statusAtTwentyTwoTwentySix())
    }

    @Test
    @Config(qualifiers = "ar-rEG")
    fun twentyFourHourSettingStillApplies() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        assertEquals("Ends 22:26", statusAtTwentyTwoTwentySix())
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun timeZoneChangeUpdatesCachedClockFormat() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        assertEquals("22:26", CatalogClock.time(context, EndsAtMs))
        val utcDateTime = CatalogClock.dateTime(context, EndsAtMs)

        TimeZone.setDefault(TimeZone.getTimeZone("GMT+02:00"))
        assertEquals("00:26", CatalogClock.time(context, EndsAtMs))
        val shiftedDateTime = CatalogClock.dateTime(context, EndsAtMs)
        assertFalse("dateTime must reflect runtime timezone change", utcDateTime == shiftedDateTime)
    }

    private fun statusAtTwentyTwoTwentySix(): String =
        WidgetText.status(context, TimerSurfaceTiming.Running(endsAtMs = EndsAtMs))

    private fun assertEndsInEnglish(status: String) {
        val skeleton = if (DateFormat.is24HourFormat(context)) "Hm" else "hm"
        val pattern = DateFormat.getBestDateTimePattern(Locale.ENGLISH, skeleton)
        val english = SimpleDateFormat(pattern, Locale.ENGLISH).format(Date(EndsAtMs))
        assertEquals("Ends $english", status)
        assertFalse(status, status.any { it in '٠'..'٩' || it in '۰'..'۹' })
        assertFalse(status, status.contains('م') || status.contains('ص'))
    }

    private companion object {
        // 2026-01-01T22:26:00Z
        const val EndsAtMs = 1_767_306_360_000L
    }
}
