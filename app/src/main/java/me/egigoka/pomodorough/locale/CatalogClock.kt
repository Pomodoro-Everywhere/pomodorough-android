package me.egigoka.pomodorough.locale

import android.content.Context
import android.icu.text.DateTimePatternGenerator
import android.text.format.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * R55-AV12: wall-clock text uses the language of the catalog whose strings surround it, so a
 * system locale without a translation (ar-EG) gets "Ends 10:26 PM", not English text around
 * native digits and day-period markers. The 12- or 24-hour choice still follows the system,
 * as in [DateFormat.getTimeFormat]. R55-AV29 uses the same clock for History dates.
 */
internal object CatalogClock {
    private val bestTimePatterns = ConcurrentHashMap<String, String>()
    private val icuPatterns = ConcurrentHashMap<String, String>()
    private val threadFormatters = ThreadLocal.withInitial { LinkedHashMap<String, SimpleDateFormat>() }
    private const val MaxCachedFormattersPerThread = 16

    /** Hours and minutes, as on the widget ("10:26 PM" or "22:26"). */
    fun time(context: Context, epochMs: Long): String {
        val locale = CatalogLocale.of(context)
        val skeleton = hourSkeleton(context)
        val pattern = bestTimePatterns.computeIfAbsent("${locale.toLanguageTag()}|$skeleton") {
            DateFormat.getBestDateTimePattern(locale, skeleton)
        }
        return render(pattern, locale, epochMs)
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
        val pattern = icuPatterns.computeIfAbsent("${locale.toLanguageTag()}|$skeleton") {
            DateTimePatternGenerator.getInstance(locale).getBestPattern(skeleton)
        }
        return render(pattern, locale, epochMs)
    }

    private fun hourSkeleton(context: Context): String = if (DateFormat.is24HourFormat(context)) "Hm" else "hm"

    private fun render(pattern: String, locale: Locale, epochMs: Long): String {
        val cache = checkNotNull(threadFormatters.get())
        val key = "${locale.toLanguageTag()}|$pattern"
        val formatter = cache[key] ?: SimpleDateFormat(pattern, locale).also { created ->
            if (cache.size >= MaxCachedFormattersPerThread) cache.clear()
            cache[key] = created
        }
        formatter.timeZone = TimeZone.getDefault()
        return formatter.format(Date(epochMs))
    }
}
