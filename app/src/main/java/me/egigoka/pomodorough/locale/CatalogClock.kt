package me.egigoka.pomodorough.locale

import android.content.Context
import android.icu.text.DateTimePatternGenerator
import android.text.format.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * R55-AV12: wall-clock text uses the language of the catalog whose strings surround it, so a
 * system locale without a translation (ar-EG) gets "Ends 10:26 PM", not English text around
 * native digits and day-period markers. The 12- or 24-hour choice still follows the system,
 * as in [DateFormat.getTimeFormat]. R55-AV29 uses the same clock for History dates.
 */
internal object CatalogClock {
    /** Hours and minutes, as on the widget ("10:26 PM" or "22:26"). */
    fun time(context: Context, epochMs: Long): String {
        val locale = CatalogLocale.of(context)
        return render(DateFormat.getBestDateTimePattern(locale, hourSkeleton(context)), locale, epochMs)
    }

    /**
     * Medium date with hours and minutes, as in History ("Jan 1, 2026, 10:26 PM"). The pattern
     * comes from ICU, not [DateFormat.getBestDateTimePattern]: for en and en-US that one swaps
     * the U+202F before AM/PM for a plain space. History kept U+202F before R55-AV29, so a
     * narrow row cannot break the line between the time and its marker.
     */
    fun dateTime(context: Context, epochMs: Long): String = format(context, epochMs, dateSkeleton = "yMMMd")

    private fun format(context: Context, epochMs: Long, dateSkeleton: String): String {
        val locale = CatalogLocale.of(context)
        val skeleton = dateSkeleton + hourSkeleton(context)
        return render(DateTimePatternGenerator.getInstance(locale).getBestPattern(skeleton), locale, epochMs)
    }

    private fun hourSkeleton(context: Context): String = if (DateFormat.is24HourFormat(context)) "Hm" else "hm"

    private fun render(pattern: String, locale: Locale, epochMs: Long): String =
        SimpleDateFormat(pattern, locale).format(Date(epochMs))
}
